package rptkit.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import rptkit.core.Json.Obj;
import rptkit.core.chart.ChartView;
import rptkit.core.chart.Charts;
import rptkit.core.model.Cur;
import rptkit.core.model.Report.Formula;
import rptkit.core.model.Rec;
import rptkit.core.model.Report;

/** Inspect of charts (chart:, designer:, template:) through rptkit.core.chart. */
public final class ChartInspect {
	private ChartInspect() {}

	/** chart:, designer: and template: targets; null for any other target or when there is no such chart. */
	public static Object special(Report main, String target) {
		Report r = main;
		String t = target;
		if (t.regionMatches(true, 0, "subreport:", 0, 10)) {
			int slash = t.indexOf('/');
			if (slash < 0) return null;
			String name = t.substring(10, slash);
			r = null;
			for (Report s : main.subreports) if (s.name.equalsIgnoreCase(name)) r = s;
			if (r == null) return null;
			t = t.substring(slash + 1);
		}
		int colon = t.indexOf(':');
		if (colon < 0) return null;
		String kind = t.substring(0, colon).toLowerCase(java.util.Locale.ROOT);
		String name = t.substring(colon + 1);
		if (!kind.equals("chart") && !kind.equals("designer") && !kind.equals("template")) return null;
		Charts.Chart c = Charts.find(r, name);
		if (c == null) return null;
		switch (kind) {
		case "template": return c.template() == null ? null : c.template().toXml();
		case "designer": return Charts.designer(c);
		default: return Charts.chartProperties(c);
		}
	}

	// ---------------------------------------------------------------------------------------------- object:<chart>

	/** Adds a chart's own keys to its object view; the keys stay in name order. */
	static Obj extend(Report r, Report.Section s, Report.Obj o, Obj j) {
		if (!o.kind.equals("Chart")) return j;
		Charts.Chart c = Charts.find(r, o.name);
		if (c == null) return j;
		ChartView.Def d = Charts.def(c);
		Map<String, Object> add = new LinkedHashMap<>();
		add.put("ChartDefinition", chartDefinition(r, c));
		Report.Area a = s.area;
		add.put("ChartGroupIndex", a != null && a.kind != null && a.kind.startsWith("Group") ? Math.max(0, a.groupNumber - 1) : 0);
		add.put("ChartReportArea", a == null ? null : a.kind);
		Obj style = ChartView.chartStyle(c.template(), d);
		Object to = style.get("TextOptions");
		if (to instanceof Obj) textFonts((Obj) to, c, o.height);
		add.put("ChartStyle", style);
		add.put("ChartStyleChangedSinceSync", false);
		add.put("GraphicInstance", ChartView.graphicInstance(c.template(), d));
		add.put("SectionCode", sectionCode(s));
		TreeMap<String, Object> all = new TreeMap<>(j);
		all.putAll(add);
		Obj out = new Obj(j.label);
		out.putAll(all);
		return out;
	}

	static final String[][] TEXT_FONTS = {{"DataLabelFont", "root/yaxis/axislabels"}, {"DataTitleFont", "root/yaxis/title"},
		{"FootnoteFont", "root/footnote"}, {"GroupLabelFont", "root/xaxis/axislabels"}, {"GroupTitleFont", "root/xaxis/title"},
		{"LegendFont", "root/legend"}, {"SeriesLabelFont", null}, {"SeriesTitleFont", "root/yaxis2/title"},
		{"SubtitleFont", "root/subtitle"}, {"TitleFont", "root/title"}};

	/** The text options' fonts: those of the chart's template; the series labels' is always Verdana 7. */
	static void textFonts(Obj to, Charts.Chart c, int height) {
		for (String[] x : TEXT_FONTS) {
			Report.Font f = new Report.Font();
			int rgb = 0;
			Object[] t = x[1] == null ? null : ChartView.textFont(c.template(), x[1], height);
			if (x[1] == null) {
				f.name = "Verdana";
				f.size = 7;
			} else if (t != null) {
				f.name = (String) t[0];
				f.size = (Double) t[1];
				int face = (Integer) t[2];
				f.weight = (face & 1) != 0 ? 700 : 400;
				f.italic = (face & 2) != 0;
				f.underline = (face & 4) != 0;
				f.strikeout = (face & 8) != 0;
				rgb = (Integer) t[3];
			} else continue;
			int bgr = (rgb & 0xff) << 16 | (rgb & 0xff00) | (rgb >> 16 & 0xff);
			to.put(x[0], Inspect.font(f, bgr, new LinkedHashMap<String, Object>()));
		}
	}

	static int sectionCode(Report.Section s) {
		Report.Area a = s.area;
		if (a == null || a.kind == null) return 0;
		int base;
		switch (a.kind) {
		case "ReportHeader": base = 1000; break;
		case "PageHeader": base = 2000; break;
		case "GroupHeader": base = 3000; break;
		case "Detail": base = 4000; break;
		case "GroupFooter": base = 5000; break;
		case "PageFooter": base = 7000; break;
		case "ReportFooter": base = 8000; break;
		default: return 0;
		}
		int g = a.kind.startsWith("Group") ? Math.max(0, a.groupNumber - 1) : 0;
		return base + g * 25;
	}

	/** The chart's data: record 296 > 284 (data source) > 294 (summaries 127, groups 229) or 287 (a group chart's summary). */
	static Obj chartDefinition(Report r, Charts.Chart c) {
		Obj cd = new Obj("(ChartDefinition)");
		Rec k284 = c.rec.find(284);
		Rec k294 = c.rec.find(294);
		boolean group = k284 != null && k284.body.length > k284.own + 2 && k284.body[k284.own + 2] == 1;
		cd.put("ChartType", group ? "Group" : "Detail");
		List<Object> cond = new ArrayList<>(), data = new ArrayList<>(), groups = new ArrayList<>(), series = new ArrayList<>();
		String groupType = "OnChangeOfGroup";
		if (!group && k294 != null) {
			byte[] b = k294.body;
			int n = b.length;
			if (n - k294.own >= 12) {
				if (u16(b, n - 10) == 1) groupType = "ForAllRecords";
				else if (u16(b, n - 12) == 1) groupType = "ForEachRecord";
			}
			List<String> gfields = new ArrayList<>();
			List<Integer> dirs = new ArrayList<>();
			for (Rec k : k294.kids) {
				if (k.tag != 229) continue;
				Cur cu = k.cur();
				gfields.add(cu.s());
				cu.skip(5);
				dirs.add(cu.u8());
			}
			for (Rec k : k294.kids) {
				if (k.tag != 127) continue;
				Rec b126 = k.self(126);
				if (b126 == null) continue;
				Cur cu = b126.cur();
				int op = cu.u8();
				cu.u8();
				int nth = cu.u16();
				String field = cu.s();
				if (groupType.equals("ForEachRecord")) data.add(field(r, field));
				else data.add(summary(r, op, nth, field));
			}
			for (String f : gfields) cond.add(field(r, f));
			if (!gfields.isEmpty()) groups.add(group(r, gfields.get(0), dirs.get(0), -1));
			if (gfields.size() > 1) series.add(group(r, gfields.get(1), dirs.get(1), -1));
			else if (!gfields.isEmpty() && ChartView.multiple(c.template())) series.add(group(r, gfields.get(0), dirs.get(0), -1));
		} else if (group) {
			Rec k287 = c.rec.find(287);
			int gi = 0;
			String text = null;
			if (k287 != null) {
				Cur cu = k287.cur();
				gi = cu.u16();
				cu.u16();
				cu.u16();
				text = cu.s();
			}
			Report.Group g = gi >= 0 && gi < r.groups.size() ? r.groups.get(gi) : (r.groups.isEmpty() ? null : r.groups.get(0));
			if (g != null) {
				cond.add(field(r, g.field));
				groups.add(group(r, g.field, g.direction, r.groups.indexOf(g)));
			}
			if (text != null) {
				// "Sum of Table.Field": the report summary of that field
				int of = text.indexOf(" of ");
				String f = of < 0 ? text : text.substring(of + 4);
				int op = 0;
				String opName = of < 0 ? "Sum" : text.substring(0, of);
				for (int i = 0; i < Inspect.OPS.length; i++) if (Inspect.OPS[i].equalsIgnoreCase(opName)) op = i;
				String[][] abbr = {{"Avg", "1"}, {"Max", "4"}, {"Min", "5"}, {"Count", "6"}, {"Distinct Count", "9"}, {"Std Dev", "3"}, {"Var", "2"}};
				for (String[] x : abbr) if (opName.equalsIgnoreCase(x[0])) op = Integer.parseInt(x[1]);
				data.add(summary(r, op, 0, f));
			}
		}
		cd.put("ConditionFields", cond);
		cd.put("DataFields", data);
		cd.put("GroupType", groupType);
		cd.put("Groups", groups);
		cd.put("LabelField", null);
		cd.put("Series", series);
		return cd;
	}

	public static List<String> conditionNames(Report r, Charts.Chart c) {
		List<String> out = new ArrayList<>();
		Rec k284 = c.rec.find(284);
		Rec k294 = c.rec.find(294);
		boolean group = k284 != null && k284.body.length > k284.own + 2 && k284.body[k284.own + 2] == 1;
		if (!group && k294 != null) {
			for (Rec k : k294.kids) if (k.tag == 229) out.add(k.cur().s());
		} else if (group) {
			Rec k287 = c.rec.find(287);
			int gi = k287 == null ? 0 : k287.cur().u16();
			Report.Group g = gi >= 0 && gi < r.groups.size() ? r.groups.get(gi) : (r.groups.isEmpty() ? null : r.groups.get(0));
			if (g != null) out.add(g.field);
		}
		return out;
	}

	static int u16(byte[] b, int o) { return o >= 0 && o + 2 <= b.length ? (b[o] & 0xff) << 8 | (b[o + 1] & 0xff) : 0; }

	static Report.DbField dbField(Report r, String f) {
		int dot = f.lastIndexOf('.');
		String alias = dot < 0 ? "" : f.substring(0, dot), name = dot < 0 ? f : f.substring(dot + 1);
		for (Report.Table t : r.tables) {
			if (!t.alias.equalsIgnoreCase(alias)) continue;
			for (Report.DbField x : t.fields) if (x.name.equalsIgnoreCase(name)) return x;
		}
		return null;
	}

	/** A field as a chart lists it: the formula's or database field's full view, or a short one. */
	static Obj field(Report r, String f) {
		if (f == null) return null;
		if (f.startsWith("@")) {
			Formula x = r.formula(f.substring(1));
			if (x != null) return Inspect.formula(x);
			Obj o = new Obj("(FormulaField " + f.substring(1) + ")");
			o.put("FormulaForm", "{" + f + "}");
			o.put("Kind", "FormulaField");
			o.put("Name", f.substring(1));
			return o;
		}
		Report.DbField x = dbField(r, f);
		if (x != null) {
			Report.DbField y = x;
			if (y.table == null || y.table.isEmpty()) {
				y = new Report.DbField();
				y.name = x.name;
				y.valueType = x.valueType;
				y.length = x.length;
				y.id = x.id;
				int dot = f.lastIndexOf('.');
				y.table = dot < 0 ? "" : f.substring(0, dot);
			}
			return Inspect.dbField(y);
		}
		Obj o = new Obj("(DBField " + f.substring(f.lastIndexOf('.') + 1) + ")");
		o.put("FormulaForm", "{" + f + "}");
		o.put("Kind", "DatabaseField");
		o.put("Name", f.substring(f.lastIndexOf('.') + 1));
		return o;
	}

	static Obj summary(Report r, int op, int nth, String f) {
		Obj fo = field(r, f);
		String name = fo == null ? "" : String.valueOf(fo.get("Name"));
		Obj o = new Obj("(SummaryField " + name + ")");
		o.put("Attributes", new LinkedHashMap<>());
		o.put("Description", "");
		o.put("FormulaForm", Inspect.op(op) + " (" + (fo == null ? "" : fo.get("FormulaForm")) + ")");
		o.put("Group", null);
		o.put("HeadingText", "");
		o.put("IsPrintTime", true);
		o.put("IsRecurring", false);
		o.put("Kind", "SummaryField");
		Object type = fo == null ? null : fo.get("Type");
		o.put("Length", fo == null ? 8 : fo.get("Length"));
		o.put("Name", name);
		o.put("Operation", Inspect.op(op));
		o.put("OperationParameter", nth);
		o.put("PercentageSummary", false);
		o.put("SecondGroupForPercentage", null);
		o.put("SecondarySummarizedField", null);
		o.put("SummarizedAcrossHierarchy", false);
		o.put("SummarizedField", fo);
		o.put("Type", type);
		return o;
	}

	static Obj group(Report r, String f) { return group(r, f, 0, -1); }

	static Obj group(Report r, String f, int direction, int index) {
		Obj g = new Obj("(Group)");
		g.put("ConditionField", field(r, f));
		g.put("GroupIndex", index);
		Obj op = new Obj("(GroupOptions)");
		op.put("ConditionFormulas", new LinkedHashMap<>());
		op.put("HierarchicalOptions", null);
		op.put("SortedHierarchically", false);
		g.put("Options", op);
		Obj so = new Obj("(Sort)");
		so.put("Direction", Inspect.direction(direction));
		so.put("SortField", field(r, f));
		g.put("Sort", so);
		return g;
	}
}
