package rptkit.core;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import rptkit.core.Json.Obj;
import rptkit.core.model.Report;

/**
 * inspect's view of the report logic the runtime-based RptKit lists: summaries (summary:n), running totals
 * (runningtotal:name) and group sorts (groupsort:n), in the shapes and words of the oracle's inspect (probes in
 * w3/logic/x).
 *
 * The runtime numbers summaries by the field objects that show them, in the outline's order of sections and objects
 * (a summary nothing shows is not listed): not by their records' order (oracle: JournalEntry after an Operation change,
 * whose record moves last, still lists it first).
 */
public final class LogicInspect {
	private LogicInspect() {}

	/** The runtime's SummaryOperation names, by the code 126 own [0] holds. */
	public static final String[] OPS = {"Sum", "Average", "Variance", "StandardDeviation", "Maximum", "Minimum", "Count", "PopVariance",
			"PopStandardDeviation", "DistinctCount", "Correlation", "Covariance", "WeightedAverage", "Median", "PthPercentile", "NthLargest",
			"NthSmallest", "Mode", "NthMostFrequent"};

	public static String op(int code) { return code >= 0 && code < OPS.length ? OPS[code] : "Op" + code; }

	/** Operations whose FormulaForm starts with their parameter: "NthLargest (3, {@x})". */
	static boolean withParameter(int op) { return op == 14 || op == 15 || op == 16 || op == 18; }

	/** Operations on two fields: "Correlation ({@x}, {@y})". */
	public static boolean twoFieldOp(int op) { return op == 10 || op == 11 || op == 12; }

	/** A summary as the outline lists it and FormulaForm shows it. */
	public static String summaryText(Report r, Report.Summary s) { return summaryText(r, s, true); }

	/** Whether a text names the summary, with its group's date condition or without it, regardless of case and spaces. */
	public static boolean names(Report r, Report.Summary s, String text) {
		String t = squash(text);
		return squash(summaryText(r, s, true)).equals(t) || squash(summaryText(r, s, false)).equals(t);
	}

	static String squash(String s) { return s.replaceAll("\\s+", "").toLowerCase(java.util.Locale.ROOT); }

	static String summaryText(Report r, Report.Summary s, boolean condition) {
		StringBuilder b = new StringBuilder(op(s.operation)).append(" (");
		if (withParameter(s.operation)) b.append(s.nth).append(", ");
		b.append(Inspect.fieldRef(r, s.field));
		if (twoFieldOp(s.operation) && s.field2 != null && !s.field2.isEmpty()) b.append(", ").append(Inspect.fieldRef(r, s.field2));
		if (s.group >= 0 && s.group < r.groups.size()) {
			Report.Group g = r.groups.get(s.group);
			b.append(", ").append(Inspect.fieldRef(r, g.field));
			int c = condition ? condition(r, g) : -1;
			if (c >= 0) b.append(", \"").append(Report.Group.CONDITIONS[c]).append('"');
		}
		return b.append(")").toString();
	}

	/** The summaries the outline lists, by record index: those field objects show, in the order of the objects. */
	public static List<Integer> shown(Report r) {
		List<Integer> out = new ArrayList<>();
		for (Report.Section s : r.sections()) {
			for (Report.Obj o : s.objects) {
				if (o.tag != 159 || o.refKind != 2 || o.refIndex < 0 || o.refIndex >= r.summaries.size()) continue;
				if (!out.contains(o.refIndex)) out.add(o.refIndex);
			}
		}
		return out;
	}

	/** The part of the report logic a target names, or null. */
	static Obj target(Report main, Report r, String kind, String name) {
		switch (kind) {
		case "summary": {
			int n = Inspect.number(name);
			List<Integer> l = shown(r);
			if (n < 1 || n > l.size()) return null;
			return summary(r, r.summaries.get(l.get(n - 1)));
		}
		case "runningtotal":
			for (Report.RunningTotal t : r.runningTotals) if (t.name.equalsIgnoreCase(name)) return runningTotal(r, t);
			return null;
		case "group": {
			int n = Inspect.number(name);
			return n < 1 || n > r.groups.size() ? null : groupObj(r, n - 1);
		}
		case "groupsort": {
			int n = Inspect.number(name);
			return n < 1 || n > r.groups.size() ? null : groupSort(r, n - 1);
		}
		default:
			return null;
		}
	}

	/** A summary field as inspect shows it. */
	public static Obj summary(Report r, Report.Summary s) {
		Obj j = new Obj("(SummaryField " + shortName(s.field) + ")");
		j.put("Attributes", new LinkedHashMap<>());
		j.put("Description", "");
		j.put("FormulaForm", summaryText(r, s));
		j.put("Group", s.group >= 0 && s.group < r.groups.size() ? group(r, s.group) : null);
		j.put("HeadingText", "");
		j.put("IsPrintTime", true);
		j.put("IsRecurring", false);
		j.put("Kind", "SummaryField");
		Object sf = field(r, s.field);
		Object len = Inspect.typeLength(s.valueType, s.length), type = Inspect.valueType(s.valueType);
		// a Sum, Average, Maximum, Minimum or Count shows the summarized field's type and length, whatever its record
		// holds (oracle: t3b's designer-form summaries hold decimal and show long; t8's Count of a decimal formula holds
		// long and shows decimal; a Count of a string field shows string)
		String op = op(s.operation);
		if (sf instanceof Obj && Arrays.asList("Sum", "Average", "Maximum", "Minimum", "Count").contains(op) && ((Obj) sf).get("Type") != null) {
			type = ((Obj) sf).get("Type");
			len = ((Obj) sf).get("Length");
		}
		j.put("Length", len);
		j.put("Name", shortName(s.field));
		j.put("Operation", op(s.operation));
		j.put("OperationParameter", s.nth);
		j.put("PercentageSummary", false);
		j.put("SecondGroupForPercentage", null);
		j.put("SecondarySummarizedField", s.field2 == null || s.field2.isEmpty() ? null : field(r, s.field2));
		j.put("SummarizedAcrossHierarchy", false);
		j.put("SummarizedField", sf);
		j.put("Type", type);
		return j;
	}

	/** A running total field as inspect shows it. */
	public static Obj runningTotal(Report r, Report.RunningTotal t) {
		Obj j = new Obj("(RunningTotalField " + t.name + ")");
		j.put("Attributes", new LinkedHashMap<>());
		j.put("Description", "");
		j.put("EvaluateCondition", condition(r, t.evalType, t.evalGroup, t.evalType == 3 ? t.evalFormula : -1, t.evalText));
		j.put("EvaluateConditionType", CONDITION_TYPES[Math.max(0, Math.min(3, t.evalType))]);
		j.put("FormulaForm", "{#" + t.name + "}");
		j.put("HeadingText", "");
		j.put("IsPrintTime", true);
		j.put("IsRecurring", false);
		j.put("Kind", "RunningTotalField");
		j.put("Length", Inspect.typeLength(t.valueType, t.length));
		j.put("Name", t.name);
		j.put("Operation", op(t.operation));
		j.put("OperationParameter", t.nth);
		j.put("ResetCondition", condition(r, t.resetType, t.resetGroup, t.resetType == 3 ? t.resetFormula : -1, t.resetText));
		j.put("ResetConditionType", CONDITION_TYPES[Math.max(0, Math.min(3, t.resetType))]);
		j.put("SecondarySummarizedField", t.field2 == null || t.field2.isEmpty() ? null : field(r, t.field2));
		j.put("SummarizedField", field(r, t.field));
		j.put("Type", Inspect.valueType(t.valueType));
		return j;
	}

	static final String[] CONDITION_TYPES = {"NoCondition", "OnChangeOfField", "OnChangeOfGroup", "OnFormula"};

	/** A running total's condition: null, the field, the group, or the formula (the hidden 119 its index names). */
	static Object condition(Report r, int type, int group, int formula, String text) {
		switch (type) {
		case 1: return field(r, text);
		case 2: return group >= 0 && group < r.groups.size() ? group(r, group) : null;
		case 3: {
			Report.Formula h = formula >= 0 && formula < r.formulas.size() ? r.formulas.get(formula) : null;
			Obj f = new Obj("(RunningTotalConditionFormula)");
			f.put("ConditionFormulaType", new LinkedHashMap<>());
			f.put("FormulaNullTreatment", h != null && h.defaultForNulls ? "Default" : "Exception");
			f.put("Syntax", h != null && h.basic ? "Basic" : "Crystal");
			f.put("Text", h == null ? "" : h.text);
			return f;
		}
		default: return null;
		}
	}

	/** A group as a summary or a running total shows it: as group:n does. */
	static Object group(Report r, int i) { return groupObj(r, i); }

	/** The group sort (a 41 on a summary) of group i, or null: the first whose summary belongs to that group. */
	public static Report.GroupSort groupSortOf(Report r, int i) {
		for (Report.GroupSort g : r.groupSorts) {
			if (g.summaryIndex >= 0 && g.summaryIndex < r.summaries.size() && r.summaries.get(g.summaryIndex).group == i) return g;
		}
		return null;
	}

	static final String[] GROUP_DIRECTIONS = {"AscendingOrder", "DescendingOrder", "NoSort", "NoSort"};

	/** A group's sort direction as group:n's Sort and groupsort:n show it. */
	public static String groupSortDirection(Report r, int i) {
		Report.Group g = r.groups.get(i);
		Report.GroupSort gs = groupSortOf(r, i);
		if (gs != null) {
			boolean top = gs.direction != 0;
			int mode = sortMode(g.record);
			if (mode == 2) return top ? "TopNPercentage" : "BottomNPercentage";
			if (mode == 1) return top ? "TopNOrder" : "BottomNOrder";
			return top ? "DescendingOrder" : "AscendingOrder";
		}
		return g.direction >= 0 && g.direction < 4 ? GROUP_DIRECTIONS[g.direction] : "NoSort";
	}

	/**
	 * A group sort's kind, from its 229: 2 a top or bottom percentage (the percentage flag), 1 a top or bottom N (an N
	 * is set), 0 all groups in the summary's order (oracle gsp probes: an N sort turned into a plain one has N 0).
	 */
	public static int sortMode(rptkit.core.model.GroupRecord x) {
		if (x == null) return 0;
		// a percentage sort at 0% is read as a sort of all groups (oracle v016: TopNPercentage with PercentageValue 0
		// shows DescendingOrder)
		if (x.percentFlag != 0) return x.percentage != 0 ? 2 : 0;
		return x.n2 > 0 || x.n > 0 ? 1 : 0;
	}

	/** The outline's line for a group: "{field} AscendingOrder", "{field} TopNOrder by Sum (...)", hierarchy. */
	public static String groupLine(Report r, int i) {
		Report.Group g = r.groups.get(i);
		String f = Inspect.fieldRef(r, g.field);
		Report.GroupSort gs = groupSortOf(r, i);
		if (gs != null) return f + " " + groupSortDirection(r, i) + " by " + summaryText(r, r.summaries.get(gs.summaryIndex));
		String d = g.direction == 3 ? "SpecifiedOrder" : g.direction == 2 ? "NoSort" : g.direction == 1 ? "DescendingOrder" : "AscendingOrder";
		if (g.record != null && g.record.hierarchical != 0 && !g.record.parent.empty()) d += ", hierarchical by " + Inspect.fieldRef(r, g.record.parent.name);
		return f + " " + d;
	}

	/** group:n as inspect shows it. */
	/** Group and summary refer to each other (a top N group sorts on its summary): past this many levels a group is its label. */
	static int nesting;

	public static Obj groupObj(Report r, int i) {
		if (nesting > 12) return new Obj("(Group)");
		nesting++;
		try {
			return groupObj0(r, i);
		} finally {
			nesting--;
		}
	}

	static Obj groupObj0(Report r, int i) {
		Report.Group g = r.groups.get(i);
		Obj o = new Obj("(Group)");
		o.put("ConditionField", field(r, g.field));
		o.put("GroupIndex", i);
		int dc = condition(r, g);
		Obj opt = new Obj(dc >= 0 ? "(DateGroupOptions)" : g.direction == 3 ? "(SpecifiedGroupOptions)" : "(GroupOptions)");
		java.util.Map<String, Object> cf = new LinkedHashMap<>();
		if (g.record != null) {
			String t = formulaText(r, g.record.nameFormula);
			if (t != null) cf.put("GroupName", t);
			t = formulaText(r, g.record.sortFormula);
			if (t != null) cf.put("SortDirection", t);
		}
		opt.put("ConditionFormulas", cf);
		if (dc >= 0) opt.put("DateCondition", DATE_CONDITIONS[dc]);
		boolean hier = g.record != null && g.record.hierarchical != 0;
		if (hier) {
			Obj h = new Obj("(GroupHierarchicalOptions)");
			h.put("GroupIndent", g.indent);
			h.put("ParentIDField", field(r, g.record.parent.name));
			opt.put("HierarchicalOptions", h);
		} else opt.put("HierarchicalOptions", null);
		opt.put("SortedHierarchically", hier);
		if (g.direction == 3 && g.record != null) {
			List<Object> fl = new ArrayList<>();
			for (String[] x : namedGroups(g)) {
				Obj n = new Obj("(SpecifiedValueFilter)");
				n.put("FilterItems", new ArrayList<>());
				n.put("FilterType", "Unknown");
				n.put("FormulaNullTreatment", "Exception");
				n.put("FreeEditingText", x[1]);
				n.put("Name", x[0]);
				n.put("Syntax", "Crystal");
				n.put("Text", x[1]);
				fl.add(n);
			}
			opt.put("SpecifiedValueFilters", fl);
			opt.put("UnspecifiedValuesName", g.record.unspecifiedName);
			opt.put("UnspecifiedValuesType", unspecifiedType(g));
		}
		o.put("Options", opt);
		o.put("Sort", groupSort(r, i));
		return o;
	}

	static final String[] UNSPECIFIED = {"MergeValues", "DiscardValues", "SeperateValues"};

	/** 231 own: u8 what becomes of the other values (0 merged into one group, 1 discarded; 2 kept apart, assumed), u16 the named groups. */
	static String unspecifiedType(Report.Group g) {
		for (rptkit.core.model.Rec k : g.rec.kids) {
			if (k.tag != 231) continue;
			int t = k.body.length > k.own ? k.body[k.own] & 0xff : 0;
			return t < UNSPECIFIED.length ? UNSPECIFIED[t] : "MergeValues";
		}
		return "MergeValues";
	}

	/** The named groups of a group in specified order: (name, condition) from its 231 > 233 children. */
	public static List<String[]> namedGroups(Report.Group g) {
		List<String[]> out = new ArrayList<>();
		if (g.rec == null) return out;
		for (rptkit.core.model.Rec k : g.rec.kids) {
			if (k.tag != 231) continue;
			for (rptkit.core.model.Rec n : k.kids) {
				if (n.tag != 233) continue;
				rptkit.core.model.Cur c = n.cur();
				try {
					// 233 own: str name, str the condition
					String name = c.s();
					String text = c.s();
					out.add(new String[] {name, text});
				} catch (RuntimeException e) {
					// not read
				}
			}
		}
		return out;
	}

	static boolean isDate(Report r, String f) {
		Object o = field(r, f);
		if (!(o instanceof Obj)) return false;
		Object t = ((Obj) o).get("Type");
		return "xsd:date".equals(t) || "xsd:dateTime".equals(t) || "xsd:time".equals(t);
	}

	static final String[] DATE_CONDITIONS = {"Daily", "Weekly", "Biweekly", "Semimonthly", "Monthly", "Quarterly", "Semiannually", "Annually",
			"by Second", "by Minute", "by Hour", "by AmPm"};

	/** A group's date condition (0 daily to 11 by AM/PM), or -1 when it is not on a date, time or date-time. */
	public static int condition(Report r, Report.Group g) {
		int c = g.condition();
		return c < 0 && isDate(r, g.field) ? 0 : c;
	}

	/** A slot's formula text: the 119 its index names, else the one of that name. */
	static String formulaText(Report r, rptkit.core.model.GroupRecord.Slot s) {
		if (s == null || s.empty()) return null;
		String n = s.name.startsWith("@") ? s.name.substring(1) : s.name;
		if (s.index >= 0 && s.index < r.formulas.size() && r.formulas.get(s.index).name.equals(n)) return r.formulas.get(s.index).text;
		for (Report.Formula f : r.formulas) if (f.name.equals(n)) return f.text;
		return null;
	}

	/** groupsort:n (and group:n's Sort) as inspect shows it. */
	public static Obj groupSort(Report r, int i) {
		Report.Group g = r.groups.get(i);
		Report.GroupSort gs = groupSortOf(r, i);
		if (gs == null) {
			Obj s = new Obj("(Sort)");
			s.put("Direction", groupSortDirection(r, i));
			s.put("SortField", field(r, g.field));
			return s;
		}
		rptkit.core.model.GroupRecord x = g.record;
		int mode = sortMode(x);
		boolean topN = mode != 0;
		Obj s = new Obj("(TopNSort)");
		java.util.Map<String, Object> cf = new LinkedHashMap<>();
		String t = x == null ? null : formulaText(r, x.count);
		if (t != null) cf.put("Count", t);
		s.put("ConditionFormulas", cf);
		s.put("Direction", groupSortDirection(r, i));
		s.put("DiscardOthers", topN && x.discard != 0);
		s.put("NIndividualGroups", topN ? x.n2 : 5);
		s.put("NotInTopBottomName", topN ? x.othersName : null);
		double p = x == null ? 0 : x.percentage;
		s.put("PercentageValue", p == 0 ? 50 : p == Math.rint(p) ? (Object) (long) p : (Object) p);
		s.put("SortField", summary(r, r.summaries.get(gs.summaryIndex)));
		s.put("WithTies", topN && x.ties != 0);
		return s;
	}

	/** A field named as records store it ("@x", "Table.Field", "?p", "#rt"), as inspect shows a field. */
	public static Object field(Report r, String ref) {
		if (ref == null || ref.isEmpty()) return null;
		String n = ref.startsWith("{") && ref.endsWith("}") ? ref.substring(1, ref.length() - 1) : ref;
		if (n.startsWith("@")) {
			Report.Formula f = r.formula(n.substring(1));
			return f != null ? Inspect.formula(f) : Inspect.fieldObj(r, n);
		}
		if (n.startsWith("?")) {
			for (Report.Parameter p : r.parameters) if (p.name.equalsIgnoreCase(n.substring(1))) return Inspect.parameter(r, p);
		}
		if (n.startsWith("#")) {
			for (Report.RunningTotal t : r.runningTotals) if (t.name.equalsIgnoreCase(n.substring(1))) return runningTotal(r, t);
		}
		int dot = n.lastIndexOf('.');
		if (dot > 0) {
			String table = n.substring(0, dot), fn = n.substring(dot + 1);
			for (Report.Table t : r.tables) {
				if (!t.alias.equalsIgnoreCase(table)) continue;
				for (Report.DbField d : t.fields) {
					if (!d.name.equalsIgnoreCase(fn)) continue;
					Report.DbField c = new Report.DbField();
					c.name = d.name;
					c.table = t.alias;
					c.valueType = d.valueType;
					c.length = d.length;
					return Inspect.dbField(c);
				}
			}
		}
		return Inspect.fieldObj(r, n);
	}

	/** A field's name without its table or prefix: "Num" for "@Num", "id" for "T.id". */
	public static String shortName(String ref) {
		if (ref == null) return "";
		String n = ref.startsWith("{") && ref.endsWith("}") ? ref.substring(1, ref.length() - 1) : ref;
		if (n.startsWith("@") || n.startsWith("?") || n.startsWith("#") || n.startsWith("%")) return n.substring(1);
		int dot = n.lastIndexOf('.');
		return dot >= 0 ? n.substring(dot + 1) : n;
	}

	static String lower(String s) { return s.toLowerCase(Locale.ROOT); }
}
