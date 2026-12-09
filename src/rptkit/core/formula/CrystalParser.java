package rptkit.core.formula;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import rptkit.core.formula.Lexer.Kind;
import rptkit.core.formula.Lexer.Token;

/**
 * Parses Crystal syntax into a tree of {@link Node}s. Stops at the first syntax error.
 *
 * Operator precedence, loosest first, as measured on the runtime:
 * := (right to left); Or, Eqv, Imp; Xor; And; one of = <> In Like StartsWith; one of < > <= >=
 * (so 1 < 2 = true is (1 < 2) = true, but 1 = 1 = true and 1 < 2 < 3 do not parse); &; ranges
 * (To _To To_ _To_, and the prefixes UpTo UpFrom and their _ forms); + -; Mod; \; * / %; the
 * prefixes - + Not $; ^ (whose right side takes no prefix: 2 ^ -1 does not parse); subscripts [ ].
 */
final class CrystalParser {

    static final String EXPECTED = "A number, currency amount, boolean, date, time, date-time, or string is expected here.";
    static final String REMAINING = "The remaining text does not appear to be part of the formula.";

    static final Set<String> TYPES = new HashSet<>(Arrays.asList(
            "numbervar", "currencyvar", "stringvar", "booleanvar", "datevar", "timevar", "datetimevar"));
    static final Set<String> SCOPES = new HashSet<>(Arrays.asList("local", "global", "shared"));

    /** Words that cannot name a variable nor start an expression on their own. */
    static final Set<String> RESERVED = new HashSet<>(Arrays.asList(
            "and", "array", "case", "default", "do", "else", "eqv", "exit", "for", "if", "imp", "in", "is",
            "like", "mod", "not", "or", "preserve", "range", "redim", "select", "startswith", "step", "then",
            "to", "_to", "to_", "_to_", "upto", "upto_", "upfrom", "upfrom_", "while", "xor", "true", "false",
            "yes", "no", "local", "global", "shared", "numbervar", "currencyvar", "stringvar", "booleanvar",
            "datevar", "timevar", "datetimevar", "function", "optional"));

    private static final Set<String> NOT_START = new HashSet<>(Arrays.asList(
            "and", "array", "case", "default", "else", "eqv", "imp", "in", "is", "like", "mod", "or",
            "preserve", "range", "startswith", "step", "then", "to", "_to", "to_", "_to_", "xor", "optional"));

    private static final Set<String> EQUALITY = new HashSet<>(Arrays.asList("=", "<>", "in", "like", "startswith"));
    private static final Set<String> ORDER = new HashSet<>(Arrays.asList("<", ">", "<=", ">="));
    private static final Set<String> RANGE_INFIX = new HashSet<>(Arrays.asList("to", "_to", "to_", "_to_"));
    private static final Set<String> RANGE_PREFIX = new HashSet<>(Arrays.asList("upto", "upto_", "upfrom", "upfrom_"));

    private final List<Token> toks;
    private final String src;
    private int p;
    private boolean stopAtTo;

    /** A custom function's parameters, when the text is one (Function (...) body). */
    Node params;
    /** Checking a custom function: a variable declared without a scope is local, not global. */
    private boolean customFunction;

    private CrystalParser(String src) {
        this.src = src;
        this.toks = Lexer.crystal(src);
    }

    static CrystalParser of(String src) {
        return new CrystalParser(src);
    }

    List<Token> tokens() {
        return toks;
    }

    /** The whole formula: statements separated by ';'. */
    Node formula(boolean customFunction) {
        this.customFunction = customFunction;
        if (customFunction && word(peek()).equals("function")) functionHeader();
        Node b = statements();
        Token t = peek();
        if (t.kind != Kind.EOF) {
            if (t.kind == Kind.BAD) throw new ParseError(t.error, t.start, t.end);
            throw new ParseError(REMAINING, t.start, src.length());
        }
        return b;
    }

    private void functionHeader() {
        Token f = next();
        if (peek().kind == Kind.IDENT && !RESERVED.contains(word(peek())) && peek(1).is("(")) next();
        expect("(", "The ( is missing.");
        params = new Node(Node.K.BLOCK, f.start, f.end);
        if (!peek().is(")")) {
            while (true) {
                Token st = peek();
                boolean optional = false;
                if (word(st).equals("optional")) {
                    next();
                    optional = true;
                }
                Node d = declaration(true);
                if (optional && d.kids.isEmpty())
                    throw new ParseError("An optional parameter needs a default value.", st.start, peek().start);
                params.add(d);
                if (peek().is(",")) {
                    next();
                    continue;
                }
                break;
            }
        }
        expect(")", "The ) is missing.");
    }

    private Node statements() {
        Node block = new Node(Node.K.BLOCK, peek().start, peek().start);
        while (true) {
            Token t = peek();
            if (t.is(";")) {
                next();
                continue;
            }
            if (!startsExpression(t)) break;
            if (t.is("(") && emptyParens()) {
                // "()" (or "(;)") stands as a statement of its own, and nowhere else
                continue;
            }
            block.add(expr());
            if (peek().is(";")) {
                next();
                continue;
            }
            break;
        }
        return block;
    }

    /** At "(", when only semicolons come before the matching ")": consumes them all. */
    private boolean emptyParens() {
        int q = p + 1;
        while (toks.get(q).is(";")) q++;
        Token close = toks.get(q);
        if (!(close.kind == Kind.OP && close.text.equals(")"))) return false;
        Token after = toks.get(Math.min(q + 1, toks.size() - 1));
        if (!(after.is(";") || after.kind == Kind.EOF || after.is(")"))) return false;
        p = q + 1;
        return true;
    }

    private boolean startsExpression(Token t) {
        switch (t.kind) {
            case NUMBER: case STRING: case DATE: case FIELD: case BAD:
                return true;
            case IDENT:
                return !NOT_START.contains(word(t));
            case OP:
                return t.is("(") || t.is("[") || t.is("-") || t.is("+") || t.is("$");
            default:
                return false;
        }
    }

    Node expr() {
        Node left = or();
        Token t = peek();
        if (t.is(":=")) {
            if (!(left.kind == Node.K.NAME || (left.kind == Node.K.SUBSCRIPT && left.kid(0).kind == Node.K.NAME)))
                throw new ParseError(REMAINING, t.start, src.length());
            next();
            Node right = expr();
            return new Node(Node.K.ASSIGN, left.start, right.end).add(left, right);
        }
        return left;
    }

    private Node or() {
        Node l = xor();
        while (true) {
            String w = word(peek());
            if (!(w.equals("or") || w.equals("eqv") || w.equals("imp"))) return l;
            next();
            l = binary(w, l, xor());
        }
    }

    private Node xor() {
        Node l = and();
        while (word(peek()).equals("xor")) {
            next();
            l = binary("xor", l, and());
        }
        return l;
    }

    private Node and() {
        Node l = compare();
        while (word(peek()).equals("and")) {
            next();
            l = binary("and", l, compare());
        }
        return l;
    }

    private Node compare() {
        Node l = order();
        String w = word(peek());
        if (EQUALITY.contains(w)) {
            next();
            l = binary(w, l, order());
        }
        return l;
    }

    private Node order() {
        Node l = concat();
        String w = word(peek());
        if (ORDER.contains(w)) {
            next();
            l = binary(w, l, concat());
        }
        return l;
    }

    private Node concat() {
        Node l = range();
        while (peek().is("&")) {
            next();
            l = binary("&", l, range());
        }
        return l;
    }

    private Node range() {
        Token t = peek();
        String w = word(t);
        if (RANGE_PREFIX.contains(w)) {
            next();
            Node r = additive();
            Node n = new Node(Node.K.RANGE, t.start, r.end);
            n.op = w;
            n.kids.add(null);
            n.kids.add(r);
            return n;
        }
        Node l = additive();
        w = word(peek());
        if (!stopAtTo && RANGE_INFIX.contains(w)) {
            next();
            Node r = additive();
            Node n = new Node(Node.K.RANGE, l.start, r.end).add(l, r);
            n.op = w;
            return n;
        }
        return l;
    }

    private Node additive() {
        Node l = mod();
        while (peek().is("+") || peek().is("-")) {
            String op = next().text;
            l = binary(op, l, mod());
        }
        return l;
    }

    private Node mod() {
        Node l = intDiv();
        while (word(peek()).equals("mod")) {
            next();
            l = binary("mod", l, intDiv());
        }
        return l;
    }

    private Node intDiv() {
        Node l = multiplicative();
        while (peek().is("\\")) {
            next();
            l = binary("\\", l, multiplicative());
        }
        return l;
    }

    private Node multiplicative() {
        Node l = unary();
        while (peek().is("*") || peek().is("/") || peek().is("%")) {
            String op = next().text;
            l = binary(op, l, unary());
        }
        return l;
    }

    private Node unary() {
        Token t = peek();
        if (t.is("-") || t.is("+") || t.is("$") || word(t).equals("not")) {
            next();
            Node e = unary();
            Node n = new Node(Node.K.UNARY, t.start, e.end).add(e);
            n.op = word(t);
            return n;
        }
        return power();
    }

    private Node power() {
        Node l = postfix();
        if (peek().is("^")) {
            next();
            l = binary("^", l, power());
        }
        return l;
    }

    private Node postfix() {
        Node e = primary();
        while (peek().is("[")) {
            next();
            boolean save = stopAtTo;
            stopAtTo = false;
            Node i = expr();
            stopAtTo = save;
            Token close = expect("]", "The ] is missing.");
            Node s = new Node(Node.K.SUBSCRIPT, e.start, close.end).add(e, i);
            s.end = close.end;
            e = s;
        }
        return e;
    }

    private Node primary() {
        Token t = peek();
        switch (t.kind) {
            case NUMBER: {
                next();
                Node n = new Node(Node.K.NUMBER, t.start, t.end);
                n.text = t.text;
                return n;
            }
            case STRING: {
                next();
                Node n = new Node(Node.K.STRING, t.start, t.end);
                n.text = t.text;
                return n;
            }
            case DATE: {
                next();
                Node n = new Node(Node.K.DATE, t.start, t.end);
                n.text = t.text;
                return n;
            }
            case FIELD: {
                next();
                Node n = new Node(Node.K.FIELD, t.start, t.end);
                n.text = t.text;
                return n;
            }
            case BAD:
                throw new ParseError(t.error, t.start, t.end);
            case OP:
                if (t.is("(")) return parens();
                if (t.is("[")) return arrayLiteral();
                throw new ParseError(EXPECTED, t.start, t.end);
            case IDENT:
                return named(t.text);
            default:
                throw new ParseError(EXPECTED, t.start, t.end);
        }
    }

    private Node named(String text) {
        Token t = peek();
        String w = text.toLowerCase(Locale.ROOT);
        switch (w) {
            case "true": case "false": case "yes": case "no": {
                next();
                Node n = new Node(Node.K.BOOL, t.start, t.end);
                n.text = (w.equals("true") || w.equals("yes")) ? "true" : "false";
                return n;
            }
            case "if": return ifExpr();
            case "select": return select();
            case "for": return forLoop();
            case "while": return whileLoop();
            case "do": return doLoop();
            case "exit": return exit();
            case "redim": return redim();
            default:
        }
        if (SCOPES.contains(w) || TYPES.contains(w)) return declaration(false);
        if (RESERVED.contains(w)) throw new ParseError(EXPECTED, t.start, t.end);
        next();
        if (w.equals("isnull") && (peek().kind == Kind.FIELD || (peek().kind == Kind.IDENT && !RESERVED.contains(word(peek()))))) {
            // IsNull alone may be called without parentheses: IsNull {Table.Field}
            Node arg = postfix();
            Node call = new Node(Node.K.CALL, t.start, arg.end).add(arg);
            call.text = t.text;
            return call;
        }
        if (peek().is("(")) {
            next();
            Node call = new Node(Node.K.CALL, t.start, t.end);
            call.text = t.text;
            boolean save = stopAtTo;
            stopAtTo = false;
            if (!peek().is(")")) {
                while (true) {
                    call.add(expr());
                    if (peek().is(",")) {
                        next();
                        continue;
                    }
                    break;
                }
            }
            stopAtTo = save;
            Token close = expect(")", "The ) is missing.");
            call.end = close.end;
            return call;
        }
        Node n = new Node(Node.K.NAME, t.start, t.end);
        n.text = t.text;
        return n;
    }

    private Node parens() {
        Token open = next();
        boolean save = stopAtTo;
        stopAtTo = false;
        Node b = statements();
        stopAtTo = save;
        if (b.kids.isEmpty()) {
            Token t = peek();
            if (t.kind == Kind.BAD) throw new ParseError(t.error, t.start, t.end);
            throw new ParseError(EXPECTED, t.start, t.end);
        }
        Token close = expect(")", "The ) is missing.");
        Node n = new Node(Node.K.BLOCK, open.start, close.end);
        n.kids.addAll(b.kids);
        n.end = close.end;
        n.text = "(";
        return n;
    }

    private Node arrayLiteral() {
        Token open = next();
        boolean save = stopAtTo;
        stopAtTo = false;
        Node a = new Node(Node.K.ARRAY, open.start, open.end);
        while (true) {
            a.add(expr());
            if (peek().is(",")) {
                next();
                continue;
            }
            break;
        }
        stopAtTo = save;
        Token close = expect("]", "The ] is missing.");
        a.end = close.end;
        return a;
    }

    private Node ifExpr() {
        Token t = next();
        Node c = expr();
        expectWord("then", "The keyword 'then' is missing.");
        Node a = expr();
        Node n = new Node(Node.K.IF, t.start, a.end).add(c, a);
        if (word(peek()).equals("else")) {
            next();
            n.add(expr());
        }
        return n;
    }

    private Node select() {
        Token t = next();
        Node subject = expr();
        Node n = new Node(Node.K.SELECT, t.start, subject.end).add(subject);
        while (word(peek()).equals("case")) {
            Token c = next();
            Node cs = new Node(Node.K.CASE, c.start, c.end);
            while (true) {
                Token v = peek();
                if (word(v).equals("is")) {
                    next();
                    Token op = peek();
                    if (!(op.is("=") || op.is("<>") || op.is("<") || op.is(">") || op.is("<=") || op.is(">=")))
                        throw new ParseError("A comparison operator is expected here.", op.start, op.end);
                    next();
                    Node e = concat();
                    Node is = new Node(Node.K.IS, v.start, e.end).add(e);
                    is.op = op.text;
                    cs.add(is);
                } else {
                    cs.add(expr());
                }
                if (peek().is(",")) {
                    next();
                    continue;
                }
                break;
            }
            expect(":", "A colon is expected here.");
            cs.add(expr());
            n.add(cs);
        }
        if (word(peek()).equals("default")) {
            Token d = next();
            expect(":", "A colon is expected here.");
            Node cs = new Node(Node.K.CASE, d.start, d.end);
            cs.op = "default";
            cs.add(expr());
            n.add(cs);
        }
        return n;
    }

    private Node forLoop() {
        Token t = next();
        Token v = peek();
        if (v.kind != Kind.IDENT || RESERVED.contains(word(v)))
            throw new ParseError("A variable name is expected here.", v.start, v.end);
        next();
        expect(":=", "The := is missing.");
        boolean save = stopAtTo;
        stopAtTo = true;
        Node from = expr();
        expectWord("to", "The keyword 'to' is missing.");
        Node to = expr();
        Node step = null;
        if (word(peek()).equals("step")) {
            next();
            step = expr();
        }
        stopAtTo = save;
        expectWord("do", "The keyword 'do' is missing.");
        Node body = expr();
        Node n = new Node(Node.K.FOR, t.start, body.end);
        n.text = v.text;
        n.op = String.valueOf(v.start);
        n.add(from, to, step, body);
        return n;
    }

    private Node whileLoop() {
        Token t = next();
        Node c = expr();
        expectWord("do", "The keyword 'do' is missing.");
        Node body = expr();
        return new Node(Node.K.WHILE, t.start, body.end).add(c, body);
    }

    private Node doLoop() {
        Token t = next();
        Node body = expr();
        expectWord("while", "The keyword 'while' is missing.");
        Node c = expr();
        return new Node(Node.K.DOWHILE, t.start, c.end).add(body, c);
    }

    private Node exit() {
        Token t = next();
        Token w = peek();
        String k = word(w);
        if (!(k.equals("for") || k.equals("while")))
            throw new ParseError("The keyword 'while' is missing.", w.start, w.end);
        next();
        Node n = new Node(Node.K.EXIT, t.start, w.end);
        n.op = k;
        return n;
    }

    private Node redim() {
        Token t = next();
        Node n = new Node(Node.K.REDIM, t.start, t.end);
        if (word(peek()).equals("preserve")) {
            next();
            n.op = "preserve";
        }
        Token v = peek();
        if (v.kind != Kind.IDENT || RESERVED.contains(word(v)))
            throw new ParseError("A variable name is expected here.", v.start, v.end);
        next();
        n.text = v.text;
        expect("[", "The [ is missing.");
        n.add(expr());
        Token close = expect("]", "The ] is missing.");
        n.end = close.end;
        n.scope = String.valueOf(v.start);
        return n;
    }

    /** [Local|Global|Shared] TypeVar [Array|Range] name [:= value] */
    private Node declaration(boolean parameter) {
        Token first = peek();
        String scope = null;
        if (SCOPES.contains(word(first))) {
            scope = word(first);
            next();
        }
        Token ty = peek();
        if (!TYPES.contains(word(ty)))
            throw new ParseError("A variable type (such as 'NumberVar') is expected here.", ty.start, ty.end);
        next();
        int shape = Type.SCALAR;
        if (word(peek()).equals("array")) {
            next();
            shape = Type.ARRAY;
        } else if (word(peek()).equals("range")) {
            next();
            shape = Type.RANGE;
        }
        Token name = peek();
        if (name.kind != Kind.IDENT || RESERVED.contains(word(name)))
            throw new ParseError("A variable name is expected here.", name.start, name.end);
        next();
        Node d = new Node(Node.K.DECL, first.start, name.end);
        d.text = name.text;
        d.op = String.valueOf(name.start);
        d.scope = scope != null ? scope : (parameter || customFunction) ? "local" : "global";
        d.declared = Type.of(baseOf(word(ty)), shape);
        if (peek().is(":=")) {
            next();
            d.add(parameter ? concat() : expr());
        }
        return d;
    }

    static Type.Base baseOf(String typeWord) {
        switch (typeWord) {
            case "numbervar": return Type.Base.NUMBER;
            case "currencyvar": return Type.Base.CURRENCY;
            case "stringvar": return Type.Base.STRING;
            case "booleanvar": return Type.Base.BOOLEAN;
            case "datevar": return Type.Base.DATE;
            case "timevar": return Type.Base.TIME;
            case "datetimevar": return Type.Base.DATETIME;
            default: return Type.Base.UNKNOWN;
        }
    }

    private Node binary(String op, Node l, Node r) {
        Node n = new Node(Node.K.BINARY, l.start, r.end).add(l, r);
        n.op = op;
        return n;
    }

    private Token peek() {
        return toks.get(p);
    }

    private Token peek(int ahead) {
        return toks.get(Math.min(p + ahead, toks.size() - 1));
    }

    private Token next() {
        Token t = toks.get(p);
        if (t.kind != Kind.EOF) p++;
        return t;
    }

    private Token expect(String op, String message) {
        Token t = peek();
        if (!t.is(op) || t.kind != Kind.OP) {
            if (t.kind == Kind.BAD) throw new ParseError(t.error, t.start, t.end);
            throw new ParseError(message, t.start, t.end);
        }
        return next();
    }

    private void expectWord(String w, String message) {
        Token t = peek();
        if (!word(t).equals(w)) {
            if (t.kind == Kind.BAD) throw new ParseError(t.error, t.start, t.end);
            throw new ParseError(message, t.start, t.end);
        }
        next();
    }

    static String word(Token t) {
        return t.kind == Kind.IDENT ? t.text.toLowerCase(Locale.ROOT) : t.kind == Kind.OP ? t.text : "";
    }
}
