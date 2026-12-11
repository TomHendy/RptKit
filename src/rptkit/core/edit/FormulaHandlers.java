package rptkit.core.edit;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import rptkit.core.Tslv;
import rptkit.core.formula.FormulaChecker;
import rptkit.core.model.Rec;
import rptkit.core.model.Report;

/**
 * Formulas and selection formulas: "set formula:<name>" (Text, Syntax, FormulaNullTreatment, Name), "add formula:<name>"
 * (new, or a copy), "remove formula:<name>" (one that nothing uses), "set selection:record|group|saveddata" (Text).
 *
 * A user formula is a 119 over 118 over 113 in the field block (see {@link Fx}); a new one goes after the block's last
 * formula record (the runtime puts it after the last user formula and moves the indexes of the rest; appending keeps
 * every index). The field block's 110 counts its 119s (own u16 at [4]). The selection formulas are 119s in the report
 * body (102), outside the field block, with option [0] 1 (record), 2 (group) or 0x17 (saved data).
 *
 * Messages, learned from the oracle: "formula X: set <keys>", "formula X: added", "formula X: removed"; "selection
 * record: Text"; a formula that does not compile is kept, with "formula X: the formula has an error: The formula could
 * not be parsed properly. --- Exception in formula '{@Temporary_...}' at '<at>':\n<message>", and the save drops the
 * saved data when a formula the report uses no longer compiles (a selection formula's error gives only that).
 */
public final class FormulaHandlers {
	private FormulaHandlers() {}

	public static void register(Registry r) {
		r.verb("set", "formula", FormulaHandlers::set);
		r.verb("add", "formula", FormulaHandlers::add);
		r.verb("remove", "formula", FormulaHandlers::remove);
		r.verb("set", "selection", FormulaHandlers::selection);
	}

	static final String[] SYNTAX = Val.type(new String[] {"SQL", "Crystal", "Basic"}, "FormulaSyntax");
	static final String[] NULLS = Val.type(new String[] {"Exception", "Default"}, "FormulaNullTreatment");
	static final String PROPS = "Attributes, Description, FormulaForm, FormulaNullTreatment, HeadingText, IsPrintTime, IsRecurring, Kind, Length, Name, Options, Syntax, Text, Type";

	static Report.Formula find(Edit e, String name) throws EditError {
		Report.Formula f = e.scope().formula(name);
		if (f == null) throw new EditError(e.label() + ": no formula " + name);
		return f;
	}

	// ------------------------------------------------------------------------------------------------ set

	static void set(Edit e) throws EditError {
		Report.Formula f = find(e, e.name);
		Map<String, Object> values = e.values();
		List<String> keys = Edit.hashOrder(values.keySet());
		for (String k : keys) {
			if (!(k.equals("Name") || k.equals("Text") || k.equals("Syntax") || k.equals("FormulaNullTreatment")))
				throw new EditError(e.label() + ": FormulaField has no property " + k + " that can be set (it has " + PROPS + ")");
		}
		String name = f.name;
		if (values.containsKey("Name")) {
			Object v = values.get("Name");
			String nu = Val.text(new Path("Name"), v);
			if (nu == null) throw new EditError(e.label() + ": java.lang.NullPointerException");
			rename(e, f, nu);
			name = nu;
			reload(e);
			f = find(e, name);
		}
		String text = f.text;
		boolean basic = f.basic, nulls = f.defaultForNulls, recompile = false;
		if (values.containsKey("Text")) {
			Object v = values.get("Text");
			if (v == null) throw new EditError(e.label() + ": java.lang.NullPointerException");
			text = Val.text(new Path("Text"), v);
			recompile = true;
		}
		if (values.containsKey("Syntax")) {
			int s = Val.enumeration(new Path("Syntax"), values.get("Syntax"), SYNTAX);
			if (s == 0) throw new EditError(e.label() + ": a formula's Syntax is Crystal or Basic (a SQL Expression is sqlexpression:)");
			if ((s == 2) != basic) recompile = true;
			basic = s == 2;
		}
		if (values.containsKey("FormulaNullTreatment")) nulls = Val.enumeration(new Path("FormulaNullTreatment"), values.get("FormulaNullTreatment"), NULLS) == 1;
		if (recompile && text.isEmpty() && fieldShown(e.scope(), name)) throw new EditError(e.label() + ": String index out of range: 0");
		if (recompile) {
			Report sc0 = e.scope();
			String key = name.toLowerCase(Locale.ROOT);
			boolean used = usedFormulas(e, sc0).contains(key);
			Fx.Compiled pre = Fx.compile(sc0, text, basic, FormulaChecker.Context.FORMULA);
			// a summary or running total that needs a number becomes a Count when the formula no longer gives one (oracle
			// fx03, fx09, fx10: Sum of @Num becomes Count of @Num, in place, and what names it follows)
			boolean toCount = pre.ok && !text.trim().isEmpty() && numeric(f.valueType) && !numeric(pre.valueType);
			// what charts and cross-tabs group or summarise on (directly), and whether those read the database now
			Set<String> direct = chartDirect(e, sc0);
			Set<String> reach = usersOf(sc0, key);
			Map<String, Boolean> dbBefore = new HashMap<>();
			for (String d : crossTabGroups(sc0)) {
				Report.Formula g = sc0.formula(d);
				if (g != null && reach.contains(d)) dbBefore.put(d, g.options[3] != 0);
			}
			boolean charted = closure(sc0, direct).contains(key);
			int typeBefore = f.valueType;
			Fx.Compiled c = Fx.write(e.scope(), f.rec.src, text, basic, nulls, 0, FormulaChecker.Context.FORMULA, used, evaluates(e));
			if (toCount) {
				SummaryHandlers.toCount(e, name);
				reload(e);
			}
			if (c.ok && groupedOn(e.scope(), name) && (c.flags[5] != 0 || c.flags[7] != 0)) e.doc.dropSavedData("Group on non-recurring field.");
			if (!c.ok) e.warn(e.label() + ": " + Fx.editWarning(c.error));
			else if (c.missing != null) throw new EditError(e.label() + ": the formula uses " + c.missing + ", a summary the report does not have yet: "
					+ "add it first (adding one through a formula is not possible in RptKit (use the Crystal Reports designer))");
			reload(e);
			boolean before = e.doc.savedDataDropped;
			// the flags that flip, as the engine works them out before and after (not against the stored bytes: the
			// runtime's own flags differ from the engine's on some formulas, which must not spread to their users)
			boolean[] flip = null;
			FormulaChecker.Result was = Fx.check(sc0, f.text, f.basic, FormulaChecker.Context.FORMULA);
			if (c.ok && was.noErrors()) {
				boolean[] o = Fx.flags(sc0, f.text, f.basic, was, new HashMap<>(), new HashSet<>());
				flip = new boolean[4];
				int[] at = {3, 5, 7, 9};
				for (int i = 0; i < 4; i++) flip[i] = o[i] != (c.flags[at[i]] != 0);
			}
			boolean[] toOn = new boolean[4];
			for (int i = 0; i < 4; i++) toOn[i] = c.flags[new int[] {3, 5, 7, 9}[i]] != 0;
			afterChange(e, name, flip, toOn);
			for (Map.Entry<String, Boolean> d : dbBefore.entrySet()) {
				Report.Formula g = e.scope().formula(d.getKey());
				if (d.getValue() && g != null && g.options[3] == 0)
					throw new EditError(e.label() + ": a cross-tab groups on {@" + g.name + "}, which would no longer read the database: Crystal Reports "
							+ "rewrites the cross-tab for that, which is not possible in RptKit (use the Crystal Reports designer)");
			}
			Report.Formula after = find(e, name);
			if (c.ok && typeBefore != after.valueType && linked(e, after)) {
				String w = "save: the report's saved data cannot be kept with these edits (InvalidFieldType), so it is saved without its data: "
						+ "it shows data again once it is refreshed against its database";
				// rptkit gives it also on a report without saved data (Documents v2): its save fails over the link's type
				if (e.doc.hasSavedData()) e.doc.dropSavedDataAs(w);
				else if (!e.doc.saveWarnings.contains(w)) e.doc.saveWarnings.add(w);
			}
			String loop = cycle(e.scope(), key);
			if (loop != null) e.doc.dropSavedData("Unable to retrieve value for formula field '" + loop + "'.");
			// a chart's or cross-tab's values are kept worked out in the saved data: the runtime works them out again, the
			// engine cannot, so the saved data would show the old values (pdf)
			if (charted) e.doc.dropSavedData("a chart or cross-tab shows values worked out from {@" + after.name
					+ "}, and saved values are not worked out again by RptKit");
			if (!before && e.doc.savedDataDropped) {
				// the saved data went after all: the constant is not worked out
				Report.Formula now = find(e, name);
				if (now.valueType == 11 && now.length != 255) {
					Layered l = new Layered(now.rec.src);
					int l113 = l.level(113);
					l.setOwn(l113, Fx.type113(l.own(l113), 11, 255, 131070));
					l.commit();
				}
			}
		} else if (values.containsKey("FormulaNullTreatment")) {
			Layered l = new Layered(f.rec.src);
			int l118 = l.level(118);
			byte[] own = Bytes.copy(l.own(l118));
			int n = Bytes.u16(own, 0), q = 2;
			for (int i = 0; i < n; i++) q += Bytes.strSize(own, q) + 3;
			q += Bytes.strSize(own, q);
			if (q + 17 < own.length) own[q + 17] = (byte) (nulls ? 1 : 0);
			l.setOwn(l118, own);
			l.commit();
		}
		e.change(e.label() + ": set " + String.join(", ", keys));
	}

	/** True when a group or record sort of the scope is on this formula. */
	/**
	 * True when a field object shows the formula, a group is on it, or a formula used so shows it (directly or not): the
	 * runtime refuses an empty Text there ("String index out of range: 0"); one only a text's field element shows, or
	 * that nothing shows, takes it (learned from the oracle on AccountBalance and 4 invoice).
	 */
	static boolean fieldShown(Report scope, String name) {
		Set<String> shown = new HashSet<>();
		for (Report.Section sec : scope.sections())
			for (Report.Obj o : sec.objects)
				if (o.tag == 159 && o.refKind == 1 && o.dataSource != null && o.dataSource.startsWith("{@") && o.dataSource.endsWith("}"))
					shown.add(o.dataSource.substring(2, o.dataSource.length() - 1).toLowerCase(Locale.ROOT));
		for (Report.Group g : scope.groups) if (g.field != null && g.field.startsWith("@")) shown.add(g.field.substring(1).toLowerCase(Locale.ROOT));
		boolean grew = true;
		while (grew) {
			grew = false;
			for (Report.Formula f : scope.userFormulas()) {
				if (!shown.contains(f.name.toLowerCase(Locale.ROOT))) continue;
				for (String d : refsOf(f.text)) if (shown.add(d)) grew = true;
			}
		}
		Report.Formula self = scope.formula(name);
		if (self != null && self.options[7] != 0) return false; // a print-time formula takes it (2 cities rebuilt)
		if (shown.contains(name.toLowerCase(Locale.ROOT))) return true;
		// a text's field element: only when nulls are converted to default values (JournalEntry Number, not 4 invoice clientName)
		if (self == null || !self.defaultForNulls) return false;
		for (Report.Section sec : scope.sections())
			for (Report.Obj o : sec.objects)
				for (Report.Paragraph pa : o.paragraphs)
					for (Report.Element el : pa.elements)
						if (el.field != null && el.field.equalsIgnoreCase("{@" + name + "}")) return true;
		return false;
	}

	/** Summary operations that need a number (sum, average, standard deviation, variance, population ones, median). */
	static final Set<Integer> NUMBER_ONLY = new HashSet<>(java.util.Arrays.asList(0, 1, 2, 3, 7, 8, 13));

	static boolean numeric(int valueType) { return valueType == 6 || valueType == 7; }

	static String typeName(int vt) {
		switch (vt) {
		case 8: return "boolean";
		case 9: return "date";
		case 10: return "time";
		case 15: return "date-time";
		case 11: return "string";
		default: return "value of another type";
		}
	}

	static boolean sameField(String field, String name) {
		if (field == null) return false;
		String x = field.trim();
		if (x.startsWith("{") && x.endsWith("}")) x = x.substring(1, x.length() - 1);
		return x.equalsIgnoreCase("@" + name);
	}

	/** The formula and the user formulas that use it, directly or not (lower case). */
	static Set<String> usersOf(Report scope, String key) {
		Set<String> out = new HashSet<>();
		out.add(key);
		boolean grew = true;
		while (grew) {
			grew = false;
			for (Report.Formula g : scope.userFormulas()) {
				String k = g.name.toLowerCase(Locale.ROOT);
				if (out.contains(k)) continue;
				for (String d : refsOf(g.text)) if (out.contains(d)) { out.add(k); grew = true; break; }
			}
		}
		return out;
	}

	/** These formulas and the ones they use, directly or not (lower case). */
	static Set<String> closure(Report scope, Set<String> start) {
		Set<String> out = new HashSet<>(start);
		boolean grew = true;
		while (grew) {
			grew = false;
			for (Report.Formula g : scope.userFormulas()) {
				if (!out.contains(g.name.toLowerCase(Locale.ROOT))) continue;
				for (String d : refsOf(g.text)) if (out.add(d)) grew = true;
			}
		}
		return out;
	}

	/**
	 * The user formulas a chart or cross-tab names directly (lower case): references ("@x", kind 1) in the records of a
	 * chart or cross-tab object, summaries there ("Sum of @x", kind 2), and the cross-tab's hidden row and column order
	 * formulas ("Column #n Order", "Row #n Order").
	 */
	static Set<String> chartDirect(Edit e, Report scope) throws EditError {
		Set<String> out = new HashSet<>();
		Records rs = contents(e, scope);
		for (Report.Section sec : scope.sections()) {
			for (Report.Obj o : sec.objects) {
				if (!"Chart".equals(o.kind) && !"Crosstab".equals(o.kind) || o.rec == null) continue;
				int a = rs.indexOf(o.rec.src), b = rs.end(o.rec.src);
				if (a < 0 || b < a) continue;
				for (Tslv.Record r : rs.list().subList(a, b + 1)) {
					for (byte[] body : Refs.levels(r)) for (int[] at : Refs.names(body)) {
						String t = Refs.text(body, at[0], at[1]);
						if (t.startsWith("@") && Refs.isRef(body, at[0], at[1], 1, -1)) out.add(t.substring(1).toLowerCase(Locale.ROOT));
						int of = t.indexOf(" of @");
						if (of > 0 && Refs.isRef(body, at[0], at[1], 2, -1)) out.add(t.substring(of + 5).toLowerCase(Locale.ROOT));
					}
				}
			}
		}
		for (Report.Formula g : scope.formulas) {
			if (g.kind == 0 || g.name == null) continue;
			if ((g.name.startsWith("Column #") || g.name.startsWith("Row #")) && g.name.endsWith(" Order")) out.addAll(refsOf(g.text));
		}
		return out;
	}

	/** The formulas a cross-tab groups on: those its hidden "Column #n Order" and "Row #n Order" formulas use (lower case). */
	static Set<String> crossTabGroups(Report scope) {
		Set<String> out = new HashSet<>();
		for (Report.Formula g : scope.formulas) {
			if (g.kind == 0 || g.name == null) continue;
			if ((g.name.startsWith("Column #") || g.name.startsWith("Row #")) && g.name.endsWith(" Order")) out.addAll(refsOf(g.text));
		}
		return out;
	}

	/** True when a subreport link (262, in the main report) is on the formula. */
	static boolean linked(Edit e, Report.Formula f) throws EditError {
		Report scope = e.scope();
		if (scope != e.doc.model) return false;
		int idx = scope.formulas.indexOf(f);
		for (Tslv.Record r : contents(e, scope).list())
			if (r.tag() == 262 && r.length() > 0 && Refs.refers(r, "@" + f.name, 1, idx)) return true;
		return false;
	}

	/**
	 * The first formula (in the list's order) of a loop of formulas that use each other through this one, or null. The
	 * runtime's save cannot work such a formula out and drops the saved data ("Unable to retrieve value for formula
	 * field 'X'.").
	 */
	static String cycle(Report scope, String key) {
		Map<String, Set<String>> uses = new HashMap<>();
		for (Report.Formula g : scope.userFormulas()) uses.put(g.name.toLowerCase(Locale.ROOT), refsOf(g.text));
		// the formulas reachable from key that reach key again
		Set<String> from = new HashSet<>();
		java.util.Deque<String> todo = new java.util.ArrayDeque<>(uses.getOrDefault(key, Set.of()));
		while (!todo.isEmpty()) {
			String x = todo.pop();
			if (!from.add(x)) continue;
			todo.addAll(uses.getOrDefault(x, Set.of()));
		}
		if (!from.contains(key)) return null;
		Set<String> back = usersOf(scope, key);
		for (Report.Formula g : scope.userFormulas()) {
			String k = g.name.toLowerCase(Locale.ROOT);
			if (from.contains(k) && back.contains(k)) return g.name;
		}
		return null;
	}

	/** True when the save would work out constant values: the report has saved data and keeps it. */
	static boolean evaluates(Edit e) { return e.doc.hasSavedData() && !e.doc.savedDataDropped; }

	/** True when a field object shows the formula itself. */
	static boolean objectShows(Report scope, String name) {
		for (Report.Section sec : scope.sections())
			for (Report.Obj o : sec.objects)
				if (o.tag == 159 && o.refKind == 1 && o.dataSource != null && o.dataSource.equalsIgnoreCase("{@" + name + "}")) return true;
		return false;
	}

	static boolean groupedOn(Report scope, String name) {
		for (Report.Group g : scope.groups) if (g.field != null && g.field.equalsIgnoreCase("@" + name)) return true;
		return false;
	}

	static void reload(Edit e) throws EditError {
		try {
			e.doc.reload();
		} catch (IOException x) {
			throw new EditError(e.label() + ": the edited report no longer reads (" + x.getMessage() + ")");
		}
	}

	/**
	 * After a formula changed: the formulas that use it (directly or not) are compiled again, as the runtime's save does;
	 * when one the report uses no longer compiles, the saved data goes. Their types follow too.
	 */
	static void afterChange(Edit e, String name) throws EditError { afterChange(e, name, null); }

	/** flip: the changed formula's flags ([3], [5], [7], [9]) that flipped, refreshed in its users; or null. */
	static void afterChange(Edit e, String name, boolean[] flip) throws EditError { afterChange(e, name, flip, null); }

	/** toOn: for each flipped flag, whether it went on. */
	static void afterChange(Edit e, String name, boolean[] flip, boolean[] toOn) throws EditError {
		Report scope = e.scope();
		Set<String> changed = new HashSet<>();
		changed.add(name.toLowerCase(Locale.ROOT));
		List<Report.Formula> order = new ArrayList<>();
		boolean grew = true;
		while (grew) {
			grew = false;
			for (Report.Formula g : scope.userFormulas()) {
				String k = g.name.toLowerCase(Locale.ROOT);
				if (changed.contains(k)) continue;
				for (String d : refsOf(g.text)) {
					if (changed.contains(d)) { changed.add(k); order.add(g); grew = true; break; }
				}
			}
		}
		// the changed formula itself, then its users: recompile the users whose type or flags follow
		for (Report.Formula g : order) {
			Report.Formula now = e.scope().formula(g.name);
			Fx.Compiled c = Fx.compile(e.scope(), now.text, now.basic, FormulaChecker.Context.FORMULA);
			if (c.ok && (c.valueType != now.valueType)) {
				Fx.write(e.scope(), now.rec.src, now.text, now.basic, now.defaultForNulls, 0, FormulaChecker.Context.FORMULA,
						usedFormulas(e, e.scope()).contains(now.name.toLowerCase(Locale.ROOT)), evaluates(e));
				reload(e);
			}
		}
		// every formula record that uses them (user formulas, and the hidden ones: cross-tab and chart orders, condition
		// formulas) takes the flags of what it uses again: a cross-tab's "Column #n Order" on a formula that no longer
		// reads the database must not say it does, or the runtime cannot load the report (oracle: 3 balance sheet,
		// Quarter set to a constant)
		if (flip != null && (flip[0] || flip[1] || flip[2] || flip[3])) refreshFlags(e, changed, flip, toOn);
		scope = e.scope();
		Set<String> used = usedFormulas(e, scope);
		Report.Formula self = scope.formula(name);
		List<Report.Formula> check = new ArrayList<>();
		check.add(self);
		for (Report.Formula g : order) check.add(scope.formula(g.name));
		for (Report.Formula g : check) {
			if (g == null || !used.contains(g.name.toLowerCase(Locale.ROOT))) continue;
			Fx.Compiled c = Fx.compile(scope, g.text, g.basic, FormulaChecker.Context.FORMULA);
			if (!c.ok) {
				e.doc.dropSavedData("Exception in formula '{@" + g.name + "}' " + Fx.atMessage(c.error));
				return;
			}
		}
	}

	/**
	 * The formula records (any kind) that use one of these formulas, directly or not, get the flags [3] database, [5]
	 * summary, [7] print time and [9] clock of what they use now. One the runtime wrote without dependencies (a formula
	 * nothing uses: no flags at all) stays as it is. Only the flags that flipped in the changed formula are touched (the
	 * others are as the runtime worked them out).
	 */
	static void refreshFlags(Edit e, Set<String> changed, boolean[] flip, boolean[] toOn) throws EditError {
		Report scope = e.scope();
		Set<String> reach = new HashSet<>(changed);
		boolean grew = true;
		while (grew) {
			grew = false;
			for (Report.Formula g : scope.userFormulas()) {
				String k = g.name.toLowerCase(Locale.ROOT);
				if (reach.contains(k)) continue;
				for (String d : refsOf(g.text)) if (reach.contains(d)) { reach.add(k); grew = true; break; }
			}
		}
		Map<String, boolean[]> memo = new HashMap<>();
		boolean any = false;
		for (Report.Formula g : scope.formulas) {
			if (g.rec == null || g.dependencies.isEmpty()) continue;
			boolean uses = false;
			for (String d : refsOf(g.text)) if (reach.contains(d)) { uses = true; break; }
			if (!uses) continue;
			FormulaChecker.Result r = Fx.check(scope, g.text, g.basic, g.kind == 0 ? FormulaChecker.Context.FORMULA : FormulaChecker.Context.CONDITION);
			if (!r.noErrors() && g.kind != 0) r = Fx.check(scope, g.text, g.basic, FormulaChecker.Context.FORMULA);
			if (!r.noErrors()) continue;
			boolean[] f = Fx.flags(scope, g.text, g.basic, r, memo, new HashSet<>());
			Layered l = new Layered(g.rec.src);
			int l118 = l.level(118);
			if (l118 < 0) continue;
			byte[] own = Bytes.copy(l.own(l118));
			int n = Bytes.u16(own, 0), q = 2;
			for (int i = 0; i < n; i++) q += Bytes.strSize(own, q) + 3;
			q += Bytes.strSize(own, q);
			if (q + 10 > own.length) continue;
			boolean ch = false;
			int[] at = {3, 5, 7, 9};
			for (int i = 0; i < 4; i++) {
				if (!flip[i]) continue;
				// only the way the changed formula's flag went (off: a user's 1 may become 0; on: a 0 may become 1)
				boolean to = toOn != null && toOn[i];
				if (f[i] != to) continue;
				byte v = (byte) (to ? 1 : 0);
				if (own[q + at[i]] != v) { own[q + at[i]] = v; ch = true; }
			}
			if (!ch) continue;
			l.setOwn(l118, own);
			l.commit();
			any = true;
		}
		if (any) reload(e);
	}

	static final Pattern REF = Pattern.compile("\\{@([^}]*)\\}");

	static Set<String> refsOf(String text) {
		Set<String> out = new HashSet<>();
		Matcher m = REF.matcher(text == null ? "" : text);
		while (m.find()) out.add(m.group(1).trim().toLowerCase(Locale.ROOT));
		return out;
	}

	/**
	 * The user formulas the report uses: shown by an object or a text's field element, named by a record other than
	 * formula records (sorts, groups, summaries, charts, links), or used by a condition or selection formula; and the
	 * formulas those use.
	 */
	static Set<String> usedFormulas(Edit e, Report scope) {
		return usedFormulas(e.doc, scope);
	}

	static Set<String> usedFormulas(Doc doc, Report scope) {
		return usedFormulas(doc, scope, false);
	}

	/** code: a name in a comment does not count (the SDK's compile). */
	static Set<String> usedFormulas(Doc doc, Report scope, boolean code) {
		return usedFormulas(doc, scope, code, null);
	}

	/** without: an object whose uses do not count (its records and condition formulas). */
	static Set<String> usedFormulas(Doc doc, Report scope, boolean code, Report.Obj without) {
		Set<String> used = new HashSet<>();
		Set<Tslv.Record> skip = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
		if (without != null && without.rec != null) {
			try {
				skip.addAll(doc.contents(scope).group(without.rec.src));
			} catch (IOException x) {
				// nothing to skip
			}
		}
		for (Report.Section s : scope.sections()) for (Report.Obj o : s.objects) if (o.rec == null || !skip.contains(o.rec.src)) collect(o, used);
		for (Report.Formula f : scope.formulas) {
			if (f.kind == 0 || f.rec != null && skip.contains(f.rec.src)) continue;
			used.addAll(refsOf(code ? uncommented(f.text, f.basic) : f.text));
		}
		used.addAll(refsOf(code ? uncommented(scope.recordSelection, false) : scope.recordSelection));
		used.addAll(refsOf(code ? uncommented(scope.groupSelection, false) : scope.groupSelection));
		// named by a record that is not a formula's (group, sort, summary, chart, subreport link)
		try {
			for (Tslv.Record r : doc.contents(scope).list()) {
				int t = r.tag();
				if (t == 119 || t == 159 || t == 196 || r.length() == 0 || skip.contains(r)) continue;
				for (byte[] body : Refs.levels(r)) for (int[] at : Refs.names(body)) {
					String s = Refs.text(body, at[0], at[1]);
					if (s.startsWith("@")) used.add(s.substring(1).toLowerCase(Locale.ROOT));
					int of = s.indexOf(" of @");
					if (of > 0) used.add(s.substring(of + 5).toLowerCase(Locale.ROOT));
				}
			}
		} catch (IOException x) {
			// nothing more
		}
		boolean grew = true;
		while (grew) {
			grew = false;
			for (Report.Formula f : scope.userFormulas()) {
				if (!used.contains(f.name.toLowerCase(Locale.ROOT))) continue;
				for (String d : refsOf(code ? uncommented(f.text, f.basic) : f.text)) if (used.add(d)) grew = true;
			}
		}
		return used;
	}

	/** The text without its comments: // in Crystal syntax, ' and Rem in Basic (strings kept). */
	static String uncommented(String text, boolean basic) {
		if (text == null) return "";
		if (!basic) return Fx.stripComments(text);
		StringBuilder b = new StringBuilder();
		for (String line : text.split("\n", -1)) {
			boolean in = false;
			int cut = line.length();
			for (int i = 0; i < line.length(); i++) {
				char ch = line.charAt(i);
				if (ch == '"') in = !in;
				else if (!in && ch == '\'') { cut = i; break; }
				else if (!in && (i == 0 || !Character.isLetterOrDigit(line.charAt(i - 1))) && line.regionMatches(true, i, "rem", 0, 3)
						&& (i + 3 == line.length() || Character.isWhitespace(line.charAt(i + 3))) && line.substring(0, i).trim().replace(":", "").isEmpty()) { cut = i; break; }
			}
			b.append(line, 0, cut).append('\n');
		}
		return b.toString();
	}

	static void collect(Report.Obj o, Set<String> used) {
		if (o.dataSource != null && o.dataSource.startsWith("{@")) used.add(o.dataSource.substring(2, o.dataSource.length() - 1).toLowerCase(Locale.ROOT));
		for (Report.Paragraph p : o.paragraphs) for (Report.Element el : p.elements) {
			if (el.field != null && el.field.startsWith("{@")) used.add(el.field.substring(2, el.field.length() - 1).toLowerCase(Locale.ROOT));
		}
		for (Report.Obj k : o.children) collect(k, used);
	}

	// ------------------------------------------------------------------------------------------------ rename

	static void rename(Edit e, Report.Formula f, String nu) throws EditError {
		if (nu.trim().isEmpty()) throw new EditError(e.label() + ": Name cannot be empty");
		if (nu.contains("{") || nu.contains("}")) throw new EditError(e.label() + ": The name of a formula, parameter or running total field cannot include { and }");
		Report scope = e.scope();
		Report.Formula other = scope.formula(nu);
		if (other != null && other != f && !other.name.equalsIgnoreCase(f.name)) throw new EditError(e.label() + ": A field with the same name already exists.");
		if (nu.equals(f.name)) return;
		String old = f.name;
		int index = scope.formulas.indexOf(f);
		// a reference in another case ({@title_no}) is not followed (oracle: the runtime warns and drops the saved data)
		Pattern any = Pattern.compile("\\{@" + Pattern.quote(old) + "\\}", Pattern.CASE_INSENSITIVE);
		List<String> byHand = new ArrayList<>();
		for (Report.Formula g : scope.userFormulas()) {
			Matcher m = any.matcher(g.text == null ? "" : g.text);
			while (m.find()) if (!m.group().equals("{@" + old + "}")) { byHand.add(g.name); break; }
		}
		try {
			List<Tslv.Stream> ss = Refs.streams(e.doc, scope);
			// formula texts: {@old} becomes {@new}, wherever it is (also in comments and strings), in every formula record
			Pattern p = Pattern.compile("\\{@" + Pattern.quote(old) + "\\}");
			String rep = Matcher.quoteReplacement("{@" + nu + "}");
			for (Tslv.Record r : e.doc.contents(scope).list()) {
				if (r.tag() != 119) continue;
				Layered l = new Layered(r);
				int l118 = l.level(118), l113 = l.level(113);
				if (l118 < 0) continue;
				byte[] own = l.own(l118);
				int n = Bytes.u16(own, 0), q = 2;
				List<Object[]> deps = new ArrayList<>();
				boolean depChanged = false;
				for (int i = 0; i < n; i++) {
					String dn = Bytes.str(own, q);
					int sz = Bytes.strSize(own, q);
					int kind = Bytes.u8(own, q + sz), idx = Bytes.u16(own, q + sz + 1);
					if (kind == 1 && dn.equals("@" + old)) { dn = "@" + nu; depChanged = true; }
					else if (kind == 2 && dn.endsWith(" of @" + old)) { dn = dn.substring(0, dn.length() - old.length()) + nu; depChanged = true; }
					deps.add(new Object[] {dn, kind, idx});
					q += sz + 3;
				}
				String text = Bytes.str(own, q);
				q += Bytes.strSize(own, q);
				byte[] opt = java.util.Arrays.copyOfRange(own, q, own.length);
				String t2 = p.matcher(text).replaceAll(rep);
				boolean self = l113 >= 0 && Bytes.str(l.own(l113), 0).equals(old) && r == f.rec.src;
				if (t2.equals(text) && !depChanged && !self) continue;
				l.setOwn(l118, ownWith(deps, t2, opt));
				if (self) l.setOwn(l113, Bytes.setStr(l.own(l113), 0, nu));
				l.commit();
			}
			// every other record that refers to it ("@old" with kind 1 and its index: field objects, elements, groups,
			// sorts, summaries, charts, links ...)
			Refs.each(ss, (tag, own) -> tag == 118 || tag == 113 ? null : Refs.rename(own, "@" + old, "@" + nu, index));
			// texts of the selection formulas sit in 119s too (done above); summaries named "Sum of @old" are 113s
			Refs.each(ss, (tag, own) -> {
				if (tag != 113) return null;
				String s = Bytes.str(own, 0);
				if (s.endsWith(" of @" + old) && s.indexOf(' ') == s.length() - old.length() - 5) return Bytes.setStr(own, 0, s.substring(0, s.length() - old.length()) + nu);
				return null;
			});
		} catch (IOException x) {
			throw new EditError(e.label() + ": " + x.getMessage());
		}
		if (!byHand.isEmpty()) {
			e.doc.dropSavedDataAs("save: the report's saved data is not kept: Crystal Reports could not convert it. "
					+ "Refresh the report in the designer to save data with it again");
			List<String> names = new ArrayList<>();
			for (String g : byHand) names.add("{@" + g + "}");
			e.warn("formula " + nu + ": renamed from " + old + ", but " + String.join(", ", names) + (byHand.size() == 1 ? " still names {@" : " still name {@") + old
					+ "}: change it by hand");
		}
	}

	static byte[] ownWith(List<Object[]> deps, String text, byte[] rest) {
		java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
		o.write(deps.size() >> 8);
		o.write(deps.size());
		for (Object[] d : deps) {
			byte[] s = Bytes.str((String) d[0]);
			o.write(s, 0, s.length);
			o.write((Integer) d[1]);
			o.write((Integer) d[2] >> 8);
			o.write((Integer) d[2]);
		}
		byte[] t = Bytes.str(text);
		o.write(t, 0, t.length);
		o.write(rest, 0, rest.length);
		return o.toByteArray();
	}

	// ------------------------------------------------------------------------------------------------ add

	static void add(Edit e) throws EditError {
		Report scope = e.scope();
		String name = e.name;
		if (name.contains("{") || name.contains("}")) throw new EditError(e.label() + ": The name of a formula, parameter or running total field cannot include { and }");
		if (name.trim().isEmpty()) throw new EditError(e.label() + ": a new formula needs a name: formula:<name>");
		if (scope.formula(name) != null) throw new EditError(e.label() + ": The formula field already exists.");
		Map<String, Object> values = e.values();
		String text = " ";
		boolean basic = false, nulls = false;
		Object copy = e.json.get("copy");
		if (copy != null) {
			String c = String.valueOf(copy);
			if (!e.scopePrefix.isEmpty() && c.regionMatches(true, 0, e.scopePrefix, 0, e.scopePrefix.length())) c = c.substring(e.scopePrefix.length());
			if (c.regionMatches(true, 0, "subreport:", 0, 10) || !c.regionMatches(true, 0, "formula:", 0, 8))
				throw new EditError(e.label() + ": add with a copy from " + c + " is not possible in RptKit (use the Crystal Reports designer)");
			Report.Formula src = scope.formula(c.substring(8));
			if (src == null) throw new EditError(e.label() + ": no formula " + c.substring(8));
			text = src.text;
			basic = src.basic;
			nulls = src.defaultForNulls;
		}
		for (String k : values.keySet()) {
			if (!(k.equals("Text") || k.equals("Syntax") || k.equals("FormulaNullTreatment")))
				throw new EditError(e.label() + ": FormulaField has no property " + k + " that can be set (it has " + PROPS + ")");
		}
		if (values.containsKey("Text")) {
			if (values.get("Text") == null) throw new EditError(e.label() + ": java.lang.NullPointerException");
			text = Val.text(new Path("Text"), values.get("Text"));
		}
		if (values.containsKey("Syntax")) {
			int s = Val.enumeration(new Path("Syntax"), values.get("Syntax"), SYNTAX);
			if (s == 0) throw new EditError(e.label() + ": A formula cannot be added with Syntax SQL: that is a SQL Expression");
			basic = s == 2;
		}
		if (values.containsKey("FormulaNullTreatment")) nulls = Val.enumeration(new Path("FormulaNullTreatment"), values.get("FormulaNullTreatment"), NULLS) == 1;
		Rec block = scope.fieldBlock;
		if (block == null) throw new EditError(e.label() + ": the report has no field block");
		Records rs = contents(e, scope);
		Tslv.Record template = null;
		Rec last = null;
		for (Rec k : block.kids) if (k.tag == 119) { last = k; template = k.src; }
		Tslv.Record rec = template != null ? Records.copy(template) : ConditionHandlers.fresh119();
		Layered l = new Layered(rec);
		int l113 = l.level(113);
		byte[] d = Bytes.cat(Bytes.str(name), new byte[] {11, 0, (byte) 255}, Bytes.str(""), new byte[] {0, 1, (byte) 0xff, (byte) 0xfe});
		l.setOwn(l113, d);
		l.setOwn(l.level(118), Fx.own118(new ArrayList<>(), text, new byte[20]));
		l.setOwn(0, new byte[4]);
		l.commit();
		int pos;
		if (last != null) pos = rs.end(last.src) + 1;
		else {
			Rec after = null;
			for (Rec k : block.kids) if (k.tag == 115) after = k;
			pos = after != null ? rs.end(after.src) + 1 : rs.indexOf(block.src) + 1;
		}
		List<Tslv.Record> one = new ArrayList<>();
		one.add(rec);
		rs.insert(pos, one);
		count(block, +1);
		reload(e);
		// its text is compiled against the report that now has it
		Report.Formula f = e.scope().formula(name);
		Fx.Compiled c = Fx.write(e.scope(), f.rec.src, text, basic, nulls, 0, FormulaChecker.Context.FORMULA, false);
		if (!c.ok) e.warn(e.label() + ": " + Fx.editWarning(c.error));
		e.change(e.label() + ": added");
	}

	static Records contents(Edit e, Report scope) throws EditError {
		try {
			return e.doc.contents(scope);
		} catch (IOException x) {
			throw new EditError(e.label() + ": " + x.getMessage());
		}
	}

	/** The field block's count of formula records (110 own u16 at [4]). */
	static void count(Rec block, int by) {
		Layered fb = new Layered(block.src);
		int lv = fb.level(110);
		if (lv < 0) return;
		byte[] b = Bytes.copy(fb.own(lv));
		Bytes.put16(b, 4, Bytes.u16(b, 4) + by);
		fb.setOwn(lv, b);
		fb.commit();
	}

	// ------------------------------------------------------------------------------------------------ remove

	static void remove(Edit e) throws EditError {
		Report.Formula f = find(e, e.name);
		Report scope = e.scope();
		String at = "@" + f.name;
		// what names it, besides its own record
		List<String> users = new ArrayList<>();
		List<String> dependents = new ArrayList<>(); // user formulas that use it: they stop compiling, with a warning
		for (Report.Formula g : scope.formulas) {
			if (g == f) continue;
			if (g.dependencies.contains(at) || refsOf(g.text).contains(f.name.toLowerCase(Locale.ROOT))) {
				if (g.kind == 0) dependents.add(g.name);
				// kind 5: a chart's or cross-tab's group order ("Detail Value Grid #10 Order")
				else users.add(g.kind == 5 ? "a chart or cross-tab" : "a condition formula");
			}
		}
		if (refsOf(scope.recordSelection).contains(f.name.toLowerCase(Locale.ROOT)) || refsOf(scope.groupSelection).contains(f.name.toLowerCase(Locale.ROOT))) users.add("the selection");
		// the field objects that show it go with it (the runtime warns for each)
		List<Report.Obj> shown = new ArrayList<>();
		java.util.Set<Tslv.Record> inShown = new java.util.HashSet<>();
		for (Report.Area a : scope.areas) for (Report.Section sec : a.sections) for (Report.Obj o : sec.objects) {
			if (o.tag != 159 || o.rec == null || o.refKind != 1 || o.dataSource == null || !o.dataSource.equalsIgnoreCase("{" + at + "}")) continue;
			shown.add(o);
		}
		Records rs = contents(e, scope);
		for (Report.Obj o : shown) {
			int a = rs.indexOf(o.rec.src), b = rs.end(o.rec.src);
			inShown.addAll(rs.stream.records.subList(a, b + 1));
		}
		int fIndex = scope.formulas.indexOf(f);
		// a running total on it, or with a condition on it, keeps it (oracle fx01: the runtime names the running total)
		for (Report.RunningTotal t : scope.runningTotals)
			if (t.fieldKind == 1 && t.fieldIndex == fIndex || t.field2Kind == 1 && t.field2Index == fIndex)
				throw new EditError(e.label() + ": The field, \"" + t.name + "\", cannot be deleted because it is in use.");
		// the summaries of it go with it, and the objects that show them (oracle fx11: Documents Line_Total)
		List<Integer> sums = new ArrayList<>();
		for (int i = 0; i < scope.summaries.size(); i++) {
			Report.Summary sm = scope.summaries.get(i);
			if (sm.rec == null || sm.owner == 2 || sm.fieldKind != 1 || sm.fieldIndex != fIndex || sm.field2 != null && !sm.field2.isEmpty()) continue;
			if (!rptkit.core.LogicInspect.shown(scope).contains(i)) continue;
			sums.add(i);
		}
		for (int i : sums) {
			Report.Summary sm = scope.summaries.get(i);
			int a = rs.indexOf(sm.rec.src), b = rs.end(sm.rec.src);
			inShown.addAll(rs.stream.records.subList(a, b + 1));
			for (Report.Area ar : scope.areas) for (Report.Section sec : ar.sections) for (Report.Obj o : sec.objects) {
				if (o.tag != 159 || o.rec == null || o.refKind != 2 || o.refIndex != i) continue;
				int oa = rs.indexOf(o.rec.src), ob = rs.end(o.rec.src);
				inShown.addAll(rs.stream.records.subList(oa, ob + 1));
			}
		}
		try {
			// the report's own records; the DataSourceManager's list of the fields the report reads (its 8s) follows by
			// renumbering below (the runtime rewrites that list on save)
			for (Tslv.Stream s : Refs.streams(e.doc, scope)) {
				if (s != rs.stream) continue;
				for (Tslv.Record r : s.records) {
					if (r == f.rec.src || r.tag() == 119 || r.length() == 0 || inShown.contains(r)) continue;
					// a group sort on one of its summaries goes with the summary
					if (r.tag() == 41 && !sums.isEmpty()) {
						boolean onSum = false;
						for (int i : sums) if (Refs.refers(r, SummaryHandlers.labelOf(scope.summaries.get(i)), 2, i)) onSum = true;
						if (onSum) continue;
					}
					// a reference (kind 1 and the formula's index), not words that only look like one
					if (!Refs.refers(r, at, 1, fIndex)) continue;
					// a subreport link on it: the runtime refuses with this (oracle: Documents v2 X_Language)
					if (r.tag() == 262) throw new EditError(e.label() + ": Subreport link already exists.");
					users.add("record " + r.tag());
					break;
				}
			}
		} catch (IOException x) {
			throw new EditError(e.label() + ": " + x.getMessage());
		}
		if (!users.isEmpty())
			throw new EditError(e.label() + ": remove is not possible on formula in RptKit (use the Crystal Reports designer) when something uses it (" + users.get(0) + ")");
		// the summaries first, the last first (the earlier keep their numbers); their warnings make one with the objects'
		List<String> also = new ArrayList<>();
		for (Report.Obj o : shown) also.add("object " + o.name);
		if (!sums.isEmpty()) {
			List<Integer> desc = new ArrayList<>(sums);
			java.util.Collections.reverse(desc);
			Map<Integer, List<String>> parts = new HashMap<>();
			for (int i : desc) {
				Report now = e.scope();
				String text = rptkit.core.LogicInspect.summaryText(now, now.summaries.get(i));
				int number = rptkit.core.LogicInspect.shown(now).indexOf(i) + 1;
				Map<String, Object> j = new java.util.LinkedHashMap<>();
				j.put("remove", "summary:" + number);
				Edit sub = new Edit(e.doc, e.number, j, "remove", "summary:" + number, e.scope, e.scopePrefix, "summary", String.valueOf(number));
				SummaryHandlers.remove(sub);
				List<String> mine = new ArrayList<>();
				for (String w : sub.warnings) {
					String pre = sub.label() + ": removing it also removed ";
					if (w.startsWith(pre)) mine.addAll(java.util.Arrays.asList(w.substring(pre.length()).split(", ")));
					else e.warn(w);
				}
				mine.add("summary " + text);
				parts.put(i, mine);
			}
			for (int i : sums) also.addAll(parts.get(i));
			reload(e);
			scope = e.scope();
			f = scope.formula(f.name);
			rs = contents(e, scope);
			List<Report.Obj> again = new ArrayList<>();
			for (Report.Obj o : shown) {
				for (Report.Area a : scope.areas) for (Report.Section sec : a.sections) for (Report.Obj x : sec.objects) if (x.name.equals(o.name)) again.add(x);
			}
			shown = again;
		}
		Rec block = scope.fieldBlock;
		int idx = scope.formulas.indexOf(f);
		Map<String, int[]> moves = new HashMap<>();
		for (int i = idx + 1; i < scope.formulas.size(); i++) moves.put("@" + scope.formulas.get(i).name + "\0" + i, new int[] {i, i - 1});
		// within a section, the last object first: the guideline numbers of the earlier ones stay as the model read them
		List<Report.Obj> order = new ArrayList<>(shown);
		order.sort((x, y) -> x.section != y.section ? Integer.compare(x.section.globalIndex, y.section.globalIndex)
				: Integer.compare(y.section.objects.indexOf(y), x.section.objects.indexOf(x)));
		Map<Report.Section, Integer> gone = new java.util.IdentityHashMap<>();
		for (Report.Obj o : order) {
			detachGuidelines(scope, rs, o);
			rs.removeGroup(o.rec.src);
			gone.merge(o.section, 1, Integer::sum);
		}
		for (Map.Entry<Report.Section, Integer> g : gone.entrySet()) {
			// the section's 140 keeps its object count in the u16 at [6] ([4..6] is another word: 0001 in Documents' page
			// header, 0000 elsewhere)
			Layered sl = new Layered(g.getKey().rec.src);
			int lv = sl.level(140);
			if (lv < 0) continue;
			byte[] so = Bytes.copy(sl.own(lv));
			if (so.length >= 8 && Bytes.u16(so, 6) >= g.getValue()) {
				Bytes.put16(so, 6, Bytes.u16(so, 6) - g.getValue());
				sl.setOwn(lv, so);
				sl.commit();
			}
		}
		if (!also.isEmpty()) {
			// one warning, the objects listed (oracle: Activity Title_Activity, shown twice), then the summaries and theirs
			e.warn(e.label() + ": removing it also removed " + String.join(", ", also));
		}
		// the saved records hold the values of the formulas the report prints, by place: the runtime rewrites them, the
		// engine does not yet, so a report that kept them would no longer open (JournalEntry: IllegalArgumentException)
		if ((!shown.isEmpty() || !dependents.isEmpty()) && e.doc.hasSavedRecords())
			e.doc.dropSavedData("the saved values of a removed formula are not rewritten by RptKit");
		rs.removeGroup(f.rec.src);
		try {
			Refs.each(Refs.streams(e.doc, scope), (tag, own) -> Refs.renumber(own, moves, 1, tag));
		} catch (IOException x) {
			throw new EditError(e.label() + ": " + x.getMessage());
		}
		count(block, -1);
		if (!dependents.isEmpty()) {
			reload(e);
			Report sc = e.scope();
			Set<String> used = usedFormulas(e, sc);
			for (String dn : dependents) {
				Report.Formula d = sc.formula(dn);
				if (d == null) continue;
				Fx.Compiled c = Fx.write(sc, d.rec.src, d.text, d.basic, d.defaultForNulls, 0, FormulaChecker.Context.FORMULA, used.contains(dn.toLowerCase(Locale.ROOT)), evaluates(e));
				if (c.ok) continue;
				e.warn(e.label() + ": formula " + d.name + " no longer compiles: The formula could not be parsed properly. " + Fx.atMessage(c.error).replace("':\n", "': "));
				if (used.contains(dn.toLowerCase(Locale.ROOT))) e.doc.dropSavedData("Exception in formula '{@" + d.name + "}' " + Fx.atMessage(c.error));
			}
			reload(e);
			for (String dn : dependents) afterChange(e, dn);
		}
		e.change(e.label() + ": removed");
	}

	/**
	 * A removed object leaves the guidelines it sits on. The guidelines are 271 (over 268: s32 position, u16 count of
	 * attachments) in the scope's 264, each with a 274 (over 273: u16 section number in print order, u16 object
	 * number in its section) per object on it. The object's 274 goes, its guideline's count drops, and the later
	 * objects of its section move down one (learned from the oracle: removing a formula shown in a page header).
	 */
	static void detachGuidelines(Report scope, Records rs, Report.Obj o) {
		int sec = o.section.globalIndex, at = o.section.objects.indexOf(o);
		if (at < 0) return;
		for (Rec g : scope.body.kids) {
			if (g.tag != 264) continue;
			for (Rec line : g.kids) {
				if (line.tag != 271) continue;
				int gone = 0;
				for (Rec a : line.kids) {
					if (a.tag != 274) continue;
					Layered l = new Layered(a.src);
					int lv = l.level(273);
					if (lv < 0) continue;
					byte[] b = Bytes.copy(l.own(lv));
					if (b.length < 4 || Bytes.u16(b, 0) != sec) continue;
					int idx = Bytes.u16(b, 2);
					if (idx == at) { rs.removeGroup(a.src); gone++; }
					else if (idx > at) { Bytes.put16(b, 2, idx - 1); l.setOwn(lv, b); l.commit(); }
				}
				if (gone > 0) {
					Layered l = new Layered(line.src);
					int lv = l.level(268);
					if (lv < 0) continue;
					byte[] b = Bytes.copy(l.own(lv));
					if (b.length >= 6) { Bytes.put16(b, 4, Math.max(0, Bytes.u16(b, 4) - gone)); l.setOwn(lv, b); l.commit(); }
				}
			}
		}
	}

	// ------------------------------------------------------------------------------------------------ selection

	static void selection(Edit e) throws EditError {
		String which = e.name.toLowerCase(Locale.ROOT);
		int kind = which.equals("record") ? 1 : which.equals("group") ? 2 : which.equals("saveddata") ? 0x17 : -1;
		if (kind < 0) throw new EditError(e.label() + ": selection:record, selection:group or selection:saveddata");
		Map<String, Object> values = e.values();
		for (String k : values.keySet()) if (!k.equals("Text")) throw new EditError(e.label() + ": a selection has Text, its formula");
		if (!values.containsKey("Text")) {
			e.change(e.label() + ": Text");
			return;
		}
		String text = values.get("Text") == null ? "" : Val.text(new Path("Text"), values.get("Text"));
		Report scope = e.scope();
		Rec holder = null;
		boolean basic = false;
		for (Rec k : scope.body.kids) {
			if (k.tag != 119) continue;
			Rec b = k.self(118);
			if (b == null) continue;
			byte[] opt = Fx.options(java.util.Arrays.copyOfRange(b.body, b.own, b.body.length));
			if ((opt[0] & 0xff) == kind) { holder = k; basic = opt[16] != 0; }
		}
		if (holder == null) throw new EditError(e.label() + ": set is not possible on this selection in RptKit (use the Crystal Reports designer; the report has no record for it)");
		// a database field the report does not read yet: it reads it now (a new 115, in the text's order), and saved
		// data without it goes (oracle: vs, c1 Usage2 "not ({Electric_Invoicing.RowNum} in 1 to 5)")
		if (kind != 0x17 && !basic) {
			FormulaChecker.Result rr = Fx.check(scope, text, false, FormulaChecker.Context.SELECTION);
			boolean added = false;
			if (rr.ok()) for (String f : rr.references().get("fields")) {
				int dot = f.lastIndexOf('.');
				if (dot < 0 || ConditionHandlers.dbIndex(e.scope(), f) >= 0) continue;
				boolean has = false;
				for (Report.Table t : e.scope().tables) if (t.alias.equalsIgnoreCase(f.substring(0, dot))) for (Report.DbField d : t.fields) if (d.name.equalsIgnoreCase(f.substring(dot + 1))) has = true;
				if (!has) continue;
				TableHandlers.read115(e, e.scope(), f.substring(0, dot), f.substring(dot + 1));
				added = true;
			}
			if (added) {
				TableHandlers.dropData(e, "Database connectivity is unsupported.");
				scope = e.scope();
			}
		}
		Fx.Compiled c = Fx.write(scope, holder.src, text, basic, false, kind, FormulaChecker.Context.SELECTION);
		if (!text.trim().isEmpty() && kind != 0x17 && !c.ok) {
			String n = kind == 1 ? "Record_Selection" : "Group_Selection";
			e.doc.dropSavedData("Exception in formula '{@" + n + "}' " + Fx.atMessage(c.error));
		}
		e.change(e.label() + ": Text");
	}
}
