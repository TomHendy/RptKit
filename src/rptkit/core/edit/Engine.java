package rptkit.core.edit;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import rptkit.core.model.Report;

/**
 * Runs a list of edits on a {@link Doc}: parses each edit, resolves its scope and target kind, and hands it to the
 * handler the {@link Registry} holds for its verb and kind. Collects the change, warning and error lines in RptKit's
 * words. An edit that fails leaves its own error and the run goes on with the next edit (as RptKit's edit does);
 * any error means the caller writes nothing.
 */
public final class Engine {
	public final List<String> changes = new ArrayList<>();
	public final List<String> warnings = new ArrayList<>();
	public final List<String> errors = new ArrayList<>();

	static final String KINDS = "object, section, area, formula, parameter, runningtotal, group, sort, summary, table, customfunction, options, "
			+ "summaryinfo, printoptions, selection, groupsort, alert, link, subreportlink, chart, template, designer, font, sqlexpression";

	/** The edit list as RptKit takes it: a list, {"edits": [...]}, or one edit. */
	@SuppressWarnings("unchecked")
	public static List<Object> editList(Object json) throws EditError {
		if (json instanceof List) return (List<Object>) json;
		if (json instanceof Map) {
			Map<String, Object> m = (Map<String, Object>) json;
			if (m.containsKey("edits") && m.get("edits") instanceof List) return (List<Object>) m.get("edits");
			List<Object> one = new ArrayList<>();
			one.add(m);
			return one;
		}
		throw new EditError("the edits must be a JSON list of edits, {\"edits\": [...]}, or one edit");
	}

	public void run(Doc doc, List<Object> edits) {
		Registry reg = Registry.get();
		// the open hooks take the report as it was opened: once a report, not again for each edit request of a session
		// (rptkit serve runs one Engine a request on the same Doc)
		if (doc.state.putIfAbsent("engine.opened", Boolean.TRUE) == null) {
			if (SdkSave.applies(doc)) {
				try {
					SdkUses.opened(doc);
				} catch (java.io.IOException | RuntimeException x) {
					errors.add("the report cannot be opened: " + x.getMessage());
					return;
				}
			}
			reg.opened(doc);
		}
		for (int i = 0; i < edits.size(); i++) {
			int n = i + 1;
			Object o = edits.get(i);
			Edit e;
			try {
				e = parse(doc, n, o);
			} catch (EditError x) {
				errors.add("edit " + n + ": " + x.getMessage());
				continue;
			}
			Registry.Verb h = reg.verb(e.verb, e.kind);
			SdkUses.Before uses = null;
			try {
				if (h == null) throw new EditError(e.label() + ": " + e.verb + " is not possible on " + e.kind + " in RptKit (use the Crystal Reports designer)");
				if (SdkSave.applies(doc)) uses = SdkUses.before(e);
				h.run(e);
				changes.addAll(e.changes);
				warnings.addAll(e.warnings);
			} catch (EditError x) {
				errors.add("edit " + n + ": " + e.labelled(x).getMessage());
			} catch (RuntimeException | StackOverflowError x) {
				// a handler's fault is this edit's error, never a crash without the summary line
				errors.add("edit " + n + ": " + e.label() + ": " + x);
				if (System.getenv("RPT_DEBUG") != null) x.printStackTrace();
			}
			try {
				doc.reload();
			} catch (Exception x) {
				errors.add("edit " + n + ": " + e.label() + ": the edited report no longer reads (" + x.getMessage() + ")");
				continue;
			}
			if (uses == null || errors.size() > 0 && errors.get(errors.size() - 1).startsWith("edit " + n + ":")) continue;
			try {
				SdkUses.after(e, uses);
			} catch (java.io.IOException | RuntimeException x) {
				errors.add("edit " + n + ": " + e.label() + ": " + x);
				if (System.getenv("RPT_DEBUG") != null) x.printStackTrace();
			}
		}
	}

	@SuppressWarnings("unchecked")
	static Edit parse(Doc doc, int n, Object o) throws EditError {
		if (!(o instanceof Map)) throw new EditError(SHAPE);
		Map<String, Object> m = (Map<String, Object>) o;
		String verb = null;
		for (String v : new String[] {"set", "add", "remove"}) {
			if (m.containsKey(v)) {
				if (verb != null) throw new EditError(SHAPE);
				verb = v;
			}
		}
		if (verb == null || !(m.get(verb) instanceof String)) throw new EditError(SHAPE);
		String target = (String) m.get(verb);
		String t = target;
		Report scope = doc.model;
		String prefix = "";
		if (t.regionMatches(true, 0, "subreport:", 0, 10)) {
			int slash = t.indexOf('/');
			String sub = slash < 0 ? t.substring(10) : t.substring(10, slash);
			scope = doc.scope(sub);
			// the name as the report spells it (oracle: "subreport:usage2/..." is no subreport of c1)
			if (scope != null && !scope.name.equals(sub)) scope = null;
			if (scope == null) {
				String rest = slash < 0 ? "" : t.substring(slash + 1);
				int c = rest.indexOf(':');
				String what = rest.isEmpty() ? "" : (c < 0 ? rest : rest.substring(0, c) + " " + rest.substring(c + 1)) + ": ";
				// the runtime answers the report-wide kinds before it looks for the subreport (probes e_sub, cf_sub)
				String rk = (c < 0 ? rest : rest.substring(0, c)).toLowerCase(java.util.Locale.ROOT);
				if (java.util.Arrays.asList("options", "printoptions", "summaryinfo", "customfunction").contains(rk))
					throw new EditError("subreport " + sub + ": " + what + rk + " belongs to the main report");
				List<String> names = new java.util.ArrayList<>();
				for (Report r : doc.model.subreports) names.add(r.name);
				throw new EditError("subreport " + sub + ": " + what + "no subreport " + sub + " (there are: " + String.join(", ", names) + ")");
			}
			if (slash < 0) throw new EditError("subreport " + sub + ": name a part of the subreport, as subreport:" + sub + "/object:<name>");
			prefix = t.substring(0, slash + 1);
			t = t.substring(slash + 1);
		}
		int colon = t.indexOf(':');
		String kind = (colon < 0 ? t : t.substring(0, colon)).toLowerCase(java.util.Locale.ROOT);
		String name = colon < 0 ? "" : t.substring(colon + 1);
		if (!(", " + KINDS + ",").contains(", " + kind + ",")) throw new EditError(kind + " " + name + ": unknown kind " + kind + " (" + KINDS + ")");
		return new Edit(doc, n, m, verb, target, scope, prefix, kind, name);
	}

	static final String SHAPE = "an edit is {\"set\": target, \"values\": {...}}, {\"add\": target, ...} or {\"remove\": target}";
}
