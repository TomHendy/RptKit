package rptkit.core.formula;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Works out the values of the constant parts of a formula, as the runtime does when it compiles
 * one, and finds the values it cannot work with.
 *
 * A value is a Double, a String, a Boolean, a LocalDateTime or a List of values (an array
 * literal); null when it is not known before the report runs (fields, variables, the current
 * date) or when this class does not work it out. Only pure functions with plain results are
 * worked out; anything else is left unknown, so an unknown value never causes an error.
 *
 * Measured on the runtime:
 * <ul>
 * <li>a constant string that ToNumber, CDbl or CCur cannot read is "The string is non-numeric";
 * one that CDate, CTime, DateValue and the like cannot read is "Bad date-time string"; a number
 * format ToText or CStr cannot use, given a constant number, is "Bad number format string";</li>
 * <li>these are found while the runtime works out values, which it does not do in the Then part
 * of an If whose condition is not known (nor is false), nor in the Else part of one whose
 * condition is true, nor right of an And whose left is false or an Or whose left is true. It does
 * in Select cases, IIF arguments, loops and assignments;</li>
 * <li>a number times a constant 0 is 0, though the number is not known;</li>
 * <li>Mod rounds its operands to whole numbers (half away from zero) first.</li>
 * </ul>
 */
final class Fold {

    /** A value the runtime cannot work with: stops the check at the first. */
    static final class Failure extends RuntimeException {
        final Node at;

        Failure(String message, Node at) {
            super(message, null, false, false);
            this.at = at;
        }
    }

    private static final Pattern YMD = Pattern.compile(
            "\\s*(\\d{4})[-/.](\\d{1,2})[-/.](\\d{1,2})(?:\\s+(\\d{1,2}):(\\d{1,2})(?::(\\d{1,2}))?)?\\s*");
    private static final Pattern VAL = Pattern.compile("\\s*[-+]?(\\d+\\.?\\d*|\\.\\d+)");

    private Fold() {
    }

    /** The value of an expression as a number, or null. */
    static Double number(Node n) {
        Object v = value(n);
        return v instanceof Double ? (Double) v : null;
    }

    /** The value of an expression or statements, or null; throws Failure for a value the runtime
     *  cannot work with. */
    static Object value(Node n) {
        if (n == null) return null;
        switch (n.kind) {
            case NUMBER:
                return parseNumber(n.text);
            case CURRENCY:
                return parseNumber(n.text.startsWith("$") ? n.text.substring(1) : n.text);
            case STRING:
                return n.text;
            case BOOL:
                return "true".equals(n.text);
            case DATE:
                return date(n.text);
            case BLOCK: {
                Object last = null;
                for (Node k : n.kids) last = value(k);
                return n.kids.size() == 1 && "(".equals(n.text) ? last : null;
            }
            case ARRAY: {
                List<Object> l = new ArrayList<>();
                for (Node k : n.kids) l.add(value(k));
                return l;
            }
            case UNARY:
                return unary(n.op, value(n.kid(0)));
            case BINARY:
                return binary(n);
            case SUBSCRIPT:
                return subscript(value(n.kid(0)), value(n.kid(1)));
            case IF: {
                Object c = value(n.kid(0));
                if (Boolean.TRUE.equals(c)) return value(n.kid(1));
                Object e = value(n.kid(2));
                return Boolean.FALSE.equals(c) ? e : null;
            }
            case CALL:
                return call(n);
            default:
                for (Node k : n.kids) value(k);
                return null;
        }
    }

    private static Double parseNumber(String s) {
        try {
            return Double.valueOf(s.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static LocalDateTime date(String s) {
        Matcher m = YMD.matcher(s);
        if (!m.matches()) return null;
        try {
            return LocalDateTime.of(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)),
                    Integer.parseInt(m.group(3)), m.group(4) == null ? 0 : Integer.parseInt(m.group(4)),
                    m.group(5) == null ? 0 : Integer.parseInt(m.group(5)),
                    m.group(6) == null ? 0 : Integer.parseInt(m.group(6)));
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static Object unary(String op, Object v) {
        if (op.equals("not")) return v instanceof Boolean ? !(Boolean) v : null;
        if (!(v instanceof Double)) return null;
        return op.equals("-") ? -(Double) v : v;
    }

    private static Object binary(Node n) {
        String op = n.op;
        Object a = value(n.kid(0));
        if ((op.equals("and") && Boolean.FALSE.equals(a)) || (op.equals("or") && Boolean.TRUE.equals(a))) return a;
        Object b = value(n.kid(1));
        if (op.equals("*") && (Double.valueOf(0).equals(a) || Double.valueOf(0).equals(b))) return 0.0;
        if (a instanceof String && b instanceof String && (op.equals("+") || op.equals("&"))) return (String) a + b;
        if (op.equals("&")) {
            String x = text(a, n.kid(0)), y = text(b, n.kid(1));
            return x != null && y != null ? x + y : null;
        }
        if (a instanceof String && b instanceof String && (op.equals("=") || op.equals("<>"))) {
            // equal strings are equal; strings that differ only in case are left unknown
            String x = (String) a, y = (String) b;
            if (!x.equals(y) && x.equalsIgnoreCase(y)) return null;
            return op.equals("=") == x.equals(y);
        }
        if (op.equals("-") && a instanceof LocalDateTime && b instanceof LocalDateTime)
            return java.time.Duration.between((LocalDateTime) b, (LocalDateTime) a).getSeconds() / 86400.0;
        if (a instanceof Boolean && b instanceof Boolean) {
            boolean x = (Boolean) a, y = (Boolean) b;
            switch (op) {
                case "and": return x && y;
                case "or": return x || y;
                case "xor": return x != y;
                default: return null;
            }
        }
        if (!(a instanceof Double) || !(b instanceof Double)) return null;
        double x = (Double) a, y = (Double) b;
        switch (op) {
            case "+": return x + y;
            case "-": return x - y;
            case "*": return x * y;
            case "/": return y == 0 ? null : x / y;
            case "\\": return y == 0 ? null : (double) (long) (x / y);
            case "mod": {
                // the operands are rounded to whole numbers first: 0.5 mod 4 is 1, -3.25 mod 4 is -3
                double p = Math.signum(x) * Math.floor(Math.abs(x) + 0.5), q = Math.signum(y) * Math.floor(Math.abs(y) + 0.5);
                return q == 0 ? null : p % q;
            }
            case "%": return y == 0 ? null : x / y * 100;
            case "^": return Math.pow(x, y);
            case "=": return x == y;
            case "<>": return x != y;
            case "<": return x < y;
            case ">": return x > y;
            case "<=": return x <= y;
            case ">=": return x >= y;
            default: return null;
        }
    }

    /** A value as & joins it to a string: a number as ToText gives it ("1,234.50"), a boolean as
     *  True or False; null for what is not worked out. */
    private static String text(Object v, Node at) {
        if (v instanceof String) return (String) v;
        if (v instanceof Boolean) return (Boolean) v ? "True" : "False";
        if (v instanceof Double) {
            double d = (Double) v;
            if (Double.isNaN(d) || Double.isInfinite(d) || Math.abs(d) > 1e15) return null;
            // measured: "x" & 1000 is "x1,000.00", "x" & -1 is "x-1.00", "x" & $1 is "x$1.00"
            boolean currency = at != null && at.type.is(Type.Base.CURRENCY);
            if (currency && d < 0) return null;
            return (currency ? "$" : "") + String.format(Locale.ROOT, "%,.2f", d);
        }
        return null;
    }

    /** A constant string's or array's element: the subscript rounded half away from zero, from the
     *  end when below 0; past a string's end gives "". Null where the runtime would object. */
    private static Object subscript(Object t, Object i) {
        if (!(i instanceof Double)) return null;
        double d = (Double) i;
        long r = (long) (Math.signum(d) * Math.floor(Math.abs(d) + 0.5));
        if (t instanceof String) {
            String s = (String) t;
            if (r == 0 || r < -s.length()) return null;
            if (r > s.length()) return "";
            int at = r > 0 ? (int) r - 1 : s.length() + (int) r;
            return s.substring(at, at + 1);
        }
        if (t instanceof List) {
            List<?> l = (List<?>) t;
            if (r >= 1 && r <= l.size()) return l.get((int) r - 1);
            if (r <= -1 && r >= -l.size()) return l.get(l.size() + (int) r);
        }
        return null;
    }

    /** Functions that read a date or time from a string. */
    private static final java.util.Set<String> DATE_STRINGS = new java.util.HashSet<>(java.util.Arrays.asList(
            "cdate", "cdatetime", "ctime", "date", "datetime", "time", "datevalue", "datetimevalue", "timevalue",
            "dtstotimefield", "dtstoseconds"));

    private static Object call(Node n) {
        List<Object> v = new ArrayList<>();
        for (Node k : n.kids) v.add(value(k));
        String f = n.text.toLowerCase(Locale.ROOT);
        int c = v.size();
        Object a = c > 0 ? v.get(0) : null, b = c > 1 ? v.get(1) : null;
        Double x = a instanceof Double ? (Double) a : null, y = b instanceof Double ? (Double) b : null;
        String s = a instanceof String ? (String) a : null;
        switch (f) {
            case "tonumber": case "cdbl": case "ccur":
                if (c != 1) return null;
                if (s != null) {
                    if (!numeric(s)) throw new Failure("The string is non-numeric.", n.kid(0));
                    return parseNumber(s.trim().replace(",", "").replace("$", ""));
                }
                return x;
            case "val": {
                if (c != 1 || s == null) return null;
                Matcher m = VAL.matcher(s);
                return m.lookingAt() ? Double.valueOf(m.group().trim()) : 0.0;
            }
            case "totext": case "cstr":
                if (c == 2 && x != null && b instanceof String && !numberFormat((String) b))
                    throw new Failure("Bad number format string.", n.kid(1));
                if (c == 1 && a instanceof Boolean) return (Boolean) a ? "True" : "False";
                if (c == 1 && s != null) return s;
                return null;
            case "iif":
                if (c == 3 && a instanceof Boolean) return (Boolean) a ? b : v.get(2);
                return null;
            case "abs": return c == 1 && x != null ? Math.abs(x) : null;
            case "sgn": return c == 1 && x != null ? Math.signum(x) : null;
            case "int": return c == 1 && x != null ? Math.floor(x) : null;
            case "fix": case "truncate":
                if (x == null || c > 2 || (c == 2 && y == null)) return null;
                return places(x, c == 2 ? y : 0, "truncate");
            case "round":
                if (x == null || c > 2 || (c == 2 && y == null)) return null;
                return places(x, c == 2 ? y : 0, "round");
            case "ceiling": return c == 1 && x != null ? Math.ceil(x) : null;
            case "floor": return c == 1 && x != null ? Math.floor(x) : null;
            case "remainder": return c == 2 && x != null && y != null && y != 0 ? Math.IEEEremainder(x, y) : null;
            case "sqr": return c == 1 && x != null && x >= 0 ? Math.sqrt(x) : null;
            case "exp": return c == 1 && x != null ? Math.exp(x) : null;
            case "length": case "len": return c == 1 && s != null ? (double) s.length() : null;
            case "instr":
                if (c != 2 || s == null || !(b instanceof String) || ((String) b).isEmpty()) return null;
                return (double) (s.indexOf((String) b) + 1);
            case "asc": return c == 1 && s != null && !s.isEmpty() ? (double) s.charAt(0) : null;
            case "minimum": case "maximum": case "sum": case "count": {
                List<Double> l = numbers(a);
                if (c != 1 || l == null || l.isEmpty()) return null;
                double r = f.equals("count") ? l.size() : f.equals("sum") ? 0 : l.get(0);
                if (!f.equals("count"))
                    for (int i = f.equals("sum") ? 0 : 1; i < l.size(); i++)
                        r = f.equals("sum") ? r + l.get(i) : f.equals("minimum") ? Math.min(r, l.get(i)) : Math.max(r, l.get(i));
                return r;
            }
            case "datediff": {
                if (c != 3 || s == null || !(b instanceof LocalDateTime) || !(v.get(2) instanceof LocalDateTime)) return null;
                LocalDateTime d1 = (LocalDateTime) b, d2 = (LocalDateTime) v.get(2);
                switch (s.toLowerCase(Locale.ROOT)) {
                    case "yyyy": return (double) (d2.getYear() - d1.getYear());
                    case "m": return (double) ((d2.getYear() - d1.getYear()) * 12 + d2.getMonthValue() - d1.getMonthValue());
                    case "d": case "y":
                        return (double) java.time.temporal.ChronoUnit.DAYS.between(d1.toLocalDate(), d2.toLocalDate());
                    default: return null;
                }
            }
            case "datepart": {
                if (c != 2 || s == null || !(b instanceof LocalDateTime)) return null;
                LocalDateTime d = (LocalDateTime) b;
                switch (s.toLowerCase(Locale.ROOT)) {
                    case "yyyy": return (double) d.getYear();
                    case "q": return (double) ((d.getMonthValue() + 2) / 3);
                    case "m": return (double) d.getMonthValue();
                    case "d": return (double) d.getDayOfMonth();
                    case "h": return (double) d.getHour();
                    case "n": return (double) d.getMinute();
                    case "s": return (double) d.getSecond();
                    default: return null;
                }
            }
            case "ubound": return c == 1 && a instanceof List ? (double) ((List<?>) a).size() : null;
            case "makearray": case "array": {
                // MakeArray(1, 2) and Basic's Array(1, 2): an array of the values (not of arrays)
                for (Object o : v) if (o instanceof List) return null;
                return c == 0 ? null : v;
            }
            case "split":
                if (c != 2 || s == null || !(b instanceof String) || ((String) b).isEmpty()) return null;
                return new ArrayList<Object>(java.util.Arrays.asList(s.split(Pattern.quote((String) b), -1)));
            case "year": case "month": case "day": case "hour": case "minute": case "second": {
                if (c != 1 || !(a instanceof LocalDateTime)) return null;
                LocalDateTime d = (LocalDateTime) a;
                switch (f) {
                    case "year": return (double) d.getYear();
                    case "month": return (double) d.getMonthValue();
                    case "day": return (double) d.getDayOfMonth();
                    case "hour": return (double) d.getHour();
                    case "minute": return (double) d.getMinute();
                    default: return (double) d.getSecond();
                }
            }
            case "replace":
                if (c != 3 || s == null || !(b instanceof String) || ((String) b).isEmpty() || !(v.get(2) instanceof String))
                    return null;
                return s.replace((String) b, (String) v.get(2));
            case "ucase": case "uppercase": return c == 1 && s != null ? s.toUpperCase(Locale.ROOT) : null;
            case "lcase": case "lowercase": return c == 1 && s != null ? s.toLowerCase(Locale.ROOT) : null;
            case "trim": return c == 1 && s != null ? s.trim() : null;
            case "ltrim": return c == 1 && s != null ? s.replaceAll("^\\s+", "") : null;
            case "rtrim": return c == 1 && s != null ? s.replaceAll("\\s+$", "") : null;
            case "strreverse": return c == 1 && s != null ? new StringBuilder(s).reverse().toString() : null;
            case "propercase": return c == 1 && s != null ? proper(s) : null;
            case "left": case "right": {
                if (c != 2 || s == null || y == null || y < 0) return null;
                int k = (int) Math.min(s.length(), (long) (double) y);
                return f.equals("left") ? s.substring(0, k) : s.substring(s.length() - k);
            }
            case "mid": {
                if (s == null || y == null || y < 1 || c < 2 || c > 3) return null;
                int st = (int) Math.min(s.length() + 1, (long) (double) y) - 1;
                if (c == 2) return s.substring(st);
                Object l = v.get(2);
                if (!(l instanceof Double) || (Double) l < 1) return null;
                return s.substring(st, (int) Math.min(s.length(), st + (long) (double) (Double) l));
            }
            case "chr": return c == 1 && x != null && x >= 32 && x < 127 ? String.valueOf((char) (int) (double) x) : null;
            case "space": return c == 1 && x != null && x >= 0 && x <= 1000 ? repeat(" ", (int) (double) x) : null;
            case "replicatestring":
                return c == 2 && s != null && y != null && y >= 0 && y <= 1000 ? repeat(s, (int) (double) y) : null;
            case "date": case "cdate": case "datetime": case "cdatetime": case "ctime":
                if (c == 1 && a instanceof LocalDateTime) {
                    LocalDateTime d = (LocalDateTime) a;
                    return f.equals("date") || f.equals("cdate") ? d.toLocalDate().atStartOfDay() : d;
                }
                if (c == 1 && s != null) dateString(s, n.kid(0));
                if ((c == 3 || c == 6) && !f.equals("ctime")) {
                    try {
                        int[] p = new int[6];
                        for (int i = 0; i < c; i++) {
                            if (!(v.get(i) instanceof Double)) return null;
                            p[i] = (int) Math.floor((Double) v.get(i));
                        }
                        return LocalDateTime.of(p[0], p[1], p[2], p[3], p[4], p[5]);
                    } catch (RuntimeException e) {
                        return null;
                    }
                }
                return null;
            default:
                if (DATE_STRINGS.contains(f) && c == 1 && s != null) dateString(s, n.kid(0));
                return null;
        }
    }

    private static void dateString(String s, Node at) {
        // measured: Time("11.00") and Time("1.5") are read; Time("11,000.00") is not
        if (s.trim().matches("\\d+(\\.\\d+)?")) return;
        if (!s.isEmpty() && DateLiteral.type(s) == null) throw new Failure("Bad date-time string.", at);
    }

    private static List<Double> numbers(Object a) {
        if (!(a instanceof List)) return null;
        List<Double> l = new ArrayList<>();
        for (Object o : (List<?>) a) {
            if (!(o instanceof Double)) return null;
            l.add((Double) o);
        }
        return l;
    }

    private static Double places(double x, double n, String how) {
        if (n != Math.floor(n) || n < -15 || n > 15) return null;
        java.math.BigDecimal d = new java.math.BigDecimal(Double.toString(x));
        return d.setScale((int) n, how.equals("round") ? java.math.RoundingMode.HALF_UP : java.math.RoundingMode.DOWN)
                .doubleValue();
    }

    private static String proper(String s) {
        StringBuilder b = new StringBuilder();
        boolean start = true;
        for (char ch : s.toCharArray()) {
            b.append(start ? Character.toUpperCase(ch) : Character.toLowerCase(ch));
            start = !Character.isLetterOrDigit(ch);
        }
        return b.toString();
    }

    private static String repeat(String s, int n) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < n; i++) b.append(s);
        return b.toString();
    }

    /** Whether ToNumber reads a string: a number, with commas and a $ allowed. */
    static boolean numeric(String s) {
        // measured: ToNumber("1-1.00") is read; how a minus inside is read is not known, so such a
        // string is taken as numeric
        if (s.trim().indexOf('-', 1) > 0) return true;
        String t = s.trim().replace(",", "");
        if (t.startsWith("$")) t = t.substring(1);
        try {
            Double.parseDouble(t);
            return !t.isEmpty();
        } catch (NumberFormatException e) {
            return false;
        }
    }

    /** Whether a number format string (ToText(x, "#,##0.00")) is one the runtime reads: only the
     *  characters # 0 . and comma, with at least one # or 0. Measured: "0", "#" and "#.00" are read;
     *  "", " ", "%", "0%", "$#", "(#)", "0.00E+00", "'x'0", "-", "." and letters are not. */
    static boolean numberFormat(String f) {
        boolean digit = false;
        for (char c : f.toCharArray()) {
            if (c == '#' || c == '0') digit = true;
            else if (c != '.' && c != ',') return false;
        }
        return digit;
    }
}
