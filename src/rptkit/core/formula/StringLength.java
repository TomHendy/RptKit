package rptkit.core.formula;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The length the .NET SDK gives a string formula when it saves a report: its longest value in characters, the
 * terminator included (L; the field's 113 has min(L, 255) and 2L bytes). L is 65535 (255 and 131070) when the SDK
 * cannot bound it. Measured on the SDK (13.0.36.5040) with formulas added to a designer-form report:
 * <ul>
 * <li>a constant part is worked out (ToText(5, 0) is "5", MonthName(1) "January", "a" &amp; 5 "a5.00");</li>
 * <li>a field has its length; "a" &amp; b is La + Lb - 1; If, IIF and Select take their longest branch, a missing
 * Else being "";</li>
 * <li>statements are read once, in order, branches included: a variable has the length last assigned to it, but an
 * assignment in a branch never shortens it, one in a loop of anything but a constant leaves it with none, and a global
 * or shared one read before this formula assigns it has none;</li>
 * <li>a value made a string has a fixed length by type, and a function its own (see the call rules).</li>
 * </ul>
 */
public final class StringLength {
	private StringLength() {}

	public static final int UNKNOWN = 65535;

	/** What the formula's fields are. */
	public interface Env {
		/** A string field's L (its 113 bytes / 2), UNKNOWN when it has none, -1 when not known here. */
		int field(String form);

		/** GroupName ({field})'s L when the field is a group's, -1 when it is not, -2 when not known here. */
		int groupName(String form);
	}

	static final class Unsure extends RuntimeException {
		Unsure() {
			super(null, null, false, false);
		}
	}

	/** A value: its type, its constant (null when not known), its L (strings) and its elements' L (arrays). */
	static final class V {
		final Type t;
		final Object k;
		final int len, elem;
		final boolean unsure;

		V(Type t, Object k, int len, int elem, boolean unsure) {
			this.t = t;
			this.k = k;
			this.len = len;
			this.elem = elem;
			this.unsure = unsure;
		}

		static V str(int len) { return new V(Type.STRING, null, Math.min(UNKNOWN, Math.max(1, len)), -1, false); }

		static V str(String s) { return new V(Type.STRING, s, Math.min(UNKNOWN, s.length() + 1), -1, false); }

		static V of(Type t) { return new V(t, null, t.is(Type.Base.STRING) ? UNKNOWN : 0, -1, false); }

		static V of(Type t, Object k) {
			if (k instanceof String) return str((String) k);
			return new V(t, k, 0, -1, false);
		}

		boolean string() { return t.is(Type.Base.STRING); }
	}

	static final V UNSURE = new V(Type.UNKNOWN, null, 0, -1, true);

	/** The formula's L, or -1 when it is not worked out here. */
	public static int of(String text, boolean basic, Symbols sym, Env env, LocalDateTime now) {
		if (text == null || text.trim().isEmpty()) return -1;
		try {
			Node root, params;
			String result = "formula";
			BasicParser bp = null;
			if (basic) {
				bp = BasicParser.of(text);
				root = bp.formula(false);
				params = bp.params;
				result = bp.result;
			} else {
				CrystalParser p = CrystalParser.of(text);
				root = p.formula(false);
				params = p.params;
			}
			Checker c = new Checker(text, FormulaChecker.Context.FORMULA, sym, basic, new References(), 0);
			if (bp != null) {
				c.result = bp.result;
				c.returns = bp.returns;
			}
			c.formula(root, params);
			if (!c.errors.isEmpty()) return -1;
			StringLength.Run r = new Run(env, now, basic, result.toLowerCase(Locale.ROOT));
			V v = r.exec(root);
			if (basic) {
				v = r.vars.get(r.result);
				if (v == null) v = V.str("");
			}
			if (v.unsure || !v.string()) return -1;
			return v.len;
		} catch (Unsure | ParseError | Fold.Failure | StackOverflowError | IndexOutOfBoundsException | NullPointerException
				| ClassCastException | NumberFormatException e) {
			return -1;
		}
	}

	static final class Run {
		final Env env;
		final LocalDateTime now;
		final boolean basic;
		final String result;
		Map<String, V> vars = new HashMap<>();
		int cond, loop;

		Run(Env env, LocalDateTime now, boolean basic, String result) {
			this.env = env;
			this.now = now;
			this.basic = basic;
			this.result = result;
		}

		V exec(Node n) {
			if (n == null) return V.of(Type.UNKNOWN);
			V v;
			try {
				v = compute(n);
			} catch (Unsure e) {
				if (!free(n)) throw e;
				return V.of(n.type);
			}
			if (v.unsure) {
				if (!free(n)) throw new Unsure();
				return V.of(n.type);
			}
			return v;
		}

		/** A value whose length does not matter (not a string, assigning nothing): when it is not worked out, its type. */
		static boolean free(Node n) {
			return n.type != null && n.type.scalar() && !n.type.is(Type.Base.STRING) && !n.type.unknown() && !assigns(n);
		}

		static boolean assigns(Node n) {
			if (n == null) return false;
			if (n.kind == Node.K.ASSIGN || n.kind == Node.K.FORMULA || n.kind == Node.K.DECL || n.kind == Node.K.REDIM) return true;
			for (Node k : n.kids) if (assigns(k)) return true;
			return false;
		}

		/** A loop's string that is not a constant has no length, whether or not it is worked out here. */
		V value(Node n) {
			if (loop == 0 || !n.type.is(Type.Base.STRING) || assigns(n)) return exec(n);
			try {
				V v = exec(n);
				return v.k == null ? V.str(UNKNOWN) : v;
			} catch (Unsure e) {
				return V.str(UNKNOWN);
			}
		}

		V compute(Node n) {
			switch (n.kind) {
			case BLOCK: {
				V last = V.of(Type.UNKNOWN);
				for (Node k : n.kids) if (k != null) last = exec(k);
				return last;
			}
			case EMPTY: return V.of(Type.UNKNOWN);
			case STRING: return V.str(n.text);
			case NUMBER: case CURRENCY: case BOOL: case DATE: return V.of(n.type, Fold.value(n));
			case FIELD: {
				if (!n.type.is(Type.Base.STRING)) return V.of(n.type);
				int l = env.field(n.text);
				if (l < 0) throw new Unsure();
				return V.str(l);
			}
			case NAME: return name(n);
			case CALL: return call(n);
			case ARRAY: {
				int e = 1;
				for (Node k : n.kids) {
					V x = exec(k);
					if (x.string()) e = Math.max(e, x.len);
				}
				return new V(n.type, null, 0, e, false);
			}
			case UNARY: {
				V x = exec(n.kid(0));
				return V.of(n.type, x.k != null ? Fold.value(n) : null);
			}
			case BINARY: return binary(n);
			case SUBSCRIPT: return subscript(n);
			case RANGE: {
				for (Node k : n.kids) if (k != null) exec(k);
				return V.of(n.type);
			}
			case ASSIGN: {
				V v = value(n.kid(1));
				Node lhs = n.kid(0);
				if (lhs.kind == Node.K.NAME) set(key(lhs.text), v);
				else if (lhs.kind == Node.K.SUBSCRIPT && lhs.kid(0).kind == Node.K.NAME) vars.put(key(lhs.kid(0).text), UNSURE);
				else throw new Unsure();
				return v;
			}
			case DECL: return declare(n);
			case FORMULA: {
				V v = value(n.kid(0));
				set(result, v);
				return v;
			}
			case IF: return ifThen(n);
			case SELECT: return select(n);
			case FOR: case WHILE: case DOWHILE: {
				loop++;
				try {
					for (Node k : n.kids) if (k != null) exec(k);
				} finally {
					loop--;
				}
				return V.of(Type.BOOLEAN);
			}
			case EXIT: case REDIM: return V.of(Type.UNKNOWN);
			default: throw new Unsure();
			}
		}

		static String key(String name) { return name.toLowerCase(Locale.ROOT); }

		/** In a loop a string that is not a constant has no length; in a branch a variable keeps its longest. */
		void set(String k, V v) {
			if (loop > 0 && v.string() && v.k == null) v = V.str(UNKNOWN);
			V was = vars.get(k);
			if (cond > 0 && was != null) {
				if (was.unsure || v.unsure) v = UNSURE;
				else if (was.string() && v.string() && v.len < was.len) v = V.str(was.len);
			}
			vars.put(k, v);
		}

		V declare(Node n) {
			String k = key(n.text);
			Type d = n.declared;
			if (n.kid(0) != null) {
				V v = exec(n.kid(0));
				set(k, v);
				return v;
			}
			if (vars.containsKey(k)) return vars.get(k);
			V v;
			if (!d.scalar()) v = UNSURE;
			else if ("local".equals(n.scope) || n.scope == null) v = initial(d);
			else v = d.is(Type.Base.STRING) ? V.str(UNKNOWN) : V.of(d);
			vars.put(k, v);
			return v.unsure ? V.of(d) : v;
		}

		static V initial(Type d) {
			switch (d.base) {
			case STRING: return V.str("");
			case NUMBER: case CURRENCY: return V.of(d, 0.0);
			case BOOLEAN: return V.of(d, false);
			default: return V.of(d);
			}
		}

		V name(Node n) {
			String k = key(n.text);
			if (basic && k.equals(result)) {
				V v = vars.get(k);
				return v == null ? V.str("") : v;
			}
			if (vars.containsKey(k)) {
				V v = vars.get(k);
				if (v.unsure || v.k == null) return v;
				return v.string() ? V.str(v.len) : V.of(v.t);
			}
			switch (k) {
			case "currentdate": case "printdate": return V.of(Type.DATE, now.toLocalDate().atStartOfDay());
			case "currentdatetime": return V.of(Type.DATETIME, now.withNano(0));
			case "currenttime": case "printtime": return V.of(Type.TIME, now.withNano(0));
			default:
			}
			if (n.type.is(Type.Base.STRING)) throw new Unsure();
			return V.of(n.type);
		}

		V binary(Node n) {
			String op = n.op == null ? n.text : n.op;
			op = op == null ? "" : op.toLowerCase(Locale.ROOT);
			if (n.type.is(Type.Base.STRING) && (op.equals("&") || op.equals("+"))) {
				V a = text(exec(n.kid(0))), b = text(exec(n.kid(1)));
				if (a.k instanceof String && b.k instanceof String) return V.str((String) a.k + b.k);
				if (a.len >= UNKNOWN || b.len >= UNKNOWN) return V.str(UNKNOWN);
				return V.str(a.len + b.len - 1);
			}
			V a = exec(n.kid(0)), b = exec(n.kid(1));
			if (n.type.is(Type.Base.STRING)) throw new Unsure();
			return V.of(n.type, a.k != null && b.k != null ? Fold.value(n) : null);
		}

		V subscript(Node n) {
			V b = exec(n.kid(0));
			Node ix = n.kid(1);
			if (!b.t.scalar()) {
				exec(ix);
				Type e = b.t.element();
				if (!e.is(Type.Base.STRING)) return V.of(e);
				if (b.elem < 1) throw new Unsure();
				return V.str(b.elem);
			}
			if (!b.string()) throw new Unsure();
			if (ix.kind == Node.K.RANGE && ix.kid(0) != null && ix.kid(1) != null && "to".equalsIgnoreCase(ix.op == null ? ix.text : ix.op)) {
				V lo = exec(ix.kid(0)), hi = exec(ix.kid(1));
				if (!(lo.k instanceof Double) || !(hi.k instanceof Double)) return V.str(UNKNOWN);
				if (b.k instanceof String) {
					Object f = Fold.value(n);
					if (f instanceof String) return V.str((String) f);
				}
				return V.str(2 * Math.max(0, (int) (double) (Double) hi.k - (int) (double) (Double) lo.k + 1) + 2);
			}
			V i = exec(ix);
			if (b.k instanceof String && i.k instanceof Double) {
				Object f = Fold.value(n);
				if (f instanceof String) return V.str((String) f);
			}
			return V.str(3);
		}

		V ifThen(Node n) {
			V c = exec(n.kid(0));
			if (Boolean.TRUE.equals(c.k)) return exec(n.kid(1));
			if (Boolean.FALSE.equals(c.k)) return n.kid(2) != null ? exec(n.kid(2)) : none(n.type);
			cond++;
			try {
				V a = exec(n.kid(1));
				V b = n.kid(2) != null ? exec(n.kid(2)) : none(n.type);
				return join(a, b, n.type);
			} finally {
				cond--;
			}
		}

		V select(Node n) {
			exec(n.kid(0));
			V out = null;
			boolean dflt = false;
			cond++;
			try {
				for (int i = 1; i < n.kids.size(); i++) {
					Node cs = n.kids.get(i);
					if (cs == null || cs.kind != Node.K.CASE) continue;
					if ("default".equals(cs.op)) dflt = true;
					for (int j = 0; j + 1 < cs.kids.size(); j++) if (cs.kids.get(j) != null && cs.kids.get(j).kind != Node.K.IS) exec(cs.kids.get(j));
					V v = exec(cs.kids.get(cs.kids.size() - 1));
					out = out == null ? v : join(out, v, n.type);
				}
			} finally {
				cond--;
			}
			if (!dflt) {
				V v = none(n.type);
				out = out == null ? v : join(out, v, n.type);
			}
			return out == null ? none(n.type) : out;
		}

		static V none(Type t) { return t.is(Type.Base.STRING) ? V.str("") : V.of(t); }

		static V join(V a, V b, Type t) {
			if (a.unsure || b.unsure) return UNSURE;
			if (a.string() && b.string()) {
				if (a.k != null && a.k.equals(b.k)) return a;
				return V.str(Math.max(a.len, b.len));
			}
			if (t.is(Type.Base.STRING)) {
				if (a.string() && !b.string() && b.t.unknown()) return a;
				if (b.string() && !a.string() && a.t.unknown()) return b;
				throw new Unsure();
			}
			return V.of(t, a.k != null && a.k.equals(b.k) ? a.k : null);
		}

		/** A value made a string as "&amp;" and ToText with no options make it. */
		V text(V v) {
			if (v.string()) return v;
			Type.Base b = v.t.scalar() ? v.t.base : Type.Base.UNKNOWN;
			if (v.k != null) {
				String s = constantText(v, b);
				if (s == null) throw new Unsure();
				return V.str(s);
			}
			switch (b) {
			case NUMBER: return V.str(152);
			case CURRENCY: return V.str(162);
			case DATE: return V.str(122);
			case DATETIME: return V.str(182);
			case TIME: return V.str(62);
			case BOOLEAN: return V.str(30);
			default: throw new Unsure();
			}
		}

		static String constantText(V v, Type.Base b) {
			if (v.k instanceof Boolean) return (Boolean) v.k ? "True" : "False";
			if (v.k instanceof Double && (b == Type.Base.NUMBER || b == Type.Base.CURRENCY)) {
				double d = (Double) v.k;
				if (b == Type.Base.CURRENCY && d < 0) return null;
				String s = number(d, 2, ",", ".");
				return s == null ? null : (b == Type.Base.CURRENCY ? "$" : "") + s;
			}
			if (v.k instanceof LocalDateTime) {
				LocalDateTime t = (LocalDateTime) v.k;
				String date = t.getMonthValue() + "/" + t.getDayOfMonth() + "/" + t.getYear();
				if (b == Type.Base.DATE) return date;
				if (b == Type.Base.DATETIME) return date + " " + format(t, "hh:mm:ss tt");
				if (b == Type.Base.TIME) return format(t, "hh:mm:sstt");
			}
			return null;
		}

		/** A number with d places (half away from zero), the thousands separator and the decimal symbol. */
		static String number(double x, int d, String sep, String dec) {
			if (Double.isNaN(x) || Double.isInfinite(x) || Math.abs(x) > 1e15 || d < 0 || d > 15) return null;
			java.math.BigDecimal v = new java.math.BigDecimal(Double.toString(Math.abs(x))).setScale(d, java.math.RoundingMode.HALF_UP);
			String s = v.toPlainString();
			String whole = d > 0 ? s.substring(0, s.indexOf('.')) : s, frac = d > 0 ? s.substring(s.indexOf('.') + 1) : "";
			StringBuilder w = new StringBuilder();
			for (int i = 0; i < whole.length(); i++) {
				if (i > 0 && (whole.length() - i) % 3 == 0) w.append(sep);
				w.append(whole.charAt(i));
			}
			boolean negative = x < 0 && v.signum() != 0;
			return (negative ? "-" : "") + w + (d > 0 ? dec + frac : "");
		}

		V call(Node n) {
			String f = n.text.toLowerCase(Locale.ROOT);
			List<V> a = new ArrayList<>();
			if (f.equals("iif") && n.kids.size() == 3) {
				V c = exec(n.kid(0));
				V x = exec(n.kid(1)), y = exec(n.kid(2));
				if (Boolean.TRUE.equals(c.k)) return x;
				if (Boolean.FALSE.equals(c.k)) return y;
				return join(x, y, n.type);
			}
			for (Node k : n.kids) a.add(exec(k));
			boolean constant = true;
			for (V x : a) if (x.k == null) constant = false;
			if (!n.type.is(Type.Base.STRING)) {
				if (!n.type.scalar() && n.type.base == Type.Base.STRING) {
					if (f.equals("split") && !a.isEmpty() && a.get(0).string()) return new V(n.type, null, 0, a.get(0).len, false);
					if (f.equals("filter") && !a.isEmpty()) return new V(n.type, null, 0, a.get(0).elem, false);
					return new V(n.type, null, 0, -1, false);
				}
				Object k = constant ? Fold.value(n) : null;
				if (k == null && constant && n.type.is(Type.Base.TIME)) k = LocalDateTime.of(2000, 1, 1, 0, 0);
				return V.of(n.type, k);
			}
			if (constant && !CLOCK_FREE.contains(f)) {
				Object k = Fold.value(n);
				if (k instanceof String) return V.str((String) k);
			}
			int c = a.size();
			V s = c > 0 ? a.get(0) : null;
			switch (f) {
			case "totext": case "cstr": return toText(n, a);
			case "left": case "right": {
				if (c != 2 || !s.string()) throw new Unsure();
				Integer m = whole(a.get(1));
				if (m == null) return V.str(UNKNOWN);
				if (s.k instanceof String) {
					String x = (String) s.k;
					int q = Math.max(0, Math.min(m, x.length()));
					return V.str(f.equals("left") ? x.substring(0, q) : x.substring(x.length() - q));
				}
				return V.str(2 * Math.max(0, m) + 2);
			}
			case "mid": {
				if (c < 2 || c > 3 || !s.string()) throw new Unsure();
				Integer from = whole(a.get(1)), m = c == 3 ? whole(a.get(2)) : null;
				if (from == null || (c == 3 && m == null)) return V.str(UNKNOWN);
				if (c == 3) return V.str(2 * Math.max(0, m) + 2);
				if (s.len >= UNKNOWN) return V.str(UNKNOWN);
				return V.str(2 * Math.max(0, s.len - 1 - from + 1) + 2);
			}
			case "trim": case "ltrim": case "rtrim": case "ucase": case "lcase": case "uppercase": case "lowercase":
			case "propercase": case "strreverse":
				if (c != 1 || !s.string()) throw new Unsure();
				return V.str(s.len);
			case "replace": {
				if (c < 3 || c > 6 || !s.string() || !a.get(1).string() || !a.get(2).string()) throw new Unsure();
				if (s.len >= UNKNOWN) return V.str(UNKNOWN);
				long cs = s.len - 1, cf = a.get(1).len - 1, cr = a.get(2).len - 1;
				long n2 = cr > cf && cf > 0 ? cs * cr / cf : cs;
				return V.str((int) Math.min(UNKNOWN, n2 + 1));
			}
			case "replicatestring": {
				if (c != 2 || !s.string()) throw new Unsure();
				Integer m = whole(a.get(1));
				if (m == null || s.len >= UNKNOWN) return V.str(UNKNOWN);
				return V.str((int) Math.min(UNKNOWN, (long) (s.len - 1) * Math.max(0, m) + 1));
			}
			case "space": return V.str(UNKNOWN);
			case "chr": case "chrw":
				if (c != 1) throw new Unsure();
				return s.k instanceof Double ? V.str(1 + 1) : V.str(3);
			case "monthname": case "weekdayname": {
				if (constant) {
					String x = names(f, a);
					if (x != null) return V.str(x);
				}
				return V.str(50);
			}
			case "towords": return V.str(700);
			case "groupname": {
				if (c < 1 || c > 2 || n.kid(0).kind != Node.K.FIELD) throw new Unsure();
				int l = env.groupName(n.kid(0).text);
				if (l == -2) throw new Unsure();
				return V.str(l < 0 ? UNKNOWN : l);
			}
			case "join": return V.str(UNKNOWN);
			default: throw new Unsure();
			}
		}

		/** Functions Fold leaves alone or works out differently from the SDK. */
		static final Set<String> CLOCK_FREE = new HashSet<>(java.util.Arrays.asList("totext", "cstr", "towords", "chr", "chrw"));

		static String names(String f, List<V> a) {
			if (!(a.get(0).k instanceof Double)) return null;
			int i = (int) (double) (Double) a.get(0).k;
			boolean abbr = a.size() > 1 && Boolean.TRUE.equals(a.get(1).k);
			if (a.size() > (f.equals("monthname") ? 2 : 2)) return null;
			if (f.equals("monthname")) {
				if (i < 1 || i > 12) return null;
				String m = java.time.Month.of(i).getDisplayName(abbr ? java.time.format.TextStyle.SHORT : java.time.format.TextStyle.FULL, Locale.US);
				return m;
			}
			if (i < 1 || i > 7) return null;
			java.time.DayOfWeek d = java.time.DayOfWeek.SUNDAY.plus(i - 1);
			return d.getDisplayName(abbr ? java.time.format.TextStyle.SHORT : java.time.format.TextStyle.FULL, Locale.US);
		}

		static Integer whole(V v) {
			if (!(v.k instanceof Double)) return null;
			double d = (Double) v.k;
			return (int) (Math.signum(d) * Math.floor(Math.abs(d) + 0.5));
		}

		V toText(Node n, List<V> a) {
			int c = a.size();
			if (c == 0) throw new Unsure();
			V x = a.get(0);
			Type.Base b = x.t.scalar() ? x.t.base : Type.Base.UNKNOWN;
			switch (b) {
			case STRING:
				if (c != 1) throw new Unsure();
				return x;
			case BOOLEAN:
				if (c == 1) return text(x);
				return V.str(UNKNOWN);
			case NUMBER: case CURRENCY: {
				int cur = b == Type.Base.CURRENCY ? 5 : 0;
				if (c == 1) return text(x);
				if (a.get(1).string()) {
					if (c != 2) throw new Unsure();
					if (!(a.get(1).k instanceof String)) return V.str(2 * (75 + cur) + 2);
					if (x.k != null || cur > 0) throw new Unsure();
					String fmt = (String) a.get(1).k;
					int commas = 0;
					for (char ch : fmt.toCharArray()) if (ch == ',') commas++;
					return V.str(2 * (fmt.length() + (fmt.indexOf('.') >= 0 ? 21 : 40) + 5 * commas) + 2);
				}
				if (c > 4) return V.str(UNKNOWN);
				Integer d = whole(a.get(1));
				String sep = c >= 3 ? (String) a.get(2).k : ",", dec = c >= 4 ? (String) a.get(3).k : ".";
				if (x.k instanceof Double && d != null && sep != null && dec != null && cur == 0) {
					String s = number((Double) x.k, d, sep, dec);
					if (s == null) throw new Unsure();
					return V.str(s);
				}
				if (x.k != null) throw new Unsure();
				int places = d == null ? 10 : Math.max(0, d);
				int sepLen = c >= 3 ? (a.get(2).k instanceof String ? ((String) a.get(2).k).length() : 5) : 5;
				int decLen = c >= 4 ? (a.get(3).k instanceof String ? ((String) a.get(3).k).length() : 15) : 15;
				return V.str(2 * (25 + places + 5 * sepLen + decLen + cur) + 2);
			}
			case DATE: case DATETIME: case TIME: {
				if (c == 1) return text(x);
				if (c != 2 || !a.get(1).string()) throw new Unsure();
				if (!(a.get(1).k instanceof String)) return text(V.of(x.t));
				if (x.k != null) {
					String s = clock(x, (String) a.get(1).k);
					if (s == null) throw new Unsure();
					return V.str(s);
				}
				int w = width((String) a.get(1).k);
				if (w == -2) throw new Unsure();
				return V.str(w < 0 ? UNKNOWN : 2 * w + 2);
			}
			default: throw new Unsure();
			}
		}

		/** A constant date or time in a format (one-letter day, hour, minute and second numbers have two digits). */
		String clock(V x, String fmt) {
			return x.k instanceof LocalDateTime ? format((LocalDateTime) x.k, fmt) : null;
		}

		static String format(LocalDateTime t, String fmt) {
			StringBuilder o = new StringBuilder();
			int h12 = t.getHour() % 12 == 0 ? 12 : t.getHour() % 12;
			for (int i = 0; i < fmt.length();) {
				char ch = fmt.charAt(i);
				if (ch == '\'' || ch == '"') {
					int e = fmt.indexOf(ch, i + 1);
					if (e < 0) return null;
					o.append(fmt, i + 1, e);
					i = e + 1;
					continue;
				}
				int j = i;
				while (j < fmt.length() && fmt.charAt(j) == ch) j++;
				int run = j - i;
				switch (ch + ":" + run) {
				case "y:4": o.append(t.getYear()); break;
				case "y:2": o.append(String.format("%02d", t.getYear() % 100)); break;
				case "M:4": o.append(t.getMonth().getDisplayName(java.time.format.TextStyle.FULL, Locale.US)); break;
				case "M:3": o.append(t.getMonth().getDisplayName(java.time.format.TextStyle.SHORT, Locale.US)); break;
				case "M:2": o.append(String.format("%02d", t.getMonthValue())); break;
				case "M:1": o.append(t.getMonthValue()); break;
				case "d:4": o.append(t.getDayOfWeek().getDisplayName(java.time.format.TextStyle.FULL, Locale.US)); break;
				case "d:3": o.append(t.getDayOfWeek().getDisplayName(java.time.format.TextStyle.SHORT, Locale.US)); break;
				case "d:2": case "d:1": o.append(String.format("%02d", t.getDayOfMonth())); break;
				case "h:2": case "h:1": o.append(String.format("%02d", h12)); break;
				case "H:2": case "H:1": o.append(String.format("%02d", t.getHour())); break;
				case "m:2": case "m:1": o.append(String.format("%02d", t.getMinute())); break;
				case "s:2": case "s:1": o.append(String.format("%02d", t.getSecond())); break;
				case "t:2": o.append(t.getHour() < 12 ? "AM" : "PM"); break;
				default:
					if ("yMdhHmst".indexOf(ch) >= 0) return null;
					o.append(fmt, i, j);
				}
				i = j;
			}
			return o.toString();
		}

		/**
		 * A date format's width: day, month, year, hour, minute and second numbers 2 (a 4-digit year 4), the month's name
		 * 25 and its short name 11, the day's name 14 and its short name 18, AM/PM 10, a quoted or other character 1 each;
		 * -1 for a run the SDK rejects (y, yyy, five or more), -2 for one not measured.
		 */
		static int width(String f) {
			int w = 0;
			for (int i = 0; i < f.length();) {
				char ch = f.charAt(i);
				if (ch == '\'' || ch == '"') {
					int e = f.indexOf(ch, i + 1);
					if (e < 0) return -2;
					w += e - i - 1;
					i = e + 1;
					continue;
				}
				int j = i;
				while (j < f.length() && f.charAt(j) == ch) j++;
				int run = j - i;
				switch (ch) {
				case 'd':
					if (run <= 2) w += 2;
					else if (run == 3) w += 18;
					else if (run == 4) w += 14;
					else return -1;
					break;
				case 'M':
					if (run <= 2) w += 2;
					else if (run == 3) w += 11;
					else if (run == 4) w += 25;
					else return -1;
					break;
				case 'y':
					if (run == 2) w += 2;
					else if (run == 4) w += 4;
					else return -1;
					break;
				case 'h': case 'H': case 'm': case 's':
					if (run > 2) return -2;
					w += 2;
					break;
				case 't':
					if (run == 1) w += 1;
					else if (run == 2) w += 10;
					else return -2;
					break;
				default:
					w += run;
				}
				i = j;
			}
			return w;
		}
	}
}
