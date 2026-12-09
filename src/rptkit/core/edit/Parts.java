package rptkit.core.edit;

import java.util.List;
import java.util.Map;
import rptkit.core.Inspect;
import rptkit.core.Json;
import rptkit.core.Tslv;
import rptkit.core.model.Rec;
import rptkit.core.model.Report;

/** Finding report parts and their records, and the error texts for unknown properties. */
public final class Parts {
	private Parts() {}

	public static Report.Obj object(Report scope, String name) {
		for (Report.Section s : scope.sections()) for (Report.Obj o : s.objects) if (o.name != null && o.name.equals(name)) return o;
		for (Report.Section s : scope.sections()) for (Report.Obj o : s.objects) if (o.name != null && o.name.equalsIgnoreCase(name)) return o;
		return name.indexOf('/') > 0 ? CrossTabHandlers.part(scope, name) : null;
	}

	public static Report.Section section(Report scope, String name) {
		for (Report.Section s : scope.sections()) if (s.name.equals(name)) return s;
		for (Report.Section s : scope.sections()) if (s.name.equalsIgnoreCase(name)) return s;
		return null;
	}

	public static Report.Area area(Report scope, String name) {
		for (Report.Area a : scope.areas) if (a.name.equals(name)) return a;
		for (Report.Area a : scope.areas) if (a.name.equalsIgnoreCase(name)) return a;
		return null;
	}

	/** The record of a kid (by tag) of a model record, or null. */
	public static Tslv.Record kid(Rec r, int tag) {
		Rec k = r == null ? null : r.kid(tag);
		return k == null ? null : k.src;
	}

	/** inspect's view of a part (the core's, which has RptKit's property names). */
	public static Json.Obj inspect(Edit e, String target) {
		return Inspect.target(e.doc.model, e.scopePrefix + target);
	}

	/**
	 * RptKit's error for a path the part does not have: "<Type> has no property <name> that can be set (it has ...)",
	 * naming the level of the path where it fails.
	 */
	@SuppressWarnings("unchecked")
	public static EditError noProperty(Edit e, String target, Path p) {
		Json.Obj o = inspect(e, target);
		Object cur = o;
		String label = o == null ? null : o.label;
		for (int i = 0; i < p.size(); i++) {
			if (!(cur instanceof Map)) break;
			Map<String, Object> m = (Map<String, Object>) cur;
			String n = p.name(i), found = null;
			for (String k : m.keySet()) if (k.equalsIgnoreCase(n)) found = k;
			if (found == null) {
				String type = label == null ? "it" : label.replaceAll("^\\(([A-Za-z]+).*\\)$", "$1");
				// on an object inside a cross-tab the oracle leaves out "that can be set" for the object's own properties
				// (FieldObject has no property Font), not deeper (NumericFieldFormat has no property ... that can be set)
				boolean inCt = i == 0 && target.startsWith("object:") && target.indexOf('/') > 0;
				return new EditError(e.label() + ": " + type + " has no property " + n + (inCt ? "" : " that can be set") + " (it has " + String.join(", ", m.keySet()) + ")");
			}
			Object next = m.get(found);
			// a part that holds properties is not a value (RptKit names its interface: IObjectFormat, IBorder, ...)
			if (i == p.size() - 1 && p.key(i) == null) {
				if (next instanceof Json.Obj && ((Json.Obj) next).label != null) {
					String t = ((Json.Obj) next).label.replaceAll("^\\(([A-Za-z]+).*\\)$", "$1");
					return new EditError(e.label() + ": " + p.text + ": a I" + t + " cannot be given as a value; set its properties instead");
				}
				if (next instanceof List) return new EditError(e.label() + ": " + p.text + ": a " + found + " cannot be given as a value; set its properties instead");
			}
			if (next instanceof Json.Obj) label = ((Json.Obj) next).label;
			else if (next instanceof List && p.index(i) >= 0 && p.index(i) < ((List<Object>) next).size()) {
				next = ((List<Object>) next).get(p.index(i));
				if (next instanceof Json.Obj) label = ((Json.Obj) next).label;
			}
			cur = next;
		}
		return new EditError(e.label() + ": " + p + " cannot be set");
	}
}
