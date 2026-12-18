package rptkit.core.edit;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import rptkit.core.Tslv;
import rptkit.core.formula.FormulaChecker;
import rptkit.core.model.GroupRecord;
import rptkit.core.model.Rec;
import rptkit.core.model.Report;

/**
 * remove group:&lt;n&gt;, as the runtime's GroupController.Remove saves it (oracle: two-group statements with group
 * summaries, running totals, specified order, a chart, a subreport, group name fields and saved data).
 *
 * The group's area pair (136 .. 137: header and footer areas, their sections and objects, its 229) goes, with the
 * summaries on it (127 own [2..3], the group from 1), its name field (121 own [0] 0, [1..2] the group from 0), its
 * hidden "Group #n Order" formula and the condition formulas only its records named. Later groups count from one less
 * in their 155s (own [1..2]), summaries, name fields and running totals (128 own: the reset, then the evaluate
 * condition, each u8 0 none, 2 a group with u16 from 1, 1 a field or 3 a formula with str, u8, s16); their
 * "Group #k Name" and "@Group #k Order" become "Group #k-1 ...". 102 own [42] counts the area pairs. A formula that
 * used a summary or the name of the group keeps its text and no longer compiles, as in the designer.
 */
public final class GroupRemoveHandlers {
	private GroupRemoveHandlers() {}

	public static void register(Registry r) {
		r.verb("remove", "group", GroupRemoveHandlers::remove);
	}

	static final String REGROUP = "save: the report's saved data was not kept: a group was removed, and its saved records are not grouped "
			+ "again by RptKit. The report shows data again once it is refreshed in the designer or on the server";

	// the designer writes "Group #1", the runtime "Group #1 Name"
	static final java.util.regex.Pattern NAME = java.util.regex.Pattern.compile("Group #(\\d+)( Name)?");

	static void remove(Edit e) throws EditError {
		Report r = e.scope();
		int n = SortHandlers.number(e, r.groups.size(), "group");
		int gi = n - 1;
		for (int k = gi; k < r.groups.size(); k++) {
			GroupRecord gr = r.groups.get(k).record;
			if (gr == null) throw new EditError(e.label() + ": group " + (k + 1) + " is not one RptKit reads whole: removing a group is not possible here (use the Crystal Reports designer)");
			if (k > gi && (!gr.count.empty() || !gr.nameFormula.empty() || !gr.sortFormula.empty() || gr.topN != 0))
				throw new EditError(e.label() + ": group " + (k + 1) + " has a formula of its own (Top N, group name or sort), which RptKit cannot "
						+ "renumber: removing an earlier group is not possible in RptKit (use the Crystal Reports designer)");
		}
		List<String> secNames = new ArrayList<>();
		for (Report.Section s : groupSections(r, n)) {
			secNames.add(s.name);
			for (Report.Obj o : s.objects) {
				if (!ObjectAddHandlers.removable(e, o) && !ChartParts.handles(o))
					throw new EditError(e.label() + ": removing a group whose sections hold a " + o.kind + " object is not possible in RptKit (use the Crystal Reports designer)");
				SubreportParts.checkRemovable(e, o);
			}
		}
		Set<Integer> sums = new HashSet<>();
		for (int i = 0; i < r.summaries.size(); i++) if (r.summaries.get(i).owner == 1 && r.summaries.get(i).group == gi) sums.add(i);
		for (Report.GroupSort gs : r.groupSorts) {
			if (gs.summaryIndex < 0 || gs.summaryIndex >= r.summaries.size()) continue;
			Report.Summary s = r.summaries.get(gs.summaryIndex);
			if (s.owner == 1 && s.group > gi)
				throw new EditError(e.label() + ": group " + (s.group + 1) + " is sorted by a summary, which RptKit cannot renumber: removing an earlier group is not "
						+ "possible in RptKit (use the Crystal Reports designer)");
		}
		Set<Tslv.Record> stale = Collections.newSetFromMap(new IdentityHashMap<>());
		try {
			guard(e, r, n, sums, groupName121(r, gi), stale);
		} catch (IOException x) {
			throw new EditError(e.label() + ": " + x.getMessage());
		}

		Set<String> readBefore = TableHandlers.readFields(e);
		Map<String, Integer> labels = new HashMap<>();
		for (int i : sums) labels.put(SummaryHandlers.labelOf(r.summaries.get(i)).toLowerCase(Locale.ROOT), i);
		int name121 = groupName121(r, gi);
		List<String> names = new ArrayList<>();
		try {
			Uses before = uses(e, r);
			if (e.doc.hasSavedData()) e.doc.dropSavedDataAs(REGROUP);
			dropDeps(stale, labels, name121);
			for (String sn : secNames)
				for (Report.Obj o : new ArrayList<>(Parts.section(e.scope(), sn).objects)) {
					if (!ChartParts.handles(o)) continue;
					names.add("object " + o.name);
					ChartParts.remove(e, Parts.object(e.scope(), o.name), false);
				}
			r = e.scope();
			List<Report.Section> secs = groupSections(r, n);
			Set<String> inGroup = new HashSet<>();
			for (Report.Section s : secs) for (Report.Obj o : s.objects) { inGroup.add(o.name); names.add("object " + o.name); }
			int j121 = groupName121(r, gi);
			Set<Integer> sumsNow = new HashSet<>();
			for (int i = 0; i < r.summaries.size(); i++) if (r.summaries.get(i).owner == 1 && r.summaries.get(i).group == gi) sumsNow.add(i);
			List<Report.Obj> elsewhere = new ArrayList<>();
			for (Report.Section s : r.sections()) {
				if (secs.contains(s)) continue;
				for (Report.Obj o : s.objects) {
					boolean heading = o.fieldObjectName != null && inGroup.contains(o.fieldObjectName);
					boolean shows = o.tag == 159 && ((o.refKind == 2 && sumsNow.contains(o.refIndex)) || (o.refKind == 4 && j121 >= 0 && o.refIndex == j121));
					if (heading || shows) { elsewhere.add(o); names.add("object " + o.name); }
				}
			}
			if (!elsewhere.isEmpty()) {
				NewObjects.removeObjects(e, elsewhere);
				NewObjects.reload(e);
				r = e.scope();
				secs = groupSections(r, n);
			}
			for (Report.Section s : secs)
				for (Report.Obj o : s.objects) {
					NewObjects.removeEmbedding(e, o);
					SubreportParts.drop(e, o);
				}
			Set<Integer> gone = new HashSet<>();
			for (Report.Section s : secs) gone.add(s.globalIndex);
			endsBefore(r, gone);
			for (Report.Section s : secs) NewObjects.objectsGone(e, s.globalIndex, null);
			int[] head = range(r, n, "GroupHeader"), foot = range(r, n, "GroupFooter");

			Records rs = e.doc.contents(r);
			Tslv.Record pair = r.groups.get(gi).pair.src;
			List<Tslv.Record> block = rs.group(pair);
			rs.removeGroup(pair);
			if (foot != null) NewObjects.shiftSectionIndexes(e, foot[1] + 1, -(foot[1] - foot[0] + 1));
			if (head != null) NewObjects.shiftSectionIndexes(e, head[1] + 1, -(head[1] - head[0] + 1));
			for (int k = gi + 1; k < r.groups.size(); k++)
				for (Tslv.Record x : rs.group(r.groups.get(k).pair.src)) groupFrom(x, k);
			pairCount(e, r, -1);

			NewObjects.reload(e);
			removeSummaries(e, gi);
			removeGroupName(e, gi);
			for (String w : runningTotals(e, n)) e.warn(e.label() + ": " + w);
			NewObjects.reload(e);
			NewObjects.dropFormulas(e, e.scope(), block);
			renameOrders(e, n);
			warnStale(e, stale);
			prune(e, before);
			TableHandlers.pruneUnread(e, readBefore);
		} catch (IOException x) {
			throw new EditError(e.label() + ": " + x.getMessage());
		}
		NewObjects.reload(e);
		if (!names.isEmpty()) e.warn(e.label() + ": removing it also removed " + String.join(", ", names));
		e.change(e.label() + ": removed");
	}

	static List<Report.Section> groupSections(Report r, int n) {
		List<Report.Section> out = new ArrayList<>();
		for (Report.Area a : r.areas)
			if ((a.kind.equals("GroupHeader") || a.kind.equals("GroupFooter")) && a.groupNumber == n) out.addAll(a.sections);
		out.sort((x, y) -> x.globalIndex - y.globalIndex);
		return out;
	}

	/** The first and last print-order index of the sections of a group's header or footer, or null. */
	static int[] range(Report r, int n, String kind) {
		int lo = Integer.MAX_VALUE, hi = -1;
		for (Report.Area a : r.areas) {
			if (!a.kind.equals(kind) || a.groupNumber != n) continue;
			for (Report.Section s : a.sections) { lo = Math.min(lo, s.globalIndex); hi = Math.max(hi, s.globalIndex); }
		}
		return hi < 0 ? null : new int[] {lo, hi};
	}

	/** The index among the 121s of a report group's name field, or -1 (a chart's own [0] is 3). */
	static int groupName121(Report r, int gi) {
		int i = 0;
		for (Rec k : r.fieldBlock.kids) {
			if (k.tag != 121) continue;
			byte[] own = new Layered(k.src).own(0);
			if (own.length >= 3 && own[0] == 0 && Bytes.u16(own, 1) == gi) return i;
			i++;
		}
		return -1;
	}

	/**
	 * What may name the summaries and name field that go: formulas (compiled again, noted in stale), field objects and
	 * group sorts (they go too), and the group's own records. Anything else (a text's field element, a chart or
	 * cross-tab elsewhere) is refused.
	 */
	static void guard(Edit e, Report r, int n, Set<Integer> sums, int name121, Set<Tslv.Record> stale) throws EditError, IOException {
		Records rs = e.doc.contents(r);
		Set<Tslv.Record> own = Collections.newSetFromMap(new IdentityHashMap<>());
		own.addAll(rs.group(r.groups.get(n - 1).pair.src));
		for (Report.Section s : r.sections())
			for (Report.Obj o : s.objects) {
				if (own.contains(o.rec.src)) continue;
				for (Report.Paragraph p : o.paragraphs)
					for (Report.Element el : p.elements)
						if ((el.refKind == 2 && sums.contains(el.refIndex)) || (el.refKind == 4 && name121 >= 0 && el.refIndex == name121))
							throw new EditError(e.label() + ": text " + o.name + " shows " + el.field + ", which goes with the group: change the text first");
			}
		Map<String, Integer> labels = new HashMap<>();
		for (int i : sums) labels.put(SummaryHandlers.labelOf(r.summaries.get(i)), i);
		List<Tslv.Record> list = rs.list();
		for (int i = 0; i < list.size(); i++) {
			Tslv.Record x = list.get(i);
			if (x.length() == 0 || own.contains(x)) continue;
			boolean names = name121 >= 0 && namesGroupName(x, name121);
			for (Map.Entry<String, Integer> m : labels.entrySet()) if (!names && Refs.refers(x, m.getKey(), 2, m.getValue())) names = true;
			if (!names) continue;
			int t = x.tag();
			if (t == 119) { stale.add(x); continue; }
			if (t == 159 || t == 41 || t == 127 || t == 121) continue;
			int top = i;
			while (top > 0 && !isObject(list.get(top).tag())) top--;
			throw new EditError(e.label() + ": " + (isObject(list.get(top).tag()) ? "object " + NewObjects.name158(list.get(top)) : "record " + t)
					+ " uses a summary or the name of the group: removing the group is not possible in RptKit while it does (use the Crystal Reports designer)");
		}
	}

	static boolean isObject(int tag) {
		return tag == 159 || tag == 161 || tag == 163 || tag == 165 || tag == 167 || tag == 170 || tag == 172 || tag == 175 || tag == 177 || tag == 180 || tag == 386;
	}

	static boolean namesGroupName(Tslv.Record x, int idx) {
		for (byte[] own : Refs.levels(x))
			for (int[] at : Refs.names(own))
				if (NAME.matcher(Refs.text(own, at[0], at[1])).matches() && Refs.isRef(own, at[0], at[1], 4, idx)) return true;
		return false;
	}

	/**
	 * A line or box from a section that stays, ending in a section that goes, ends at the bottom of the nearest section
	 * before it that stays, as when a section goes (SectionAddHandlers.endsBefore).
	 */
	static void endsBefore(Report r, Set<Integer> gone) {
		for (Report.Section t : r.sections()) {
			if (gone.contains(t.globalIndex)) continue;
			for (Report.Obj o : t.objects) {
				if (o.tag != 170 && o.tag != 172) continue;
				Layered l = new Layered(o.rec.src);
				byte[] own = l.ownOf(169);
				if (own.length < 2 || !gone.contains(Bytes.u16(own, 0))) continue;
				int end = Bytes.u16(own, 0);
				Report.Section prev = null;
				for (Report.Section p : r.sections())
					if (!gone.contains(p.globalIndex) && p.globalIndex < end && (prev == null || p.globalIndex > prev.globalIndex)) prev = p;
				if (prev == null) continue;
				int h = NewObjects.heightCount(prev.rec.src)[0];
				int bottom = Math.max(0, h - 1);
				l.setOwnOf(169, Placement.lineEnd(own, prev.globalIndex, null, bottom, null));
				l.commit();
				NewObjects.base158(o.rec.src, null, prev == t ? Math.abs(bottom - o.top) : h, null);
			}
		}
	}

	static void groupFrom(Tslv.Record x, int k) {
		if (x.length() == 0) return;
		Layered l = new Layered(x);
		int lv = l.level(155);
		if (lv < 0) return;
		byte[] b = Bytes.copy(l.own(lv));
		if (b.length < 3 || (b[0] & 0xff) != 3 || Bytes.u16(b, 1) != k) return;
		Bytes.put16(b, 1, k - 1);
		l.setOwn(lv, b);
		l.commit();
	}

	/** 102 own [42]: the number of area pairs. */
	static void pairCount(Edit e, Report r, int by) throws IOException {
		for (Tslv.Record rec : e.doc.contents(r).list()) {
			if (rec.tag() != 102) continue;
			Layered l = new Layered(rec);
			byte[] b = Bytes.copy(l.own(0));
			if (b.length > 42 && (b[42] & 0xff) + by >= 0) {
				b[42] = (byte) ((b[42] & 0xff) + by);
				l.setOwn(0, b);
				l.commit();
			}
			return;
		}
	}

	/** The summaries on the group go, with the group sorts on them; those on later groups count from one less. */
	static void removeSummaries(Edit e, int gi) throws IOException, EditError {
		boolean sorts = false;
		while (true) {
			Report r = e.scope();
			int idx = -1;
			for (int i = r.summaries.size() - 1; i >= 0 && idx < 0; i--) if (r.summaries.get(i).owner == 1 && r.summaries.get(i).group == gi) idx = i;
			if (idx < 0) break;
			Records rs = e.doc.contents(r);
			Report.Summary s = r.summaries.get(idx);
			List<Tslv.Record> gone = new ArrayList<>();
			for (Tslv.Record x : rs.list()) if (x.tag() == 41 && x.length() > 0 && Refs.refers(x, SummaryHandlers.labelOf(s), 2, idx)) gone.add(x);
			for (Tslv.Record x : gone) rs.removeGroup(x);
			sorts |= !gone.isEmpty();
			Map<String, int[]> moves = new HashMap<>();
			for (int i = idx + 1; i < r.summaries.size(); i++) moves.put(SummaryHandlers.labelOf(r.summaries.get(i)) + "\0" + i, new int[] {i, i - 1});
			rs.removeGroup(s.rec.src);
			SummaryHandlers.count(r.fieldBlock, 8, -1);
			if (!moves.isEmpty()) Refs.each(Refs.streams(e.doc, r), (tag, own) -> Refs.renumber(own, moves, 2, tag));
			NewObjects.reload(e);
		}
		Report r = e.scope();
		for (Report.Summary s : r.summaries) {
			if (s.owner != 1 || s.group <= gi) continue;
			Layered l = new Layered(s.rec.src);
			byte[] b = Bytes.copy(l.own(0));
			Bytes.put16(b, 2, s.group);
			l.setOwn(0, b);
			l.commit();
		}
		if (sorts) {
			Records rs = e.doc.contents(r);
			int left = 0;
			for (Tslv.Record x : rs.list()) if (x.tag() == 41 && x.length() > 0 && SummaryHandlers.summarySort(x)) left++;
			for (Tslv.Record x : rs.list()) {
				if (x.tag() != 102) continue;
				Layered l = new Layered(x);
				byte[] own = Bytes.copy(l.own(0));
				if (own.length > 40) { own[40] = (byte) left; l.setOwn(0, own); l.commit(); }
				break;
			}
		}
		NewObjects.reload(e);
	}

	/**
	 * The group's name field goes and a later group's counts from one less. A reference to a name field (a string, kind
	 * 4, its index among the 121s) follows the field's new index; a later group's "Group #k Name" becomes "Group #k-1
	 * Name" (a chart's group names keep theirs).
	 */
	static void removeGroupName(Edit e, int gi) throws IOException {
		Report r = e.scope();
		int j = -1, i = 0;
		Map<Integer, Integer> renames = new HashMap<>();
		Tslv.Record gone = null;
		for (Rec k : r.fieldBlock.kids) {
			if (k.tag != 121) continue;
			Layered l = new Layered(k.src);
			byte[] own = l.own(0);
			if (own.length >= 3 && own[0] == 0) {
				int g = Bytes.u16(own, 1);
				if (g == gi && gone == null) { j = i; gone = k.src; }
				else if (g > gi) {
					byte[] b = Bytes.copy(own);
					Bytes.put16(b, 1, g - 1);
					l.setOwn(0, b);
					l.commit();
					renames.put(i, g);
				}
			}
			i++;
		}
		if (gone == null && renames.isEmpty()) return;
		if (gone != null) {
			e.doc.contents(r).removeGroup(gone);
			SummaryHandlers.count(r.fieldBlock, 10, -1);
		}
		int removed = j;
		Refs.each(Refs.streams(e.doc, r), (tag, own) -> nameRefs(own, tag, removed, renames));
	}

	static byte[] nameRefs(byte[] own, int tag, int removed, Map<Integer, Integer> renames) {
		List<int[]> at = Refs.names(own);
		byte[] b = own;
		for (int i = at.size() - 1; i >= 0; i--) {
			int q = at.get(i)[0], len = at.get(i)[1], end = q + 4 + len;
			if (end > b.length) continue;
			java.util.regex.Matcher m = NAME.matcher(Refs.text(b, q, len));
			if (!m.matches()) continue;
			int ip;
			if (end + 3 <= b.length && (b[end] & 0xff) == 4) ip = end + 1;
			else if (end + 4 <= b.length && b[end] == 0 && (b[end + 1] & 0xff) == 4) ip = end + 2;
			else continue;
			int idx = Bytes.u16(b, ip);
			int ni = removed >= 0 && idx > removed ? idx - 1 : idx;
			Integer to = renames.get(idx);
			String nu = to != null && Integer.parseInt(m.group(1)) == to + 1 ? "Group #" + to + (m.group(2) == null ? "" : " Name") : null;
			if (ni == idx && nu == null) continue;
			if (b == own) b = Bytes.copy(own);
			Bytes.put16(b, ip, ni);
			if ((tag == 159 || tag == 196 || (tag == 64 && (b[b.length - 1] & 0xff) == 4)) && b.length >= 3 && Bytes.u16(b, b.length - 3) == idx) Bytes.put16(b, b.length - 3, ni);
			if (nu != null) b = Bytes.splice(b, q, 4 + len, Bytes.str(nu));
		}
		return b == own ? null : b;
	}

	/** A running total on the group loses that condition; one on a later group counts from one less. */
	static List<String> runningTotals(Edit e, int n) {
		List<String> out = new ArrayList<>();
		for (Report.RunningTotal t : e.scope().runningTotals) {
			Layered l = new Layered(t.rec.src);
			byte[] b = l.own(0), o = b;
			int q = 0;
			for (int part = 0; part < 2 && q < b.length; part++) {
				int type = b[q] & 0xff;
				if (type == 2 && q + 3 <= b.length) {
					int g = Bytes.u16(b, q + 1);
					if (g == n) {
						b = Bytes.splice(b, q, 3, new byte[] {0});
						out.add("running total " + t.name + (part == 0 ? " no longer resets (it reset on a change of this group)"
							: " is now evaluated for each record (it was evaluated on a change of this group)"));
						q += 1;
						continue;
					}
					if (g > n) {
						if (b == o) b = Bytes.copy(o);
						Bytes.put16(b, q + 1, g - 1);
					}
					q += 3;
				} else if (type == 1 || type == 3) q += 1 + Bytes.strSize(b, q + 1) + 3;
				else q += 1;
			}
			if (b != o) { l.setOwn(0, b); l.commit(); }
		}
		return out;
	}

	static void renameOrders(Edit e, int n) throws IOException, EditError {
		NewObjects.reload(e);
		Report r = e.scope();
		for (int k = n + 1; k <= r.groups.size() + 1; k++) {
			String old = "Group #" + k + " Order", nu = "Group #" + (k - 1) + " Order";
			for (int i = 0; i < r.formulas.size(); i++) {
				Report.Formula f = r.formulas.get(i);
				if (f.kind == 0 || !f.name.equals(old)) continue;
				Layered l = new Layered(f.rec.src);
				int l113 = l.level(113);
				l.setOwn(l113, Bytes.setStr(l.own(l113), 0, nu));
				l.commit();
				int idx = i;
				Refs.each(Refs.streams(e.doc, r), (tag, own) -> Refs.rename(own, "@" + old, "@" + nu, idx));
			}
		}
		NewObjects.reload(e);
	}

	/**
	 * The formulas that named a summary or the name field that went keep their text, and their other dependencies (oracle:
	 * a section's suppress formula on GroupName of the group and the next group's name keeps the latter, renamed).
	 */
	static void dropDeps(Set<Tslv.Record> stale, Map<String, Integer> sums, int name121) {
		for (Tslv.Record x : stale) {
			Layered l = new Layered(x);
			int lv = l.level(118);
			if (lv < 0) continue;
			byte[] own = l.own(lv);
			int n = Bytes.u16(own, 0), q = 2, kept = 0;
			java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
			for (int i = 0; i < n; i++) {
				int sz = Bytes.strSize(own, q), kind = own[q + sz] & 0xff, idx = Bytes.u16(own, q + sz + 1);
				String s = Bytes.str(own, q);
				boolean gone = s != null && ((kind == 2 && Integer.valueOf(idx).equals(sums.get(s.toLowerCase(Locale.ROOT))))
						|| (kind == 4 && idx == name121 && NAME.matcher(s).matches()));
				if (!gone) {
					out.write(own, q, sz + 3);
					kept++;
				}
				q += sz + 3;
			}
			if (kept == n) continue;
			byte[] count = new byte[2];
			Bytes.put16(count, 0, kept);
			l.setOwn(lv, Bytes.cat(count, out.toByteArray(), java.util.Arrays.copyOfRange(own, q, own.length)));
			l.commit();
		}
	}

	static void warnStale(Edit e, Set<Tslv.Record> stale) {
		Report r = e.scope();
		List<Report.Formula> all = new ArrayList<>(r.formulas);
		for (Rec k : r.body.kids) {
			if (k.tag != 119 || !stale.contains(k.src)) continue;
			Rec b = k.self(118);
			if (b == null) continue;
			int kind = Fx.options(java.util.Arrays.copyOfRange(b.body, b.own, b.body.length))[0] & 0xff;
			if (kind != 1 && kind != 2) continue;
			String text = kind == 1 ? r.recordSelection : r.groupSelection;
			Fx.Compiled c = Fx.compile(r, text, kind == 1 ? r.recordSelectionBasic : r.groupSelectionBasic, FormulaChecker.Context.SELECTION);
			if (!c.ok) e.warn(e.label() + ": the " + (kind == 1 ? "record" : "group") + " selection no longer compiles: " + Fx.atMessage(c.error).replace("':\n", "': "));
		}
		for (Report.Formula f : all) {
			if (f.rec == null || !stale.contains(f.rec.src)) continue;
			Fx.Compiled c = Fx.compile(r, f.text, f.basic, f.kind == 0 ? FormulaChecker.Context.FORMULA : FormulaChecker.Context.CONDITION);
			if (!c.ok) e.warn(e.label() + ": " + (f.kind == 0 ? "formula " : "condition formula ") + f.name + " no longer compiles: " + Fx.atMessage(c.error).replace("':\n", "': "));
		}
	}

	/** A 119's compiled dependency list (118 own: u16 count, then str, u8 kind, u16 index each) is emptied. */
	static void clearDeps(Tslv.Record rec) {
		Layered l = new Layered(rec);
		int lv = l.level(118);
		if (lv < 0) return;
		byte[] own = l.own(lv);
		int n = Bytes.u16(own, 0), q = 2;
		if (n == 0) return;
		for (int i = 0; i < n; i++) q += Bytes.strSize(own, q) + 3;
		l.setOwn(lv, Bytes.cat(new byte[2], java.util.Arrays.copyOfRange(own, q, own.length)));
		l.commit();
	}

	/** The user formulas (119) and running totals (lower case) in use, and the summaries (127) something names. */
	static final class Uses {
		final Set<Tslv.Record> formulas = Collections.newSetFromMap(new IdentityHashMap<>());
		final Set<String> runningTotals = new HashSet<>();
		final Set<Tslv.Record> summaries = Collections.newSetFromMap(new IdentityHashMap<>());
	}

	/**
	 * In use, as the runtime has it: what a record other than a formula's names, and what the dependencies of the
	 * condition formulas and of the formulas in use name. A running total's condition formulas count while the running
	 * total does.
	 */
	static Uses uses(Edit e, Report r) throws IOException {
		Uses u = new Uses();
		Map<String, Report.Formula> formulas = new HashMap<>();
		for (Report.Formula f : r.userFormulas()) formulas.put("@" + f.name.toLowerCase(Locale.ROOT), f);
		Map<String, List<Report.Formula>> conditions = new HashMap<>();
		Set<Integer> ofTotals = new HashSet<>();
		for (Report.RunningTotal t : r.runningTotals) {
			List<Report.Formula> c = new ArrayList<>();
			for (int i : new int[] {t.resetType == 3 ? t.resetFormula : -1, t.evalType == 3 ? t.evalFormula : -1})
				if (i >= 0 && i < r.formulas.size()) { c.add(r.formulas.get(i)); ofTotals.add(i); }
			conditions.put(t.name.toLowerCase(Locale.ROOT), c);
		}
		java.util.ArrayDeque<Report.Formula> todo = new java.util.ArrayDeque<>();
		for (int i = 0; i < r.formulas.size(); i++) if (r.formulas.get(i).kind != 0 && !ofTotals.contains(i)) todo.add(r.formulas.get(i));
		Records rs = e.doc.contents(r);
		for (Tslv.Record x : rs.list()) {
			int t = x.tag();
			if (x.length() == 0 || t == 119) continue;
			for (byte[] own : Refs.levels(x))
				for (int[] at : Refs.names(own)) {
					String s = Refs.text(own, at[0], at[1]).toLowerCase(Locale.ROOT);
					if (Refs.isRef(own, at[0], at[1], 1, -1)) use(u, formulas.get(s), todo);
					else if (t != 128 && s.startsWith("#") && Refs.isRef(own, at[0], at[1], 9, -1)) total(u, s.substring(1), conditions, todo);
				}
		}
		while (!todo.isEmpty()) {
			Report.Formula f = todo.poll();
			for (int k = 0; k < f.dependencies.size() && k < f.dependencyKinds.size(); k++) {
				String d = f.dependencies.get(k).toLowerCase(Locale.ROOT);
				int kind = f.dependencyKinds.get(k);
				if (kind == 1) use(u, formulas.get(d), todo);
				else if (kind == 9 && d.startsWith("#")) total(u, d.substring(1), conditions, todo);
			}
		}
		for (int i = 0; i < r.summaries.size(); i++) if (SummaryHandlers.named(e, r, i)) u.summaries.add(r.summaries.get(i).rec.src);
		return u;
	}

	static void use(Uses u, Report.Formula f, java.util.Deque<Report.Formula> todo) {
		if (f != null && f.rec != null && u.formulas.add(f.rec.src)) todo.add(f);
	}

	static void total(Uses u, String name, Map<String, List<Report.Formula>> conditions, java.util.Deque<Report.Formula> todo) {
		if (u.runningTotals.add(name) && conditions.containsKey(name)) todo.addAll(conditions.get(name));
	}

	/**
	 * What only the group used is written as the runtime writes what is not in use: a formula without dependencies (its
	 * options and type kept), a running total's condition formulas likewise, and a summary nothing names goes (oracle:
	 * the group's field formula; the running totals only the group's footer showed; grand totals only a formula of the
	 * group's footer named).
	 */
	static void prune(Edit e, Uses before) throws IOException, EditError {
		boolean any = true;
		while (any) {
			any = false;
			NewObjects.reload(e);
			Report r = e.scope();
			Uses now = uses(e, r);
			for (Report.Formula f : r.userFormulas()) {
				if (f.rec == null || !before.formulas.contains(f.rec.src) || now.formulas.contains(f.rec.src) || f.dependencies.isEmpty()) continue;
				clearDeps(f.rec.src);
				any = true;
			}
			for (Report.RunningTotal t : r.runningTotals) {
				String k = t.name.toLowerCase(Locale.ROOT);
				if (!before.runningTotals.contains(k) || now.runningTotals.contains(k)) continue;
				for (int i : new int[] {t.resetType == 3 ? t.resetFormula : -1, t.evalType == 3 ? t.evalFormula : -1}) {
					if (i < 0 || i >= r.formulas.size() || r.formulas.get(i).dependencies.isEmpty()) continue;
					clearDeps(r.formulas.get(i).rec.src);
					any = true;
				}
			}
			if (any) NewObjects.reload(e);
			for (int i = e.scope().summaries.size() - 1; i >= 0; i--) {
				Report sc = e.scope();
				if (i >= sc.summaries.size() || !before.summaries.contains(sc.summaries.get(i).rec.src) || SummaryHandlers.named(e, sc, i)) continue;
				SummaryHandlers.dropIfUnused(e, i);
				any = true;
			}
		}
		NewObjects.reload(e);
	}
}
