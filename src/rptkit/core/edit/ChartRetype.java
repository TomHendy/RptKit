package rptkit.core.edit;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import rptkit.core.Json.Obj;
import rptkit.core.chart.ChartDraw;
import rptkit.core.chart.ChartView;
import rptkit.core.chart.Charts;
import rptkit.core.chart.Tf3;
import rptkit.core.model.Rec;
import rptkit.core.model.Report;

/**
 * An existing chart's type, subtype and direction: "set object:<chart>" with ChartStyle.Type, ChartStyle.Subtype and
 * ChartStyle.IsVertical, set together.
 *
 * What the SDK writes when the type changes (oracle: ChartStyle.Type through the SDK, to each type from charts of each
 * kind, vertical and horizontal):
 * - the definition record (289): the type's and the subtype's codes (Numeric, Gantt, Funnel and Gauge keep the old
 *   subtype's); a pie's or doughnut's settings 2 bytes longer at +6 (the pie size of tail +21, 00), a 3D chart's 1
 *   byte longer at +84 (01); tail +75, +77 and +87 cleared, and the pitch of the fonts the old and the new kind of
 *   chart keep none for; the palette's colors 17..19; the rest kept, the direction (settings +4) with it;
 * - the template: the type's own (ChartFresh) with the subtype's and direction's records, the old chart's gauge (pie,
 *   doughnut, 3D, stock and gauge types), the old fonts' faces, sizes and colors, and the definition's settings, left
 *   undrawn; the saved data is dropped.
 * A new direction alone keeps the template, which takes the type's records (graph type, its name, subtype, the series'
 * riser types; a doughnut drawn flat, as the engine draws it). The SDK's retype to Histogram fails ("Invalid graph
 * type"): a chart of the bar family keeps its template as a new direction does, another takes a new chart's, keeping
 * the series' colors and patterns, the legend when it is turned off and the titles shown or hidden.
 * A Gantt chart on two fields is refused, as the SDK refuses it (VIZ_00148).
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

	static final List<String> ONE_WAY = Arrays.asList("Pie", "Doughnut", "3DRiser", "3DSurface", "Radar", "Stock", "Gauge", "Funnel");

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
		ChartView.Def cur = ChartView.def(d.body);
		// a chart drawn one way only has its direction in the definition alone
		boolean curVertical = ONE_WAY.contains(curType) && cur.settings + 4 < d.body.length ? d.body[cur.settings + 4] != 0
				: Boolean.TRUE.equals(st.get("IsVertical"));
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
		if (type.equals("Gantt") && nCond == 2)
			throw new EditError(e.label() + ": a Gantt chart drawn on two fields is not possible (a Gantt chart is drawn on one)");
		byte[] fresh = same ? null : ChartFresh.template(type);
		if (fresh == null && !kept && (group || k294 == null))
			throw new EditError(e.label() + ": a chart in the Group layout changed from a " + curType + " to a " + type
					+ " chart is not possible in RptKit (use the Crystal Reports designer)");
		if (fresh != null) {
			Tf3 tf = Tf3.read(fresh);
			patch(tf, type, variant[0]);
			if (KEEPS_GAUGE.contains(type)) gauge(tf, old);
			if (type.equals("Gauge")) keep(tf, old, "GRAPH_TIMEAXIS");
			if (ROUND_NAME.contains(type)) roundName(tf, old);
			byte[] def = def289(d.body, type, variant[1], vertical);
			palette(def, type);
			if (sub == null && KEEPS_SUBTYPE.contains(type)) {
				def = oldSubtype(def, d.body);
				subtypeLook(tf, type, ChartView.def(def).subtype);
			}
			ChartDraw.retype(tf, old, ChartView.def(d.body), ChartView.def(def));
			try {
				e.doc.contents(r);
			} catch (IOException x) {
				throw new EditError(e.label() + ": " + x.getMessage());
			}
			d.src.setBody(def);
			ChartHandlers.writeTemplate(c, tf.toBytes());
			e.doc.state.put(SdkSave.FRESH + r.storage + "\n" + o.name, Boolean.TRUE);
			if (e.doc.hasSavedData()) e.doc.dropSavedDataAs(DROPPED);
			if (ChartNew.NEEDS_TWO.containsKey(type) && nData < 2)
				e.warn(e.label() + ": a " + type + " chart draws nothing with one value (the Chart Expert asks for " + ChartNew.NEEDS_TWO.get(type) + ")");
			return;
		}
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

	/** The types the SDK gives the old chart's subtype code when no subtype is asked for. */
	static final List<String> KEEPS_SUBTYPE = Arrays.asList("Numeric", "Gantt", "Funnel", "Gauge");

	/** An area chart's subtype codes as the SDK writes them when they are kept: 20..23 become 21, 22, 24 and 25. */
	static final int[] AREA_KEPT = {21, 22, 24, 25};

	static byte[] oldSubtype(byte[] def, byte[] old) {
		int a = (def[1] & 0x80) != 0 ? 3 : 2, b = (old[1] & 0x80) != 0 ? 3 : 2;
		byte[] out = Bytes.cat(new byte[] {def[0]}, Arrays.copyOfRange(old, 1, b), Arrays.copyOfRange(def, a, def.length));
		if (old[0] == 2 && out[1] >= 20 && out[1] <= 23) out[1] = (byte) AREA_KEPT[out[1] - 20];
		return out;
	}

	/**
	 * What a kept subtype writes into the new template (oracle: the SDK's retype to each of these types from each
	 * subtype): the pie look's tilt (@4), depth (@8) and multiple pies (@10, @18), and the bars' depth.
	 */
	static void subtypeLook(Tf3 t, String type, int sub) {
		boolean deep = sub >= 3 && sub <= 5 || sub == 22 || sub == 23, many = sub == 32 || sub == 33 || sub == 41 || sub == 42;
		boolean pie = sub >= 30 && sub <= 33 || sub >= 40 && sub <= 42;
		int tilt = -1, depth = -1;
		boolean blade = false;
		if (type.equals("Numeric") || type.equals("Gantt")) {
			blade = deep || sub == 31;
			if (sub == 30) tilt = depth = 0;
			else if (pie) { tilt = 30; depth = 300; }
		} else if (type.equals("Funnel")) {
			tilt = deep ? 33 : sub == 31 ? 30 : -1;
			depth = sub == 30 ? 0 : pie ? 300 : -1;
		} else if (deep) {
			tilt = 20;
			depth = 500;
		} else if (sub == 31) {
			tilt = 30;
			depth = 300;
		}
		Tf3.Rec look = find(t, "PIELOOKCLASS_002"), bars = find(t, "BLADEPTHCLASS");
		if (look != null && look.data.length >= 20) {
			if (tilt >= 0) look.put16(4, tilt);
			if (depth >= 0) look.put16(8, depth);
			if (many) {
				look.put16(10, 3);
				look.put16(18, 1);
			}
		}
		if (blade && bars != null && bars.data.length >= 6) bars.put16(4, 1);
	}

	/** The types whose new template keeps the old chart's gauge (the SDK's retype); the others take the type's own. */
	static final List<String> KEEPS_GAUGE = Arrays.asList("Pie", "Doughnut", "3DRiser", "3DSurface", "Stock", "Gauge");

	/** The old chart's gauge records, and the bytes of three number formats the SDK copies with them (26..27, 162..179, 446..456). */
	static void gauge(Tf3 into, Tf3 from) {
		List<Tf3.Rec> a = gauges(into), b = gauges(from);
		if (a.size() == b.size())
			for (int i = 0; i < a.size(); i++)
				if (a.get(i).id == b.get(i).id && a.get(i).data.length == b.get(i).data.length) a.get(i).data = b.get(i).data.clone();
		for (String dest : new String[] {"DLOOK_ADVFORMATSUM", "Y1DATA_ADVFORMATDTXT", "Y1DATA_ADVFORMAT"}) {
			Tf3.Rec x = first(into, dest), y = first(from, dest);
			if (x == null || y == null || x.id != y.id || x.data.length != y.data.length || x.data.length < 457) continue;
			System.arraycopy(y.data, 26, x.data, 26, 2);
			System.arraycopy(y.data, 162, x.data, 162, 18);
			System.arraycopy(y.data, 446, x.data, 446, 11);
		}
	}

	static Tf3.Rec first(Tf3 t, String dest) {
		for (Tf3.Rec x : t.recs) if (dest.equals(x.destName())) return x;
		return null;
	}

	static List<Tf3.Rec> gauges(Tf3 t) {
		List<Tf3.Rec> out = new ArrayList<>();
		for (Tf3.Rec x : t.recs) {
			String dest = x.destName();
			if (x.id == 10021 || x.id == 10027 || (x.id == 9001 || x.id == 9003) && dest != null && dest.startsWith("GRAPH_GAUGE")) out.add(x);
		}
		return out;
	}

	/** A subtype's or direction's records in a new template: each one changed as the variant changes it in the type's default. */
	static void patch(Tf3 tf, String type, String ops) {
		if (ops.equals("=")) return;
		byte[] plain = ChartNew.defaultTemplate(type);
		if (plain == null) return;
		Tf3 d = Tf3.read(plain);
		for (String hunk : ops.split("\\|")) {
			String[] x = hunk.split(",", -1);
			int at = Integer.parseInt(x[0]), del = Integer.parseInt(x[1]);
			String[] recs = x[2].isEmpty() ? new String[0] : x[2].split(";");
			for (int i = 0; i < recs.length && i < del; i++) {
				byte[] b = NewObjects.hex(recs[i]);
				Tf3.Rec was = d.recs.get(at + i), now = new Tf3.Rec((b[0] & 0xff) << 8 | (b[1] & 0xff), Arrays.copyOfRange(b, 2, b.length));
				Tf3.Rec into = same(tf, d, was);
				if (into == null || now.id != was.id) continue;
				if (into.data.length == was.data.length && now.data.length == was.data.length) {
					for (int k = 0; k < now.data.length; k++) if (now.data[k] != was.data[k]) into.data[k] = now.data[k];
				} else into.data = now.data.clone();
			}
		}
	}

	/** The record of t in the place of x of d: the same id, destination and element, as many times over. */
	static Tf3.Rec same(Tf3 t, Tf3 d, Tf3.Rec x) {
		int n = 0;
		for (Tf3.Rec y : d.recs) {
			if (y == x) break;
			if (y.id == x.id && y.dest() == x.dest() && y.element() == x.element()) n++;
		}
		for (Tf3.Rec y : t.recs) if (y.id == x.id && y.dest() == x.dest() && y.element() == x.element() && n-- == 0) return y;
		return null;
	}

	/** The types whose name the SDK writes over the old chart's name, leaving what is past it. */
	static final List<String> ROUND_NAME = Arrays.asList("Pie", "Doughnut", "3DRiser", "Gauge");

	static void roundName(Tf3 into, Tf3 from) {
		Tf3.Rec a = find(into, "LOOK_SZTYPE"), b = find(from, "LOOK_SZTYPE");
		if (a == null || b == null) return;
		byte[] out = Arrays.copyOf(b.data, a.data.length);
		for (int k = 0; k + 1 < a.data.length; k += 2) {
			out[k] = a.data[k];
			out[k + 1] = a.data[k + 1];
			if (a.data[k] == 0 && a.data[k + 1] == 0) break;
		}
		a.data = out;
	}

	static void keep(Tf3 into, Tf3 from, String dest) {
		Tf3.Rec a = first(into, dest), b = first(from, dest);
		if (a != null && b != null && a.id == b.id && a.data.length == b.data.length) a.data = b.data.clone();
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
	/** The palette's colors 17..19 in a chart of a type that keeps the gauge; another type's are the palette's filler. */
	static final int[] ROUND_COLORS = {0x323db6, 0x91ce34, 0x597aff};

	static void palette(byte[] def, String type) {
		int p = ChartDraw.paletteAt(ChartView.def(def));
		if (p >= 0 && Bytes.s32(def, p) >= 20 && p + 84 <= def.length)
			for (int i = 17; i < 20; i++) Bytes.put32(def, p + 4 + 4 * i, KEEPS_GAUGE.contains(type) ? ROUND_COLORS[i - 17] : 0xd4a4b7);
	}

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
		byte[] size = d.pie() && set.length >= 8 ? Arrays.copyOfRange(set, 6, 8) : new byte[] {(byte) d.tail(21), 0};
		if (d.pie()) set = Bytes.cat(Arrays.copyOf(set, 6), Arrays.copyOfRange(set, 8, set.length));
		else if (d.type == 5 || d.type == 6) set = Bytes.cat(Arrays.copyOf(set, 84), Arrays.copyOfRange(set, 85, set.length));
		if (type.equals("Pie") || type.equals("Doughnut")) set = Bytes.cat(Arrays.copyOf(set, 6), size, Arrays.copyOfRange(set, 6, set.length));
		else if (type.startsWith("3D")) set = Bytes.cat(Arrays.copyOf(set, 84), new byte[] {1}, Arrays.copyOfRange(set, 84, set.length));
		if (FAMILIES.get(0).contains(type)) set[4] = (byte) (vertical ? 1 : 0);
		byte[] out = Bytes.cat(head, Arrays.copyOfRange(b, d.titleAt[0], d.settings), set);
		ChartView.Def nd = ChartView.def(out);
		if (nd.tail >= 0 && nd.tail + 87 < out.length) out[nd.tail + 75] = out[nd.tail + 77] = out[nd.tail + 87] = 0;
		return out;
	}
}
