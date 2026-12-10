package rptkit.core.formula;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Crystal syntax's built-in functions and constants, with the argument types each accepts.
 *
 * The table (BuiltinData) has one line per function: {@code Name|flags|sig;sig;...}. A sig is
 * argument codes joined by ',', then '>' and the return code; a trailing '!' marks a summary over
 * a group, whose last field must be a group of the report. Argument codes: N number, C currency,
 * S string, B boolean, D date, T time, DT date-time, NA number array, SA string array, NR number
 * range, and FN, FS, FDT for a field (not just a value) of number, string or date-time type.
 * Return codes are the same letters, with A for an array, R for a range, and X for "depends".
 * Flags: b usable bare (without parentheses), f only in a formatting (condition) formula,
 * x only in a cross-tab's formatting formula.
 *
 * IIf, Switch, Choose, MakeArray and HasValue take any number or any type of arguments and are
 * written out in {@link #callSpecial}.
 */
final class Builtins {

    static final class Sig {
        final String[] params;
        final String ret;
        final boolean group;

        Sig(String[] params, String ret, boolean group) {
            this.params = params;
            this.ret = ret;
            this.group = group;
        }
    }

    static final class Fn {
        final String name;
        final boolean bare;
        final boolean formatting;
        final boolean crosstab;
        final List<Sig> sigs = new ArrayList<>();

        Fn(String name, String flags) {
            this.name = name;
            this.bare = flags.contains("b");
            this.formatting = flags.contains("f");
            this.crosstab = flags.contains("x");
        }
    }

    private static final Map<String, Fn> FNS = new HashMap<>();

    /** Functions whose return type the probes could not see (their probe calls fail on values). */
    private static final Map<String, String> RETURNS = new HashMap<>();

    static final Set<String> SPECIAL = new HashSet<>(Arrays.asList("iif", "switch", "choose", "makearray", "hasvalue"));

    /** Summaries: they take only fields that recur (not parameters nor running totals). */
    static final Set<String> SUMMARIES = new HashSet<>(Arrays.asList(
            "sum", "average", "count", "distinctcount", "maximum", "minimum", "stddev", "populationstddev",
            "variance", "populationvariance", "median", "mode", "nthlargest", "nthsmallest", "nthmostfrequent",
            "pthpercentile", "percentofsum", "percentofaverage", "percentofmaximum", "percentofminimum",
            "percentofcount", "percentofdistinctcount", "correlation", "covariance", "weightedaverage"));

    static final Set<String> EVALUATION_TIME = new HashSet<>(Arrays.asList(
            "whileprintingrecords", "whilereadingrecords", "beforereadingrecords", "evaluateafter"));

    /** Special fields: what the designer lists under Special Fields. */
    static final Set<String> SPECIAL_FIELDS = new HashSet<>(Arrays.asList(
            "pagenumber", "pagenofm", "totalpagecount", "printdate", "printtime", "datadate", "datatime",
            "modificationdate", "modificationtime", "recordnumber", "groupnumber", "reporttitle", "reportcomments",
            "fileauthor", "filecreationdate", "filename", "recordselection", "groupselection", "printtimezone",
            "datatimezone", "contentlocale", "currentceusername", "currentceuserid", "currentceusertimezone",
            "horizontalpagenumber"));

    static {
        RETURNS.put("alertmessage", "S");
        RETURNS.put("isalertenabled", "B");
        RETURNS.put("isalerttriggered", "B");
        RETURNS.put("amordegrc", "N");
        RETURNS.put("currentcolumnindex", "N");
        RETURNS.put("currentrowindex", "N");
        RETURNS.put("currentsummaryindex", "N");
        RETURNS.put("dateadd", "DT");
        RETURNS.put("datediff", "N");
        RETURNS.put("datepart", "N");
        RETURNS.put("groupname", "S");
        for (String line : BuiltinData.LINES) {
            String[] parts = line.split("\\|", -1);
            Fn f = new Fn(parts[0], parts[1]);
            String key = parts[0].toLowerCase(Locale.ROOT);
            if (!parts[2].isEmpty()) {
                for (String s : parts[2].split(";")) {
                    int gt = s.indexOf('>');
                    String args = s.substring(0, gt);
                    String ret = s.substring(gt + 1);
                    boolean group = ret.endsWith("!");
                    if (group) ret = ret.substring(0, ret.length() - 1);
                    if (ret.equals("X") && RETURNS.containsKey(key)) ret = RETURNS.get(key);
                    f.sigs.add(new Sig(args.isEmpty() ? new String[0] : args.split(","), ret, group));
                }
            }
            FNS.put(key, f);
        }
        // a summary over a group returns what the summary of the whole report does
        for (Fn f : FNS.values()) {
            for (int i = 0; i < f.sigs.size(); i++) {
                Sig s = f.sigs.get(i);
                if (!s.ret.equals("X") || s.params.length == 0) continue;
                for (Sig o : f.sigs) {
                    if (o.params.length == 1 && o.params[0].equals(s.params[0]) && !o.ret.equals("X")) {
                        f.sigs.set(i, new Sig(s.params, o.ret, s.group));
                        break;
                    }
                }
            }
        }
        // the group forms take a group field of any type in each group place (measured:
        // NthLargest(2, {number}, {string group}), WeightedAverage(x, y, {string group})), and
        // summarize what the whole-report form does (NthLargest(2, {string}, {group}) is a string)
        for (Fn f : FNS.values()) {
            boolean grouped = false;
            for (Sig g : f.sigs) grouped |= g.group;
            if (!grouped || f.name.equalsIgnoreCase("GroupName")) continue;
            Set<String> have = new HashSet<>();
            for (Sig g : f.sigs) have.add(String.join(",", g.params));
            List<Sig> more = new ArrayList<>();
            for (Sig o : f.sigs) {
                if (o.group || o.params.length == 0 || !o.params[o.params.length - 1].startsWith("F")) continue;
                for (String gt : new String[] {"FN", "FS", "FDT"}) {
                    String[] p = Arrays.copyOf(o.params, o.params.length + 1);
                    p[p.length - 1] = gt;
                    if (have.add(String.join(",", p))) more.add(new Sig(p, o.ret, true));
                }
            }
            for (Sig g : f.sigs) {
                if (!g.group || g.params.length < 2) continue;
                int places = f.name.toLowerCase(Locale.ROOT).startsWith("percentof") && g.params.length == 3 ? 2 : 1;
                for (String[] p : groupPlaces(g.params, places)) {
                    if (have.add(String.join(",", p))) more.add(new Sig(p, g.ret, true));
                }
            }
            f.sigs.addAll(more);
            // a date, time or date-time group takes its condition after it: Sum ({x}, {date}, "monthly")
            for (Sig g : new ArrayList<>(f.sigs)) {
                if (!g.group || !g.params[g.params.length - 1].equals("FDT")) continue;
                String[] p = Arrays.copyOf(g.params, g.params.length + 1);
                p[p.length - 1] = "S";
                if (have.add(String.join(",", p))) f.sigs.add(new Sig(p, g.ret, true));
            }
        }
        for (String s : SPECIAL) FNS.put(s, new Fn(s, ""));
    }

    /** The parameter lists with the last 'places' parameters replaced by a field of each type. */
    private static List<String[]> groupPlaces(String[] params, int places) {
        List<String[]> out = new ArrayList<>();
        out.add(params.clone());
        for (int k = params.length - places; k < params.length; k++) {
            List<String[]> next = new ArrayList<>();
            for (String[] p : out) {
                for (String gt : new String[] {"FN", "FS", "FDT"}) {
                    String[] q = p.clone();
                    q[k] = gt;
                    next.add(q);
                }
            }
            out = next;
        }
        return out;
    }

    private Builtins() {
    }

    static Fn get(String name) {
        return FNS.get(name.toLowerCase(Locale.ROOT));
    }

    static Set<String> names() {
        Set<String> out = new LinkedHashSet<>();
        for (Fn f : FNS.values()) out.add(f.name);
        return Collections.unmodifiableSet(out);
    }

    /** An argument as the checker sees it. */
    static final class Arg {
        final Type type;
        final boolean field;      // a field reference, not just a value
        final char fieldKind;     // 'd' database, '@' formula, '?' parameter, '#' running total, '%' SQL expression
        final Node node;

        Arg(Type type, boolean field, char fieldKind, Node node) {
            this.type = type;
            this.field = field;
            this.fieldKind = fieldKind;
            this.node = node;
        }
    }

    /** The result of resolving a call: a return type, or an error message (and the argument it is about). */
    static final class Resolved {
        final Type type;
        final String error;
        final Node at;
        final boolean group;

        Resolved(Type type, String error, Node at, boolean group) {
            this.type = type;
            this.error = error;
            this.at = at;
            this.group = group;
        }
    }

    static Resolved resolve(Fn f, List<Arg> args, Node call) {
        String key = f.name.toLowerCase(Locale.ROOT);
        if (SPECIAL.contains(key)) return callSpecial(key, args, call);
        String noMatch = "The function call does not match any overloads of " + key + ".";
        List<Sig> exact = new ArrayList<>();
        for (Sig s : f.sigs) {
            if (s.params.length != args.size()) continue;
            boolean ok = true;
            for (int i = 0; i < args.size() && ok; i++) ok = accepts(s.params[i], args.get(i));
            if (ok) exact.add(s);
        }
        if (!exact.isEmpty()) {
            Sig first = exact.get(0);
            Type t = typeOf(first.ret);
            for (Sig s : exact) if (!s.ret.equals(first.ret)) t = Type.UNKNOWN;
            return new Resolved(t, null, null, first.group);
        }
        // a looser match, for argument types the probes did not try: per signature, a field of any
        // type where fields of all three probed types are taken in that place, an array of any type
        // where both probed arrays are, and a range of any type where a number range is
        for (Sig sg : f.sigs) {
            if (sg.params.length != args.size()) continue;
            boolean ok = true;
            for (int i = 0; i < args.size() && ok; i++) {
                if (accepts(sg.params[i], args.get(i))) continue;
                Set<String> codes = new HashSet<>();
                for (Sig o : f.sigs) if (o.params.length == args.size()) codes.add(o.params[i]);
                ok = loose(sg.params[i], codes, args.get(i));
            }
            if (ok) return new Resolved(typeOf(sg.ret), null, null, sg.group);
        }
        return new Resolved(Type.UNKNOWN, noMatch, call, false);
    }

    private static boolean accepts(String code, Arg a) {
        Type t = a.type;
        if (t.unknown()) {
            if (t.shape == Type.SCALAR) return !code.endsWith("A") && !code.endsWith("R");
            return code.endsWith(t.shape == Type.ARRAY ? "A" : "R");
        }
        switch (code) {
            case "N": return t.is(Type.Base.NUMBER);
            case "C": return t.is(Type.Base.CURRENCY);
            case "S": return t.is(Type.Base.STRING);
            case "B": return t.is(Type.Base.BOOLEAN);
            case "D": return t.is(Type.Base.DATE);
            case "T": return t.is(Type.Base.TIME);
            case "DT": return t.is(Type.Base.DATETIME);
            case "NA": return t.shape == Type.ARRAY && (t.base == Type.Base.NUMBER || t.base == Type.Base.CURRENCY);
            case "SA": return t.shape == Type.ARRAY && t.base == Type.Base.STRING;
            case "NR": return t.shape == Type.RANGE;
            case "FN": return a.field && t.numeric();
            case "FS": return a.field && t.is(Type.Base.STRING);
            case "FDT": return a.field && t.dateLike();
            default: return false;
        }
    }

    private static boolean loose(String code, Set<String> codes, Arg a) {
        Type t = a.type;
        if (code.startsWith("F") && a.field && t.scalar() && codes.contains("FN") && codes.contains("FS")
                && codes.contains("FDT")) return true;
        if ((code.equals("NA") || code.equals("SA")) && t.shape == Type.ARRAY && codes.contains("NA") && codes.contains("SA"))
            return true;
        return code.equals("NR") && t.shape == Type.RANGE;
    }

    static Type typeOf(String code) {
        if (code.equals("X")) return Type.UNKNOWN;
        int shape = Type.SCALAR;
        String b = code;
        if (code.length() > 1 && code.endsWith("A") && !code.equals("A")) {
            shape = Type.ARRAY;
            b = code.substring(0, code.length() - 1);
        } else if (code.length() > 1 && code.endsWith("R")) {
            shape = Type.RANGE;
            b = code.substring(0, code.length() - 1);
        }
        Type.Base base;
        switch (b) {
            case "N": base = Type.Base.NUMBER; break;
            case "C": base = Type.Base.CURRENCY; break;
            case "S": base = Type.Base.STRING; break;
            case "B": base = Type.Base.BOOLEAN; break;
            case "D": base = Type.Base.DATE; break;
            case "T": base = Type.Base.TIME; break;
            case "DT": base = Type.Base.DATETIME; break;
            default: base = Type.Base.UNKNOWN;
        }
        return Type.of(base, shape);
    }

    private static Resolved callSpecial(String key, List<Arg> args, Node call) {
        String notEnough = "Not enough arguments have been given to this function.";
        String noMatch = "The function call does not match any overloads of " + key + ".";
        switch (key) {
            case "iif": {
                if (args.size() != 3) return new Resolved(Type.UNKNOWN, noMatch, call, false);
                if (!args.get(0).type.unknown() && !args.get(0).type.is(Type.Base.BOOLEAN))
                    return new Resolved(Type.UNKNOWN, noMatch, call, false);
                Type a = args.get(1).type, b = args.get(2).type;
                if (!compatible(a, b))
                    return new Resolved(Type.UNKNOWN, "The second and third arguments must be of the same type.", call, false);
                return new Resolved(Type.join(a, b), null, null, false);
            }
            case "switch": {
                if (args.size() < 2 || args.size() % 2 != 0) return new Resolved(Type.UNKNOWN, notEnough, call, false);
                Type r = Type.UNKNOWN;
                for (int i = 0; i < args.size(); i += 2) {
                    Type c = args.get(i).type;
                    if (!c.unknown() && !c.is(Type.Base.BOOLEAN))
                        return new Resolved(Type.UNKNOWN, "The odd arguments must all be boolean.", args.get(i).node, false);
                    Type v = args.get(i + 1).type;
                    if (!compatible(r, v))
                        return new Resolved(Type.UNKNOWN, "The even arguments must be of the same type.", args.get(i + 1).node, false);
                    r = Type.join(r, v);
                }
                return new Resolved(r, null, null, false);
            }
            case "choose": {
                if (args.size() < 2) return new Resolved(Type.UNKNOWN, notEnough, call, false);
                if (!args.get(0).type.unknown() && !args.get(0).type.numeric())
                    return new Resolved(Type.UNKNOWN, noMatch, call, false);
                Type r = Type.UNKNOWN;
                for (int i = 1; i < args.size(); i++) {
                    Type v = args.get(i).type;
                    if (!compatible(r, v))
                        return new Resolved(Type.UNKNOWN, "The second and following arguments must be of the same type.", args.get(i).node, false);
                    r = Type.join(r, v);
                }
                return new Resolved(r, null, null, false);
            }
            case "makearray": {
                // MakeArray(a, b, ...): values of one type; the first may be an array, whose
                // elements the rest join, but no other may be
                if (args.isEmpty()) return new Resolved(Type.UNKNOWN, notEnough, call, false);
                Type first = args.get(0).type;
                Type r = first.shape == Type.ARRAY ? first.element() : first;
                boolean ranges = first.shape == Type.RANGE;
                for (int i = 1; i < args.size(); i++) {
                    Arg a = args.get(i);
                    if (a.type.shape == Type.ARRAY)
                        return new Resolved(Type.UNKNOWN, "An array cannot be an element of another array.", a.node, false);
                    if (a.type.shape == Type.RANGE) ranges = true;
                    if (!Type.sameFamily(r.base, a.type.base))
                        return new Resolved(Type.UNKNOWN, "All elements of an array must be of the same type.", a.node, false);
                    r = Type.join(r, Type.of(a.type.base, Type.SCALAR));
                }
                if (ranges) return new Resolved(Type.of(r.base, Type.ARRAY), null, null, false);
                return new Resolved(Type.of(r.base, Type.ARRAY), null, null, false);
            }
            case "hasvalue": {
                if (args.size() != 1 || !(args.get(0).field && args.get(0).fieldKind == '?'))
                    return new Resolved(Type.UNKNOWN, noMatch, call, false);
                return new Resolved(Type.BOOLEAN, null, null, false);
            }
            default:
                return new Resolved(Type.UNKNOWN, null, null, false);
        }
    }

    /** Whether two values could be the two branches of an If: one family and one shape. */
    static boolean compatible(Type a, Type b) {
        if (a.unknown() || b.unknown()) return true;
        return a.shape == b.shape && Type.sameFamily(a.base, b.base);
    }
}
