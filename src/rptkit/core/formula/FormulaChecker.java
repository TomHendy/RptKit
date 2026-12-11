package rptkit.core.formula;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import rptkit.core.formula.Lexer.Kind;
import rptkit.core.formula.Lexer.Token;

/**
 * Checks Crystal Reports formula text without the Crystal runtime: syntax (Crystal or Basic),
 * the names it uses, and the types of its values, as the runtime does when it compiles a
 * formula. It also lists what the formula refers to.
 *
 * <pre>
 * Result r = FormulaChecker.check("{Orders.Amount} * 1.06", Syntax.CRYSTAL, Context.FORMULA, symbols);
 * r.ok();   r.errors();   r.warnings();   r.references().get("fields");
 * </pre>
 *
 * With no symbols (null), references are listed but not checked, and their types are unknown,
 * so only what holds whatever they are is reported.
 */
public final class FormulaChecker {

    public enum Syntax { CRYSTAL, BASIC }

    /**
     * Where the formula is used. A condition formula (an x+2 button) may use the formatting
     * functions (CurrentFieldValue, DefaultAttribute, the cross-tab ones); a selection formula
     * must give a boolean; a custom function may return an array.
     */
    public enum Context { FORMULA, CONDITION, SELECTION, CUSTOM_FUNCTION }

    private FormulaChecker() {
    }

    public static final class Result {
        private final List<Diagnostic> errors;
        private final List<Diagnostic> warnings;
        private final References refs;
        private final String type;
        boolean comparesStrings;

        Result(List<Diagnostic> errors, List<Diagnostic> warnings, References refs, String type) {
            this.errors = Collections.unmodifiableList(errors);
            this.warnings = Collections.unmodifiableList(warnings);
            this.refs = refs;
            this.type = type;
        }

        /**
         * No errors and no warnings: what the runtime would accept, as far as the symbols tell. A
         * warning (a field, formula, function or name the symbols do not know) is something the
         * runtime rejects too, so a formula with one is not ok.
         */
        public boolean ok() {
            return errors.isEmpty() && warnings.isEmpty();
        }

        /** No errors: what is wrong, if anything, is only names the symbols do not know. */
        public boolean noErrors() {
            return errors.isEmpty();
        }

        public List<Diagnostic> errors() {
            return errors;
        }

        public List<Diagnostic> warnings() {
            return warnings;
        }

        public References references() {
            return refs;
        }

        /** The text compares strings (the SDK's option byte 11). */
        public boolean comparesStrings() {
            return comparesStrings;
        }

        /** The type of the formula's value (number, string, dateTime, ...), or unknown. */
        public String type() {
            return type;
        }

        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("ok", ok());
            m.put("type", type);
            List<Object> e = new ArrayList<>();
            for (Diagnostic d : errors) e.add(d.toMap());
            List<Object> w = new ArrayList<>();
            for (Diagnostic d : warnings) w.add(d.toMap());
            m.put("errors", e);
            m.put("warnings", w);
            m.put("references", refs.toMap());
            return m;
        }

        public String toJson() {
            return Json.write(toMap());
        }
    }

    /** The runtime's message when a formula is too deeply nested for it. */
    static final String TOO_DEEP = "Processing this formula has failed due to a stack overflow error. "
            + "Please reduce the formula complexity or increase the stack size.";

    public static Result check(String text, Syntax syntax, Context ctx, Symbols symbols) {
        try {
            return checkOnce(text, syntax, ctx, symbols);
        } catch (StackOverflowError e) {
            List<Diagnostic> errors = new ArrayList<>();
            errors.add(new Diagnostic("syntax", TOO_DEEP, 0, 0, text));
            return new Result(errors, new ArrayList<>(), new References(), "unknown");
        }
    }

    private static Result checkOnce(String text, Syntax syntax, Context ctx, Symbols symbols) {
        References refs = new References();
        List<Diagnostic> errors = new ArrayList<>();
        Node root, params = null;
        boolean basic = syntax == Syntax.BASIC;
        BasicParser bp = null;
        try {
            if (basic) {
                bp = BasicParser.of(text);
                root = bp.formula(ctx == Context.CUSTOM_FUNCTION);
                params = bp.params;
            } else {
                CrystalParser p = CrystalParser.of(text);
                root = p.formula(ctx == Context.CUSTOM_FUNCTION);
                params = p.params;
            }
        } catch (ParseError e) {
            errors.add(new Diagnostic("syntax", e.getMessage(), e.start, e.end, text));
            // list the references the text names, even though it does not parse
            List<Token> ts = basic ? Lexer.basic(text) : Lexer.crystal(text);
            for (Token t : ts) if (t.kind == Kind.FIELD) refs.field(Symbols.kindOf(t.text), Symbols.nameOf(t.text));
            return new Result(errors, new ArrayList<>(), refs, "unknown");
        }
        Checker c = new Checker(text, ctx, symbols, basic, refs, 0);
        if (bp != null) {
            c.result = bp.result;
            c.returns = bp.returns;
        }
        Type t = c.formula(root, params);
        Result res = new Result(c.errors, c.warnings, refs, t.name());
        res.comparesStrings = c.comparesStrings;
        return res;
    }

    /** The names of the built-in functions and constants the checker knows. */
    public static java.util.Set<String> builtins() {
        return Builtins.names();
    }
}
