package rptkit.core.edit;

import java.util.ArrayList;
import java.util.List;

/**
 * A property path as inspect names it: names joined by dots, each optionally with one [index] or [key]
 * ("Paragraphs[0].ParagraphElements[1].Text", "Format.ConditionFormulas[EnableSuppress]"). Keys may hold dots.
 */
public final class Path {
	public final String text;
	public final List<String> names = new ArrayList<>();
	public final List<String> keys = new ArrayList<>(); // null where a part has no [..]

	public Path(String text) throws EditError {
		this.text = text;
		int i = 0;
		StringBuilder cur = new StringBuilder();
		String key = null;
		while (i < text.length()) {
			char c = text.charAt(i);
			if (c == '[') {
				int j = text.indexOf(']', i);
				if (j < 0) throw new EditError(text + ": a [ without its ]");
				key = text.substring(i + 1, j);
				i = j + 1;
				continue;
			}
			if (c == '.') {
				names.add(cur.toString());
				keys.add(key);
				cur.setLength(0);
				key = null;
				i++;
				continue;
			}
			cur.append(c);
			i++;
		}
		names.add(cur.toString());
		keys.add(key);
	}

	public int size() { return names.size(); }

	public String name(int i) { return i < names.size() ? names.get(i) : null; }

	public String key(int i) { return i < keys.size() ? keys.get(i) : null; }

	/** The index in part i ([n]), or -1. */
	public int index(int i) {
		String k = key(i);
		if (k == null) return -1;
		try { return Integer.parseInt(k.trim()); } catch (NumberFormatException e) { return -1; }
	}

	/** True when the names are exactly these (case ignored), with no keys except where the name has one. */
	public boolean is(String... ns) {
		if (ns.length != names.size()) return false;
		for (int i = 0; i < ns.length; i++) if (!names.get(i).equalsIgnoreCase(ns[i])) return false;
		return true;
	}

	/** True when the path starts with these names (case ignored). */
	public boolean starts(String... ns) {
		if (ns.length > names.size()) return false;
		for (int i = 0; i < ns.length; i++) if (!names.get(i).equalsIgnoreCase(ns[i])) return false;
		return true;
	}

	/** The last name. */
	public String last() { return names.get(names.size() - 1); }

	/** A condition formula path: "...ConditionFormulas[Name]": the prefix ("Format", "Border", ...) and the name. */
	public boolean isCondition() {
		return last().equalsIgnoreCase("ConditionFormulas") && key(names.size() - 1) != null;
	}

	public String conditionName() { return key(names.size() - 1); }

	/** The names before the last, joined with dots ("FieldFormat.CommonFormat"). */
	public String prefix() { return String.join(".", names.subList(0, names.size() - 1)); }

	@Override public String toString() { return text; }
}
