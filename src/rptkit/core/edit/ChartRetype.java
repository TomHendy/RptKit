package rptkit.core.edit;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import rptkit.core.Json.Obj;
import rptkit.core.chart.ChartView;
import rptkit.core.chart.Charts;
import rptkit.core.chart.Tf3;
import rptkit.core.model.Rec;
import rptkit.core.model.Report;

/**
 * An existing chart's type, subtype and direction: "set object:<chart>" with ChartStyle.Type, ChartStyle.Subtype and
 * ChartStyle.IsVertical, set together.
 *
 * What the runtime writes (oracle: ChartStyle.Type through the SDK, on charts RptKit made and on designer-made pies,
 * vertical and horizontal):
 * - the definition record (289): its first bytes the type's and the subtype's codes; a pie's or doughnut's settings
 *   2 bytes longer at +6 (10 00), a 3D chart's 1 byte longer at +84 (01); tail +75, +77 and +87 cleared; the rest kept,
 *   the direction (settings +4) with it;
 * - the template, exported again by the chart engine: a designer-made chart keeps its look, with the type's records
 *   changed and its layout worked out again from the saved data.
 * Without the engine: between types of one family (FAMILIES) the template keeps its look and takes the type's
 * records (graph type, its name, subtype, the series' riser types; a doughnut drawn flat, as the engine draws it);
 * between families the type's default template, as a new chart gets it, replaces it, keeping the series' colors and
 * patterns, the legend when it is turned off (a 3D chart's is turned off) and the titles shown or hidden, and the saved
 * data is dropped. The SDK's retype to Numeric, Gauge, Gantt and Funnel writes subtype code 0, and to Gauge and Gantt
 * a pie's and a bar's template; to Histogram it fails ("Invalid graph type"): those types take a new chart's codes and
 * template here. A Gantt chart on two fields is refused, as the SDK refuses it (VIZ_00148).
 */
final class ChartRetype {
	private ChartRetype() {}

	static final List<String> KEYS = Arrays.asList("ChartStyle.Type", "ChartStyle.Subtype", "ChartStyle.IsVertical");

	static final List<List<String>> FAMILIES = Arrays.asList(Arrays.asList("Bar", "Line", "Area", "Numeric", "Histogram"),
			Arrays.asList("Pie", "Doughnut"), Arrays.asList("3DRiser", "3DSurface"), Arrays.asList("XYScatter", "Bubble"));

	static final String[] SHOWN = {"LOOK_BSHOWTITLE", "LOOK_BSHOWSUBTITLE", "LOOK_BSHOWFOOTNOTE", "LOOK_BSHOWXAXISTITLE",
		"LOOK_BSHOWY1AXISTITLE", "LOOK_BSHOWY2AXISTITLE"};

	static final String DROPPED = "save: the report's saved data was not kept: a chart's new template is laid out from the saved data, "
			+ "which is not done by RptKit. The report shows data again once it is refreshed in the designer or on the server";

	static void set(Edit e, Report.Obj o) throws EditError {
		if (e.doc.state.get("chart-retype") == e) return;
		e.doc.state.put("chart-retype", e);
		Map<String, Object> values = e.values();
		Report r = e.scope();
		Charts.Chart c = Charts.find(r, o.name);
		Rec d = c == null ? null : c.rec.find(289);
		Tf3 old = c == null ? null : c.template();
		if (d == null || old == null) throw new EditError(e.label() + ": the chart has no template");
		Obj st = ChartView.chartStyle(old, ChartView.def(d.body));
		String curType = String.valueOf(st.get("Type")), curSub = String.valueOf(st.get("Subtype"));
		boolean curVertical = Boolean.TRUE.equals(st.get("IsVertical"));
		Object to = values.get("ChartStyle.Type"), so = values.get("ChartStyle.Subtype"), vo = values.get("ChartStyle.IsVertical");
		String[] style = ChartNew.style(e, to, so, curType, false);
		String type = style[0], sub = style[1];
		boolean vertical = vo == null ? curVertical : Val.bool(new Path("ChartStyle.IsVertical"), vo);
		boolean same = type.equals(curType) && (sub == null || sub.equals(curSub));
		if (same && vertical == curVertical) return;
		if (sub == null && type.equals(curType)) sub = curSub;
		String[] variant = ChartNew.variant(type, sub, !vertical);
		if (variant == null)
			throw new EditError(e.label() + ": " + (vertical ? "a " : "a horizontal ") + (sub == null ? type : sub) + " chart is not possible in RptKit (use the Crystal Reports designer)");
		// a type drawn one way only (a pie, a 3D chart) is left as it is
		if (same && Arrays.equals(variant, ChartNew.variant(type, sub, !curVertical))) return;
		Rec k284 = c.rec.find(284), k294 = c.rec.find(294);
		boolean group = k284 != null && k284.body.length > k284.own + 2 && k284.body[k284.own + 2] == 1;
		int nCond = k294 == null ? 0 : k294.kids(229).size(), nData = k294 == null ? 0 : k294.kids(127).size();
		boolean each = k294 != null && k294.body.length - k294.own >= 12 && Bytes.u16(k294.body, k294.body.length - 12) == 1;
		boolean kept = family(type) != null && family(type) == family(curType);
		if (!kept && (group || k294 == null))
			throw new EditError(e.label() + ": a chart in the Group layout changed from a " + curType + " to a " + type
					+ " chart is not possible in RptKit (use the Crystal Reports designer)");
		if (type.equals("Gantt") && nCond == 2)
			throw new EditError(e.label() + ": a Gantt chart drawn on two fields is not possible (a Gantt chart is drawn on one)");
		byte[] plain = ChartNew.defaultTemplate(type);
		if (plain == null) throw new EditError(e.label() + ": the chart template does not decode");
		Tf3 target = Tf3.read(plain);
		ChartNew.applyOps(target, variant[0]);
		Tf3 tf;
		if (kept) {
			tf = Tf3.read(c.templateBytes());
			// a pie made a doughnut stays a pie (38) of the doughnut's subtype (oracle: the SDK's retype of designer-made pies)
			boolean onePie = type.equals("Doughnut") && "38".equals(value(tf, "LOOK_NGRAPHTYPE")) && "36".equals(value(target, "LOOK_NGRAPHTYPE"))
					&& (sub == null || sub.equals("Doughnut"));
			for (String tag : onePie ? new String[] {"LOOK_SUBTYPE"} : new String[] {"LOOK_NGRAPHTYPE", "LOOK_SZTYPE", "LOOK_SUBTYPE"}) {
				Tf3.Rec from = find(target, tag), into = find(tf, tag);
				if (from != null && into != null) into.data = from.data.clone();
			}
			String g = Tf3.attributes(find(tf, "LOOK_NGRAPHTYPE")).get("Value");
			int serdep = Tf3.tagId("SERDEPDATACLASS");
			for (Tf3.Rec x : tf.recs) {
				String rt = x.id == serdep ? Tf3.attributes(x).get("RiserType") : null;
				if (rt != null && !rt.equals("0")) Tf3.set(x, "RiserType", g);
			}
			if (type.equals("Doughnut")) flat(tf);
		} else {
			tf = target;
			// a 3D chart's legend is turned off (oracle: the SDK's retype from a bar to either 3D type)
			if ("0".equals(value(old, "LOOK_BLEGENDWANTED")) || type.startsWith("3D")) ChartNew.setValue(tf, "LOOK_BLEGENDWANTED", "0");
			for (String s : SHOWN) {
				String v = value(old, s);
				if (v != null) ChartNew.setValue(tf, s, v);
			}
			// the series' colors and patterns: in black and white (ColorMode, kept in 289) a default template draws white
			int[] from = series(old), into = series(tf);
			if (from != null && into != null) {
				List<Tf3.Rec> keep = new ArrayList<>();
				for (int i = from[0]; i < from[1]; i++) keep.add(old.recs.get(i).copy());
				tf.recs.subList(into[0], into[1]).clear();
				tf.recs.addAll(into[0], keep);
			}
			ChartNew.setValue(tf, "DLOOK_BAXISSWAP", ChartNew.swap(type, nCond, each) ? "1" : "0");
		}
		byte[] def = def289(d.body, type, variant[1], vertical);
		try {
			e.doc.contents(r);
		} catch (IOException x) {
			throw new EditError(e.label() + ": " + x.getMessage());
		}
		d.src.setBody(def);
		ChartHandlers.writeTemplate(c, tf.toBytes());
		e.doc.state.put(SdkSave.FRESH + r.storage + "\n" + o.name, Boolean.TRUE);
		if (!kept) {
			if (e.doc.hasSavedData()) e.doc.dropSavedDataAs(DROPPED);
			e.warn(e.label() + ": the chart's fonts, axes and layout are a new " + type + " chart's (a " + curType
					+ " chart's carry over only in the Crystal Reports designer); its series colors are kept");
		}
		if (ChartNew.NEEDS_TWO.containsKey(type) && nData < 2)
			e.warn(e.label() + ": a " + type + " chart draws nothing with one value (the Chart Expert asks for " + ChartNew.NEEDS_TWO.get(type) + ")");
	}

	static List<String> family(String type) {
		for (List<String> f : FAMILIES) if (f.contains(type)) return f;
		return null;
	}

	static Tf3.Rec find(Tf3 t, String tag) {
		int id = Tf3.tagId(tag);
		for (Tf3.Rec x : t.recs) if (x.id == id) return x;
		return null;
	}

	/** The series' colors: the records from the first to the last for LOOK_VARISERCOLORS, with the fills after it. */
	static int[] series(Tf3 t) {
		int first = -1, last = -1;
		for (int i = 0; i < t.recs.size(); i++) {
			if (!"LOOK_VARISERCOLORS".equals(t.recs.get(i).destName())) continue;
			if (first < 0) first = i;
			last = i;
		}
		if (first < 0) return null;
		int end = last + 1;
		while (end < t.recs.size() && ChartFills.fillRecord(t.recs.get(end).id)) end++;
		return new int[] {first, end};
	}

	static String value(Tf3 t, String tag) {
		Tf3.Rec x = find(t, tag);
		return x == null ? null : Tf3.attributes(x).get("Value");
	}

	/** A doughnut has no tilt or depth: the pie look's first and third values cleared, as the engine clears them. */
	static void flat(Tf3 t) {
		int pl = Tf3.tagId("PIELOOKCLASS_002");
		for (Tf3.Rec x : t.recs) {
			if (x.id != pl) continue;
			String h = Tf3.attributes(x).get("Data");
			if (h == null || h.length() < 12) continue;
			Tf3.set(x, "Data", "0000" + h.substring(4, 8) + "0000" + h.substring(12));
		}
	}

	/**
	 * The definition record retyped: the head of the type's (with the subtype's code), the settings block without the
	 * old type's extra bytes and with the new type's, the direction of a type drawn either way, the tail's flags
	 * cleared.
	 */
	static byte[] def289(byte[] b, String type, String changes, boolean vertical) {
		ChartView.Def d = ChartView.def(b);
		byte[] x = NewObjects.hex(ChartTemplates.DEF289.get(type));
		if (!changes.isEmpty()) for (String ch : changes.split(",")) {
			String[] kv = ch.split(":");
			int at = Integer.parseInt(kv[0]);
			if (at < ChartView.def(x).titleAt[0]) x[at] = (byte) Integer.parseInt(kv[1]);
		}
		byte[] head = Arrays.copyOf(x, ChartView.def(x).titleAt[0]);
		byte[] set = Arrays.copyOfRange(b, d.settings, b.length);
		if (d.pie()) set = Bytes.cat(Arrays.copyOf(set, 6), Arrays.copyOfRange(set, 8, set.length));
		else if (d.type == 5 || d.type == 6) set = Bytes.cat(Arrays.copyOf(set, 84), Arrays.copyOfRange(set, 85, set.length));
		if (type.equals("Pie") || type.equals("Doughnut")) set = Bytes.cat(Arrays.copyOf(set, 6), new byte[] {0x10, 0}, Arrays.copyOfRange(set, 6, set.length));
		else if (type.startsWith("3D")) set = Bytes.cat(Arrays.copyOf(set, 84), new byte[] {1}, Arrays.copyOfRange(set, 84, set.length));
		if (FAMILIES.get(0).contains(type)) set[4] = (byte) (vertical ? 1 : 0);
		byte[] out = Bytes.cat(head, Arrays.copyOfRange(b, d.titleAt[0], d.settings), set);
		ChartView.Def nd = ChartView.def(out);
		if (nd.tail >= 0 && nd.tail + 87 < out.length) out[nd.tail + 75] = out[nd.tail + 77] = out[nd.tail + 87] = 0;
		return out;
	}
}
