package rptkit.core.formula;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * What a formula may refer to in its report (or subreport): database fields, formulas,
 * parameters, running totals, SQL expressions, groups and custom functions, with their types
 * where known.
 *
 * As JSON, every part is optional, and each of fields, formulas, parameters, runningtotals and
 * sqlexpressions is a list of names, or an object from name to type:
 * <pre>
 * {"fields": {"Orders.Amount": "xsd:decimal", "Customer.Name": "xsd:string", "Customer.Notes": "persistentMemo"},
 *  "formulas": ["total"], "parameters": {"from": "xsd:date"}, "runningtotals": [],
 *  "sqlexpressions": [], "groups": ["{Customer.Country}"], "alerts": ["Overdue"],
 *  "customfunctions": ["Margin", {"name": "Tax", "text": "Function (NumberVar x) x * 0.2"}],
 *  "types": {"{@total}": "xsd:decimal"}}
 * </pre>
 * A formula may also be given as an object with its text, so that whether it can be summarized
 * (it recurs: it depends on database fields and is not worked out while printing) and whether it
 * has a previous value can be told: in a list {"name": "total", "type": "xsd:decimal",
 * "text": "Sum({Orders.Amount})", "syntax": "Crystal"}, or in a map "total": {"type": ..., "text": ...}.
 * A memo field (persistentMemo, transientMemo, memo) cannot be summarized.
 * Names are given without braces or prefixes (a field as Table.Field). Types are as the report
 * model names them (xsd:decimal, xsd:string, xsd:dateTime, currency, ...; "array:xsd:string"
 * for a multi-value parameter). "types" gives types by formula form, as a second way. A part
 * that is left out is not checked; "groups", when given, lets group summaries be checked, and
 * "alerts" the alert names given to IsAlertEnabled, IsAlertTriggered and AlertMessage.
 */
public final class Symbols {

    /** name (lower case) -> type, per kind: 'd' database field, '@', '?', '#', '%' */
    private final Map<Character, Map<String, Type>> kinds = new HashMap<>();
    /** name (lower case) -> the name as the symbols spell it, per kind */
    private final Map<Character, Map<String, String>> spelled = new HashMap<>();
    /** memo fields (lower case), which cannot be summarized */
    private final java.util.Set<String> memos = new java.util.HashSet<>();
    /** formula (lower case) -> its text and syntax, when given */
    private final Map<String, String[]> formulaTexts = new HashMap<>();
    private final Map<String, Recurrence.Kind> recurrence = new HashMap<>();
    private final java.util.Set<String> visiting = new java.util.HashSet<>();
    private List<String> groups;
    private List<String> alerts;
    private final Map<String, CustomFunction> custom = new HashMap<>();

    static final class CustomFunction {
        final String name;
        final String text;
        final String syntax;

        CustomFunction(String name, String text, String syntax) {
            this.name = name;
            this.text = text;
            this.syntax = syntax;
        }
    }

    public static Symbols fromJson(String json) {
        Object o = Json.parse(json);
        if (!(o instanceof Map)) throw new IllegalArgumentException("symbols: expected a JSON object");
        Map<?, ?> m = (Map<?, ?>) o;
        Symbols s = new Symbols();
        s.load(m.get("fields"), 'd');
        s.load(m.get("formulas"), '@');
        s.load(m.get("parameters"), '?');
        s.load(m.get("runningtotals"), '#');
        s.load(m.get("sqlexpressions"), '%');
        Object g = m.get("groups");
        if (g instanceof List) {
            s.groups = new ArrayList<>();
            for (Object x : (List<?>) g) {
                // a date group names its condition after the field: {Orders.Date}, "monthly"
                java.util.regex.Matcher dm = DATED.matcher(String.valueOf(x));
                if (dm.matches()) s.groups.add(norm(strip(dm.group(1))) + "\n" + norm(dm.group(2)));
                else s.groups.add(norm(strip(String.valueOf(x))));
            }
        }
        Object al = m.get("alerts");
        if (al instanceof List) {
            s.alerts = new ArrayList<>();
            for (Object x : (List<?>) al) s.alerts.add(norm(String.valueOf(x)));
        }
        Object types = m.get("types");
        if (types instanceof Map) {
            for (Map.Entry<?, ?> e : ((Map<?, ?>) types).entrySet()) {
                String form = String.valueOf(e.getKey()).trim();
                char k = kindOf(form);
                String name = nameOf(form);
                Map<String, Type> names = s.kinds.get(k);
                if (names != null && names.containsKey(norm(name))) {
                    String model = e.getValue() == null ? null : String.valueOf(e.getValue());
                    names.put(norm(name), Type.fromModel(model));
                    if (k == 'd' && memo(model)) s.memos.add(norm(name));
                }
            }
        }
        Object cf = m.get("customfunctions");
        if (cf instanceof List) {
            for (Object x : (List<?>) cf) {
                if (x instanceof String) s.custom.put(norm((String) x), new CustomFunction((String) x, null, null));
                else if (x instanceof Map) {
                    Map<?, ?> c = (Map<?, ?>) x;
                    String name = String.valueOf(c.get("name"));
                    Object text = c.get("text"), syn = c.get("syntax");
                    s.custom.put(norm(name), new CustomFunction(name, text == null ? null : String.valueOf(text),
                            syn == null ? null : String.valueOf(syn)));
                }
            }
        }
        return s;
    }

    private void load(Object part, char kind) {
        if (part == null) return;
        Map<String, Type> names = new HashMap<>();
        Map<String, String> spell = new HashMap<>();
        if (part instanceof List) {
            for (Object x : (List<?>) part) {
                if (x instanceof Map) entry(kind, String.valueOf(((Map<?, ?>) x).get("name")), x, names, spell);
                else entry(kind, String.valueOf(x), null, names, spell);
            }
        } else if (part instanceof Map) {
            for (Map.Entry<?, ?> e : ((Map<?, ?>) part).entrySet())
                entry(kind, String.valueOf(e.getKey()), e.getValue(), names, spell);
        }
        kinds.put(kind, names);
        spelled.put(kind, spell);
    }

    /** One name, with its type (a model type name) or an object with type, text and syntax. */
    private void entry(char kind, String name, Object v, Map<String, Type> names, Map<String, String> spell) {
        String n = strip(name);
        String model = null;
        if (v instanceof Map) {
            Map<?, ?> o = (Map<?, ?>) v;
            if (o.get("type") != null) model = String.valueOf(o.get("type"));
            if (kind == '@' && o.get("text") != null)
                formulaTexts.put(norm(n), new String[] {String.valueOf(o.get("text")),
                        o.get("syntax") == null ? "Crystal" : String.valueOf(o.get("syntax"))});
        } else if (v != null) {
            model = String.valueOf(v);
        }
        names.put(norm(n), Type.fromModel(model));
        spell.put(norm(n), n);
        if (kind == 'd' && memo(model)) memos.add(norm(n));
    }

    private static boolean memo(String model) {
        if (model == null) return false;
        String m = model.trim().toLowerCase(Locale.ROOT);
        return m.equals("persistentmemo") || m.equals("transientmemo") || m.equals("memo");
    }

    /** A name as given in the symbols: with or without its braces and prefix. */
    private static String strip(String s) {
        s = s.trim();
        if (s.startsWith("{") && s.endsWith("}")) return nameOf(s);
        return s;
    }

    static String norm(String s) {
        return s.trim().toLowerCase(Locale.ROOT);
    }

    /** The kind of a field reference in formula form: 'd' database field, '@', '?', '#', '%'. */
    static char kindOf(String form) {
        String in = form.substring(1, form.length() - 1).trim();
        if (!in.isEmpty() && "@?#%".indexOf(in.charAt(0)) >= 0) return in.charAt(0);
        return 'd';
    }

    /** The name inside a formula form, without braces and prefix. */
    static String nameOf(String form) {
        String in = form.substring(1, form.length() - 1).trim();
        if (!in.isEmpty() && "@?#%".indexOf(in.charAt(0)) >= 0) return in.substring(1).trim();
        return in;
    }

    /** Whether references of this kind are checked (the kind was given). */
    boolean checks(char kind) {
        return kinds.containsKey(kind);
    }

    /** A name as the symbols spell it (Lines.Credit for lines.credit), or the name as given. */
    String spelling(char kind, String name) {
        Map<String, String> m = spelled.get(kind);
        String s = m == null ? null : m.get(norm(name));
        return s == null ? name : s;
    }

    /** Whether a database field is a memo, which cannot be summarized. */
    boolean isMemo(String name) {
        return memos.contains(norm(name));
    }

    /** Whether a formula recurs (can be summarized), is worked out while printing (has no
     *  previous value either), or is constant; UNKNOWN when its text is not given. */
    Recurrence.Kind recurrence(String formula) {
        String k = norm(formula);
        Recurrence.Kind r = recurrence.get(k);
        if (r != null) return r;
        String[] t = formulaTexts.get(k);
        if (t == null || !visiting.add(k)) return Recurrence.Kind.UNKNOWN;
        try {
            boolean basic = t[1].equalsIgnoreCase("basic");
            r = Recurrence.of(t[0], basic, this);
            // a formula with an error neither recurs nor is worked out while printing (measured:
            // Count({@f}) is rejected, Previous({@f}) is not)
            if (r != Recurrence.Kind.UNKNOWN && r != Recurrence.Kind.CONSTANT && !FormulaChecker.check(t[0], basic ? FormulaChecker.Syntax.BASIC
                    : FormulaChecker.Syntax.CRYSTAL, FormulaChecker.Context.FORMULA, this).ok())
                r = Recurrence.Kind.CONSTANT;
        } finally {
            visiting.remove(k);
        }
        recurrence.put(k, r);
        return r;
    }

    /** Whether a formula recurs: it reads the database and is not worked out while printing (a chart's or a sort's
     *  field must). A formula whose text is not given counts as recurring. */
    public boolean recurs(String formula) {
        Recurrence.Kind k = recurrence(formula);
        return k == Recurrence.Kind.RECURRING || k == Recurrence.Kind.UNKNOWN;
    }

    boolean has(char kind, String name) {
        Map<String, Type> m = kinds.get(kind);
        return m != null && m.containsKey(norm(name));
    }

    Type type(char kind, String name) {
        Map<String, Type> m = kinds.get(kind);
        if (m == null) return Type.UNKNOWN;
        Type t = m.get(norm(name));
        return t == null ? Type.UNKNOWN : t;
    }

    boolean checksGroups() {
        return groups != null;
    }

    static final java.util.regex.Pattern DATED = java.util.regex.Pattern.compile("\\s*(\\{[^}]*\\})\\s*,\\s*\"([^\"]*)\"\\s*");

    /** Whether a group is on the field, with the date condition given (null: any). */
    boolean isGroup(String form, String condition) {
        if (groups == null) return false;
        String f = norm(nameOf(form));
        for (String x : groups) {
            int nl = x.indexOf('\n');
            if (!(nl < 0 ? x : x.substring(0, nl)).equals(f)) continue;
            if (condition == null || nl < 0 || x.substring(nl + 1).equals(norm(condition))) return true;
        }
        return false;
    }

    /** Whether the alert names are known; and whether one is the name of an alert. */
    boolean checksAlerts() {
        return alerts != null;
    }

    boolean hasAlert(String name) {
        return alerts != null && alerts.contains(norm(name));
    }

    CustomFunction customFunction(String name) {
        return custom.get(norm(name));
    }

    boolean checksCustomFunctions() {
        return !custom.isEmpty();
    }
}
