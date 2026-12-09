package rptkit.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import rptkit.core.Json.Obj;
import rptkit.core.model.Cur;
import rptkit.core.model.Rec;
import rptkit.core.model.Report;

/**
 * A cross-tab as `inspect object:<cross-tab>` shows it: its definition (rows, columns, summaries), its style, its rows'
 * and columns' formats with their label objects, and its cells; and the objects inside it (object:<cross-tab>/<name>).
 *
 * Records (185 over 184 over 158): 184 own holds the Customize Style flags, 185 own the grand total flags and summary
 * labels. 323 > 325 (x20) the grid lines. 206 (columns) and 210 (rows) one per level, the grand total (level 0) first,
 * each over 204/205 over 203 (background colour, sizes, alias), own u16 the number of summary labels on it; it holds a
 * 223 > 229 group (field, date condition, order, suppress subtotal and label), a 161 field (the group's value, not on
 * level 0) and 167 texts (the total's label, then the summary labels). 215 > 214 one cell box per row level and column
 * level (214 [0..3] left margin, [16..17] row level, [18..19] column level), over 219 (last byte: summaries across)
 * and the 161 summary fields, one per summary.
 */
public final class CrossTabInspect {
	private CrossTabInspect() {}

	/** One level of an axis: its record, its group (null for the grand total), and its label objects. */
	static final class Level {
		Rec rec;
		int number; // 0 grand total, then 1.. outermost first
		Rec group; // 229
		Report.Obj field; // 161: the group's value
		final List<Report.Obj> texts = new ArrayList<>(); // 167: the total's label, then the summary labels
	}

	static final class Cell {
		int row, column;
		final List<Report.Obj> summaries = new ArrayList<>();
		Rec box, rec;
	}

	static final class View {
		final List<Level> columns = new ArrayList<>(), rows = new ArrayList<>();
		final List<Cell> cells = new ArrayList<>();
		final Map<Report.Obj, String> names = new LinkedHashMap<>();
	}

	static View view(Report r, Report.Obj ct) {
		View v = new View();
		Map<Rec, Report.Obj> parts = new LinkedHashMap<>();
		for (Report.Obj p : ct.parts) parts.put(p.rec, p);
		for (Rec k : ct.rec.kids) {
			if (k.tag == 206 || k.tag == 210) {
				Level l = new Level();
				l.rec = k;
				List<Level> axis = k.tag == 206 ? v.columns : v.rows;
				l.number = axis.size();
				axis.add(l);
				Rec g = k.find(229);
				l.group = g != null && !groupField(g).isEmpty() ? g : null;
				for (Rec x : k.kids) {
					Report.Obj p = parts.get(x);
					if (p == null) continue;
					if (x.tag == 161) l.field = p;
					else l.texts.add(p);
				}
			} else if (k.tag == 215) {
				Cell c = new Cell();
				c.rec = k;
				c.box = k.self(214);
				if (c.box != null) {
					byte[] b = rptkit.core.Compact.narrow(flatOwn(c.box), 8, 4);
					c.row = u16(b, 16);
					c.column = u16(b, 18);
				}
				List<Rec> fields = new ArrayList<>();
				collect(k, fields);
				for (Rec x : fields) {
					Report.Obj p = parts.get(x);
					// a new cross-tab's cell shows a stand-in summary of no field ("SUMMARYTYPE19") until it has one
					if (p == null || x.self(159) == null || x.self(159).cur().s().startsWith("SUMMARYTYPE")) continue;
					c.summaries.add(p);
				}
				v.cells.add(c);
			}
		}
		String n = ct.name;
		for (Level l : v.rows) {
			if (l.field != null) v.names.put(l.field, n + "_Row" + l.number + "_Field");
			if (!l.texts.isEmpty()) v.names.put(l.texts.get(0), n + "_Row" + l.number + "_Text");
		}
		for (Level l : v.columns) {
			if (l.field != null) v.names.put(l.field, n + "_Column" + l.number + "_Field");
			if (!l.texts.isEmpty()) v.names.put(l.texts.get(0), n + "_Column" + l.number + "_Text");
		}
		for (Cell c : v.cells) {
			for (int i = 0; i < c.summaries.size(); i++)
				v.names.put(c.summaries.get(i), n + "_Row" + c.row + "_Column" + c.column + "_Summary" + i);
		}
		return v;
	}

	static void collect(Rec r, List<Rec> out) {
		for (Rec k : r.kids) {
			if (k.tag == 161) out.add(k);
			else collect(k, out);
		}
	}

	static byte[] flatOwn(Rec r) {
		byte[] out = new byte[r.body.length - r.own];
		System.arraycopy(r.body, r.own, out, 0, out.length);
		return out;
	}

	static int u8(byte[] b, int i) { return i >= 0 && i < b.length ? b[i] & 0xff : 0; }

	static int u16(byte[] b, int i) { return (u8(b, i) << 8) | u8(b, i + 1); }

	static int s32(byte[] b, int i) { return (u16(b, i) << 16) | u16(b, i + 2); }

	static String groupField(Rec g) { return g.cur().s(); }

	/** The levels in the order inspect lists them: the groups outermost first, then the grand total. */
	static List<Level> listed(List<Level> axis) {
		List<Level> out = new ArrayList<>();
		for (Level l : axis) if (l.number > 0) out.add(l);
		for (Level l : axis) if (l.number == 0) out.add(l);
		return out;
	}

	/** 229 in a cross-tab: field, 6 bytes ([3] date condition, [5] order), "Others" names, the hidden name formulas, flags. */
	static final class Group {
		String field;
		int dateCondition, direction;
		boolean suppressSubtotal, suppressLabel;
	}

	static Group group(Rec g) {
		Group x = new Group();
		if (g == null) return x;
		Cur c = g.cur();
		x.field = c.s();
		int[] b = new int[6];
		for (int i = 0; i < 6; i++) b[i] = c.u8();
		x.dateCondition = b[3];
		x.direction = b[5];
		c.s(); // "Others"
		c.skip(4);
		c.s(); // "Others"
		c.s(); // "Column #1 Name"
		c.skip(3);
		c.s(); // "@Column #n Order"
		c.u16();
		c.u16();
		c.u16();
		c.u16();
		x.suppressSubtotal = c.u16() != 0;
		c.u16();
		x.suppressLabel = c.u16() != 0;
		return x;
	}

	static final String[] DATE_CONDITIONS = {"Daily", "Weekly", "Biweekly", "Semimonthly", "Monthly", "Quarterly",
			"Semiannually", "Annually", "BySecond", "ByMinute", "ByHour", "ByAMPM"};

	static boolean dateType(Object type) {
		return "xsd:date".equals(type) || "xsd:dateTime".equals(type) || "xsd:time".equals(type);
	}

	/** True when a cross-tab group on this field has a DateCondition (a date, date-time or time field). */
	public static boolean dateField(Report r, String field) {
		Obj f = ChartInspect.field(r, field);
		return f != null && dateType(f.get("Type"));
	}

	static Obj groupJson(Report r, Group g, int index) {
		Obj o = ChartInspect.group(r, g.field, g.direction, index);
		Obj f = ChartInspect.field(r, g.field);
		if (f != null && dateType(f.get("Type"))) {
			Obj op = (Obj) o.get("Options");
			Obj n = new Obj("(DateGroupOptions)");
			n.put("ConditionFormulas", op.get("ConditionFormulas"));
			n.put("DateCondition", g.dateCondition < DATE_CONDITIONS.length ? DATE_CONDITIONS[g.dateCondition] : "Value" + g.dateCondition);
			n.put("HierarchicalOptions", null);
			n.put("SortedHierarchically", false);
			o.put("Options", n);
		}
		return o;
	}

	static final Map<String, String> OP_NAMES = Map.of("SampleVariance", "Variance", "SampleStandardDeviation",
			"StandardDeviation", "PopulationVariance", "PopVariance", "PopulationStandardDeviation", "PopStandardDeviation");

	static String opName(int op) {
		String n = Inspect.op(op);
		return OP_NAMES.getOrDefault(n, n);
	}

	static boolean nth(String op) {
		return op.equals("NthLargest") || op.equals("NthSmallest") || op.equals("NthMostFrequent") || op.equals("Percentile");
	}

	static Obj summaryJson(Report r, Report.Summary s) {
		Obj o = ChartInspect.summary(r, s.operation, s.nth, s.field);
		String op = opName(s.operation);
		o.put("Operation", op);
		Obj f = (Obj) o.get("SummarizedField");
		String ff = f == null ? "" : String.valueOf(f.get("FormulaForm"));
		o.put("FormulaForm", nth(op) ? op + " (" + s.nth + ", " + ff + ")" : op + " (" + ff + ")");
		Obj x = new Obj("(CrossTabSummary)");
		x.put("PercentageFrom", "Horizontal");
		x.put("SummaryField", o);
		return x;
	}

	/** The summaries: those the first cell shows, in order. */
	static List<Report.Summary> summaries(Report r, View v) {
		List<Report.Summary> out = new ArrayList<>();
		if (v.cells.isEmpty()) return out;
		for (Report.Obj p : v.cells.get(0).summaries) {
			if (p.refKind == 2 && p.refIndex >= 0 && p.refIndex < r.summaries.size()) out.add(r.summaries.get(p.refIndex));
		}
		return out;
	}

	static Obj extend(Report r, Report.Section s, Report.Obj ct, Obj j) {
		View v = view(r, ct);
		// the runtime gives every cross-tab these, whatever its format record holds
		Obj f = (Obj) j.get("Format");
		if (f != null) {
			f.put("EnableCanGrow", true);
			f.put("EnableKeepTogether", false);
		}
		Obj def = new Obj("(CrossTabDefinition)");
		List<Object> cg = new ArrayList<>(), rg = new ArrayList<>(), sf = new ArrayList<>();
		int i = 0;
		for (Level l : listed(v.columns)) if (l.group != null) cg.add(groupJson(r, group(l.group), i++));
		i = 0;
		for (Level l : listed(v.rows)) if (l.group != null) rg.add(groupJson(r, group(l.group), i++));
		for (Report.Summary x : summaries(r, v)) sf.add(summaryJson(r, x));
		def.put("ColumnGroups", cg);
		def.put("RowGroups", rg);
		def.put("SummaryFields", sf);
		j.put("CrossTabCharts", null);
		j.put("CrossTabDefinition", def);
		j.put("CrossTabFlashObjs", null);
		Obj fmt = new Obj("(CrossTabFormat)");
		fmt.put("CrossTabStyle", style(ct, v));
		j.put("CrossTabFormat", fmt);
		j.put("Rows", axis(r, s, ct, v, v.rows));
		j.put("Columns", axis(r, s, ct, v, v.columns));
		List<Level> rows = listed(v.rows), cols = listed(v.columns);
		List<Object> cells = new ArrayList<>();
		for (int ri = 0; ri < rows.size(); ri++) {
			for (int ci = 0; ci < cols.size(); ci++) {
				Cell c = cell(v, rows.get(ri).number, cols.get(ci).number);
				if (c == null) continue;
				for (int k = 0; k < c.summaries.size(); k++) {
					Obj x = new Obj(null);
					x.put("Row", ri);
					x.put("Column", ci);
					x.put("Summary", k);
					x.put("Object", v.names.get(c.summaries.get(k)));
					cells.add(x);
				}
			}
		}
		j.put("Cells", cells);
		return j;
	}

	static Cell cell(View v, int row, int column) {
		for (Cell c : v.cells) if (c.row == row && c.column == column) return c;
		return null;
	}

	static Obj style(Report.Obj ct, View v) {
		Rec r184 = ct.rec.self(184), r185 = ct.rec.self(185);
		byte[] a = r184 == null ? new byte[0] : Compact.narrow(flatOwn(r184), 16, 2);
		byte[] b = r185 == null ? new byte[0] : flatOwn(r185);
		Obj st = new Obj("(CrossTabStyle)");
		st.put("ColumnLabelIndentHeight", u16(a, 49));
		st.put("ColumnTotalsOnTopEnabled", u8(a, 36) != 0);
		List<Object> lines = new ArrayList<>();
		Rec grid = ct.rec.kid(323);
		if (grid != null) {
			for (Rec k : grid.kids) {
				if (k.tag != 325) continue;
				byte[] g = flatOwn(k);
				Obj x = new Obj("(CrossTabGridLineOptions)");
				int color = s32(g, 0);
				x.put("Color", Inspect.color(color));
				x.put("IsDraw", true);
				x.put("LineStyle", lineStyle(u8(g, 4)));
				x.put("Width", s32(g, 5));
				lines.add(x);
			}
		}
		Obj gi = new Obj("(CrossTabGridLineFormattingInfo)");
		gi.put("GridLineOptionsList", lines);
		st.put("GridLineFormattingInfo", gi);
		st.put("IndentColumnLabelsEnabled", u8(a, 46) != 0);
		st.put("IndentRowLabelsEnabled", u8(a, 40) != 0);
		st.put("KeepColumnsTogetherEnabled", u8(a, 22) != 0);
		st.put("RepeatRowLabelsEnabled", u8(a, 24) != 0);
		st.put("RowLabelIndentWidth", s32(a, 41));
		st.put("RowTotalsOnLeftEnabled", u8(a, 38) != 0);
		boolean margins = true, across = false;
		if (!v.cells.isEmpty()) {
			Cell c = v.cells.get(0);
			if (c.box != null) margins = s32(flatOwn(c.box), 0) != 0;
			Rec cs = c.rec.kid(219);
			if (cs != null) {
				byte[] x = flatOwn(cs);
				across = x.length > 0 && x[x.length - 1] != 0;
			}
		}
		st.put("ShowCellMarginsEnabled", margins);
		st.put("ShowGridlines", u8(a, 1) != 0);
		st.put("ShowSummaryLabels", u8(b, 21) != 0);
		st.put("SummarizedFieldDirection", across ? "Horizontal" : "Vertical");
		st.put("SuppressColumnGrandTotalsEnabled", u8(b, 1) != 0);
		st.put("SuppressEmptyColumnsEnabled", u8(a, 26) != 0);
		st.put("SuppressEmptyRowsEnabled", u8(a, 28) != 0);
		st.put("SuppressRowGrandTotalsEnabled", u8(b, 3) != 0);
		return st;
	}

	static final String[] LINE_STYLES = {"NoLine", "Single", "Double", "Dashed", "Dotted"};

	static String lineStyle(int s) { return s < LINE_STYLES.length ? LINE_STYLES[s] : "Value" + s; }

	static List<Object> axis(Report r, Report.Section s, Report.Obj ct, View v, List<Level> levels) {
		List<Object> out = new ArrayList<>();
		for (Level l : listed(levels)) {
			Obj x = new Obj(null);
			Rec r203 = l.rec.self(203);
			byte[] b = r203 == null ? new byte[0] : Compact.narrow(flatOwn(r203), 4, 4);
			Group g = group(l.group);
			String alias = "";
			if (b.length > 27) alias = new Cur(b, 27).s();
			x.put("AliasForFormulas", alias);
			x.put("BackgroundColor", Inspect.color(s32(b, 0)));
			if (l.number > 0) {
				x.put("GroupLabel", l.field == null ? null : new Json.Detached(part(r, s, ct, v, l.field)));
				x.put("GroupSubTotalLabel", l.texts.isEmpty() ? null : new Json.Detached(part(r, s, ct, v, l.texts.get(0))));
			} else {
				x.put("GroupLabel", l.texts.isEmpty() ? null : new Json.Detached(part(r, s, ct, v, l.texts.get(0))));
				x.put("GroupSubTotalLabel", null);
			}
			byte[] own = flatOwn(l.rec);
			x.put("NumGroupSummaryLabels", u16(own, 0));
			x.put("SuppressLabelEnabled", g.suppressLabel);
			x.put("SuppressSubtotalEnabled", g.suppressSubtotal);
			out.add(x);
		}
		return out;
	}

	/** An object inside the cross-tab, as inspect shows it: named, placed from the cross-tab's corner, in its section. */
	static Obj part(Report r, Report.Section s, Report.Obj ct, View v, Report.Obj p) {
		String name = v.names.get(p);
		p.name = name == null ? "" : name;
		p.sectionName = ct.sectionName;
		p.section = ct.section;
		if (p.tag == 161 && p.refKind == 4) {
			// a group's value: the group's field
			for (Level l : v.rows) if (l.field == p) groupValue(r, p, l);
			for (Level l : v.columns) if (l.field == p) groupValue(r, p, l);
		}
		int left = p.left, top = p.top;
		p.left = left - ct.left;
		p.top = top - ct.top;
		Obj j = Inspect.object(r, s, p);
		p.left = left;
		p.top = top;
		return j;
	}

	static void groupValue(Report r, Report.Obj p, Level l) {
		Group g = group(l.group);
		p.dataSource = g.field == null || g.field.isEmpty() ? p.dataSource : "{" + g.field + "}";
		Obj f = ChartInspect.field(r, g.field);
		Object t = f == null ? null : f.get("Type");
		if (t != null) {
			for (int vt = 0; vt <= 16; vt++) {
				if (t.equals(Inspect.valueType(vt))) {
					p.valueType = vt;
					break;
				}
			}
		}
	}

	/** The object inside a cross-tab that "<cross-tab>/<name>" names (named, in its cross-tab's section), or null. */
	public static Report.Obj part(Report r, String name) {
		int slash = name.indexOf('/');
		if (slash < 0) return null;
		String ctName = name.substring(0, slash), partName = name.substring(slash + 1);
		for (Report.Section s : r.sections()) {
			for (Report.Obj o : s.objects) {
				if (!o.name.equalsIgnoreCase(ctName) || !o.kind.equals("Crosstab")) continue;
				View v = view(r, o);
				for (Map.Entry<Report.Obj, String> e : v.names.entrySet()) {
					if (!e.getValue().equalsIgnoreCase(partName)) continue;
					Report.Obj p = e.getKey();
					p.name = o.name + "/" + e.getValue();
					p.section = s;
					p.sectionName = s.name;
					return p;
				}
			}
		}
		return null;
	}

	/** object:<cross-tab>/<name>: the object inside the cross-tab of that name. */
	static Obj target(Report r, String name) {
		int slash = name.indexOf('/');
		if (slash < 0) return null;
		String ctName = name.substring(0, slash), partName = name.substring(slash + 1);
		for (Report.Section s : r.sections()) {
			for (Report.Obj o : s.objects) {
				if (!o.name.equalsIgnoreCase(ctName) || !o.kind.equals("Crosstab")) continue;
				View v = view(r, o);
				for (Map.Entry<Report.Obj, String> e : v.names.entrySet()) {
					if (e.getValue().equalsIgnoreCase(partName)) return part(r, s, o, v, e.getKey());
				}
			}
		}
		return null;
	}
}
