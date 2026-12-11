package rptkit.core.edit;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import rptkit.core.Tslv;
import rptkit.core.chart.ChartView;
import rptkit.core.chart.Charts;
import rptkit.core.chart.Tf3;
import rptkit.core.model.Rec;
import rptkit.core.model.Report;

/**
 * A new chart ("add object:<name>", "kind": "chart") without the runtime: the Chart Expert's Advanced layout ("Detail")
 * on none, one or two fields, for all records or each record, with the values given; every chart type with its default
 * template, the subtypes and horizontal charts the oracle was seen to make (ChartTemplates.VARIANT), the titles
 * and the legend.
 *
 * What the runtime writes (oracle probes w4/charts b3, b4: one chart added to a report without saved data, each
 * setting on its own):
 * - the chart object (180) with its definition (296 > 284 > 294, a 127 per value, a 229 per field, two 319; 289, the
 *   Chart Expert's record of the type, titles and legend);
 * - per field, a hidden order formula ("@Detail Value Grid #N Order", "if IsNull ({field}) then 2 else 2") last in the
 *   field block's formulas, and a group name record (121, "Group #N+1 Name", own [0] 3, [1..2] N) after the summaries;
 *   the 229 names both (kind 1 and its formula index; kind 4 and its place in the 121 list); N is a counter of the
 *   runtime's session: any unused number reads the same;
 * - the type's default template (or the variant of it the runtime writes for the subtype and direction), in a new
 *   CHART stream whose number the 289 holds (settings +84); the streams numbered after it move up one.
 * A Group layout chart and a subtype and direction not seen are left to the runtime; in a report with saved data the
 * chart engine lays the template out from the data, which is not done: the saved data is dropped with a warning.
 * Notes: w4/charts NOTES-r4-charts.txt.
 */
final class ChartNew {
	private ChartNew() {}

	static final List<String> TYPES = Arrays.asList("Bar", "Line", "Area", "Pie", "Doughnut", "3DRiser", "3DSurface", "XYScatter", "Radar",
			"Bubble", "Stock", "Numeric", "Gauge", "Gantt", "Funnel", "Histogram");

	/** The runtime's lists, as its messages give them. */
	static final String TYPE_LIST = "Bar, Line, Area, Pie, Doughnut, 3DRiser, 3DSurface, XYScatter, Radar, Bubble, Stock, Stock, Numeric, Gauge, "
			+ "Gantt, Funnel, Histogram, UserDefined, Unknown";
	static final String SUBTYPE_LIST = "Bar, BarStacked, BarPercent, Line, LineStacked, LinePercent, AreaStacked, AreaPercent, Pie, PieMultiple, "
			+ "PieProportionalMultiple, Doughnut, DoughnutMultiple, DoughnutProportionalMultiple, ThreeDBar, ThreeDPyramid, ThreeDOctagon, "
			+ "ThreeDCutCorners, ThreeDSurface, ThreeDSurfaceWithSides, ThreeDSurfaceHoneycomb, Scatter, Radar, RadarStacked, Bubble, "
			+ "StockHighLow, StockhighLowOpenClose, NumericBar, NumericLine, NumericArea, NumericdateBar, NumericdateLine, NumericdateArea, "
			+ "Gauge, Gantt, Funnel, Histogram, Unknown";

	/** The type a subtype belongs to. */
	static String typeOf(String sub) {
		if (sub.startsWith("Bar")) return "Bar";
		if (sub.startsWith("Line")) return "Line";
		if (sub.startsWith("Area")) return "Area";
		if (sub.startsWith("Pie")) return "Pie";
		if (sub.startsWith("Doughnut")) return "Doughnut";
		if (sub.startsWith("ThreeDSurface")) return "3DSurface";
		if (sub.startsWith("ThreeD")) return "3DRiser";
		if (sub.equals("Scatter")) return "XYScatter";
		if (sub.startsWith("Radar")) return "Radar";
		if (sub.startsWith("Stock")) return "Stock";
		if (sub.startsWith("Numeric")) return "Numeric";
		return sub; // Bubble, Gauge, Gantt, Funnel, Histogram, Unknown
	}

	/**
	 * The variant of the type's template and 289 for a subtype (null: the type's own) drawn horizontally or not, as
	 * ChartTemplates holds them (probes b3-b6): the exact one, else the subtype's with a horizontal of the type's own
	 * that changes nothing, or the other way round; null when neither is known.
	 */
	static String[] variant(String type, String sub, boolean horizontal) {
		String hv = horizontal ? "H" : "V";
		String[] v = pick(type + "|" + (sub == null ? "-" : sub) + "|" + hv);
		if (v == null && (sub == null || sub.equals(type))) v = pick(type + "|-|" + hv);
		if (v != null) return v;
		String[] none = {"=", ""};
		String[] a = sub == null || sub.equals(type) ? none : pick(type + "|" + sub + "|V");
		if (!horizontal) return a == none ? none : a;
		String[] h = pick(type + "|-|H");
		if (a == null || h == null) return null;
		if (h[0].equals("=") && h[1].isEmpty()) return a;
		if (a[0].equals("=") && a[1].isEmpty()) return h;
		return null;
	}

	static String[] pick(String key) {
		String o = ChartTemplates.VARIANT.get(key);
		return o == null ? null : new String[] {o, ChartTemplates.V289.getOrDefault(key, "")};
	}

	/** What the Chart Expert asks for, for types that draw nothing with one value (the runtime-based RptKit warns). */
	static final Map<String, String> NEEDS_TWO = new HashMap<>();
	static {
		NEEDS_TWO.put("Bubble", "a value and a bubble size");
		NEEDS_TWO.put("Stock", "high and low values");
		NEEDS_TWO.put("Gantt", "start and end dates");
	}

	static final List<String> KEYS = Arrays.asList("ChartDefinition.ChartType", "ChartDefinition.ConditionFields", "ChartDefinition.GroupType",
			"ChartDefinition.DataFields", "ChartStyle.Type", "ChartStyle.Subtype", "ChartStyle.IsVertical", "ChartStyle.TextOptions.Title",
			"ChartStyle.TextOptions.Subtitle", "ChartStyle.TextOptions.Footnote", "ChartStyle.TextOptions.GroupTitle",
			"ChartStyle.TextOptions.DataTitle", "ChartStyle.EnableShowLegend");

	static EditError runtime(Edit e, String what) {
		return new EditError(e.label() + ": " + what + " is not possible on a new chart in RptKit (use the Crystal Reports designer)");
	}

	/** The type and the subtype asked for (the subtype null when not given), checked as the runtime checks them. */
	static String[] style(Edit e, Object to, Object so, String type, boolean added) throws EditError {
		if (to != null) {
			type = String.valueOf(to);
			if (!TYPES.contains(type)) {
				if (Arrays.asList(TYPE_LIST.split(", ")).contains(type))
					throw added ? runtime(e, "ChartStyle.Type " + type) : new EditError(e.label() + ": ChartStyle.Type " + type + " is not possible in RptKit (use the Crystal Reports designer)");
				throw new EditError(e.label() + ": " + type + " is not a ChartStyleType (" + TYPE_LIST + ")");
			}
		}
		String sub = null;
		if (so != null) {
			sub = String.valueOf(so);
			if (!Arrays.asList(SUBTYPE_LIST.split(", ")).contains(sub))
				throw new EditError(e.label() + ": " + sub + " is not a ChartStyleSubtype (" + SUBTYPE_LIST + ")");
			String of = typeOf(sub);
			if (to == null && !of.equals("Stock") && TYPES.contains(of)) type = of; // the subtype alone gives the type (probe b6 sub_only)
			// the Stock subtypes belong to the second Stock of the runtime's list, which a chart cannot be set to (probe b6)
			if (!of.equals(type) || of.equals("Stock"))
				throw new EditError(e.label() + ": ChartStyle.Subtype: " + sub + " is a subtype of " + of + ", not of " + type);
		}
		return new String[] {type, sub};
	}

	static final class Field {
		NewObjects.FieldRef f;
		String text; // as given
	}

	/** Adds the chart; the oracle checks the values before the section (probe b3 g_gh1_grp). */
	static void add(Edit e, String secName, Map<String, Object> values) throws EditError {
		Report r = e.scope();
		// ---- the settings, checked before anything changes
		Object to = values.get("ChartStyle.Type"), so = values.get("ChartStyle.Subtype");
		String[] style = style(e, to, so, "Bar", true);
		String type = style[0], sub = style[1];
		Object ct = values.get("ChartDefinition.ChartType");
		boolean group = "Group".equals(ct);
		if (ct != null && !"Detail".equals(ct) && !group) throw runtime(e, "ChartDefinition.ChartType " + ct);
		Object dfo = values.get("ChartDefinition.DataFields");
		if (dfo == null) throw new EditError(e.label() + ": a new chart needs ChartDefinition.DataFields, a list of the values it shows");
		if (!(dfo instanceof List) || ((List<?>) dfo).isEmpty()) throw runtime(e, "ChartDefinition.DataFields other than a list of values");
		Object cfo = values.get("ChartDefinition.ConditionFields");
		List<?> cfl = cfo == null ? new ArrayList<>() : cfo instanceof List ? (List<?>) cfo : null;
		if (cfl == null) throw runtime(e, "ChartDefinition.ConditionFields other than a list");
		if (group) {
			for (Object x : (List<?>) dfo)
				if (!(x instanceof Map)) throw new EditError(e.label() + ": ChartDefinition.DataFields: a Group chart shows summaries of its group "
						+ "({\"SummarizedField\": ..., \"Operation\": ...})");
			if (cfl.size() != 1) throw new EditError(e.label() + ": ChartDefinition.ConditionFields: a list of one group, by number or by its field");
		}
		if (cfl.size() > 2) throw new EditError(e.label() + ": ChartDefinition.ConditionFields: a list of at most two fields");
		Report.Section s = Parts.section(r, secName);
		if (s == null) throw new EditError(e.label() + ": no section " + secName);
		if (!(s.kind.equals("ReportHeader") || s.kind.equals("ReportFooter") || s.kind.equals("GroupHeader") || s.kind.equals("GroupFooter")))
			throw new EditError(e.label() + ": a chart goes in a report header or footer, or a group header or footer, not in " + s.name);
		NewObjects.checkName(e);
		if (group) {
			// the group the chart is drawn on must be one of the report's (verifier case F_err 0011)
			Object x = cfl.get(0);
			if (!(x instanceof Number)) {
				String want = String.valueOf(x).replaceAll("^\\{|\\}$", "");
				boolean found = false;
				for (Report.Group g : r.groups) if (g.field != null && g.field.replaceAll("^\\{|\\}$", "").equalsIgnoreCase(want)) found = true;
				if (!found) throw new EditError(e.label() + ": ChartDefinition.ConditionFields: no group on " + x);
			}
			throw runtime(e, "a Group layout");
		}
		String gt = values.get("ChartDefinition.GroupType") == null ? null : String.valueOf(values.get("ChartDefinition.GroupType"));
		boolean each = false, all = false;
		if (gt == null || gt.equals("OnChangeOfGroup")) {
			if (cfl.isEmpty()) all = true;
		} else if (gt.equals("ForAllRecords") || gt.equals("ForEachRecord")) {
			if (!cfl.isEmpty()) throw runtime(e, "ChartDefinition.GroupType " + gt + " with ConditionFields");
			if (gt.equals("ForEachRecord")) each = true;
			else all = true;
		} else throw runtime(e, "ChartDefinition.GroupType " + gt);
		List<Field> conds = new ArrayList<>();
		for (Object x : cfl) {
			String ref;
			if (x instanceof Number) {
				int g = ((Number) x).intValue();
				if (g < 1 || g > r.groups.size()) throw runtime(e, "ChartDefinition.ConditionFields group " + x);
				String gf = r.groups.get(g - 1).field;
				ref = gf.startsWith("{") ? gf : "{" + gf + "}";
			} else ref = String.valueOf(x);
			NewObjects.FieldRef sf = null;
			try {
				sf = NewObjects.field(e, r, ref);
			} catch (EditError z) {
				// reported by field() below
			}
			// a special field cannot be sorted on (verifier case F_err 0010: PrintDate)
			if (sf != null && sf.specialCode >= 0) throw new EditError(e.label() + ": Sorting field not found");
			conds.add(field(e, r, ref));
		}
		List<SummaryHandlers.Spec> data = new ArrayList<>();
		// first, a field the chart is drawn on is sorted on: a formula that does not read the database, or is worked out
		// while printing, cannot be (oracle runs/new1: 63 of 63 cases, with Symbols' recurrence)
		rptkit.core.formula.Symbols sy = null;
		for (Field c : conds) {
			if (c.f.kind != 1) continue;
			if (sy == null) sy = rptkit.core.FormulaReport.symbols(r);
			if (!sy.recurs(c.f.ref.replaceFirst("^@", ""))) throw new EditError(e.label() + ": Cannot sort on the field");
		}
		// then the values: a summary for each record, and, on fields, any operation but Count and DistinctCount on a
		// field that is not a number (oracle runs/new3: Maximum of a string or a date is refused too; for all records
		// the runtime takes them, and they are left to it here)
		for (Object x : (List<?>) dfo) {
			if (!(x instanceof Map)) continue;
			if (each) throw new EditError(e.label() + ": Chart is expecting a non-summarized field");
			Object sf = ((Map<?, ?>) x).get("SummarizedField"), op = ((Map<?, ?>) x).get("Operation");
			int oi = op == null ? 0 : Arrays.asList(SummaryHandlers.OPS).indexOf(String.valueOf(op));
			if (!conds.isEmpty() && sf != null && oi >= 0 && oi != 6 && oi != 9 && !SummaryHandlers.numeric(field(e, r, String.valueOf(sf)).f.valueType))
				throw new EditError(e.label() + ": The data fields in chart definition must be numeric fields.");
		}
		for (Object x : (List<?>) dfo) {
			SummaryHandlers.Spec sp = new SummaryHandlers.Spec();
			if (x instanceof Map) {
				Map<?, ?> m = (Map<?, ?>) x;
				for (Object k : m.keySet())
					if (!"SummarizedField".equals(k) && !"Operation".equals(k)) throw runtime(e, "a value's " + k);
				Object sf = m.get("SummarizedField"), op = m.get("Operation");
				if (sf == null) throw runtime(e, "a value without SummarizedField");
				sp.f = field(e, r, String.valueOf(sf)).f;
				int oi = op == null ? 0 : Arrays.asList(SummaryHandlers.OPS).indexOf(String.valueOf(op));
				if (oi < 0 || oi > 9) throw runtime(e, "the operation " + op);
				if (oi != 6 && oi != 9 && !SummaryHandlers.numeric(sp.f.valueType)) throw runtime(e, "the operation " + op + " on " + sf);
				sp.op = oi;
			} else {
				sp.f = field(e, r, String.valueOf(x)).f;
				sp.op = each || !SummaryHandlers.numeric(sp.f.valueType) ? 6 : 0;
			}
			if (each) sp.op = 6;
			data.add(sp);
		}
		if (type.equals("Gantt") && conds.size() == 2)
			throw new EditError(e.label() + ": feedDefId:NONE is not declared within this dataFeedId:PFJGanttStyleFeed. (VIZ_00148)");
		Object vo = values.get("ChartStyle.IsVertical");
		boolean horizontal = vo != null && !Boolean.TRUE.equals(vo) && !"true".equals(String.valueOf(vo));
		String[] variant = variant(type, sub, horizontal);
		if (variant == null) throw runtime(e, (horizontal ? "a horizontal " : "a ") + (sub == null ? type : sub) + " chart");
		Object lo = values.get("ChartStyle.EnableShowLegend");
		boolean noLegend = lo != null && !Boolean.TRUE.equals(lo) && !"true".equals(String.valueOf(lo));
		String[] titles = new String[8];
		String[] tk = {"Title", "Subtitle", "Footnote", null, null, "GroupTitle", "DataTitle"};
		for (int i = 0; i < tk.length; i++) {
			if (tk[i] == null) continue;
			Object t = values.get("ChartStyle.TextOptions." + tk[i]);
			if (t != null) titles[i] = String.valueOf(t);
		}
		// ---- saved data: the chart engine lays the template out from it; not done here
		if (e.doc.hasSavedData()) e.doc.dropSavedDataAs(DROPPED);
		// ---- records
		try {
			build(e, r, s, type, variant, conds, data, each, all, noLegend, titles);
		} catch (IOException x) {
			throw new EditError(e.label() + ": " + x.getMessage());
		}
		Map<String, Object> rest = new LinkedHashMap<>(values);
		for (String k : KEYS) rest.remove(k);
		ObjectAddHandlers.applyValues(e, e.name, rest);
		NewObjects.fit(e, e.name);
		if (NEEDS_TWO.containsKey(type) && data.size() < 2)
			e.warn(e.label() + ": a " + type + " chart draws nothing with one value (the Chart Expert asks for " + NEEDS_TWO.get(type) + ")");
	}

	static final String DROPPED = "save: the report's saved data was not kept: a new chart is drawn from the saved data, which is not done "
			+ "by RptKit. The report shows data again once it is refreshed in the designer or on the server";

	static Field field(Edit e, Report r, String ref) throws EditError {
		NewObjects.FieldRef f;
		try {
			f = NewObjects.field(e, r, ref);
		} catch (EditError x) {
			throw new EditError(e.label() + ": " + x.getMessage());
		}
		if (f == null) throw new EditError(e.label() + ": no field " + ref);
		if (f.newDbField != null) throw new EditError(e.label() + ": a database field the report does not use yet ({" + f.ref + "}) is not possible in RptKit (use the Crystal Reports designer)");
		if (f.kind != 0 && f.kind != 1) throw runtime(e, "a chart on " + ref);
		Field x = new Field();
		x.f = f;
		x.text = ref;
		return x;
	}

	static final Pattern NUMBERED = Pattern.compile("#([0-9,]+) (Order|Name)$");

	/** A number above every session number the scope's hidden group names use. */
	static int nextNumber(Report r) {
		int max = 1;
		for (Report.Formula f : r.formulas) max = Math.max(max, number(f.name));
		for (Report.GroupNameField g : r.groupNames) max = Math.max(max, number(g.name));
		List<Rec> all = new ArrayList<>();
		for (Rec t : r.top) t.findAll(229, all);
		for (Rec g : all) for (String s : ChartParts.strings(g.body)) max = Math.max(max, number(s));
		return max + 1;
	}

	static int number(String s) {
		if (s == null) return 0;
		Matcher m = NUMBERED.matcher(s);
		if (!m.find()) return 0;
		try {
			return Integer.parseInt(m.group(1).replace(",", ""));
		} catch (NumberFormatException x) {
			return 0;
		}
	}

	static void build(Edit e, Report r, Report.Section s, String type, String[] variant, List<Field> conds, List<SummaryHandlers.Spec> data,
			boolean each, boolean all, boolean noLegend, String[] titles) throws IOException, EditError {
		int number = streamNumber(e, r);
		Records rs = e.doc.contents(r);
		int base = nextNumber(r);
		int formulaIdx = r.formulas.size(), nameIdx = r.groupNames.size();
		// the group name records are listed in the order of the charts and cross-tabs that name them (the runtime
		// numbers them so at its save: x case 0046, a chart added before a chart of a later section): the new ones go
		// before the first that a chart or cross-tab of a later section names, and the references from there on move up
		Rec before121 = null;
		if (!conds.isEmpty()) {
			int first = Integer.MAX_VALUE;
			for (Report.Section t : r.sections()) {
				if (t.globalIndex <= s.globalIndex) continue;
				for (Report.Obj o : t.objects) {
					if (o.tag != 180 && o.tag != 185) continue;
					List<Rec> gs = new ArrayList<>();
					o.rec.findAll(229, gs);
					for (Rec x : gs) for (int i : ChartParts.groupNameRefs(Arrays.copyOfRange(x.body, x.own, x.body.length))) first = Math.min(first, i);
				}
			}
			int index = 0;
			for (Rec k : r.fieldBlock.kids) {
				if (k.tag != 121) continue;
				if (index == first) before121 = k;
				index++;
			}
			if (before121 != null) {
				nameIdx = first;
				final int from = first, by = conds.size();
				Refs.each(Refs.streams(e.doc, r), (tag, own) -> ChartParts.groupNameShift(own, from, by, tag));
			}
		}
		// ---- the field block: order formulas and group names
		List<Tslv.Record> f119 = new ArrayList<>(), f121 = new ArrayList<>();
		for (int i = 0; i < conds.size(); i++) {
			NewObjects.FieldRef f = conds.get(i).f;
			int n = base + 2 * i;
			f119.add(order119(n, f, clockFlag(r, f)));
			f121.add(name121(n, f));
		}
		if (!conds.isEmpty()) {
			// the formulas follow the database fields (115): with none, the order formula goes after the last field
			// (verifier cases r5_x 0028, db0a.rpt: before the 115s the runtime cannot load the report)
			Rec last119 = null, last115 = null, lastBefore121 = null;
			for (Rec k : r.fieldBlock.kids) {
				if (k.tag == 119) last119 = k;
				if (k.tag == 115) last115 = k;
				if (k.tag == 115 || k.tag == 119 || k.tag == 120 || k.tag == 127 || k.tag == 121) lastBefore121 = k;
			}
			int at121 = before121 != null ? rs.indexOf(before121.src)
					: lastBefore121 == null ? rs.indexOf(r.fieldBlock.src) + 1 : rs.end(lastBefore121.src) + 1;
			rs.insert(at121, f121);
			if (last119 == null) last119 = last115;
			int at119 = last119 == null ? rs.indexOf(r.fieldBlock.src) + 1 : rs.end(last119.src) + 1;
			rs.insert(at119, f119);
			SummaryHandlers.count(r.fieldBlock, 4, conds.size());
			SummaryHandlers.count(r.fieldBlock, 10, conds.size());
		}
		// ---- the object
		List<Tslv.Record> g = NewObjects.group(ChartTemplates.HEAD);
		g.add(NewObjects.rec(296, new byte[0]));
		// 284: u16 the group of the section it is in (0 in a report header or footer), u8 1 for a Group layout, 0, and a
		// counter of the runtime's session
		int gn = s.kind.startsWith("Group") && s.area != null ? s.area.groupNumber : 0;
		g.add(NewObjects.rec(284, new byte[] {(byte) (gn >> 8), (byte) gn, 0, 0, 1}));
		g.add(NewObjects.rec(294, def294(data.size(), conds.size(), each, all)));
		for (SummaryHandlers.Spec sp : data) g.add(sum127(e, sp));
		for (int i = 0; i < conds.size(); i++) {
			int n = base + 2 * i;
			g.add(group229(conds.get(i).f, n, nameIdx + i, formulaIdx + i));
			g.add(NewObjects.close(229));
		}
		g.addAll(NewObjects.group(ChartTemplates.TAIL319));
		g.add(NewObjects.close(294));
		g.add(NewObjects.close(284));
		g.add(NewObjects.rec(289, def289(type, variant[1], noLegend, titles, number)));
		g.add(NewObjects.close(296));
		g.add(NewObjects.close(180));
		NewObjects.base158(g.get(0), null, null, e.name);
		markNeighbours(e, r, s);
		e.doc.state.put("chart-new:" + e.name, Boolean.TRUE);
		NewObjects.reload(e);
		NewObjects.insertObject(e, Parts.section(e.scope(), s.name), g);
		NewObjects.reload(e);
		// ---- the template
		addTemplate(e, type, variant[0], noLegend, conds.size(), each, number);
	}

	/**
	 * The definition's settings: u32 values, u32 fields, u16 for each record, u16 1, u16 values, then per value u16 0 and
	 * u16 for each record, u16 for all records, u32 1, u32 0xffff (probes b3: cf0each, cf0all, d2).
	 */
	static byte[] def294(int nData, int nCond, boolean each, boolean all) {
		byte[] b = new byte[14 + 4 * nData + 10];
		Bytes.put32(b, 0, nData);
		Bytes.put32(b, 4, nCond);
		Bytes.put16(b, 8, each ? 1 : 0);
		Bytes.put16(b, 10, 1);
		Bytes.put16(b, 12, nData);
		int q = 14;
		for (int i = 0; i < nData; i++, q += 4) Bytes.put16(b, q + 2, each ? 1 : 0);
		Bytes.put16(b, q, all && !each ? 1 : 0);
		Bytes.put32(b, q + 2, 1);
		Bytes.put32(b, q + 6, 0xffff);
		return b;
	}

	/** A value: as a report summary's 127 (SummaryHandlers.append), with no name and own 0002 0000. */
	static Tslv.Record sum127(Edit e, SummaryHandlers.Spec s) {
		int[] t = RunningTotalHandlers.type(e.scope(), s);
		byte[] own113 = Bytes.cat(Bytes.str(""), new byte[] {(byte) t[0], (byte) (t[1] >> 8), (byte) t[1]}, Bytes.str(""), SummaryHandlers.int32(t[2]));
		byte[] own126 = Bytes.cat(new byte[] {(byte) s.op, 0, 0, 0}, Bytes.str(s.f.ref), new byte[] {(byte) s.f.kind, (byte) (s.f.index >> 8), (byte) s.f.index},
				Bytes.str(""), new byte[] {0, (byte) 0xff, (byte) 0xff}, new byte[4]);
		return NewObjects.rec(127, NewObjects.rec(126, NewObjects.rec(113, own113), own126), new byte[] {0, 2, 0, 0});
	}

	static String orderName(int n) { return "Detail Value Grid #" + n + " Order"; }

	static String groupName(int n) { return "Group #" + (n + 1) + " Name"; }

	/**
	 * The hidden order formula: the template's, with its name, its field and its text. Its option byte 9 is set when
	 * the field drawn on reads the clock (clockFlag: AccountBalance's {@TotalDueAmount} through {@AgingDate}, which
	 * reads CurrentDate; verifier runs A_new_main 0040, A3 0029).
	 */
	static Tslv.Record order119(int n, NewObjects.FieldRef f, byte option9) {
		return order119(orderName(n), f, option9);
	}

	static Tslv.Record order119(String name, NewObjects.FieldRef f, byte option9) {
		Tslv.Record t = NewObjects.group(ChartTemplates.ORDER119).get(0);
		Layered l = new Layered(t);
		int l113 = l.level(113), l118 = l.level(118);
		byte[] o113 = l.own(l113);
		int sz = Bytes.strSize(o113, 0);
		l.setOwn(l113, Bytes.cat(Bytes.str(name), Arrays.copyOfRange(o113, sz, o113.length)));
		byte[] o118 = l.own(l118);
		// u16 count, the dependency (name, kind, index), the text, then the rest
		int q = 2;
		q += Bytes.strSize(o118, q) + 3;
		q += Bytes.strSize(o118, q);
		String dep = f.kind == 1 ? "@" + f.ref.replaceFirst("^@", "") : f.ref;
		String text = "if IsNull ({" + dep + "})\r\nthen 2\r\nelse 2";
		byte[] opts = Arrays.copyOfRange(o118, q, o118.length);
		if (opts.length > 9) opts[9] = option9;
		l.setOwn(l118, Bytes.cat(new byte[] {0, 1}, Bytes.str(dep), new byte[] {(byte) f.kind, (byte) (f.index >> 8), (byte) f.index}, Bytes.str(text),
				opts));
		l.commit();
		return t;
	}

	/**
	 * Option byte 9 of a formula drawn on: set when it reads the clock (CurrentDate and the like), itself or through
	 * other formulas, as Fx works it out, or as the file has it.
	 */
	static byte clockFlag(Report r, NewObjects.FieldRef f) {
		if (f.kind != 1) return 0;
		Report.Formula g = r.formula(f.ref.replaceFirst("^@", ""));
		if (g == null) return 0;
		if (g.options[9] != 0) return 1;
		rptkit.core.formula.FormulaChecker.Result c = Fx.check(r, g.text, g.basic, rptkit.core.formula.FormulaChecker.Context.FORMULA);
		return Fx.flags(r, g.text, g.basic, c, new HashMap<>(), new java.util.HashSet<>())[3] ? (byte) 1 : 0;
	}

	/** The group name record: a string, "Group #N+1 Name", own 3, N, 0, 0, 0, 1, 0. */
	static Tslv.Record name121(int n, NewObjects.FieldRef f) {
		// a group's name is a string whatever the field's type (oracle runs/new3: a date-time field's 121 is 0b 00ff)
		int vt = 11;
		int[] len = {255, 131070};
		byte[] own113 = Bytes.cat(Bytes.str(""), new byte[] {(byte) vt, (byte) (len[0] >> 8), (byte) len[0]}, Bytes.str(groupName(n)), SummaryHandlers.int32(len[1]));
		return NewObjects.rec(121, NewObjects.rec(113, own113), new byte[] {3, (byte) (n >> 8), (byte) n, 0, 0, 0, 1, 0});
	}

	/** A field's 229: the template's with the field, the group name and the order formula put in. */
	static Tslv.Record group229(NewObjects.FieldRef f, int n, int nameIdx, int formulaIdx) {
		byte[] t = NewObjects.group(ChartTemplates.GROUP229).get(0).body();
		int fs = Bytes.strSize(t, 0);
		byte[] head = Bytes.cat(Bytes.str(f.ref), new byte[] {(byte) f.kind, (byte) (f.index >> 8), (byte) f.index}, Arrays.copyOfRange(t, fs + 3, fs + 6));
		// the group name string and the order formula string, found in the template by their text
		int gn = find(t, "Group #3 Name"), on = find(t, "@Detail Value Grid #2 Order");
		byte[] mid = Arrays.copyOfRange(t, fs + 6, gn);
		int gEnd = gn + Bytes.strSize(t, gn);
		int oEnd = on + Bytes.strSize(t, on);
		byte[] out = Bytes.cat(head, mid, Bytes.str(groupName(n)), new byte[] {4, (byte) (nameIdx >> 8), (byte) nameIdx}, Arrays.copyOfRange(t, gEnd + 3, on),
				Bytes.str("@" + orderName(n)), new byte[] {1, (byte) (formulaIdx >> 8), (byte) formulaIdx}, Arrays.copyOfRange(t, oEnd + 3, t.length));
		return NewObjects.rec(229, out);
	}

	/** Where the length-prefixed string s starts in b. */
	static int find(byte[] b, String s) {
		byte[] x = Bytes.str(s);
		outer:
		for (int i = 0; i + x.length <= b.length; i++) {
			for (int j = 0; j < x.length; j++) if (b[i + j] != x[j]) continue outer;
			return i;
		}
		throw new IllegalStateException("chart template lacks " + s);
	}

	/**
	 * The 289: the type's, with the variant's changes, the titles, the legend; a subtitle or footnote given is not the
	 * automatic one any more (settings +205, +207); settings +84 (+shift), a u32, is the number of the chart's CHART
	 * stream (Charts.streamNumber).
	 */
	static byte[] def289(String type, String changes, boolean noLegend, String[] titles, int stream) {
		byte[] b = NewObjects.hex(ChartTemplates.DEF289.get(type));
		if (!changes.isEmpty()) for (String c : changes.split(",")) {
			String[] kv = c.split(":");
			b[Integer.parseInt(kv[0])] = (byte) Integer.parseInt(kv[1]);
		}
		ChartView.Def d = ChartView.def(b);
		int sh = shift(b, d);
		List<byte[]> parts = new ArrayList<>();
		parts.add(Arrays.copyOf(b, d.titleAt[0]));
		for (int i = 0; i < 8; i++) {
			String t = titles[i] == null ? "" : titles[i];
			byte[] u = t.getBytes(java.nio.charset.StandardCharsets.UTF_8);
			byte[] s = new byte[4 + u.length + 1];
			Bytes.put32(s, 0, u.length + 1);
			System.arraycopy(u, 0, s, 4, u.length);
			parts.add(s);
		}
		parts.add(Arrays.copyOfRange(b, d.titleAt[8], b.length));
		byte[] out = Bytes.cat(parts.toArray(new byte[0][]));
		ChartView.Def nd = ChartView.def(out);
		if (noLegend) out[nd.settings + 1] = 0;
		Bytes.put32(out, nd.settings + 84 + sh, stream);
		if (titles[1] != null) out[nd.settings + 205 + sh] = 0;
		if (titles[2] != null) out[nd.settings + 207 + sh] = 0;
		return out;
	}

	static int shift(byte[] b, ChartView.Def d) {
		return Charts.shiftOf(d);
	}

	/**
	 * The charts read from the file that share the section a chart is added to get settings +80 set to 1 (probes b4
	 * x_rh_before, b5 after_pie; charts in other sections and charts added in the same edit list keep 0). A pie's or
	 * doughnut's byte is 2 later, as its settings from +6 on are; a 3D chart's extra byte comes after it (+84), so its
	 * flag stays at +80 (+81 is its ColorMode; oracle: verifier repro d3a/d3b, D3's byte 202 of 387).
	 */
	static void markNeighbours(Edit e, Report r, Report.Section s) throws IOException {
		for (Report.Obj o : s.objects) {
			if (o.tag != 180 || o.rec == null) continue;
			Rec d = o.rec.find(289);
			if (d == null || d.src == null || e.doc.state.containsKey("chart-new:" + o.name)) continue;
			byte[] b = d.body.clone();
			ChartView.Def x = ChartView.def(b);
			int at = x.settings + 80 + (x.pie() ? shift(b, x) : 0);
			if (at >= b.length || b[at] != 0) continue;
			b[at] = 1;
			e.doc.contents(r);
			d.src.setBody(b);
		}
	}

	/** The type's default template in a new CHART stream, set as asked, and the templates kept in the charts' order. */
	static void addTemplate(Edit e, String type, String ops, boolean noLegend, int nCond, boolean each, int number) throws EditError {
		Report r = e.scope();
		rptkit.core.Report codec = e.doc.src.codec;
		String storage = r.storage;
		byte[] plain = defaultTemplate(type);
		byte[] iv = codec.contentsIv(storage);
		if (plain == null || iv == null) throw new EditError(e.label() + ": the chart template does not decode");
		// the stream is encrypted under its storage's Contents IV
		byte[] raw = new rptkit.core.Crypto(rptkit.core.Crypto.MAIN).encrypt(iv, rptkit.core.Zlib.deflate(plain, 6));
		rptkit.core.Report.Part np = codec.addPart(codec.cfb.addStream(storage, "CHART " + number + "l", raw));
		if (np.segments.isEmpty() || np.segments.get(0).plain == null) throw new EditError(e.label() + ": the chart template does not decode");
		Tf3 tf = Tf3.read(np.segments.get(0).plain);
		applyOps(tf, ops);
		if (noLegend) setValue(tf, "LOOK_BLEGENDWANTED", "0");
		setValue(tf, "DLOOK_BAXISSWAP", swap(type, nCond, each) ? "1" : "0");
		byte[] tb = tf.toBytes();
		np.segments.get(0).plain = tb;
	}

	/** The type's default template, as the chart engine writes it; null when it does not decode. */
	static byte[] defaultTemplate(String type) {
		StringBuilder raw64 = new StringBuilder();
		for (String x : ChartTemplates.CHART.get(type)) raw64.append(x);
		byte[] z = Base64.getDecoder().decode(raw64.toString());
		rptkit.core.Zlib.Inflated plain = rptkit.core.Zlib.inflate(z, 0, z.length);
		return plain == null ? null : plain.data;
	}

	/**
	 * Whether the axes are swapped (probes b7): a pie or doughnut on one field or for each record; an XY scatter,
	 * bubble, gauge or funnel for each record; no other.
	 */
	static boolean swap(String type, int nCond, boolean each) {
		if (type.equals("Pie") || type.equals("Doughnut")) return nCond == 1 || each;
		return each && Arrays.asList("XYScatter", "Bubble", "Gauge", "Funnel").contains(type);
	}

	static final Pattern STREAM_NUMBER = Pattern.compile("^(\\S+) ([0-9]+)(l?)$");

	/**
	 * The streams a storage numbers after its CHART streams: their numbers move when a chart comes or goes (the
	 * runtime numbers ReportParametersStream 0, ViewInformationStream, the zlibBLOB pictures, DataSourceManager, the
	 * CHARTs, then these). A Flash object's stream (FlashObject) is numbered on its own and keeps its number (oracle:
	 * w/objects/fix/out/m3.rpt, FlashObject 1l 2l 3l next to a new CHART 2l), as does any stream not named here.
	 */
	static final List<String> AFTER_CHARTS = Arrays.asList("ConstantRecordsStream", "TotallerStream", "SavedRecordsStream", "FormulaRecordsStream",
			"MemoValuesStream", "AnalysisGridsStream");

	/** The streams numbered before the CHARTs. */
	static final List<String> BEFORE_CHARTS = Arrays.asList("ReportParametersStream", "ViewInformationStream", "zlibBLOB", "DataSourceManager", "CHART");

	/**
	 * The number of a new CHART stream: the one after the last CHART (or, with none, after the streams numbered before
	 * the CHARTs; 2 when there are none), as the runtime gives it. The streams numbered after the CHARTs move up one
	 * (oracle runs/new1 subhier: AnalysisGridsStream 3l -> 4l), and record 97, whose second u32 is the
	 * AnalysisGridsStream's number, follows (0002 0003 -> 0002 0004).
	 */
	static int streamNumber(Edit e, Report r) throws EditError {
		rptkit.core.Report codec = e.doc.src.codec;
		int last = 1;
		for (rptkit.core.Report.Part p : codec.parts) {
			if (!p.storage().equals(r.storage)) continue;
			Matcher m = STREAM_NUMBER.matcher(p.entry.name);
			if (m.find() && BEFORE_CHARTS.contains(m.group(1))) last = Math.max(last, Integer.parseInt(m.group(2)));
		}
		int n = last + 1;
		if (!SdkDefaults.on(e)) moveAfterCharts(e, r, n, 1);
		return n;
	}

	/**
	 * Moves the streams numbered after the CHARTs whose number is at least from by delta (1 or -1), with record 97's
	 * AnalysisGridsStream number.
	 */
	static void moveAfterCharts(Edit e, Report r, int from, int delta) throws EditError {
		rptkit.core.Report codec = e.doc.src.codec;
		String storage = r.storage;
		List<rptkit.core.Report.Part> moved = new ArrayList<>();
		for (rptkit.core.Report.Part p : codec.parts) {
			if (!p.storage().equals(storage)) continue;
			Matcher m = STREAM_NUMBER.matcher(p.entry.name);
			if (m.find() && AFTER_CHARTS.contains(m.group(1)) && Integer.parseInt(m.group(2)) >= from) moved.add(p);
		}
		if (moved.isEmpty()) return;
		int ags = -1;
		// from the highest up, from the lowest down, so that no two streams share a name on the way
		moved.sort((a, b) -> delta > 0 ? Integer.compare(num(b), num(a)) : Integer.compare(num(a), num(b)));
		for (rptkit.core.Report.Part p : moved) {
			Matcher m = STREAM_NUMBER.matcher(p.entry.name);
			m.find();
			int was = Integer.parseInt(m.group(2));
			if (m.group(1).equals("AnalysisGridsStream")) ags = was;
			byte[] data = p.entry.data;
			codec.cfb.remove(p.path());
			p.entry = codec.cfb.addStream(storage, m.group(1) + " " + (was + delta) + m.group(3), data);
		}
		if (ags < 0) return;
		for (Rec t : r.top) {
			if (t.tag != 97 || t.src == null || t.body.length - t.own != 8) continue;
			int q = t.own + 4;
			int v = (t.body[q] & 0xff) << 24 | (t.body[q + 1] & 0xff) << 16 | (t.body[q + 2] & 0xff) << 8 | (t.body[q + 3] & 0xff);
			if (v != ags) continue;
			byte[] b = t.body.clone();
			Bytes.put32(b, q, ags + delta);
			try {
				e.doc.contents(r);
			} catch (IOException x) {
				throw new EditError(e.label() + ": " + x.getMessage());
			}
			t.src.setBody(b);
		}
	}

	static int num(rptkit.core.Report.Part p) {
		Matcher m = STREAM_NUMBER.matcher(p.entry.name);
		return m.find() ? Integer.parseInt(m.group(2)) : -1;
	}

	/** Applies a variant's hunks ("at,deleted,records", last first) to the default template's records. */
	static void applyOps(Tf3 tf, String ops) {
		if (ops.equals("=")) return;
		String[] hunks = ops.split("\\|");
		for (int h = hunks.length - 1; h >= 0; h--) {
			String[] x = hunks[h].split(",", -1);
			int at = Integer.parseInt(x[0]), del = Integer.parseInt(x[1]);
			for (int i = 0; i < del; i++) tf.recs.remove(at);
			if (x[2].isEmpty()) continue;
			String[] recs = x[2].split(";");
			for (int i = recs.length - 1; i >= 0; i--) {
				byte[] b = NewObjects.hex(recs[i]);
				tf.recs.add(at, new Tf3.Rec((b[0] & 0xff) << 8 | (b[1] & 0xff), Arrays.copyOfRange(b, 2, b.length)));
			}
		}
	}

	static void setValue(Tf3 tf, String tag, String v) {
		int id = Tf3.tagId(tag);
		for (Tf3.Rec x : tf.recs) if (x.id == id) Tf3.set(x, "Value", v);
	}

	static void setText(Tf3 tf, String tag, String v) {
		int id = Tf3.tagId(tag);
		for (Tf3.Rec x : tf.recs) if (x.id == id) Tf3.set(x, "Text", v);
	}

}
