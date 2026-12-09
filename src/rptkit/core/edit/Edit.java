package rptkit.core.edit;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import rptkit.core.model.Report;

/** One edit of the list being run: what it asks for, where, and what it changed. */
public final class Edit {
	public final Doc doc;
	public final int number; // from 1
	public final Map<String, Object> json;
	public final String verb; // set, add, remove
	public final String target; // as given
	public final Report scope; // the main report or a subreport
	public final String scopePrefix; // "" or "subreport:<Name>/"
	public final String kind; // object, section, ...
	public final String name; // after the colon ("" when none)
	public final List<String> changes = new ArrayList<>();
	public final List<String> warnings = new ArrayList<>();

	Edit(Doc doc, int number, Map<String, Object> json, String verb, String target, Report scope, String scopePrefix, String kind, String name) {
		this.doc = doc;
		this.number = number;
		this.json = json;
		this.verb = verb;
		this.target = target;
		this.scope = scope;
		this.scopePrefix = scopePrefix;
		this.kind = kind;
		this.name = name;
	}

	/** The scope as the model now holds it (the model is read again after each change). */
	public Report scope() {
		if (scopePrefix.isEmpty()) return doc.model;
		Report r = doc.scope(scope.name);
		return r != null ? r : scope;
	}

	/** "object Text1", "subreport Usage: object Text1": the label messages use. */
	public String label() { return label(kind, name); }

	public String label(String k, String n) {
		String pre = scopePrefix.isEmpty() ? "" : "subreport " + scope.name + ": ";
		return pre + k + (n == null || n.isEmpty() ? "" : " " + n);
	}

	/** An error of a handler with the edit's label in front (once). */
	public EditError labelled(EditError x) {
		String m = x.getMessage(), l = label();
		return m.startsWith(l + ": ") || m.equals(l) ? x : new EditError(l + ": " + m);
	}

	/**
	 * The keys of a JSON object in the order RptKit lists them in a change line and sets them: the order of a
	 * java.util.HashMap filled in the given order (bucket (h ^ h >>> 16) & (capacity - 1) of String.hashCode, capacity
	 * 16 doubled while the size passes 3/4 of it; insertion order within a bucket). Learned from the oracle's change
	 * lines (three or more keys come out in this order).
	 */
	public static List<String> hashOrder(java.util.Collection<String> keys) {
		int cap = 16;
		while (keys.size() > cap * 3 / 4) cap *= 2;
		List<List<String>> buckets = new ArrayList<>();
		for (int i = 0; i < cap; i++) buckets.add(new ArrayList<>());
		for (String k : keys) {
			int h = k.hashCode();
			buckets.get((h ^ (h >>> 16)) & (cap - 1)).add(k);
		}
		List<String> out = new ArrayList<>();
		for (List<String> b : buckets) out.addAll(b);
		return out;
	}

	public void change(String line) { changes.add(line); }

	public void warn(String line) { warnings.add(line); }

	/** The edit's values (an empty map when none). */
	@SuppressWarnings("unchecked")
	public Map<String, Object> values() throws EditError {
		Object v = json.get("values");
		if (v == null) return new java.util.LinkedHashMap<>();
		if (!(v instanceof Map)) throw new EditError("values must be an object of property paths and values");
		return (Map<String, Object>) v;
	}
}
