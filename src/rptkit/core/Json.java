package rptkit.core;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Two small JSON writers.
 * <ul>
 * <li>Static: {@link #write(Object, int)} prints maps, lists and scalars; a {@link Obj} carries a label that stands for it
 * below the depth limit (inspect's form).</li>
 * <li>A builder: {@code new Json(pretty).obj().put(k, v)...endObj()}, for the codec's commands.</li>
 * </ul>
 */
public final class Json {
	// ---------------------------------------------------------------------------------------------- builder

	private final StringBuilder sb = new StringBuilder();
	private final boolean pretty;
	private int depth;
	private boolean first = true;

	public Json(boolean pretty) { this.pretty = pretty; }

	private void sep() {
		if (!first) sb.append(',');
		if (pretty && depth > 0) { sb.append('\n'); for (int i = 0; i < depth; i++) sb.append(' '); }
		first = false;
	}

	public Json obj() { sep(); sb.append('{'); depth++; first = true; return this; }
	public Json obj(String k) { key(k); sb.append('{'); depth++; first = true; return this; }
	public Json arr() { sep(); sb.append('['); depth++; first = true; return this; }
	public Json arr(String k) { key(k); sb.append('['); depth++; first = true; return this; }
	public Json endObj() { depth--; if (pretty && !first) { sb.append('\n'); for (int i = 0; i < depth; i++) sb.append(' '); } sb.append('}'); first = false; return this; }
	public Json endArr() { depth--; if (pretty && !first) { sb.append('\n'); for (int i = 0; i < depth; i++) sb.append(' '); } sb.append(']'); first = false; return this; }

	private void key(String k) { sep(); str(k); sb.append(pretty ? ": " : ":"); first = true; }

	public Json put(String k, String v) { key(k); first = false; if (v == null) sb.append("null"); else str(v); return this; }
	public Json put(String k, long v) { key(k); first = false; sb.append(v); return this; }
	public Json put(String k, boolean v) { key(k); first = false; sb.append(v); return this; }
	public Json val(String v) { sep(); str(v); return this; }
	public Json val(long v) { sep(); sb.append(v); return this; }

	private void str(String s) { str(sb, s); }

	@Override public String toString() { return sb.toString(); }

	// ---------------------------------------------------------------------------------------------- tree writer

	/** A JSON object with a label such as "(Border)" shown in its place when it is too deep. */
	public static final class Obj extends LinkedHashMap<String, Object> {
		private static final long serialVersionUID = 1L;
		public final String label;

		public Obj(String label) { this.label = label; }

		public Obj put2(String k, Object v) {
			put(k, v);
			return this;
		}
	}

	/**
	 * An object written as a part of its own: from level 0, two levels less deep than the target it is in (a cross-tab's
	 * row and column label objects, as the runtime-based inspect writes them).
	 */
	public static final class Detached extends LinkedHashMap<String, Object> {
		private static final long serialVersionUID = 1L;
		public final Obj obj;

		public Detached(Obj obj) { this.obj = obj; }
	}

	public static String write(Object v) { return write(v, Integer.MAX_VALUE); }

	/** Objects at nesting level depth or deeper print as their label; a list adds a level. */
	public static String write(Object v, int depth) {
		StringBuilder sb = new StringBuilder();
		write(sb, v, 0, depth, "");
		return sb.toString();
	}

	private static void write(StringBuilder sb, Object v, int level, int depth, String ind) {
		if (v == null) {
			sb.append("null");
		} else if (v instanceof String) {
			str(sb, (String) v);
		} else if (v instanceof Boolean || v instanceof Integer || v instanceof Long) {
			sb.append(v);
		} else if (v instanceof Double) {
			double d = (Double) v;
			if (d == Math.rint(d) && !Double.isInfinite(d) && Math.abs(d) < 1e15) sb.append((long) d);
			else sb.append(d);
		} else if (v instanceof Detached) {
			int d = depth == Integer.MAX_VALUE ? depth : Math.max(0, depth - 2);
			write(sb, ((Detached) v).obj, 0, d, ind);
		} else if (v instanceof Map) {
			Map<?, ?> m = (Map<?, ?>) v;
			if (level >= depth && v instanceof Obj && ((Obj) v).label != null) {
				str(sb, ((Obj) v).label);
				return;
			}
			if (m.isEmpty()) {
				sb.append("{}");
				return;
			}
			sb.append("{\n");
			int i = 0;
			for (Map.Entry<?, ?> e : m.entrySet()) {
				sb.append(ind).append("  ");
				str(sb, String.valueOf(e.getKey()));
				sb.append(": ");
				write(sb, e.getValue(), level + 1, depth, ind + "  ");
				if (++i < m.size()) sb.append(',');
				sb.append('\n');
			}
			sb.append(ind).append('}');
		} else if (v instanceof List) {
			List<?> l = (List<?>) v;
			if (l.isEmpty()) {
				sb.append("[]");
				return;
			}
			sb.append("[\n");
			for (int i = 0; i < l.size(); i++) {
				sb.append(ind).append("  ");
				write(sb, l.get(i), level + 1, depth, ind + "  ");
				if (i + 1 < l.size()) sb.append(',');
				sb.append('\n');
			}
			sb.append(ind).append(']');
		} else {
			str(sb, v.toString());
		}
	}

	public static String quote(String s) {
		if (s == null) return "null";
		StringBuilder sb = new StringBuilder();
		str(sb, s);
		return sb.toString();
	}

	static void str(StringBuilder sb, String s) {
		sb.append('"');
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			switch (c) {
			case '"': sb.append("\\\""); break;
			case '\\': sb.append("\\\\"); break;
			case '\n': sb.append("\\n"); break;
			case '\r': sb.append("\\r"); break;
			case '\t': sb.append("\\t"); break;
			default:
				if (c < 0x20) sb.append(String.format("\\u%04x", (int) c));
				else sb.append(c);
			}
		}
		sb.append('"');
	}
}
