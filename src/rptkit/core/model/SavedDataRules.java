package rptkit.core.model;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import rptkit.core.formula.FieldRefs;

/**
 * Where a report's parameters are used, for the rules on when the runtime keeps a report's saved data (see
 * rptkit.core.edit.MissingValues), and the one such rule the model itself follows ({@link #totalsLeftOut}).
 * <p>
 * The uses of a parameter, by the place that evaluates it (names in lower case):
 * <ul>
 * <li>{@code S}: the record or group selection, itself or through formulas;
 * <li>{@code D}: a field object or a text object's field that shows the parameter itself;
 * <li>{@code V}: a formula, through one formula or more, that a field object, a text object, a group, a sort, a
 * summary or a running total shows or reads;
 * <li>{@code C}: a hidden formula the report evaluates (a condition formula of an object, section or area, a group's
 * order, a running total's condition, the saved data selection), itself or through formulas;
 * <li>{@code A}: an alert's condition or message.
 * </ul>
 * References are read by the formula lexer: a name in a comment or a string is not one.
 */
public final class SavedDataRules {
	private SavedDataRules() {}

	/** For each parameter (lower case) the uses it has, as a string of the letters above. */
	public static Map<String, String> uses(Report r) {
		Map<String, Set<Character>> m = new LinkedHashMap<>();
		Set<Integer> alertFormulas = new HashSet<>();
		for (Report.Alert a : r.alerts) {
			if (a.condition >= 0) alertFormulas.add(a.condition);
			if (a.messageFormula >= 0) alertFormulas.add(a.messageFormula);
		}
		add(m, 'S', r, r.recordSelection, r.recordSelectionBasic, false);
		add(m, 'S', r, r.groupSelection, r.groupSelectionBasic, false);
		add(m, 'C', r, r.savedDataSelection, r.savedDataSelectionBasic, false);
		for (Report.Formula f : r.formulas) {
			if (f.kind == 0) continue;
			add(m, alertFormulas.contains(f.index) ? 'A' : 'C', r, f.text, f.basic, false);
		}
		for (Report.Area a : r.areas) for (Report.Section s : a.sections) for (Report.Obj o : s.objects) {
			shown(m, r, o.dataSource);
			for (Report.Obj c : o.children) shown(m, r, c.dataSource);
			for (Report.Paragraph p : o.paragraphs) for (Report.Element e : p.elements) shown(m, r, e.field);
		}
		for (Report.Group g : r.groups) through(m, r, g.field);
		for (Report.Sort s : r.sorts) through(m, r, s.field);
		for (Report.Summary s : r.summaries) { through(m, r, s.field); through(m, r, s.field2); }
		for (Report.RunningTotal t : r.runningTotals) { through(m, r, t.field); through(m, r, t.field2); }
		Map<String, String> out = new LinkedHashMap<>();
		for (Map.Entry<String, Set<Character>> e : m.entrySet()) {
			StringBuilder b = new StringBuilder();
			for (char c : e.getValue()) b.append(c);
			out.put(e.getKey(), b.toString());
		}
		return out;
	}

	/** A field object's or text field's data source: a parameter shows itself (D), a formula through it (V). */
	private static void shown(Map<String, Set<Character>> m, Report r, String source) {
		if (source == null) return;
		String t = source.startsWith("{") ? source : "{" + source + "}";
		for (String f : FieldRefs.of(t, false)) {
			if (f.startsWith("{?")) put(m, name(f), 'D');
			else if (f.startsWith("{@")) formula(m, 'V', r, name(f), new HashSet<>());
		}
	}

	/** A group's, sort's, summary's or running total's field: a formula's parameters are used through it (V). */
	private static void through(Map<String, Set<Character>> m, Report r, String field) {
		if (field == null) return;
		String t = field.startsWith("{") ? field : field.startsWith("@") ? "{" + field + "}" : null;
		if (t == null) return;
		for (String f : FieldRefs.of(t, false)) if (f.startsWith("{@")) formula(m, 'V', r, name(f), new HashSet<>());
	}

	private static void add(Map<String, Set<Character>> m, char kind, Report r, String text, boolean basic, boolean dummy) {
		if (text == null || text.isEmpty()) return;
		for (String f : FieldRefs.of(text, basic)) {
			if (f.startsWith("{?")) put(m, name(f), kind);
			else if (f.startsWith("{@")) formula(m, kind, r, name(f), new HashSet<>());
		}
	}

	private static void formula(Map<String, Set<Character>> m, char kind, Report r, String name, Set<String> seen) {
		Deque<String> todo = new ArrayDeque<>();
		todo.push(name);
		while (!todo.isEmpty()) {
			String n = todo.pop();
			if (!seen.add(n)) continue;
			Report.Formula f = r.formula(n);
			if (f == null) continue;
			for (String x : FieldRefs.of(f.text, f.basic)) {
				if (x.startsWith("{?")) put(m, name(x), kind);
				else if (x.startsWith("{@")) todo.push(name(x));
			}
		}
	}

	private static void put(Map<String, Set<Character>> m, String p, char kind) {
		m.computeIfAbsent(p, k -> new LinkedHashSet<>()).add(kind);
	}

	private static String name(String field) {
		return field.substring(2, field.length() - 1).toLowerCase(Locale.ROOT);
	}

	/**
	 * True for a main report saved with totals and no records whose record selection uses a string parameter the saved
	 * data was made with a value for: the runtime leaves such saved data out as it opens the report, with the
	 * parameters' current values, and every save drops it. Oracle, round 4: the budget samples B1Budget_M and _Q and a
	 * runtime-written copy (bq1v) do, whatever the edits (also with the selection "true" or the formulas on the
	 * parameters made constants); Picklist, Picklist_HANA and runtime-written variants keep theirs (number parameters
	 * with values, in the selection or not, with a cross-tab added or not, a formula printing one). The cause inside the
	 * runtime is not known; this is the narrowest rule that parts the two families. The caller checks the records.
	 */
	public static boolean totalsLeftOut(Report r) {
		Set<String> strings = new HashSet<>();
		for (Report.Parameter p : r.parameters) if (p.valueType == 11 && p.savedValues >= 1) strings.add(p.name.toLowerCase(Locale.ROOT));
		if (strings.isEmpty()) return false;
		Map<String, Set<Character>> m = new LinkedHashMap<>();
		add(m, 'S', r, r.recordSelection, r.recordSelectionBasic, false);
		for (String p : m.keySet()) if (strings.contains(p)) return true;
		return false;
	}
}
