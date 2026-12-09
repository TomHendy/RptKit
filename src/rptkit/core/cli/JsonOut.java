package rptkit.core.cli;

import java.util.List;
import java.util.Map;
import rptkit.core.Json;
import rptkit.core.edit.JsonIn;

/**
 * JSON as rptkit prints it. {@link #write} puts it on one line (session answers); {@link #pretty} lays it out as the
 * runtime-based rptkit's inspect does (org.json's layout with an indent of 2: an object with one key and a list with one
 * item stay on their line). Inspect's labelled objects print as their label below the depth asked for.
 */
final class JsonOut {
	private JsonOut() {}

	static String pretty(Object v, int depth) {
		StringBuilder sb = new StringBuilder();
		pretty(sb, v, 0, depth, 0);
		return sb.toString();
	}

	private static void indent(StringBuilder sb, int n) { for (int i = 0; i < n; i++) sb.append(' '); }

	private static void pretty(StringBuilder sb, Object v, int level, int depth, int ind) {
		if (v instanceof Json.Detached) {
			// a part written as its own object (a cross-tab's label objects): from level 0, two levels less deep
			pretty(sb, ((Json.Detached) v).obj, 0, depth == Integer.MAX_VALUE ? depth : Math.max(0, depth - 2), ind);
			return;
		}
		if (v instanceof Map && !(level >= depth && v instanceof Json.Obj && ((Json.Obj) v).label != null)) {
			Map<?, ?> m = (Map<?, ?>) v;
			sb.append('{');
			if (m.size() == 1) {
				Map.Entry<?, ?> e = m.entrySet().iterator().next();
				str(sb, String.valueOf(e.getKey()));
				sb.append(": ");
				pretty(sb, e.getValue(), level + 1, depth, ind);
			} else if (!m.isEmpty()) {
				boolean first = true;
				for (Map.Entry<?, ?> e : m.entrySet()) {
					if (!first) sb.append(',');
					first = false;
					sb.append('\n');
					indent(sb, ind + 2);
					str(sb, String.valueOf(e.getKey()));
					sb.append(": ");
					pretty(sb, e.getValue(), level + 1, depth, ind + 2);
				}
				sb.append('\n');
				indent(sb, ind);
			}
			sb.append('}');
		} else if (v instanceof List) {
			List<?> l = (List<?>) v;
			sb.append('[');
			if (l.size() == 1) {
				pretty(sb, l.get(0), level + 1, depth, ind);
			} else if (!l.isEmpty()) {
				boolean first = true;
				for (Object x : l) {
					if (!first) sb.append(',');
					first = false;
					sb.append('\n');
					indent(sb, ind + 2);
					pretty(sb, x, level + 1, depth, ind + 2);
				}
				sb.append('\n');
				indent(sb, ind);
			}
			sb.append(']');
		} else {
			write(sb, v, level, depth);
		}
	}

	static String write(Object v) { return write(v, Integer.MAX_VALUE); }

	static String write(Object v, int depth) {
		StringBuilder sb = new StringBuilder();
		write(sb, v, 0, depth);
		return sb.toString();
	}

	private static void write(StringBuilder sb, Object v, int level, int depth) {
		if (v instanceof Json.Detached) {
			write(sb, ((Json.Detached) v).obj, 0, depth == Integer.MAX_VALUE ? depth : Math.max(0, depth - 2));
			return;
		}
		if (v == null) {
			sb.append("null");
		} else if (v instanceof String) {
			str(sb, (String) v);
		} else if (v instanceof Boolean || v instanceof Integer || v instanceof Long || v instanceof Short || v instanceof Byte) {
			sb.append(v);
		} else if (v instanceof JsonIn.Num) {
			sb.append(((JsonIn.Num) v).text);
		} else if (v instanceof Double || v instanceof Float) {
			double d = ((Number) v).doubleValue();
			if (Double.isNaN(d) || Double.isInfinite(d)) sb.append("null");
			else if (d == Math.rint(d) && Math.abs(d) < 1e15) sb.append((long) d);
			else sb.append(d);
		} else if (v instanceof Number) {
			sb.append(v);
		} else if (v instanceof Map) {
			if (level >= depth && v instanceof Json.Obj && ((Json.Obj) v).label != null) {
				str(sb, ((Json.Obj) v).label);
				return;
			}
			sb.append('{');
			boolean first = true;
			for (Map.Entry<?, ?> e : ((Map<?, ?>) v).entrySet()) {
				if (!first) sb.append(',');
				first = false;
				str(sb, String.valueOf(e.getKey()));
				sb.append(':');
				write(sb, e.getValue(), level + 1, depth);
			}
			sb.append('}');
		} else if (v instanceof List) {
			sb.append('[');
			boolean first = true;
			for (Object x : (List<?>) v) {
				if (!first) sb.append(',');
				first = false;
				write(sb, x, level + 1, depth);
			}
			sb.append(']');
		} else {
			str(sb, v.toString());
		}
	}

	/** A string as org.json quotes it (as the runtime-based rptkit prints them). */
	static void str(StringBuilder sb, String s) {
		sb.append('"');
		char prev = 0;
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			switch (c) {
			case '"': sb.append("\\\""); break;
			case '\\': sb.append("\\\\"); break;
			case '/': if (prev == '<') sb.append('\\'); sb.append(c); break;
			case '\b': sb.append("\\b"); break;
			case '\t': sb.append("\\t"); break;
			case '\n': sb.append("\\n"); break;
			case '\f': sb.append("\\f"); break;
			case '\r': sb.append("\\r"); break;
			default:
				if (c < ' ' || (c >= '\u0080' && c < '\u00a0') || (c >= '\u2000' && c < '\u2100')) sb.append(String.format("\\u%04x", (int) c));
				else sb.append(c);
			}
			prev = c;
		}
		sb.append('"');
	}
}
