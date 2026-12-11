package rptkit.core.formula;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.Locale;
import java.util.Map;

/**
 * Checks a parsed formula: names, references, types and the rules the runtime applies when it
 * compiles a formula. Works on the trees of both syntaxes; Basic's statements carry no value,
 * so its If and Select are not typed as Crystal's are.
 *
 * Errors are what the runtime rejects. Warnings are references that the symbol table does not
 * know (fields, formulas, parameters, running totals, SQL expressions, functions and names):
 * the runtime rejects those too, but the symbol table may be incomplete.
 */
final class Checker {

    private static final class Var {
        final Type type;
        final String scope;
        /** Basic: declared without a type; it takes the type of what is assigned to it. */
        final boolean variant;

        Var(Type type, String scope) {
            this(type, scope, false);
        }

        Var(Type type, String scope, boolean variant) {
            this.type = type;
            this.scope = scope;
            this.variant = variant;
        }
    }

    /** Stops the check at the first error, as the runtime does. */
    private static final class Stop extends RuntimeException {
        Stop() {
            super(null, null, false, false);
        }
    }

    private final String text;
    private final FormulaChecker.Context ctx;
    private final Symbols sym;
    private final boolean basic;
    final List<Diagnostic> errors = new ArrayList<>();
    final List<Diagnostic> warnings = new ArrayList<>();
    final References refs;
    private final Map<String, Var> vars = new HashMap<>();
    private final Deque<String> loops = new ArrayDeque<>();
    private int evaluationTimes;
    private final int depth;
    /** Basic: the variable that gives the value (Formula, or a custom function's name), and the
     *  type a custom function declares it returns. */
    String result = "formula";
    Type returns;
    /** Basic: variables declared without a type (Variants) not yet assigned, by name (lower case). */
    private final Set<String> unassigned = new HashSet<>();

    Checker(String text, FormulaChecker.Context ctx, Symbols sym, boolean basic, References refs, int depth) {
        this.text = text;
        this.ctx = ctx;
        this.sym = sym;
        this.basic = basic;
        this.refs = refs;
        this.depth = depth;
    }

    /** Checks a whole formula; returns its value's type. */
    Type formula(Node root, Node params) {
        if (returns != null) basicResult = returns;
        try {
            if (params != null) for (Node p : params.kids) declare(p, p.declared, "local");
            Type t = visit(root);
            try {
                Fold.value(root);
            } catch (Fold.Failure f) {
                error("value", f.getMessage(), f.at);
            }
            if (basic) t = basicResult;
            if (basic && ctx != FormulaChecker.Context.CUSTOM_FUNCTION && !root.kids.isEmpty() && !assigns(root))
                error("syntax", "The formula must assign a value to the special variable 'formula'.", text.length(), text.length());
            if (!t.unknown() && !t.scalar() && ctx != FormulaChecker.Context.CUSTOM_FUNCTION && !root.kids.isEmpty())
                error("type", "The formula returns a " + t.name() + " but requires a unknown.", 0, text.length());
            if (ctx == FormulaChecker.Context.SELECTION && !t.unknown() && !t.is(Type.Base.BOOLEAN) && !root.kids.isEmpty())
                error("type", "The formula result must be a boolean.", 0, text.length());
            return t;
        } catch (Stop s) {
            return Type.UNKNOWN;
        }
    }

    Type basicResult = Type.UNKNOWN;
    /** The text compares strings: =, <>, <, >, in, like, startswith or a select on a string. */
    boolean comparesStrings;

    /** Whether a Basic formula assigns to Formula anywhere. */
    private static boolean assigns(Node n) {
        if (n == null) return false;
        if (n.kind == Node.K.FORMULA) return true;
        for (Node k : n.kids) if (assigns(k)) return true;
        return false;
    }

    private boolean inCustomFunction() {
        return ctx == FormulaChecker.Context.CUSTOM_FUNCTION;
    }

    /** What a custom function may not use: what belongs to a report or is known only while it prints
     *  (measured by calling custom functions that use each). PrintDate, PrintTime, PrintTimeZone,
     *  CurrentDate, BeforeReadingRecords and summaries of arrays are allowed. */
    private static final Set<String> NOT_IN_CUSTOM_FUNCTIONS = new HashSet<>(java.util.Arrays.asList(
            "previous", "next", "previousisnull", "nextisnull", "previousvalue", "nextvalue", "onfirstrecord",
            "onlastrecord", "inrepeatedgroupheader", "groupname", "drilldowngrouplevel", "hasvalue", "isalerttriggered",
            "isalertenabled", "alertmessage", "rnd", "whileprintingrecords", "whilereadingrecords", "evaluateafter",
            "selectionlocale", "currentceusername", "currentceuserid", "currentceusertimezone"));

    private void customFunctionUse(String k, Node n) {
        if (!inCustomFunction()) return;
        boolean special = Builtins.SPECIAL_FIELDS.contains(k) && !k.equals("printdate") && !k.equals("printtime")
                && !k.equals("printtimezone");
        if (special || NOT_IN_CUSTOM_FUNCTIONS.contains(k))
            error("context", "A custom function cannot use " + n.text + ": it belongs to a report.", n);
    }

    private void error(String code, String message, Node n) {
        error(code, message, n.start, n.end);
    }

    private void error(String code, String message, int start, int end) {
        errors.add(new Diagnostic(code, message, start, end, text));
        throw new Stop();
    }

    private void warn(String code, String message, Node n) {
        warnings.add(new Diagnostic(code, message, n.start, n.end, text));
    }

    private Type visit(Node n) {
        Type t = compute(n);
        n.type = t;
        return t;
    }

    private Type compute(Node n) {
        switch (n.kind) {
            case BLOCK: {
                Type last = Type.UNKNOWN;
                for (Node k : n.kids) last = visit(k);
                return last;
            }
            case EMPTY: return Type.UNKNOWN;
            case NUMBER: return Type.NUMBER;
            case CURRENCY: return Type.CURRENCY;
            case STRING: return Type.STRING;
            case BOOL: return Type.BOOLEAN;
            case DATE: {
                Type t = DateLiteral.type(n.text);
                if (t == null) error("value", "This date time literal was not understood.", n);
                return t;
            }
            case FIELD: return field(n);
            case NAME: return name(n);
            case CALL: return call(n);
            case ARRAY: return array(n);
            case UNARY: return unary(n);
            case BINARY: return binary(n);
            case RANGE: return range(n);
            case SUBSCRIPT: return subscript(n);
            case ASSIGN: return assign(n);
            case IF: return ifExpr(n);
            case SELECT: return select(n);
            case FOR: return forLoop(n);
            case WHILE: case DOWHILE: {
                Node cond = n.kind == Node.K.WHILE ? n.kid(0) : n.kid(1);
                Node body = n.kind == Node.K.WHILE ? n.kid(1) : n.kid(0);
                if (n.kind == Node.K.WHILE) requireBoolean(cond, visit(cond));
                loops.push("while");
                visit(body);
                loops.pop();
                if (n.kind == Node.K.DOWHILE) requireBoolean(cond, visit(cond));
                return Type.BOOLEAN;
            }
            case EXIT: {
                if (!loops.contains(n.op)) error("syntax", "There is no '" + n.op + "' loop to exit.", n);
                return Type.BOOLEAN;
            }
            case DECL: return declaration(n);
            case REDIM: {
                Var v = vars.get(key(n.text));
                int at = Integer.parseInt(n.scope);
                if (v == null || v.type.shape != Type.ARRAY)
                    error("type", "An array variable name is required here.", at, at + n.text.length());
                Type size = visit(n.kid(0));
                if (!size.unknown() && !size.numeric()) error("type", "A number is required here.", n.kid(0));
                return v.type;
            }
            case FORMULA: {
                Type v = visit(n.kid(0));
                if (returns != null && !Type.assignable(returns, v))
                    error("type", "This value must be of the same type as the variable being assigned.", n.kid(0));
                if (!basicResult.unknown() && !v.unknown() && !Builtins.compatible(basicResult, v))
                    error("type", "This value must be of the same type as the previous value of the formula.", n.kid(0));
                basicResult = Type.join(basicResult, v);
                return v;
            }
            case IS: case CASE: default:
                return Type.UNKNOWN;
        }
    }

    // ---- references ----

    private Type field(Node n) {
        String form = n.text;
        char kind = Symbols.kindOf(form);
        String name = Symbols.nameOf(form);
        refs.field(kind, sym == null ? name : sym.spelling(kind, name));
        if (inCustomFunction())
            error("context", "A custom function cannot use report fields, formulas, parameters or running totals.", n);
        if (name.isEmpty() || (kind == 'd' && !name.contains("."))) {
            warn("unknown-field", "This field name is not known: " + form, n);
            return Type.UNKNOWN;
        }
        if (sym != null && sym.checks(kind)) {
            if (!sym.has(kind, name)) {
                warn("unknown-field", "This field name is not known: " + form, n);
                return Type.UNKNOWN;
            }
            return sym.type(kind, name);
        }
        return Type.UNKNOWN;
    }

    private static final java.util.Set<String> DATE_PARTS = new java.util.HashSet<>(java.util.Arrays.asList(
            "date", "cdate", "datetime", "cdatetime", "time", "ctime"));

    /** Constant years, months, days, hours, minutes and seconds out of range, as the runtime finds them. */
    private void dateParts(String k, Node n) {
        int count = n.kids.size();
        boolean time = k.equals("time") || k.equals("ctime");
        String[] parts;
        if (time && count == 3) parts = new String[] {"h", "mi", "s"};
        else if (!time && count == 3) parts = new String[] {"y", "mo", "d"};
        else if (!time && count == 6 && k.contains("datetime")) parts = new String[] {"y", "mo", "d", "h", "mi", "s"};
        else return;
        Double y = null, mo = null;
        for (int i = 0; i < count; i++) {
            Node a = n.kids.get(i);
            if (!a.type.numeric()) return;
            Double v = constant(a);
            if (v == null) continue;
            double f = Math.floor(v);
            switch (parts[i]) {
                case "y":
                    y = f;
                    if (f < 1 || f > 9999) error("value", "Dates must be between year 1 and year 9999.", a);
                    break;
                case "mo":
                    mo = f;
                    if (f < 1 || f > 12) error("value", "A month number must be between 1 and 12.", a);
                    break;
                case "d": {
                    int max = 31;
                    if (mo != null) {
                        int[] days = {31, 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31};
                        max = days[(int) (double) mo - 1];
                        if (mo == 2 && (y == null || (y % 4 == 0 && (y % 100 != 0 || y % 400 == 0)))) max = 29;
                    }
                    if (f < 1 || f > max)
                        error("value", "Day must be between 1 and the maximum number of days in the month.", a);
                    break;
                }
                case "h":
                    if (f < 0 || f > 23) error("value", "Hours must be between 0 and 23.", a);
                    break;
                case "mi":
                    if (f < 0 || f > 59) error("value", "Minutes must be between 0 and 59.", a);
                    break;
                default:
                    if (f < 0 || f > 59) error("value", "Seconds must be between 0 and 59.", a);
            }
        }
    }

    /** Constant values StdDev, Variance and IRR cannot work with: a single number, or an array
     *  literal of too few values (or, for IRR, of values that are not both positive and negative). */
    private void arrayValues(String k, Node n) {
        boolean spread = k.equals("stddev") || k.equals("variance");
        if ((!spread && !k.equals("irr")) || n.kids.isEmpty() || (spread && n.kids.size() != 1)) return;
        Node a = n.kids.get(0);
        if (a.kind == Node.K.FIELD) return;
        List<Double> values = new ArrayList<>();
        if (a.kind == Node.K.ARRAY) {
            for (Node e : a.kids) {
                Double d = constant(e);
                if (d == null) return;
                values.add(d);
            }
        } else {
            Double d = constant(a);
            if (d == null) return;
            values.add(d);
        }
        if (spread && values.size() < 2) error("value", "There must be at least two elements in the array.", a);
        boolean pos = false, neg = false;
        for (double d : values) {
            pos |= d > 0;
            neg |= d < 0;
        }
        if (!spread && !(pos && neg))
            error("value", "The values array argument of IRR must have both positive and negative entries.", a);
    }

    /** Constant start positions and lengths Mid, Left and Right cannot take. */
    private void stringPositions(String k, Node n) {
        if (k.equals("mid") && n.kids.size() >= 2) {
            Double st = constant(n.kids.get(1));
            if (st != null && (long) (double) st < 1)
                error("value", "Start position is less than 1 or not an integer.", n.kids.get(1));
            Double len = n.kids.size() == 3 ? constant(n.kids.get(2)) : null;
            if (len != null && len < 1)
                error("value", "String length is less than 0 or not an integer.", n.kids.get(2));
        }
        if ((k.equals("left") || k.equals("right")) && n.kids.size() == 2) {
            Double len = constant(n.kids.get(1));
            if (len != null && (long) (double) len < 0) error("value", "String length is less than 0 or not an integer.", n.kids.get(1));
        }
    }

    /** A function by name; Basic has no Date, Time, DateTime, Next and Previous functions, but has
     *  Array, NextValue and PreviousValue. */
    private Builtins.Fn lookup(String name) {
        if (basic) {
            switch (key(name)) {
                case "date": case "time": case "datetime": case "next": case "previous": return null;
                case "array": return Builtins.get("makearray");
                case "nextvalue": return Builtins.get("next");
                case "previousvalue": return Builtins.get("previous");
                default:
            }
        }
        return Builtins.get(name);
    }

    private static String key(String name) {
        return name.toLowerCase(Locale.ROOT);
    }

    private Type name(Node n) {
        Var v = vars.get(key(n.text));
        if (v != null) {
            used(n.text, n.start, n.start + n.text.length());
            return v.type;
        }
        if (basic && key(n.text).equals(key(result))) return basicResult;
        Builtins.Fn f = lookup(n.text);
        if (f != null && !Builtins.SPECIAL.contains(key(n.text))) {
            note(f, n);
            Builtins.Sig zero = null;
            for (Builtins.Sig s : f.sigs) if (s.params.length == 0) zero = s;
            if (f.bare || zero != null) return zero == null ? Type.UNKNOWN : Builtins.typeOf(zero.ret);
            error("type", "The function call does not match any overloads of " + key(n.text) + ".", n);
        }
        if (f != null) error("type", "The function call does not match any overloads of " + key(n.text) + ".", n);
        Symbols.CustomFunction cf = sym == null ? null : sym.customFunction(n.text);
        if (cf != null) {
            refs.add("customfunctions", cf.name);
            return customCall(cf, new ArrayList<>(), n);
        }
        refs.add("unknown", n.text);
        warn("unknown-name", "'" + n.text + "' is not a variable declared before here, a function or a constant.", n);
        return Type.UNKNOWN;
    }

    /** Basic: a Variant used before anything is assigned to it. */
    private void used(String name, int start, int end) {
        if (basic && unassigned.contains(key(name)))
            error("value", "The variable must be assigned a value before it can be used.", start, end);
    }

    private void note(Builtins.Fn f, Node n) {
        String k = key(f.name);
        customFunctionUse(k, n);
        if (Builtins.SPECIAL_FIELDS.contains(k)) refs.add("specialfields", f.name);
        else refs.add("functions", f.name);
        if (Builtins.EVALUATION_TIME.contains(k) && !(inCustomFunction() && k.equals("beforereadingrecords"))) {
            evaluationTimes++;
            if (evaluationTimes > 1) error("syntax", "This formula already specifies an evaluation time.", n);
        }
        boolean formatting = ctx == FormulaChecker.Context.CONDITION;
        if (f.formatting && !formatting) {
            error("context", k.equals("defaultattribute") ? "There is no default attribute associated with this formula."
                    : "There is no current field associated with this formula.", n);
        }
        if (f.crosstab && !formatting) error("context", "CrosstabContextError", n);
    }

    private Type call(Node n) {
        Var v = vars.get(key(n.text));
        if (v != null && basic && n.kids.size() == 1) {
            // Basic indexes an array, or a string, with parentheses
            used(n.text, n.start, n.start + n.text.length());
            if (v.type.scalar() && !v.type.unknown() && !v.type.is(Type.Base.STRING))
                error("type", "A string or an array is required here.", n.start, n.start + n.text.length());
            Type i = visit(n.kid(0));
            boolean range = i.shape == Type.RANGE && (i.base == Type.Base.NUMBER || i.base == Type.Base.CURRENCY || i.unknown());
            if (!i.unknown() && !i.numeric() && !range) error("type", "A number or number range is required here.", n.kid(0));
            if (v.type.unknown()) return Type.UNKNOWN;
            if (v.type.is(Type.Base.STRING)) return Type.STRING;
            return range ? v.type : v.type.element();
        }
        if (v != null) error("syntax", CrystalParser.REMAINING, n.start, text.length());
        Builtins.Fn f = lookup(n.text);
        List<Builtins.Arg> args = new ArrayList<>();
        for (Node a : n.kids) {
            Type t = visit(a);
            char fk = a.kind == Node.K.FIELD ? Symbols.kindOf(a.text) : 0;
            args.add(new Builtins.Arg(t, a.kind == Node.K.FIELD, fk, a));
        }
        if (f != null) {
            note(f, n);
            Builtins.Resolved r = Builtins.resolve(f, args, n);
            if (r.error != null) error("type", r.error, r.at == null ? n : r.at);
            String k = key(f.name);
            if (r.group && sym != null && sym.checksGroups()) {
                Node g = null, c = null;
                for (int i = k.equals("groupname") ? 0 : 1; i < n.kids.size(); i++)
                    if (n.kids.get(i).kind == Node.K.FIELD) {
                        g = n.kids.get(i);
                        c = i + 1 < n.kids.size() && n.kids.get(i + 1).kind == Node.K.STRING ? n.kids.get(i + 1) : null;
                    }
                if (g != null && !sym.isGroup(g.text, c == null ? null : c.text)) error("value", "There must be a group that matches this field.", n);
            }
            if ((k.equals("previous") || k.equals("next") || k.equals("previousisnull") || k.equals("nextisnull"))
                    && !n.kids.isEmpty() && n.kids.get(0).kind == Node.K.FIELD) {
                Node a = n.kids.get(0);
                char fk = Symbols.kindOf(a.text);
                if (fk == '#' || (fk == '@' && sym != null && sym.recurrence(Symbols.nameOf(a.text)) == Recurrence.Kind.PRINT_TIME))
                    error("value", "This field has no previous or next value.", a);
            }
            if (Builtins.SUMMARIES.contains(k)) {
                for (Node a : n.kids) {
                    if (a.kind != Node.K.FIELD || !a.type.scalar()) continue;
                    char fk = Symbols.kindOf(a.text);
                    if (fk == '?' || fk == '#')
                        error("value", "This field cannot be summarized. Only recurring fields can be summarized.", a);
                }
                summarized(k, n);
            }
            if (DATE_PARTS.contains(k)) dateParts(k, n);
            if (k.equals("dateserial") && n.kids.size() == 3) {
                Double y = constant(n.kids.get(0));
                if (y != null && (Math.floor(y) < 1 || Math.floor(y) > 9999))
                    error("value", "Dates must be between year 1 and year 9999.", n.kids.get(0));
            }
            stringPositions(k, n);
            arrayValues(k, n);
            argumentRanges(k, n);
            if ((k.equals("isalertenabled") || k.equals("isalerttriggered") || k.equals("alertmessage"))
                    && sym != null && sym.checksAlerts() && n.kids.size() == 1 && n.kids.get(0).kind == Node.K.STRING
                    && !sym.hasAlert(n.kids.get(0).text))
                error("value", "The alert name was not recognized.", n);
            return r.type;
        }
        Symbols.CustomFunction cf = sym == null ? null : sym.customFunction(n.text);
        if (cf != null) {
            refs.add("customfunctions", cf.name);
            return customCall(cf, args, n);
        }
        refs.add("unknown", n.text);
        warn("unknown-function", "'" + n.text + "' is not a known function.", n);
        return Type.UNKNOWN;
    }

    /**
     * The fields a summary summarizes (not its group fields): a memo field, and a formula that is
     * constant or worked out while printing, cannot be summarized.
     */
    private void summarized(String k, Node n) {
        if (sym == null) return;
        int first = k.startsWith("nth") || k.equals("pthpercentile") ? 1 : 0;
        int count = k.equals("correlation") || k.equals("covariance") || k.equals("weightedaverage") ? 2 : 1;
        for (int i = first; i < first + count && i < n.kids.size(); i++) {
            Node a = n.kids.get(i);
            if (a.kind != Node.K.FIELD) continue;
            char fk = Symbols.kindOf(a.text);
            String name = Symbols.nameOf(a.text);
            Recurrence.Kind r = fk == '@' ? sym.recurrence(name) : Recurrence.Kind.UNKNOWN;
            if ((fk == 'd' && sym.isMemo(name)) || r == Recurrence.Kind.CONSTANT || r == Recurrence.Kind.PRINT_TIME)
                error("value", "This field cannot be summarized. Only recurring fields can be summarized.", a);
        }
    }

    private static final Set<String> INTERVALS = new HashSet<>(java.util.Arrays.asList(
            "yyyy", "q", "m", "y", "d", "w", "ww", "h", "n", "s"));
    private static final String OUT_OF_RANGE = "Argument is out of range.";
    private static final String COMPARE = "Compare condition must be 0 or 1.";

    /**
     * Constant arguments out of the range a function takes, as the runtime finds them (measured).
     * A number is cut to a whole number toward zero first, except where it must be a whole number.
     */
    private void argumentRanges(String k, Node n) {
        List<Node> a = n.kids;
        int c = a.size();
        switch (k) {
            case "dateadd":
                if (c >= 1) interval(a.get(0));
                break;
            case "datediff":
                if (c >= 1) interval(a.get(0));
                if (c == 4) within(a.get(3), 0, 7, OUT_OF_RANGE);
                break;
            case "datepart":
                if (c >= 1) interval(a.get(0));
                if (c >= 3) within(a.get(2), 0, 7, OUT_OF_RANGE);
                if (c >= 4) within(a.get(3), 0, 3, OUT_OF_RANGE);
                break;
            case "monthname":
                if (c >= 1) within(a.get(0), 1, 12, "A month number must be between 1 and 12.");
                break;
            case "weekdayname":
                if (c >= 1) within(a.get(0), 1, 7, OUT_OF_RANGE);
                if (c == 3) within(a.get(2), 0, 7, OUT_OF_RANGE);
                break;
            case "chr": case "chrw":
                if (c == 1) within(a.get(0), 0, 65535, "Numeric overflow.");
                break;
            case "instr":
                if (c >= 3 && a.get(0).type.numeric())
                    within(a.get(0), 1, Long.MAX_VALUE, "Start position is less than 1 or not an integer.");
                break;
            case "instrrev":
                if (c >= 3) {
                    Long v = whole(a.get(2));
                    if (v != null && v < 1 && v != -1)
                        error("value", "Start position must be -1 or greater than zero.", a.get(2));
                }
                if (c == 4) within(a.get(3), 0, 1, COMPARE);
                break;
            case "strcmp":
                if (c == 3) within(a.get(2), 0, 1, COMPARE);
                break;
            case "filter":
                if (c == 4) within(a.get(3), 0, 1, COMPARE);
                break;
            case "sqr": case "log":
                if (c == 1) {
                    Double v = number(a.get(0));
                    if (v != null && v < 0) error("value", "The argument must be non-negative.", a.get(0));
                }
                break;
            case "remainder":
                if (c == 2) {
                    Double v = number(a.get(1));
                    if (v != null && v == 0) error("value", "Division by zero.", a.get(1));
                }
                break;
            case "roman":
                if (c >= 1) within(a.get(0), 0, 3999, OUT_OF_RANGE);
                if (c == 2) within(a.get(1), 0, 4, OUT_OF_RANGE);
                break;
            case "nthlargest": case "nthsmallest": case "nthmostfrequent":
                if (c >= 2) integer(a.get(0), 1, 100);
                break;
            case "pthpercentile":
                if (c >= 2) integer(a.get(0), 0, 100);
                break;
            case "totext": case "cstr":
                if (c >= 2 && a.get(0).type.numeric() && a.get(1).type.numeric() && number(a.get(0)) != null)
                    within(a.get(1), 0, Long.MAX_VALUE, "Number of decimal places is not a valid number.");
                break;
            case "datevalue": case "cdate": case "cdatetime": case "datetimevalue":
                if (c == 1) {
                    // a number of days from 1899-12-30
                    Double v = number(a.get(0));
                    if (v != null && (v <= -693593 || v >= 2958466))
                        error("value", "Dates must be between year 1 and year 9999.", a.get(0));
                }
                break;
            default:
        }
    }

    private Double number(Node a) {
        return a.type.numeric() || a.type.unknown() ? constant(a) : null;
    }

    private Long whole(Node a) {
        Double v = number(a);
        return v == null ? null : (long) (double) v;
    }

    private void within(Node a, long lo, long hi, String message) {
        Long v = whole(a);
        if (v != null && (v < lo || v > hi)) error("value", message, a);
    }

    private void integer(Node a, long lo, long hi) {
        Double v = number(a);
        if (v != null && (v != Math.floor(v) || v < lo || v > hi))
            error("value", "This number must be an integer between " + lo + " and " + hi + ".", a);
    }

    /** DateAdd's, DateDiff's and DatePart's interval: yyyy, q, m, y, d, w, ww, h, n or s (any case). */
    private void interval(Node a) {
        Object v;
        try {
            v = Fold.value(a);
        } catch (Fold.Failure f) {
            error("value", f.getMessage(), f.at);
            return;
        }
        if (v instanceof String && !INTERVALS.contains(((String) v).toLowerCase(Locale.ROOT)))
            error("value", OUT_OF_RANGE, a);
    }

    /** A call of a custom function given in the symbols: its arguments against its parameters, and
     *  its text checked as a custom function ("There is an error in this custom function." if not). */
    private Type customCall(Symbols.CustomFunction cf, List<Builtins.Arg> args, Node n) {
        if (cf.text == null || depth > 4) return Type.UNKNOWN;
        boolean b = cf.syntax != null && cf.syntax.equalsIgnoreCase("basic");
        String bad = "There is an error in this custom function.";
        Node body, params;
        BasicParser bp = null;
        try {
            if (b) {
                bp = BasicParser.of(cf.text);
                body = bp.formula(true);
                params = bp.params;
                if (params == null || !key(bp.result).equals(key(cf.name))) error("value", bad, n);
            } else {
                CrystalParser p = CrystalParser.of(cf.text);
                body = p.formula(true);
                params = p.params;
            }
        } catch (ParseError e) {
            error("value", bad, n);
            return Type.UNKNOWN;
        }
        if (params != null) {
            int required = 0;
            for (Node d : params.kids) if (d.kids.isEmpty()) required++;
            if (args.size() < required || args.size() > params.kids.size())
                error("type", "The function call does not match any overloads of " + key(cf.name) + ".", n);
            for (int i = 0; i < args.size(); i++) {
                Type want = params.kids.get(i).declared;
                // measured: an array parameter (x() As Number, NumberVar Array a) takes a single value too
                if (want.shape == Type.ARRAY && args.get(i).type.scalar()
                        && (args.get(i).type.unknown() || Type.assignable(want.element(), args.get(i).type))) continue;
                if (!Type.assignable(want, args.get(i).type))
                    error("type", "The function call does not match any overloads of " + key(cf.name) + ".", n);
            }
        }
        Checker c = new Checker(cf.text, FormulaChecker.Context.CUSTOM_FUNCTION, sym, b, new References(), depth + 1);
        if (bp != null) {
            c.result = bp.result;
            c.returns = bp.returns;
        }
        Type t = c.formula(body, params);
        if (!c.errors.isEmpty() || !c.warnings.isEmpty()) error("value", bad, n);
        if (bp != null && bp.returns != null) return bp.returns;
        return t;
    }

    // ---- values ----

    private Type array(Node n) {
        Type r = Type.UNKNOWN;
        boolean ranges = false;
        for (Node k : n.kids) {
            Type t = visit(k);
            if (t.shape == Type.ARRAY) error("type", "An array cannot be an element of another array.", k);
            // values and ranges may be mixed: [1 to 2, 5]
            if (!Type.sameFamily(r.base, t.base) || (!r.unknown() && !t.unknown() && r.shape != t.shape
                    && !(r.shape != Type.ARRAY && t.shape != Type.ARRAY)))
                error("type", "All elements of an array must be of the same type.", k);
            if (t.shape == Type.RANGE && !t.unknown()) ranges = true;
            if (!t.unknown()) r = r.unknown() ? t : Type.join(r, t);
        }
        if (r.shape == Type.RANGE || ranges) return Type.of(r.base, Type.ARRAY);
        return r.unknown() ? Type.of(Type.Base.UNKNOWN, Type.ARRAY) : r.array();
    }

    private Type unary(Node n) {
        Node e = n.kid(0);
        Type t = visit(e);
        switch (n.op) {
            case "not":
                requireBoolean(e, t);
                return Type.BOOLEAN;
            case "$":
                if (!t.unknown() && !t.numeric()) error("type", "A number or currency is required here.", e);
                return Type.CURRENCY;
            default:
                if (!t.unknown() && !t.numeric()) error("type", "A number or currency is required here.", e);
                return t;
        }
    }

    private void requireBoolean(Node e, Type t) {
        if (!t.unknown() && !t.is(Type.Base.BOOLEAN)) error("type", "A boolean is required here.", e);
    }

    private Type binary(Node n) {
        String op = n.op;
        Node ln = n.kid(0), rn = n.kid(1);
        Type l = visit(ln);
        switch (op) {
            case "and": case "or": case "xor": case "eqv": case "imp":
                if (!l.unknown() && !l.is(Type.Base.BOOLEAN)) error("type", "A boolean is required here.", ln);
                Type rb = visit(rn);
                if (!rb.unknown() && !rb.is(Type.Base.BOOLEAN)) error("type", "A boolean is required here.", rn);
                return Type.BOOLEAN;
            default:
        }
        Type r = visit(rn);
        switch (op) {
            case "+": return plus(l, r, ln, rn);
            case "-": return minus(l, r, ln, rn);
            case "*": case "/": case "\\": case "mod": case "^": case "%": {
                if (!l.unknown() && !l.numeric()) error("type", "A number or currency is required here.", ln);
                if (!r.unknown() && !r.numeric()) error("type", "A number or currency is required here.", rn);
                if (!op.equals("*") && !op.equals("^")) {
                    Double d = constant(rn);
                    if (d != null && d == 0 && constant(ln) != null) error("value", "Division by zero.", n);
                }
                if (l.unknown() || r.unknown()) return op.equals("%") ? Type.NUMBER : Type.UNKNOWN;
                switch (op) {
                    case "*": return Type.join(l, r);
                    case "/": return l.is(Type.Base.CURRENCY) && r.is(Type.Base.NUMBER) ? Type.CURRENCY : Type.NUMBER;
                    case "%": case "^": return Type.NUMBER;
                    default: return l;
                }
            }
            case "&": {
                if (!l.unknown() && !l.scalar())
                    error("type", "A number, currency, boolean, date, time, date-time, or string is required here.", ln);
                if (!r.unknown() && !r.scalar())
                    error("type", "A number, currency, boolean, date, time, date-time, or string is required here.", rn);
                return Type.STRING;
            }
            case "=": case "<>": case "<": case ">": case "<=": case ">=":
                if (l.base == Type.Base.STRING || r.base == Type.Base.STRING) comparesStrings = true;
                compare(op, l, r, ln, rn);
                return Type.BOOLEAN;
            case "in":
                if (l.base == Type.Base.STRING || r.base == Type.Base.STRING) comparesStrings = true;
                in(l, r, ln, rn);
                return Type.BOOLEAN;
            case "like": case "startswith":
                comparesStrings = true;
                if (!l.unknown() && !l.is(Type.Base.STRING)) error("type", "A string is required here.", ln);
                if (!r.unknown() && !(r.base == Type.Base.STRING && r.shape != Type.RANGE))
                    error("type", "A string or a string array is required here.", rn);
                return Type.BOOLEAN;
            default:
                return Type.UNKNOWN;
        }
    }

    private Type plus(Type l, Type r, Node ln, Node rn) {
        // + also appends to an array: [1, 2] + 3, 3 + [1, 2], [1] + [2]
        if (l.shape == Type.ARRAY || r.shape == Type.ARRAY) {
            Type a = l.shape == Type.ARRAY ? l : r;
            Type o = l.shape == Type.ARRAY ? r : l;
            Node on = l.shape == Type.ARRAY ? rn : ln;
            if (!o.unknown() && (o.shape == Type.RANGE || !Type.sameFamily(a.base, o.base)))
                error("type", "A " + a.element().phrase() + " array is required here.", on);
            return Type.join(a, o.shape == Type.ARRAY ? o : o.array());
        }
        if (l.unknown()) {
            if (!r.unknown() && (!r.scalar() || r.is(Type.Base.BOOLEAN)))
                error("type", "A number, currency, date, time, date-time, or string is required here.", rn);
            return r.is(Type.Base.STRING) ? Type.STRING : Type.UNKNOWN;
        }
        if (l.is(Type.Base.STRING)) {
            if (!r.unknown() && !r.is(Type.Base.STRING)) error("type", "A string is required here.", rn);
            return Type.STRING;
        }
        if (l.is(Type.Base.CURRENCY)) {
            if (!r.unknown() && !r.numeric()) error("type", "A number or currency is required here.", rn);
            return Type.CURRENCY;
        }
        if (l.is(Type.Base.NUMBER)) {
            if (r.unknown()) return Type.UNKNOWN;
            if (r.numeric()) return r;
            if (r.is(Type.Base.DATE) || r.is(Type.Base.DATETIME) || r.is(Type.Base.TIME)) return r;
            error("type", "A number, currency, date, time, or date-time is required here.", rn);
        }
        if (l.is(Type.Base.DATE)) {
            if (r.unknown()) return Type.UNKNOWN;
            if (r.is(Type.Base.NUMBER)) return Type.DATE;
            if (r.is(Type.Base.TIME)) return Type.DATETIME;
            error("type", "A number or time is required here.", rn);
        }
        if (l.is(Type.Base.DATETIME)) {
            if (r.unknown()) return Type.UNKNOWN;
            if (r.is(Type.Base.NUMBER)) return Type.DATETIME;
            error("type", "A number or date-time is required here.", rn);
        }
        if (l.is(Type.Base.TIME)) {
            if (r.unknown()) return Type.UNKNOWN;
            if (r.is(Type.Base.NUMBER)) return Type.TIME;
            if (r.is(Type.Base.DATE)) return Type.DATETIME;
            error("type", "A number or date is required here.", rn);
        }
        error("type", "A number, currency, date, time, date-time, or string is required here.", ln);
        return Type.UNKNOWN;
    }

    private Type minus(Type l, Type r, Node ln, Node rn) {
        if (!l.unknown() && !l.scalar())
            error("type", "A number, currency, date, time, or date-time is required here.", ln);
        if (l.unknown()) {
            if (!r.unknown() && !(r.numeric() || r.dateLike() || r.is(Type.Base.TIME)))
                error("type", "A number, currency, date, time, or date-time is required here.", rn);
            return Type.UNKNOWN;
        }
        if (l.numeric()) {
            if (!r.unknown() && !r.numeric()) error("type", "A number or currency is required here.", rn);
            return r.unknown() ? l : Type.join(l, r);
        }
        if (l.dateLike()) {
            if (r.unknown()) return Type.UNKNOWN;
            if (r.dateLike()) return Type.NUMBER;
            if (r.is(Type.Base.NUMBER)) return l;
            error("type", l.is(Type.Base.DATE) ? "A number or date is required here." : "A number or date-time is required here.", rn);
        }
        if (l.is(Type.Base.TIME)) {
            if (r.unknown()) return Type.UNKNOWN;
            if (r.is(Type.Base.TIME)) return Type.NUMBER;
            if (r.is(Type.Base.NUMBER)) return Type.TIME;
            error("type", "A number or time is required here.", rn);
        }
        error("type", "A number, currency, date, time, or date-time is required here.", ln);
        return Type.UNKNOWN;
    }

    private static String required(Type l) {
        switch (l.base) {
            case NUMBER: case CURRENCY: return "A number or currency is required here.";
            case STRING: return "A string is required here.";
            case BOOLEAN: return "A boolean is required here.";
            case DATE: return "A date is required here.";
            case DATETIME: return "A date-time is required here.";
            case TIME: return "A time is required here.";
            default: return "A value of the same type is required here.";
        }
    }

    // measured: a value is compared with a range on either side, and tested (= or <>) against an array on either side;
    // an array in an ordering, or compared with another array or range, must be subscripted
    private void compare(String op, Type l, Type r, Node ln, Node rn) {
        boolean order = !(op.equals("=") || op.equals("<>"));
        if (l.shape == Type.ARRAY && (order || r.shape == Type.ARRAY)) {
            error("type", "This array must be subscripted.  For example: Array [i].", ln);
            return;
        }
        if (r.shape == Type.ARRAY && order) {
            error("type", "This array must be subscripted.  For example: Array [i].", rn);
            return;
        }
        if (!l.scalar() && !r.scalar()) {
            error("type", "A number, currency amount, date, time, date-time, or string is required here.", rn);
            return;
        }
        Type le = l.scalar() ? l : l.element();
        Type re = r.scalar() ? r : r.element();
        if (order && le.is(Type.Base.BOOLEAN))
            error("type", "A number, currency, date, time, date-time, or string is required here.", ln);
        if (le.unknown() || re.unknown()) return;
        if (!Type.sameFamily(le.base, re.base)) error("type", required(le), rn);
    }

    private void in(Type l, Type r, Node ln, Node rn) {
        if (!l.unknown() && !l.scalar())
            error("type", "A number, currency, boolean, date, time, date-time, or string is required here.", ln);
        if (r.unknown()) return;
        if (l.unknown()) {
            if (r.scalar() && !r.is(Type.Base.STRING)) error("type", "A range or an array is required here.", rn);
            return;
        }
        boolean ok;
        if (l.is(Type.Base.STRING)) ok = r.base == Type.Base.STRING || r.base == Type.Base.UNKNOWN;
        else ok = !r.scalar() && Type.sameFamily(l.base, r.base);
        if (!ok) {
            String what;
            switch (l.base) {
                case NUMBER: case CURRENCY: what = "A number or currency range or array is required here."; break;
                case STRING: what = "A string or a string range or array is required here."; break;
                case DATE: case DATETIME: what = "A date or date-time range or array is required here."; break;
                case TIME: what = "A time range or array is required here."; break;
                default: what = "A boolean array is required here.";
            }
            error("type", what, rn);
        }
    }

    private Type range(Node n) {
        if (n.kid(0) == null) {
            Type r = visit(n.kid(1));
            if (!r.unknown() && !r.scalar()) error("type", "A single value is required here.", n.kid(1));
            return r.range();
        }
        Type l = visit(n.kid(0));
        Type r = visit(n.kid(1));
        if (!l.unknown() && !l.scalar()) error("type", "A single value is required here.", n.kid(0));
        if (!l.unknown() && !r.unknown() && !(r.scalar() && Type.sameFamily(l.base, r.base)))
            error("type", "This value must be of the same type as the previous one.", n.kid(1));
        return Type.join(l, r).range();
    }

    private Type subscript(Node n) {
        Node target = n.kid(0), index = n.kid(1);
        Type t = visit(target);
        Type i = visit(index);
        if (t.unknown() && t.scalar()) return Type.UNKNOWN;
        if (t.is(Type.Base.STRING)) {
            if (!i.unknown() && !(i.numeric() || (i.shape == Type.RANGE && (i.base == Type.Base.NUMBER || i.base == Type.Base.CURRENCY))))
                error("type", "A number or number range is required here.", index);
            constantSubscript(target, index, i);
            return Type.STRING;
        }
        if (t.shape == Type.ARRAY) {
            if (!i.unknown() && !(i.numeric() || i.shape == Type.RANGE))
                error("type", "A number or number range is required here.", index);
            constantSubscript(target, index, i);
            if (i.shape == Type.RANGE) return t;
            // measured: an element of an array that holds ranges is a range ([1 to 2, 5][2])
            return holdsRanges(target) ? t.element().range() : t.element();
        }
        error("type", "A string or an array is required here.", target);
        return Type.UNKNOWN;
    }

    /**
     * A constant subscript of a constant string or array the runtime finds out of range. Measured:
     * the subscript is rounded half away from zero; an array takes 1..n and -n..-1 (from its end);
     * a string takes any but 0 and those below -length (past its end gives ""), and a range of a
     * string may not start at 0.
     */
    private void constantSubscript(Node target, Node index, Type it) {
        Object tv;
        try {
            tv = Fold.value(target);
        } catch (Fold.Failure f) {
            return;
        }
        if (!(tv instanceof String) && !(tv instanceof List)) return;
        if (it.shape == Type.RANGE) {
            if (tv instanceof String && index.kind == Node.K.RANGE && index.kid(0) != null) {
                Double d = constant(index.kid(0));
                if (d != null && roundAway(d) == 0) error("value", "The subscript is too big or too small.", index);
            }
            return;
        }
        Double d = constant(index);
        if (d == null) return;
        long r = roundAway(d);
        boolean bad;
        if (tv instanceof String) bad = r == 0 || r < -((String) tv).length();
        else {
            int size = ((List<?>) tv).size();
            bad = !((r >= 1 && r <= size) || (r <= -1 && r >= -size));
        }
        if (bad) error("value", "The subscript is too big or too small.", index);
    }

    private static boolean holdsRanges(Node a) {
        boolean literal = a.kind == Node.K.ARRAY
                || (a.kind == Node.K.CALL && (key(a.text).equals("makearray") || key(a.text).equals("array")));
        if (!literal) return false;
        for (Node k : a.kids) if (k.type.shape == Type.RANGE) return true;
        return false;
    }

    private static long roundAway(double d) {
        return (long) (Math.signum(d) * Math.floor(Math.abs(d) + 0.5));
    }

    private Type assign(Node n) {
        Node lhs = n.kid(0), rhs = n.kid(1);
        if (lhs.kind == Node.K.NAME) {
            Var v = vars.get(key(lhs.text));
            if (v == null) error("syntax", CrystalParser.REMAINING, lhs.start, text.length());
            Type r = visit(rhs);
            if (v.variant) {
                // a Variant takes the type of what is assigned (Dim w() : w = Array(1))
                v = new Var(r, v.scope, true);
                vars.put(key(lhs.text), v);
            } else if (!Type.assignable(v.type, r))
                error("type", "This value must be of the same type as the variable being assigned.", rhs);
            unassigned.remove(key(lhs.text));
            lhs.type = v.type;
            return v.type;
        }
        Node name = lhs.kid(0);
        Var v = vars.get(key(name.text));
        if (v == null) error("syntax", CrystalParser.REMAINING, name.start, text.length());
        if (v.type.shape != Type.ARRAY) error("type", "An array variable name is required here.", name);
        Type i = visit(lhs.kid(1));
        if (!i.unknown() && !i.numeric()) error("type", "A number is required here.", lhs.kid(1));
        Type r = visit(rhs);
        if (!Type.assignable(v.type.element(), r))
            error("type", "This value must be of the same type as the variable being assigned.", rhs);
        return v.type.element();
    }

    private Type ifExpr(Node n) {
        Node c = n.kid(0);
        requireBoolean(c, visit(c));
        Type a = visit(n.kid(1));
        if (n.kid(2) == null) return a;
        Type b = visit(n.kid(2));
        if (basic) return Type.UNKNOWN;
        if (!Builtins.compatible(a, b))
            error("type", "This value must be of the same type as the previous 'if' clause.", n.kid(2));
        return Type.join(a, b);
    }

    private Type select(Node n) {
        Type s = visit(n.kid(0));
        if (s.base == Type.Base.STRING) comparesStrings = true;
        Type r = Type.UNKNOWN;
        for (int i = 1; i < n.kids.size(); i++) {
            Node cs = n.kids.get(i);
            int last = cs.kids.size() - 1;
            for (int j = 0; j < last; j++) {
                Node v = cs.kids.get(j);
                Node val = v.kind == Node.K.IS ? v.kid(0) : v;
                Type vt = visit(val);
                if (!s.unknown() && !vt.unknown() && !Type.sameFamily(s.base, vt.base))
                    error("type", "The 'case' values must be of the same type as the selected value.", val);
            }
            Node body = cs.kids.get(last);
            Type bt = visit(body);
            if (basic) continue;
            if (!Builtins.compatible(r, bt))
                error("type", "This value must be of the same type as the previous 'select' clause.", body);
            r = Type.join(r, bt);
        }
        return basic ? Type.UNKNOWN : r;
    }

    private Type forLoop(Node n) {
        int at = Integer.parseInt(n.op);
        Var v = vars.get(key(n.text));
        if (v != null && basic && v.type.unknown()) {
            unassigned.remove(key(n.text));
            v = new Var(Type.NUMBER, v.scope);
        }
        if (v == null || !(v.type.numeric()))
            error("syntax", "A variable name is expected here.", at, at + n.text.length());
        for (int i = 0; i < 3; i++) {
            Node b = n.kid(i);
            if (b == null) continue;
            Type t = visit(b);
            if (!t.unknown() && !t.numeric()) error("type", "A number is required here.", b);
        }
        loops.push("for");
        visit(n.kid(3));
        loops.pop();
        return Type.BOOLEAN;
    }

    private Type declaration(Node n) {
        int at = Integer.parseInt(n.op);
        if (inCustomFunction() && !"local".equals(n.scope))
            error("context", "A custom function can only use local variables.", n);
        declareAt(n.text, n.declared, n.scope, at);
        if (basic && n.declared.unknown() && n.kids.isEmpty()) {
            unassigned.add(key(n.text));
            vars.put(key(n.text), new Var(Type.UNKNOWN, n.scope, true));
        }
        if (!n.kids.isEmpty()) {
            Type v = visit(n.kid(0));
            if (!Type.assignable(n.declared, v))
                error("type", "This value must be of the same type as the variable being assigned.", n.kid(0));
        }
        refs.variable(n.text, n.scope, n.declared);
        return n.declared;
    }

    private void declare(Node d, Type t, String scope) {
        declareAt(d.text, t, scope, Integer.parseInt(d.op));
    }

    private void declareAt(String name, Type t, String scope, int at) {
        Var old = vars.get(key(name));
        if (old != null && !old.variant && (!sameType(old.type, t) || !old.scope.equals(scope)))
            error("type", "A variable cannot be redeclared with a different type.", at, at + name.length());
        vars.put(key(name), new Var(t, scope));
    }

    private static boolean sameType(Type a, Type b) {
        return a.base == b.base && a.shape == b.shape;
    }

    /** The value of a constant numeric expression, or null; a value the runtime cannot work with
     *  on the way is an error. */
    private Double constant(Node n) {
        try {
            return Fold.number(n);
        } catch (Fold.Failure f) {
            error("value", f.getMessage(), f.at);
            return null;
        }
    }
}
