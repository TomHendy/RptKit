package rptkit.core.edit;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A small JSON reader for edit lists: objects are LinkedHashMaps (key order kept), arrays Lists, strings Strings,
 * true/false Booleans, null null, numbers {@link Num} (the literal is kept, so 10 and 10.0 stay apart).
 */
public final class JsonIn {
	private final String s;
	private int i;

	private JsonIn(String s) { this.s = s; }

	/** A JSON number as written. */
	public static final class Num extends Number {
		private static final long serialVersionUID = 1L;
		public final String text;
		public Num(String text) { this.text = text; }
		public BigDecimal big() { return new BigDecimal(text); }
		public boolean integral() { return text.indexOf('.') < 0 && text.indexOf('e') < 0 && text.indexOf('E') < 0; }
		@Override public int intValue() { return big().intValue(); }
		@Override public long longValue() { return big().longValue(); }
		@Override public float floatValue() { return Float.parseFloat(text); }
		@Override public double doubleValue() { return Double.parseDouble(text); }
		@Override public String toString() { return text; }
	}

	public static Object parse(String text) {
		JsonIn j = new JsonIn(text);
		j.ws();
		Object v = j.value();
		j.ws();
		if (j.i != text.length()) throw j.error("unexpected text after the value");
		return v;
	}

	private IllegalArgumentException error(String what) {
		int line = 1, col = 1;
		for (int k = 0; k < i && k < s.length(); k++) { if (s.charAt(k) == '\n') { line++; col = 1; } else col++; }
		return new IllegalArgumentException("not valid JSON: " + what + " at line " + line + " column " + col);
	}

	private void ws() { while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++; }

	private Object value() {
		if (i >= s.length()) throw error("unexpected end");
		char c = s.charAt(i);
		switch (c) {
		case '{': {
			i++;
			Map<String, Object> m = new LinkedHashMap<>();
			ws();
			if (peek('}')) { i++; return m; }
			while (true) {
				ws();
				if (!peek('"')) throw error("expected a key");
				String k = string();
				ws();
				expect(':');
				ws();
				m.put(k, value());
				ws();
				if (peek(',')) { i++; continue; }
				expect('}');
				return m;
			}
		}
		case '[': {
			i++;
			List<Object> l = new ArrayList<>();
			ws();
			if (peek(']')) { i++; return l; }
			while (true) {
				ws();
				l.add(value());
				ws();
				if (peek(',')) { i++; continue; }
				expect(']');
				return l;
			}
		}
		case '"': return string();
		case 't': word("true"); return Boolean.TRUE;
		case 'f': word("false"); return Boolean.FALSE;
		case 'n': word("null"); return null;
		default:
			if (c == '-' || (c >= '0' && c <= '9')) return number();
			throw error("unexpected character '" + c + "'");
		}
	}

	private boolean peek(char c) { return i < s.length() && s.charAt(i) == c; }

	private void expect(char c) {
		if (!peek(c)) throw error("expected '" + c + "'");
		i++;
	}

	private void word(String w) {
		if (!s.startsWith(w, i)) throw error("unexpected word");
		i += w.length();
	}

	private Num number() {
		int st = i;
		if (peek('-')) i++;
		while (i < s.length() && "0123456789.eE+-".indexOf(s.charAt(i)) >= 0) i++;
		String t = s.substring(st, i);
		try { new BigDecimal(t); } catch (NumberFormatException e) { throw error("bad number " + t); }
		return new Num(t);
	}

	private String string() {
		expect('"');
		StringBuilder b = new StringBuilder();
		while (true) {
			if (i >= s.length()) throw error("unterminated string");
			char c = s.charAt(i++);
			if (c == '"') return b.toString();
			if (c != '\\') { b.append(c); continue; }
			if (i >= s.length()) throw error("unterminated string");
			char e = s.charAt(i++);
			switch (e) {
			case 'n': b.append('\n'); break;
			case 't': b.append('\t'); break;
			case 'r': b.append('\r'); break;
			case 'b': b.append('\b'); break;
			case 'f': b.append('\f'); break;
			case 'u':
				if (i + 4 > s.length()) throw error("bad escape");
				b.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
				i += 4;
				break;
			default: b.append(e);
			}
		}
	}

	/** A value written back as JSON (for messages). */
	public static String write(Object v) {
		StringBuilder b = new StringBuilder();
		write(b, v);
		return b.toString();
	}

	private static void write(StringBuilder b, Object v) {
		if (v == null) b.append("null");
		else if (v instanceof String) {
			b.append('"');
			for (char c : ((String) v).toCharArray()) {
				if (c == '"' || c == '\\') b.append('\\').append(c);
				else if (c == '\n') b.append("\\n");
				else if (c < 0x20) b.append(String.format("\\u%04x", (int) c));
				else b.append(c);
			}
			b.append('"');
		} else if (v instanceof Map) {
			b.append('{');
			boolean first = true;
			for (Map.Entry<?, ?> e : ((Map<?, ?>) v).entrySet()) {
				if (!first) b.append(", ");
				first = false;
				write(b, String.valueOf(e.getKey()));
				b.append(": ");
				write(b, e.getValue());
			}
			b.append('}');
		} else if (v instanceof List) {
			b.append('[');
			boolean first = true;
			for (Object o : (List<?>) v) {
				if (!first) b.append(", ");
				first = false;
				write(b, o);
			}
			b.append(']');
		} else b.append(v);
	}
}
