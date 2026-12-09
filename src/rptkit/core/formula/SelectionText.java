package rptkit.core.formula;

/**
 * A record selection written again the way the runtime writes it when a subreport link adds or takes away a clause
 * (it rebuilds the formula from its parse tree and prints it in its own layout, without comments). Learned from the
 * oracle with one link per probe on 40 selection texts (w3/data/cases/sel_probe.jsonl):
 *   - the selection is a chain of clauses joined by " and" and a new line; a clause that is itself an And or an Or
 *     is put in parentheses, its own lines indented one space per level ("(a or\r\n b) and\r\nc");
 *   - parentheses in the text go; the runtime adds its own: around a function call, a string concatenation (written
 *     with +) or a string array on the right of a comparison, around both ends of a range of calls, around an
 *     arithmetic right operand that is itself arithmetic ("1 - (3 * {x})"), and after Not around a comparison;
 *   - calls are "name (a, b)" with the name as written (IsNull as isNull), StartsWith as startsWith, True and False
 *     capitalised, numbers without trailing zeros, strings in double quotes unless they hold one;
 *   - If-Then-Else is written on three lines, unparenthesised.
 *   - a date literal (#2020-01-01#) is a date-time without leading zeros (#2020-1-1 0:0:0#).
 * Anything else (Basic syntax, variables, statements, other literals, ...) gives null: the caller then leaves the
 * edit to the runtime.
 */
public final class SelectionText {
    private SelectionText() {}

    static final class Unsupported extends RuntimeException {
        Unsupported() { super(null, null, false, false); }
    }

    /** The parse tree's single expression, or null when the text is empty or not one expression. */
    static Node expression(String text) {
        if (text == null || text.trim().isEmpty()) return null;
        Node b = CrystalParser.of(text).formula(false);
        if (b.kids.size() != 1) throw new Unsupported();
        return b.kids.get(0);
    }

    /**
     * The text of "old and clause" as the runtime writes it, or the clause alone when old is empty; null when the
     * runtime's layout of old is not known. Throws ParseError when old does not parse.
     */
    public static String withClause(String old, String clause) {
        try {
            Node c = expression(clause);
            Node o = expression(old);
            if (o == null) return print(c, 0);
            Node and = new Node(Node.K.BINARY, 0, 0);
            and.op = "and";
            and.kids.add(o);
            and.kids.add(c);
            return print(and, 0);
        } catch (Unsupported x) {
            return null;
        }
    }

    /** The runtime's layout of a text (null when not known; "" for an empty text). */
    public static String canonical(String text) {
        try {
            Node o = expression(text);
            return o == null ? "" : print(o, 0);
        } catch (Unsupported x) {
            return null;
        }
    }

    /** The clauses of the top And chain, each in the runtime's layout (null when not known). */
    public static java.util.List<String> clauses(String text) {
        try {
            java.util.List<String> out = new java.util.ArrayList<>();
            Node o = expression(text);
            if (o == null) return out;
            java.util.List<Node> ns = new java.util.ArrayList<>();
            chain(o, ns);
            for (Node n : ns) out.add(operand(n, 0));
            return out;
        } catch (Unsupported x) {
            return null;
        }
    }

    /** Joins clauses (as clauses() gives them) into one selection. */
    public static String join(java.util.List<String> clauses) {
        return String.join(" and\r\n", clauses);
    }

    static void chain(Node n, java.util.List<Node> out) {
        n = strip(n);
        if (isOp(n, "and")) {
            chain(n.kid(0), out);
            out.add(n.kid(1));
        } else out.add(n);
    }

    static Node strip(Node n) {
        while (n != null && n.kind == Node.K.BLOCK && "(".equals(n.text)) {
            if (n.kids.size() != 1) throw new Unsupported();
            n = n.kids.get(0);
        }
        return n;
    }

    static boolean isOp(Node n, String op) {
        return n != null && n.kind == Node.K.BINARY && op.equals(n.op);
    }

    static boolean isBool(Node n) {
        return isOp(n, "and") || isOp(n, "or");
    }

    static String indent(int depth) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < depth; i++) b.append(' ');
        return b.toString();
    }

    /** An And/Or chain at a depth: its left side continues the chain when it has the same operator. */
    static String bool(Node n, int depth) {
        Node l = strip(n.kid(0)), r = strip(n.kid(1));
        String ls = isOp(l, n.op) ? bool(l, depth) : operand(l, depth);
        return ls + " " + n.op + "\r\n" + indent(depth) + operand(r, depth);
    }

    /** A clause of a chain: an And or Or in parentheses one level deeper, anything else as an expression. */
    static String operand(Node n, int depth) {
        n = strip(n);
        if (isBool(n)) return "(" + bool(n, depth + 1) + ")";
        return expr(n, depth);
    }

    static String print(Node n, int depth) {
        n = strip(n);
        if (isBool(n)) return bool(n, depth);
        return expr(n, depth);
    }

    static final java.util.Set<String> COMPARE = new java.util.HashSet<>(java.util.Arrays.asList("=", "<>", "<", ">", "<=", ">=", "in", "like", "startswith"));
    static final java.util.Set<String> ARITH = new java.util.HashSet<>(java.util.Arrays.asList("+", "-", "*", "/", "mod", "\\", "%", "^"));

    static String expr(Node n, int depth) {
        n = strip(n);
        switch (n.kind) {
        case FIELD:
            return n.text;
        case NAME:
            return n.text;
        case NUMBER:
            return number(n.text);
        case STRING:
            return string(n.text);
        case BOOL:
            return n.text.equals("true") ? "True" : "False";
        case DATE:
            return date(n.text);
        case CALL: {
            StringBuilder b = new StringBuilder(n.text.equalsIgnoreCase("isnull") ? "isNull" : n.text).append(" (");
            for (int i = 0; i < n.kids.size(); i++) {
                if (i > 0) b.append(", ");
                b.append(expr(n.kids.get(i), depth));
            }
            return b.append(')').toString();
        }
        case ARRAY: {
            StringBuilder b = new StringBuilder("[");
            for (int i = 0; i < n.kids.size(); i++) {
                if (i > 0) b.append(", ");
                Node k = strip(n.kids.get(i));
                if (k.kind != Node.K.NUMBER && k.kind != Node.K.STRING) throw new Unsupported();
                b.append(expr(k, depth));
            }
            return b.append(']').toString();
        }
        case UNARY: {
            Node k = strip(n.kid(0));
            if ("not".equals(n.op)) {
                if (k.kind == Node.K.BINARY) return "not (" + print(k, depth) + ")";
                return "not " + expr(k, depth);
            }
            if ("-".equals(n.op) && (k.kind == Node.K.NUMBER || k.kind == Node.K.FIELD || k.kind == Node.K.NAME)) return "-" + expr(k, depth);
            throw new Unsupported();
        }
        case RANGE: {
            if (!"to".equals(n.op) || n.kid(0) == null) throw new Unsupported();
            return side(n.kid(0), depth) + " to " + side(n.kid(1), depth);
        }
        case IF: {
            if (depth != 0 || n.kids.size() != 3) throw new Unsupported();
            // a branch's own lines are indented by its keyword ("else " is 5: oracle vs sel8)
            return "if " + print(n.kid(0), depth + 3) + "\r\nthen " + print(n.kid(1), depth + 5) + "\r\nelse " + print(n.kid(2), depth + 5);
        }
        case BINARY: {
            String op = n.op;
            Node l = strip(n.kid(0)), r = strip(n.kid(1));
            if (COMPARE.contains(op)) {
                String o = op.equals("startswith") ? "startsWith" : op;
                return expr(l, depth) + " " + o + " " + right(r, depth);
            }
            if (op.equals("&")) return "(" + expr(l, depth) + " + " + expr(r, depth) + ")";
            if (ARITH.contains(op)) {
                String rs = r.kind == Node.K.BINARY ? "(" + expr(r, depth) + ")" : side(r, depth);
                return expr(l, depth) + " " + op + " " + rs;
            }
            throw new Unsupported();
        }
        default:
            throw new Unsupported();
        }
    }

    /** A comparison's right side: calls, string arrays and concatenations in parentheses. */
    static String right(Node r, int depth) {
        r = strip(r);
        if (r.kind == Node.K.CALL) return "(" + expr(r, depth) + ")";
        if (r.kind == Node.K.ARRAY && !r.kids.isEmpty() && strip(r.kids.get(0)).kind == Node.K.STRING) return "(" + expr(r, depth) + ")";
        if (r.kind == Node.K.BINARY && !ARITH.contains(r.op) && !r.op.equals("&")) throw new Unsupported();
        return expr(r, depth);
    }

    /** An end of a range or an arithmetic right side: a call in parentheses. */
    static String side(Node r, int depth) {
        r = strip(r);
        if (r.kind == Node.K.CALL) return "(" + expr(r, depth) + ")";
        return expr(r, depth);
    }

    static String number(String t) {
        if (t.indexOf('.') < 0) return t;
        String s = t;
        while (s.endsWith("0")) s = s.substring(0, s.length() - 1);
        if (s.endsWith(".")) s = s.substring(0, s.length() - 1);
        if (s.isEmpty() || s.startsWith(".")) s = "0" + s;
        return s;
    }

    /** A date literal as a date-time without leading zeros: #2020-01-01# is #2020-1-1 0:0:0# (oracle: vs sel5). */
    static String date(String t) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\s*(\\d{4})-(\\d{1,2})-(\\d{1,2})(?:\\s+(\\d{1,2}):(\\d{1,2})(?::(\\d{1,2}))?)?\\s*").matcher(t);
        if (!m.matches()) throw new Unsupported();
        int[] v = new int[6];
        for (int i = 0; i < 6; i++) v[i] = m.group(i + 1) == null ? 0 : Integer.parseInt(m.group(i + 1));
        return "#" + v[0] + "-" + v[1] + "-" + v[2] + " " + v[3] + ":" + v[4] + ":" + v[5] + "#";
    }

    static String string(String v) {
        if (v.indexOf('"') >= 0 && v.indexOf('\'') < 0) return "'" + v + "'";
        return "\"" + v.replace("\"", "\"\"") + "\"";
    }

    /** Whether a text has comments (the runtime's rewrite drops them, with a warning). */
    public static boolean hasComments(String text) {
        if (text == null) return false;
        // a // outside strings and fields
        boolean inS = false, inF = false;
        char q = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (inS) { if (c == q) inS = false; continue; }
            if (inF) { if (c == '}') inF = false; continue; }
            if (c == '"' || c == '\'') { inS = true; q = c; continue; }
            if (c == '{') { inF = true; continue; }
            if (c == '/' && i + 1 < text.length() && text.charAt(i + 1) == '/') return true;
        }
        return false;
    }
}
