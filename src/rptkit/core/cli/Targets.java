package rptkit.core.cli;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import rptkit.core.Inspect;
import rptkit.core.Json;
import rptkit.core.model.Report;

/**
 * inspect's targets: which ones RptKit's model reads, which it reads in part (answered with a note), and Crystal
 * Reports' words for a target that is not there. A target outside {@link #CORE_KINDS} and an object of a kind in
 * {@link #PARTIAL_OBJECTS} are not read (an error says so). These lists are the one place to change when RptKit reads
 * more (API.md, "Limits", says the same in words).
 */
final class Targets {
	private Targets() {}

	/**
	 * The target kinds the core's inspect reads. Round 3 (w3/integrated isweep, 113 reports, depth 6, every target equal to
	 * the runtime's): summary 69, runningtotal 9, groupsort 30, group 30, alert 1, designer 65 (and the charts part's 652);
	 * a chart's view (chart:) is read with the values the chart engine works out from the data left as the template
	 * keeps them (charts part: 99.7% of the values), so it is a partial kind.
	 */
	static final Set<String> CORE_KINDS = new HashSet<>(Arrays.asList(
			"object", "section", "area", "formula", "parameter", "selection", "sort", "group", "table", "link", "subreportlink",
			"summary", "runningtotal", "groupsort", "alert", "designer", "chart",
			// round 4 (w4/logic sweep, 214 reports, value by value against the runtime's inspect at depth 8): options 6848/6848,
			// printoptions 3210/3210, summaryinfo 1284/1284, font 2010/2010, customfunction 14/14, template 115/115,
			// sqlexpression (probes), selection:saveddata 364/364
			"options", "printoptions", "summaryinfo", "customfunction", "font", "template", "sqlexpression"));

	/** Kinds the runtime keeps to the main report ("options belongs to the main report"). */
	static final Set<String> MAIN_ONLY = new HashSet<>(Arrays.asList("options", "printoptions", "summaryinfo", "customfunction"));

	/** Objects RptKit does not read (maps, OLAP grids). */
	static final Set<String> PARTIAL_OBJECTS = new HashSet<>(Arrays.asList("Map", "OlapGrid", "Olap"));

	/**
	 * Targets the core reads with known gaps (w3/cli case B, 16 reports, whole targets equal to the runtime's: parameters
	 * 0/39 (Usage, current values, panel flags), groups 0/4 (hierarchical options), tables 10/35 (a command's parameters,
	 * Old Password); sections holding a chart or cross-tab show them in part). The answer comes with a note.
	 */
	static final Set<String> PARTIAL_KINDS = new HashSet<>(Arrays.asList("parameter", "table", "chart"));

	/**
	 * Objects the core reads with known gaps that it still shows (cli-verify sweep: a BLOB field object lacks about 10 of its
	 * properties). The answer comes with a note.
	 */
	static final Set<String> PARTIAL_SHOWN = new HashSet<>(Arrays.asList("BlobField", "Chart"));

	/** The object records the core's model reads (an object record is one over record 158). */
	static final Set<Integer> OBJECT_TAGS = new HashSet<>(Arrays.asList(159, 163, 165, 167, 170, 172, 175, 177, 180, 185, 386));

	/**
	 * The objects of a section that the core's model leaves out (maps, OLAP grids), by name, with their kind: the runtime
	 * shows and edits them, the core does not see them and keeps their records as they are.
	 */
	static Map<String, String> unread(Report.Section s) {
		Map<String, String> m = new java.util.LinkedHashMap<>();
		if (s.rec == null) return m;
		for (rptkit.core.model.Rec k : s.rec.kids) {
			if (OBJECT_TAGS.contains(k.tag)) continue;
			rptkit.core.model.Rec b = k.self(158);
			if (b == null) continue;
			try {
				rptkit.core.model.Cur c = b.cur();
				c.s32();
				c.s32();
				c.s32();
				c.s32();
				String name = c.s();
				if (name != null && !name.isEmpty()) m.put(name, "record " + k.tag);
			} catch (RuntimeException e) {
				m.put("?", "record " + k.tag);
			}
		}
		return m;
	}

	/** The objects the core leaves out in a scope (all its sections). */
	static Map<String, String> unread(Report scope) {
		Map<String, String> m = new java.util.LinkedHashMap<>();
		for (Report.Area a : scope.areas) for (Report.Section s : a.sections) m.putAll(unread(s));
		return m;
	}

	/** The objects the core leaves out anywhere in the report, as "Name (kind)" (subreport ones as subreport:S/Name). */
	static List<String> unreadAll(Report main) {
		List<String> l = new ArrayList<>();
		for (Map.Entry<String, String> e : unread(main).entrySet()) l.add(e.getKey() + " (" + e.getValue() + ")");
		for (Report s : main.subreports) for (Map.Entry<String, String> e : unread(s).entrySet()) l.add("subreport:" + s.name + "/" + e.getKey() + " (" + e.getValue() + ")");
		return l;
	}

	/** Why a section's content is read only in part (a chart, cross-tab or object the core does not read), or null. */
	static String sectionGap(Report.Section s) {
		for (Report.Obj o : s.objects) {
			if (o.kind != null && (PARTIAL_OBJECTS.contains(o.kind) || PARTIAL_SHOWN.contains(o.kind))) return "RptKit reads only part of the " + o.kind + " object it holds";
		}
		Map<String, String> u = unread(s);
		if (!u.isEmpty()) {
			Map.Entry<String, String> e = u.entrySet().iterator().next();
			return "RptKit does not read the " + e.getValue() + " object " + e.getKey() + " it holds";
		}
		return null;
	}

	/** Every kind RptKit knows (its error for any other names them). */
	static final String KINDS = "object, section, area, formula, parameter, runningtotal, group, sort, summary, table, customfunction, options, "
			+ "summaryinfo, printoptions, selection, groupsort, alert, link, subreportlink, chart, template, designer, font, sqlexpression";

	/** What a target gives: a value to print, an error in Crystal Reports' words, or why RptKit cannot read it. */
	static final class Result {
		Object value;
		/** When set, the value is RptKit's best, and Crystal Reports would show more or other values. */
		String partial;
		String error;
		String unreadable;
	}

	static Result value(Object v) { Result r = new Result(); r.value = v; return r; }
	static Result error(String e) { Result r = new Result(); r.error = e; return r; }
	static Result unreadable(String why) { Result r = new Result(); r.unreadable = why; return r; }

	/** The outline (target null) or one target of the report. */
	static Result resolve(Report main, String target) {
		if (target == null || target.isEmpty()) {
			Result r = value(Inspect.outline(main));
			List<String> u = unreadAll(main);
			if (!u.isEmpty()) r.partial = "RptKit does not read " + String.join(", ", u) + " yet, and leaves it out";
			return r;
		}
		Report scope = main;
		String t = target;
		if (t.regionMatches(true, 0, "subreport:", 0, 10)) {
			int slash = t.indexOf('/');
			String sub = slash < 0 ? t.substring(10) : t.substring(10, slash);
			if (slash > 0) {
				// the runtime answers these before it looks for the subreport
				String rest = t.substring(slash + 1), rk = (rest.indexOf(':') < 0 ? rest : rest.substring(0, rest.indexOf(':'))).toLowerCase(Locale.ROOT);
				if (MAIN_ONLY.contains(rk)) return error(rk + " belongs to the main report");
				if (rk.equals("font")) return value(Inspect.targetAny(main, rest));
			}
			scope = null;
			for (Report s : main.subreports) if (s.name.equals(sub)) scope = s;
			if (scope == null && slash > 0 && t.substring(slash + 1).toLowerCase(Locale.ROOT).startsWith("sqlexpression")) return error("no subreport " + sub);
			if (scope == null) return error("no subreport " + sub + " (there are: " + names(main) + ")");
			if (slash < 0) {
				// as the runtime shows it: the outline's head, with the subreport's scope alone
				Map<?, ?> one = Inspect.target(main, "subreport:" + sub);
				if (one == null) return unreadable("RptKit does not read " + target + " yet");
				Map<?, ?> all = Inspect.outline(main);
				Json.Obj o = new Json.Obj(null);
				o.put("Report", all.get("Report"));
				o.put("Subreports", all.get("Subreports"));
				o.put("Scopes", one.get("Scopes"));
				Result r = value(o);
				Map<String, String> u = unread(scope);
				if (!u.isEmpty()) r.partial = "RptKit does not read " + String.join(", ", u.keySet()) + " yet, and leaves it out";
				return r;
			}
			t = t.substring(slash + 1);
		}
		int colon = t.indexOf(':');
		String kind = (colon < 0 ? t : t.substring(0, colon)).toLowerCase(Locale.ROOT);
		String name = colon < 0 ? "" : t.substring(colon + 1);
		if (!(", " + KINDS + ",").contains(", " + kind + ",")) return error("unknown kind " + kind + " (" + KINDS + ")");
		if (!CORE_KINDS.contains(kind)) return unreadable("RptKit does not read " + kind + " targets yet");
		String pre = scope == main ? "" : "subreport:" + scope.name + "/";
		switch (kind) {
		case "object": {
			Report.Obj o = null;
			for (Report.Section s : scope.sections()) for (Report.Obj x : s.objects) if (o == null && x.name.equals(name)) o = x;
			if (o == null) {
				if (name.indexOf('/') > 0) {
					// a cross-tab's cell or label (charts part: the probes' cells read as the runtime reads them)
					Object cell = Inspect.target(main, pre + "object:" + name);
					if (cell != null) { Result r = value(cell); r.partial = "RptKit reads a cross-tab's cells with few checks yet"; return r; }
					return error("no object " + name);
				}
				String u = unread(scope).get(name);
				if (u != null) return unreadable("RptKit does not read " + u + " objects yet");
				return error(name.isEmpty() ? "no object" : "no object " + name);
			}
			if (o.kind != null && PARTIAL_OBJECTS.contains(o.kind)) return unreadable("RptKit reads only part of a " + o.kind + " object");
			Result r = found(Inspect.target(main, pre + "object:" + name), target);
			if (r.value != null && o.kind != null && PARTIAL_SHOWN.contains(o.kind)) r.partial = "RptKit does not read every setting of a " + o.kind + " object yet";
			return r;
		}
		case "section": {
			for (Report.Area a : scope.areas) for (Report.Section s : a.sections) {
				if (!s.name.equals(name)) continue;
				Result r = found(Inspect.target(main, pre + "section:" + name), target);
				if (r.value != null) r.partial = sectionGap(s);
				return r;
			}
			return error(name.isEmpty() ? "no section" : "no section " + name);
		}
		case "area": {
			for (Report.Area a : scope.areas) {
				if (!a.name.equals(name)) continue;
				Result r = found(Inspect.target(main, pre + "area:" + name), target);
				for (Report.Section s : a.sections) if (r.value != null && r.partial == null) r.partial = sectionGap(s);
				return r;
			}
			return error(name.isEmpty() ? "no area" : "no area " + name);
		}
		case "formula":
		case "parameter":
		case "table": {
			Object v = Inspect.target(main, pre + kind + ":" + name);
			if (v != null) return partial(value(v), kind);
			return error(name.isEmpty() ? "no " + kind : "no " + kind + " " + name);
		}
		case "selection": {
			String n = name.toLowerCase(Locale.ROOT);
			if (n.equals("record") || n.equals("group")) return found(Inspect.target(main, pre + "selection:" + n), target);
			if (n.equals("saveddata")) return found(Inspect.target(main, pre + "selection:saveddata"), target);
			return error("selection:record, selection:group or selection:saveddata");
		}
		case "sort":
			return numbered(main, pre, kind, name, scope.sorts.size(), "sorts", "sort");
		case "group":
			return numbered(main, pre, kind, name, scope.groups.size(), "groups", "group");
		case "link":
			return numbered(main, pre, kind, name, scope.links.size(), "links", "link");
		case "subreportlink": {
			if (scope != main) return error("subreportlink belongs to the main report");
			int sl = name.lastIndexOf('/');
			if (sl < 0) return error("a subreport link is subreportlink:<subreport>/<number>, from 1 (subreportlink:" + name + "/1)");
			String sub = name.substring(0, sl);
			Report sr = null;
			for (Report s : main.subreports) if (s.name.equals(sub)) sr = s;
			if (sr == null) return error("no subreport " + sub + " (there are: " + names(main) + ")");
			int count = 0;
			for (Report.Section s : main.sections()) for (Report.Obj o : s.objects) if (o.subreportName != null && o.subreportName.equalsIgnoreCase(sub)) { count = o.links.size(); break; }
			int n = number(name.substring(sl + 1));
			if (n == Integer.MIN_VALUE) return error("subreportlink is named by its number, from 1 (subreportlink:1)");
			if (n < 1 || n > count) return error(count(count, "subreportlinks", "subreportlink"));
			return found(Inspect.target(main, "subreportlink:" + name), target);
		}
		case "summary":
			return numbered(main, pre, kind, name, rptkit.core.LogicInspect.shown(scope).size(), "summarys", "summary");
		case "groupsort":
			return numbered(main, pre, kind, name, scope.groups.size(), "groups", "group");
		case "runningtotal":
		case "alert": {
			Object v = Inspect.target(main, pre + kind + ":" + name);
			if (v != null) return value(v);
			return error(name.isEmpty() ? "no " + kind : "no " + kind + " " + name);
		}
		case "options":
		case "printoptions":
		case "summaryinfo":
			return found(Inspect.target(main, kind), target);
		case "customfunction": {
			Object v = name.isEmpty() ? null : Inspect.target(main, "customfunction:" + name);
			return v != null ? value(v) : error(name.isEmpty() ? "no custom function" : "no custom function " + name);
		}
		case "font":
			return value(Inspect.targetAny(main, "font:" + name));
		case "sqlexpression": {
			Object v = name.isEmpty() ? null : Inspect.target(main, pre + "sqlexpression:" + name);
			return v != null ? value(v) : error(name.isEmpty() ? "no SQL Expression" : "no SQL Expression " + name);
		}
		case "template": {
			if (name.isEmpty()) return error("IllegalArgumentException");
			Report.Obj o = null;
			for (Report.Section s : scope.sections()) for (Report.Obj x : s.objects) if (o == null && x.name.equalsIgnoreCase(name)) o = x;
			if (o == null) return error(unread(scope).containsKey(name) ? name + " is not a chart" : "no object " + name);
			if (!"Chart".equals(o.kind)) return error(name + " is not a chart");
			return found(Inspect.targetAny(main, pre + "template:" + o.name), target);
		}
		case "chart":
		case "designer": {
			if (name.isEmpty()) return unreadable("RptKit does not read " + kind + ": without a name");
			Report.Obj o = null;
			for (Report.Section s : scope.sections()) for (Report.Obj x : s.objects) if (o == null && x.name.equals(name)) o = x;
			if (o == null) return error("no object " + name);
			if (!"Chart".equals(o.kind)) return error(name + " is not a chart");
			Result r = found(Inspect.targetAny(main, pre + kind + ":" + name), target);
			return kind.equals("chart") ? partial(r, kind) : r;
		}
		default:
			return unreadable("RptKit does not read " + kind + " targets yet");
		}
	}

	static Result numbered(Report main, String pre, String kind, String name, int count, String plural, String singular) {
		int n = number(name);
		if (n == Integer.MIN_VALUE) return error(kind + " is named by its number, from 1 (" + kind + ":1)");
		if (n < 1 || n > count) return error(count(count, plural, singular));
		return partial(found(Inspect.target(main, pre + kind + ":" + n), pre + kind + ":" + n), kind);
	}

	static Result partial(Result r, String kind) {
		if (r.value != null && PARTIAL_KINDS.contains(kind)) r.partial = "RptKit does not read every setting of a " + kind + " yet";
		return r;
	}

	static String count(int count, String plural, String singular) {
		return count == 1 ? "there is 1 " + singular + ", numbered from 1" : "there are " + count + " " + plural + ", numbered from 1";
	}

	/** A target found by name that the inspect still did not give: RptKit cannot read it. */
	static Result found(Object v, String target) {
		return v != null ? value(v) : unreadable("RptKit does not read " + target + " yet");
	}

	static int number(String s) {
		try {
			return Integer.parseInt(s.trim());
		} catch (NumberFormatException e) {
			return Integer.MIN_VALUE;
		}
	}

	static String names(Report main) {
		List<String> n = new ArrayList<>();
		for (Report s : main.subreports) n.add(s.name);
		return String.join(", ", n);
	}
}
