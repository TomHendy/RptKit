package rptkit.core.edit;

import java.math.BigDecimal;
import java.util.Locale;

/** Conversion of JSON values to what records store, with RptKit's error wording. */
public final class Val {
	private Val() {}

	static String show(Object v) { return v instanceof String ? (String) v : JsonIn.write(v); }

	/** The part of a path a value error names: its last property, with its [key] if it has one. */
	static String pre(Path p) {
		String k = p.key(p.size() - 1);
		return p.last() + (k == null ? "" : "[" + k + "]");
	}

	/** An integer: a JSON number or a numeric string (as RptKit takes it). */
	public static int integer(Path p, Object v) throws EditError {
		BigDecimal d = decimal(p, v);
		try {
			return d.intValueExact();
		} catch (ArithmeticException e) {
			// a fraction is cut as the runtime's conversion does
			if (d.abs().compareTo(BigDecimal.valueOf(Integer.MAX_VALUE)) > 0) throw new EditError(pre(p) + ": For input string: \"" + show(v) + "\"");
			return d.intValue();
		}
	}

	public static BigDecimal decimal(Path p, Object v) throws EditError {
		if (v instanceof JsonIn.Num) return ((JsonIn.Num) v).big();
		if (v instanceof Number) return new BigDecimal(v.toString());
		if (v instanceof String) {
			try {
				return new BigDecimal(((String) v).trim());
			} catch (NumberFormatException e) {
				throw new EditError(pre(p) + ": For input string: \"" + v + "\"");
			}
		}
		if (v == null) throw new EditError(pre(p) + ": a value is needed");
		throw new EditError(pre(p) + ": a number is needed, not " + show(v));
	}

	public static double number(Path p, Object v) throws EditError { return decimal(p, v).doubleValue(); }

	public static boolean bool(Path p, Object v) throws EditError {
		if (v instanceof Boolean) return (Boolean) v;
		if (v instanceof String) {
			String s = ((String) v).trim().toLowerCase(Locale.ROOT);
			if (s.equals("true")) return true;
			if (s.equals("false")) return false;
		}
		if (v == null) throw new EditError(pre(p) + ": a value is needed");
		throw new EditError(pre(p) + ": true or false is needed, not " + show(v));
	}

	public static String text(Path p, Object v) throws EditError {
		if (v == null) return null;
		if (v instanceof String) return (String) v;
		if (v instanceof JsonIn.Num || v instanceof Boolean) return v.toString();
		throw new EditError(pre(p) + ": text is needed, not " + show(v));
	}

	/** "#RRGGBB" as a Windows COLORREF (0x00BBGGRR). */
	public static int color(Path p, Object v) throws EditError {
		if (v instanceof JsonIn.Num) {
			int c = integer(p, v);
			return c;
		}
		if (v instanceof String) {
			String s = ((String) v).trim();
			if (s.startsWith("#") && s.length() == 7) {
				try {
					int rgb = Integer.parseInt(s.substring(1), 16);
					int r = (rgb >> 16) & 0xff, g = (rgb >> 8) & 0xff, b = rgb & 0xff;
					return r | g << 8 | b << 16;
				} catch (NumberFormatException e) {
					throw new EditError(pre(p) + ": For input string: \"" + s.substring(1) + "\" under radix 16");
				}
			}
		}
		if (v == null) throw new EditError(pre(p) + ": a value is needed");
		throw new EditError(pre(p) + ": a colour is #RRGGBB, not " + show(v));
	}

	/** The runtime's enumeration types: name, then the names its messages list (some cannot be set). */
	static final java.util.Map<String[], String[]> TYPES = new java.util.IdentityHashMap<>();

	/** Names an enumeration for messages: "<value> is not a <type> (<all names>)". */
	static String[] type(String[] names, String type, String... more) {
		String[] all = new String[1 + more.length];
		all[0] = type;
		System.arraycopy(more, 0, all, 1, more.length);
		TYPES.put(names, all);
		return names;
	}

	/** An enumeration by name (case ignored) or number (its index); names[i] == null is no value. */
	public static int enumeration(Path p, Object v, String[] names) throws EditError {
		if (v instanceof String) {
			String s = ((String) v).trim();
			for (int i = 0; i < names.length; i++) if (names[i] != null && names[i].equalsIgnoreCase(s)) return i;
			try {
				int n = Integer.parseInt(s);
				if (n >= 0 && n < names.length && names[n] != null) return n;
			} catch (NumberFormatException e) {
				// below
			}
		} else if (v instanceof JsonIn.Num) {
			int n = integer(p, v);
			if (n >= 0 && n < names.length && names[n] != null) return n;
		}
		if (v == null) throw new EditError(pre(p) + ": a value is needed");
		StringBuilder b = new StringBuilder();
		for (String n : names) if (n != null) b.append(b.length() == 0 ? "" : ", ").append(n);
		String[] t = TYPES.get(names);
		if (t != null) for (int i = 1; i < t.length; i++) b.append(", ").append(t[i]);
		throw new EditError(pre(p) + ": " + show(v) + " is not a" + (t == null ? " value" : (t[0].matches("[AEIOU].*") ? "n " : " ") + t[0]) + " (" + b + ")");
	}
}
