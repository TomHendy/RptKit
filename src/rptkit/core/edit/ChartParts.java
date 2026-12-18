package rptkit.core.edit;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import rptkit.core.Tslv;
import rptkit.core.chart.Charts;
import rptkit.core.model.Rec;
import rptkit.core.model.Report;

/**
 * Removing a chart (180) or a cross-tab (185) without the runtime (oracle probes w4/charts b1, b2).
 *
 * The runtime's save takes out, besides the object's records:
 * - the hidden order formulas only the object's groups named ("@Detail Value Grid #N Order" for a chart,
 *   "@Row #N Order" / "@Column #N Order" for a cross-tab), and a cross-tab's "No Summarized Fields" formula;
 * - the group name records (121) of those groups: own [0] the kind (1 column, 2 row, 3 chart), [1..2] N, the number
 *   in the order formula's name (a cross-tab's is written with thousands separators: "#22,016"); the field block's
 *   count of them (110 own [10..11]) goes down;
 * - the summaries (127 in the field block) nothing else names (a cross-tab's summaries);
 * - a chart's CHART stream (its template).
 * With saved data, the runtime groups the saved records again for what is left (DataSourceManager: the chart's grid
 * goes, the lists are numbered again); that is not done here: the saved data is dropped with a warning that says so,
 * and rptkit runs the edit on the runtime when it is there.
 */
final class ChartParts {
	private ChartParts() {}

	static final String DROPPED = "save: the report's saved data was not kept: a %s was removed, and the saved data's groups and totals are "
			+ "not made again by RptKit. The report shows data again once it is refreshed in the designer or on the server";

	static final Pattern ORDER = Pattern.compile("#([0-9,]+) Order$");

	static boolean handles(Report.Obj o) {
		return o.tag == 180 || o.tag == 185;
	}

	static void remove(Edit e, Report.Obj o) throws EditError {
		remove(e, o, true);
	}

	/** Removes a chart or cross-tab; with a change line or not (when its section goes, the section's warning names it). */
	static void remove(Edit e, Report.Obj o, boolean changeLine) throws EditError {
		Report r = e.scope();
		boolean chart = o.tag == 180;
		// the order formulas the object's groups name, and their numbers
		Set<Integer> numbers = new HashSet<>();
		List<Rec> g229 = new ArrayList<>();
		o.rec.findAll(229, g229);
		for (Rec g : g229) {
			for (String s : strings(g.body)) {
				Matcher m = ORDER.matcher(s);
				if (s.startsWith("@") && m.find()) {
					try {
						numbers.add(Integer.parseInt(m.group(1).replace(",", "")));
					} catch (NumberFormatException x) {
						// not a number: no group name record names it
					}
				}
			}
		}
		// the group name fields the object's groups name ("Group #61 Name", kind 4, the index among the 121s): a chart's
		// 121 counts its N from 0, so its number need not be the one in the order formula's name
		Set<Integer> named = new HashSet<>();
		for (Rec g : g229)
			for (int[] at : Refs.names(g.body)) {
				byte[] b = g.body;
				int q = at[0] + 4 + at[1];
				if (q + 3 <= b.length && (b[q] & 0xff) == 4) named.add(Bytes.u16(b, q + 1));
				else if (q + 4 <= b.length && b[q] == 0 && (b[q + 1] & 0xff) == 4) named.add(Bytes.u16(b, q + 2));
			}
		Charts.Chart c = chart ? Charts.find(r, o.name) : null;
		String stream = c == null ? null : c.streamPath;
		// the summaries the object's records name (a cross-tab's cells)
		Set<String> sums = new HashSet<>();
		List<Rec> all = new ArrayList<>();
		collect(o.rec, all);
		for (int i = 0; i < r.summaries.size(); i++) {
			String label = SummaryHandlers.labelOf(r.summaries.get(i));
			for (Rec x : all) {
				if (x.src != null && Refs.refers(x.src, label, 2, i)) {
					sums.add(label + "\0" + i);
					break;
				}
			}
		}
		// a cross-tab's own summaries carry its number (184 own [20]) in their 127 own: the placeholder of an empty
		// cross-tab ("No Summarized Fields") is named by nothing else
		int ctId = -1;
		if (!chart) {
			Rec b = o.rec.self(184);
			if (b != null && b.own + 20 < b.body.length) ctId = b.body[b.own + 20] & 0xff;
		}
		// first: the saved data's lists name the object's formulas and groups
		if (e.doc.hasSavedData()) e.doc.dropSavedDataAs(String.format(DROPPED, chart ? "chart" : "cross-tab"));
		try {
			NewObjects.removeObjects(e, Collections.singletonList(o));
			FormulaHandlers.reload(e);
			// group name records
			Report now = e.scope();
			if ((!numbers.isEmpty() || !named.isEmpty()) && now.fieldBlock != null) {
				Records rs = e.doc.contents(now);
				int gone = 0, index = 0;
				List<Integer> removed = new ArrayList<>();
				for (Rec k : new ArrayList<>(now.fieldBlock.kids)) {
					if (k.tag != 121 || k.src == null) continue;
					int at = k.own;
					int kind = at < k.body.length ? k.body[at] & 0xff : -1;
					int n = at + 3 <= k.body.length ? (k.body[at + 1] & 0xff) << 8 | (k.body[at + 2] & 0xff) : -1;
					if (kind >= 1 && kind <= 3 && (numbers.contains(n) || named.contains(index))) {
						rs.removeGroup(k.src);
						removed.add(index);
						gone++;
					}
					index++;
				}
				// the group name references (a name, kind 4, u16 index into the 121 list) after them move down
				for (int i = removed.size() - 1; i >= 0; i--) {
					int k = removed.get(i);
					Refs.each(Refs.streams(e.doc, now), (tag, own) -> groupNameRenumber(own, k, tag));
				}
				if (gone > 0) {
					SummaryHandlers.count(now.fieldBlock, 10, -gone);
					FormulaHandlers.reload(e);
				}
			}
			// summaries nothing names any more, from the last
			for (int i = e.scope().summaries.size() - 1; i >= 0; i--) {
				Report sc = e.scope();
				if (i >= sc.summaries.size()) continue;
				String label = SummaryHandlers.labelOf(sc.summaries.get(i));
				boolean was = false;
				for (String s : sums) if (s.startsWith(label + "\0")) was = true;
				if (!was && ctId > 0) {
					Rec x = sc.summaries.get(i).rec;
					int n = x.body.length;
					was = x.own <= n - 4 && Bytes.u16(x.body, n - 4) == 0 && Bytes.u16(x.body, n - 2) == ctId;
				}
				if (was) SummaryHandlers.dropIfUnused(e, i, true);
			}
			// a cross-tab's placeholder formula goes with the last cross-tab
			if (!chart) dropNoSummarized(e);
		} catch (IOException x) {
			throw new EditError(e.label() + ": " + x.getMessage());
		}
		if (stream != null) {
			rptkit.core.Report codec = e.doc.src.codec;
			for (java.util.Iterator<rptkit.core.Report.Part> it = codec.parts.iterator(); it.hasNext();) {
				rptkit.core.Report.Part p = it.next();
				if (p.path().equals(stream)) {
					codec.cfb.remove(p.path());
					it.remove();
				}
			}
			// the streams numbered after the CHARTs move down one when the last CHART goes, as the runtime numbers
			// them (runs/remove2: AnalysisGridsStream 4l -> 3l); a CHART left above it keeps its number, and so do they
			Matcher m = ChartNew.STREAM_NUMBER.matcher(stream.substring(stream.lastIndexOf('/') + 1));
			if (m.find()) {
				int n = Integer.parseInt(m.group(2));
				boolean above = false;
				for (String p : Charts.chartStreams(e.scope())) {
					Matcher q = ChartNew.STREAM_NUMBER.matcher(p.substring(p.lastIndexOf('/') + 1));
					if (q.find() && Integer.parseInt(q.group(2)) > n) above = true;
				}
				if (!above && !SdkDefaults.on(e)) ChartNew.moveAfterCharts(e, e.scope(), n + 1, -1);
			}
		}
		if (changeLine) e.change(e.label() + ": removed");
	}

	/** "No Summarized Fields" (a hidden formula every cross-tab shares) goes when no cross-tab is left. */
	static void dropNoSummarized(Edit e) throws IOException, EditError {
		Report r = e.scope();
		for (Report.Section s : r.sections()) for (Report.Obj x : s.objects) if (x.tag == 185) return;
		for (int i = r.formulas.size() - 1; i >= 0; i--) {
			Report.Formula f = r.formulas.get(i);
			if (f.kind == 0 || f.rec == null || !"No Summarized Fields".equals(f.name)) continue;
			if (NewObjects.named(e, r, f, i)) return;
			Records rs = e.doc.contents(r);
			java.util.Map<String, int[]> moves = new java.util.HashMap<>();
			for (int j = i + 1; j < r.formulas.size(); j++) moves.put("@" + r.formulas.get(j).name + "\0" + j, new int[] {j, j - 1});
			rs.removeGroup(f.rec.src);
			Refs.each(Refs.streams(e.doc, r), (tag, own) -> Refs.renumber(own, moves, 1, tag));
			SummaryHandlers.count(r.fieldBlock, 4, -1);
			e.doc.reload();
			return;
		}
	}

	static final Pattern GROUP_NAME = Pattern.compile("^((Group|Row|Column) #[0-9,]+ Name|GroupName ?\\(.*)$");

	/** Moves the group name references above index k down one (returns null when nothing changed). */
	static byte[] groupNameRenumber(byte[] own, int k, int tag) {
		return groupNameShift(own, k + 1, -1, tag);
	}

	/** The group name indexes (kind 4, u16) a record's own bytes name. */
	static List<Integer> groupNameRefs(byte[] own) {
		List<Integer> out = new ArrayList<>();
		for (int[] at : Refs.names(own)) {
			String s = Refs.text(own, at[0], at[1]);
			if (!GROUP_NAME.matcher(s).find()) continue;
			int q = at[0] + 4 + at[1];
			if (q + 3 > own.length || (own[q] & 0xff) != 4) continue;
			int idx = Bytes.u16(own, q + 1);
			if (idx != 0xffff) out.add(idx);
		}
		return out;
	}

	/** Moves the group name references at index from or above by delta (returns null when nothing changed). */
	static byte[] groupNameShift(byte[] own, int from, int delta, int tag) {
		return groupNameMap(own, i -> i >= from ? i + delta : i, tag);
	}

	/** Gives each group name reference the index f maps it to (returns null when nothing changed). */
	static byte[] groupNameMap(byte[] own, java.util.function.IntUnaryOperator f, int tag) {
		byte[] b = null;
		for (int[] at : Refs.names(own)) {
			String s = Refs.text(own, at[0], at[1]);
			if (!GROUP_NAME.matcher(s).find()) continue;
			int q = at[0] + 4 + at[1];
			byte[] cur = b == null ? own : b;
			if (q + 3 > cur.length || (cur[q] & 0xff) != 4) continue;
			int idx = Bytes.u16(cur, q + 1);
			if (idx == 0xffff) continue;
			int to = f.applyAsInt(idx);
			if (to == idx) continue;
			if (b == null) b = Bytes.copy(own);
			Bytes.put16(b, q + 1, to);
			if (tag == 159 && b.length - 3 >= q + 3 && Bytes.u16(b, b.length - 3) == idx) Bytes.put16(b, b.length - 3, to);
		}
		return b;
	}

	static void collect(Rec r, List<Rec> out) {
		out.add(r);
		for (Rec k : r.kids) collect(k, out);
	}

	/** The length-prefixed (u32) strings of a record body, as text. */
	static List<String> strings(byte[] b) {
		List<String> out = new ArrayList<>();
		for (int i = 0; i + 4 < b.length; i++) {
			int n = (b[i] & 0xff) << 24 | (b[i + 1] & 0xff) << 16 | (b[i + 2] & 0xff) << 8 | (b[i + 3] & 0xff);
			if (n < 2 || n > 300 || i + 4 + n > b.length || b[i + 4 + n - 1] != 0) continue;
			boolean ok = true;
			for (int j = i + 4; j < i + 4 + n - 1 && ok; j++) ok = b[j] >= 32 && b[j] < 127;
			if (!ok) continue;
			out.add(new String(b, i + 4, n - 1, java.nio.charset.StandardCharsets.ISO_8859_1));
			i += 3 + n;
		}
		return out;
	}
}
