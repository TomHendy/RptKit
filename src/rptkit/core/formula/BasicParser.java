package rptkit.core.formula;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import rptkit.core.formula.Lexer.Kind;
import rptkit.core.formula.Lexer.Token;

/**
 * Parses Basic syntax into the same tree as Crystal syntax. A Basic formula is statements, one
 * per line or separated by ':'; it gives its value by assigning to Formula. Comments start with
 * ' or Rem; a line ending in " _" goes on on the next.
 *
 * Operator precedence, loosest first: Imp; Eqv; Xor; Or; And; one of = <> Like In StartsWith; one
 * of < > <= >=; &; ranges (To ...); + -; Mod; \; * /; the prefixes - + Not; ^ (with no prefix on its
 * right); an index in parentheses, on a string or an array ("abc"(1), s(1 To 2), Array(1, 2)(2)).
 * Not binds as tightly as a minus sign, as in Crystal syntax: Not 1 >= 0.5 is (Not 1) >= 0.5.
 *
 * A custom function is one Function name(params) [As type] ... End Function, on lines of its own;
 * its value is given by assigning to its name, as a formula's is by assigning to Formula.
 */
final class BasicParser {

    static final String STATEMENT = "A statement is expected here.";

    static final Set<String> RESERVED = new HashSet<>(Arrays.asList(
            "and", "as", "case", "dim", "do", "each", "else", "elseif", "end", "eqv", "exit", "false", "for",
            "function", "global", "if", "imp", "in", "is", "like", "local", "loop", "mod", "next", "not", "or",
            "preserve", "redim", "select", "shared", "step", "then", "to", "true", "until", "wend", "while", "xor",
            "startswith", "_to", "to_", "_to_", "upto", "upfrom", "upto_", "upfrom_", "date", "time", "datetime"));

    private static final Set<String> EQUALITY = new HashSet<>(Arrays.asList("=", "<>", "like", "in", "startswith"));
    private static final Set<String> ORDER = new HashSet<>(Arrays.asList("<", ">", "<=", ">="));

    private final List<Token> toks;
    private final String src;
    private int p;

    /** The variable that gives the value: Formula, or a custom function's name. */
    String result = "formula";
    /** A custom function's parameters (DECL nodes, a default value as kid 0), when the text is one. */
    Node params;
    /** A custom function's return type, when it names one. */
    Type returns;
    private boolean customFunction;

    private BasicParser(String src) {
        this.src = src;
        this.toks = Lexer.basic(src);
    }

    static BasicParser of(String src) {
        return new BasicParser(src);
    }

    List<Token> tokens() {
        return toks;
    }

    Node formula(boolean customFunction) {
        this.customFunction = customFunction;
        while (peek().kind == Kind.NEWLINE) next();
        if (customFunction && word(peek()).equals("function")) return function();
        Node b = block();
        Token t = peek();
        if (t.kind != Kind.EOF) {
            if (t.kind == Kind.BAD) throw new ParseError(t.error, t.start, t.end);
            throw new ParseError(STATEMENT, t.start, t.end);
        }
        return b;
    }

    /** Function name(params) [As type], a newline, statements, End Function, and nothing after. */
    private Node function() {
        next();
        Token name = peek();
        if (name.kind != Kind.IDENT || RESERVED.contains(word(name)))
            throw new ParseError("A function name is expected here.", name.start, name.end);
        next();
        result = name.text;
        expect("(", "The ( is missing.");
        params = new Node(Node.K.BLOCK, name.start, name.end);
        if (!peek().is(")")) {
            while (true) {
                boolean optional = false;
                if (word(peek()).equals("optional")) {
                    next();
                    optional = true;
                }
                Token v = peek();
                if (v.kind != Kind.IDENT || RESERVED.contains(word(v)))
                    throw new ParseError("A variable name is expected here.", v.start, v.end);
                next();
                int shape = Type.SCALAR;
                if (peek().is("(")) {
                    next();
                    expect(")", "The ) is missing.");
                    shape = Type.ARRAY;
                }
                Type.Base base = asType(true);
                if (word(peek()).equals("range")) {
                    next();
                    if (shape == Type.SCALAR) shape = Type.RANGE;
                }
                Node d = new Node(Node.K.DECL, v.start, v.end);
                d.text = v.text;
                d.op = String.valueOf(v.start);
                d.scope = "local";
                d.declared = Type.of(base, shape);
                if (optional) {
                    expect("=", "An optional parameter needs a default value.");
                    d.add(concat());
                }
                params.add(d);
                if (peek().is(",")) {
                    next();
                    continue;
                }
                break;
            }
        }
        expect(")", "The ) is missing.");
        if (word(peek()).equals("as")) {
            Type.Base base = asType(true);
            int shape = Type.SCALAR;
            if (word(peek()).equals("range")) {
                next();
                shape = Type.RANGE;
            }
            if (peek().is("(")) throw new ParseError(STATEMENT, peek().start, peek().end);
            returns = Type.of(base, shape);
        }
        if (peek().kind != Kind.NEWLINE) {
            Token t = peek();
            if (t.kind == Kind.BAD) throw new ParseError(t.error, t.start, t.end);
            throw new ParseError(CrystalParser.REMAINING, t.start, src.length());
        }
        Node body = block();
        endOf("function");
        while (peek().kind == Kind.NEWLINE) next();
        Token t = peek();
        if (t.kind != Kind.EOF) throw new ParseError(CrystalParser.REMAINING, t.start, src.length());
        return body;
    }

    /** As type: one of the type names; required when the word As is required. */
    private Type.Base asType(boolean required) {
        if (!word(peek()).equals("as")) {
            if (!required) return Type.Base.UNKNOWN;
            throw new ParseError("A variable type (for example, 'string') is missing.", peek().start, peek().end);
        }
        next();
        Token ty = peek();
        Type.Base base = baseOf(word(ty));
        if (base == null) throw new ParseError("A variable type (for example, 'string') is missing.", ty.start, ty.end);
        next();
        return base;
    }

    /** Statements until a word that ends a block (End, Else, ElseIf, Case, Next, Loop, Wend) or the end. */
    private Node block() {
        Node b = new Node(Node.K.BLOCK, peek().start, peek().start);
        while (true) {
            Token t = peek();
            if (t.kind == Kind.NEWLINE || t.is(":")) {
                next();
                continue;
            }
            if (t.kind == Kind.EOF) break;
            String w = word(t);
            if (w.equals("end") || w.equals("else") || w.equals("elseif") || w.equals("case") || w.equals("next")
                    || w.equals("loop") || w.equals("wend")) break;
            b.add(statement());
            Token after = peek();
            if (!(after.kind == Kind.NEWLINE || after.is(":") || after.kind == Kind.EOF || word(after).equals("else")))
                throw new ParseError(CrystalParser.REMAINING, after.start, src.length());
        }
        return b;
    }

    private Node statement() {
        Token t = peek();
        if (t.kind == Kind.BAD) throw new ParseError(t.error, t.start, t.end);
        if (t.kind != Kind.IDENT) throw new ParseError(STATEMENT, t.start, t.end);
        String w = word(t);
        switch (w) {
            case "dim": case "global": case "shared": case "local":
                return dim();
            case "redim": return redim();
            case "if": return ifStatement();
            case "select": return select();
            case "for": return forLoop();
            case "do": return doLoop();
            case "while": return whileLoop();
            case "exit": return exit();
            default:
        }
        if (RESERVED.contains(w)) throw new ParseError(STATEMENT, t.start, t.end);
        next();
        Node target = new Node(Node.K.NAME, t.start, t.end);
        target.text = t.text;
        if (peek().is("(")) {
            Node call = new Node(Node.K.CALL, t.start, t.end);
            call.text = t.text;
            arguments(call);
            target = call;
        }
        if (peek().is("=")) {
            next();
            Node v = expr();
            if (w.equals(result.toLowerCase(Locale.ROOT)) && target.kind == Node.K.NAME)
                return new Node(Node.K.FORMULA, t.start, v.end).add(v);
            Node lhs = target;
            if (target.kind == Node.K.CALL) {
                lhs = new Node(Node.K.SUBSCRIPT, t.start, target.end);
                Node name = new Node(Node.K.NAME, t.start, t.end);
                name.text = t.text;
                lhs.add(name, target.kid(0));
            }
            return new Node(Node.K.ASSIGN, t.start, v.end).add(lhs, v);
        }
        // a call made for its effect, its value unused: the evaluation-time functions, and any function (measured:
        // Replace (...), Len (...), CurrentDate)
        if (Builtins.EVALUATION_TIME.contains(w) || Builtins.get(w) != null) return target;
        throw new ParseError(STATEMENT, t.start, t.end);
    }

    private Node dim() {
        Token first = next();
        String scope = word(first).equals("dim") ? "local" : word(first);
        Node block = new Node(Node.K.BLOCK, first.start, first.end);
        if (!scope.equals("local") && word(peek()).equals("dim")) next();
        while (true) {
            Token name = peek();
            if (name.kind != Kind.IDENT || RESERVED.contains(word(name)))
                throw new ParseError("A variable name is expected here.", name.start, name.end);
            next();
            int shape = Type.SCALAR;
            if (peek().is("(")) {
                next();
                if (!peek().is(")")) expr();
                expect(")", "The ) is missing.");
                shape = Type.ARRAY;
            }
            Type.Base base = Type.Base.UNKNOWN;
            if (word(peek()).equals("as")) {
                base = asType(true);
                if (word(peek()).equals("range")) {
                    next();
                    shape = shape == Type.ARRAY ? Type.ARRAY : Type.RANGE;
                }
            }
            Node d = new Node(Node.K.DECL, name.start, name.end);
            d.text = name.text;
            d.op = String.valueOf(name.start);
            d.scope = scope;
            // Dim x() without a type is a Variant like Dim x: not an array, and unassigned
            d.declared = Type.of(base, base == Type.Base.UNKNOWN ? Type.SCALAR : shape);
            block.add(d);
            if (peek().is(",")) {
                next();
                continue;
            }
            break;
        }
        return block;
    }

    static Type.Base baseOf(String w) {
        switch (w) {
            case "number": case "double": return Type.Base.NUMBER;
            case "currency": return Type.Base.CURRENCY;
            case "string": return Type.Base.STRING;
            case "boolean": return Type.Base.BOOLEAN;
            case "date": return Type.Base.DATE;
            case "time": return Type.Base.TIME;
            case "datetime": return Type.Base.DATETIME;
            default: return null;
        }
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
        n.scope = String.valueOf(v.start);
        expect("(", "The ( is missing.");
        n.add(expr());
        Token close = expect(")", "The ) is missing.");
        n.end = close.end;
        return n;
    }

    private Node ifStatement() {
        Token t = next();
        Node c = expr();
        expectWord("then", "The keyword 'then' is missing.");
        Node n = new Node(Node.K.IF, t.start, c.end).add(c);
        if (peek().kind != Kind.NEWLINE && !peek().is(":") && peek().kind != Kind.EOF) {
            // the one-line form: If c Then s [: s] [Else s [: s]]
            Node thenB = lineStatements();
            n.add(thenB);
            if (word(peek()).equals("else")) {
                next();
                n.add(lineStatements());
            }
            return n;
        }
        n.add(block());
        Token w = peek();
        if (word(w).equals("elseif")) {
            Node nested = ifStatementElseIf();
            Node b = new Node(Node.K.BLOCK, nested.start, nested.end).add(nested);
            n.add(b);
            return n;
        }
        if (word(w).equals("else")) {
            next();
            n.add(block());
        }
        endOf("if");
        return n;
    }

    /** ElseIf c Then block ... End If, as an If nested in the Else of the one before. */
    private Node ifStatementElseIf() {
        Token t = next();
        Node c = expr();
        expectWord("then", "The keyword 'then' is missing.");
        Node n = new Node(Node.K.IF, t.start, c.end).add(c);
        n.add(block());
        if (word(peek()).equals("elseif")) {
            Node nested = ifStatementElseIf();
            n.add(new Node(Node.K.BLOCK, nested.start, nested.end).add(nested));
            return n;
        }
        if (word(peek()).equals("else")) {
            next();
            n.add(block());
        }
        endOf("if");
        return n;
    }

    private Node lineStatements() {
        Node b = new Node(Node.K.BLOCK, peek().start, peek().start);
        while (true) {
            b.add(statement());
            if (peek().is(":")) {
                next();
                if (peek().kind == Kind.NEWLINE || peek().kind == Kind.EOF || word(peek()).equals("else")) break;
                continue;
            }
            break;
        }
        return b;
    }

    private void endOf(String what) {
        Token e = peek();
        if (!word(e).equals("end")) throw new ParseError("'end " + what + "' is expected here.", e.start, e.end);
        next();
        Token w = peek();
        if (!word(w).equals(what)) throw new ParseError("'end " + what + "' is expected here.", e.start, w.end);
        next();
    }

    private Node select() {
        Token t = next();
        expectWord("case", "The keyword 'case' is missing.");
        Node subject = expr();
        Node n = new Node(Node.K.SELECT, t.start, subject.end).add(subject);
        while (peek().kind == Kind.NEWLINE || peek().is(":")) next();
        while (word(peek()).equals("case")) {
            Token c = next();
            Node cs = new Node(Node.K.CASE, c.start, c.end);
            if (word(peek()).equals("else")) {
                next();
                cs.op = "default";
            } else {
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
            }
            cs.add(block());
            n.add(cs);
        }
        endOf("select");
        return n;
    }

    private Node forLoop() {
        Token t = next();
        Token v = peek();
        if (v.kind != Kind.IDENT || RESERVED.contains(word(v)))
            throw new ParseError("A variable name is expected here.", v.start, v.end);
        next();
        expect("=", "The = is missing.");
        boolean save = noRange;
        noRange = true;
        Node from = expr();
        expectWord("to", "The keyword 'to' is missing.");
        Node to = expr();
        Node step = null;
        if (word(peek()).equals("step")) {
            next();
            step = expr();
        }
        noRange = save;
        Node body = block();
        Token nx = peek();
        if (!word(nx).equals("next")) throw new ParseError("'next' is expected here.", nx.start, nx.end);
        next();
        if (peek().kind == Kind.IDENT && word(peek()).equalsIgnoreCase(v.text)) next();
        Node n = new Node(Node.K.FOR, t.start, nx.end);
        n.text = v.text;
        n.op = String.valueOf(v.start);
        n.add(from, to, step, body);
        return n;
    }

    private boolean noRange;

    private Node doLoop() {
        Token t = next();
        Node pre = null;
        if (word(peek()).equals("while") || word(peek()).equals("until")) {
            next();
            pre = expr();
        }
        Node body = block();
        Token l = peek();
        if (!word(l).equals("loop")) throw new ParseError("'loop' is expected here.", l.start, l.end);
        next();
        Node post = null;
        if (word(peek()).equals("while") || word(peek()).equals("until")) {
            next();
            post = expr();
        }
        if (pre != null) return new Node(Node.K.WHILE, t.start, l.end).add(pre, body);
        Node cond = post;
        if (cond == null) {
            cond = new Node(Node.K.BOOL, l.start, l.end);
            cond.text = "true";
        }
        return new Node(Node.K.DOWHILE, t.start, l.end).add(body, cond);
    }

    private Node whileLoop() {
        Token t = next();
        Node c = expr();
        Node body = block();
        Token w = peek();
        if (!word(w).equals("wend")) throw new ParseError("'wend' is expected here.", w.start, w.end);
        next();
        return new Node(Node.K.WHILE, t.start, w.end).add(c, body);
    }

    private Node exit() {
        Token t = next();
        Token w = peek();
        String k = word(w);
        if (customFunction && k.equals("function") && params != null) {
            next();
            return new Node(Node.K.EMPTY, t.start, w.end);
        }
        if (!(k.equals("for") || k.equals("do")))
            throw new ParseError("The keyword 'do' is missing.", w.start, w.end);
        next();
        Node n = new Node(Node.K.EXIT, t.start, w.end);
        n.op = k.equals("for") ? "for" : "while";
        return n;
    }

    // ---- expressions ----

    Node expr() {
        Node l = eqv();
        while (word(peek()).equals("imp")) {
            next();
            l = binary("imp", l, eqv());
        }
        return l;
    }

    private Node eqv() {
        Node l = xor();
        while (word(peek()).equals("eqv")) {
            next();
            l = binary("eqv", l, xor());
        }
        return l;
    }

    private Node xor() {
        Node l = or();
        while (word(peek()).equals("xor")) {
            next();
            l = binary("xor", l, or());
        }
        return l;
    }

    private Node or() {
        Node l = and();
        while (word(peek()).equals("or")) {
            next();
            l = binary("or", l, and());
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
        if (w.equals("upto") || w.equals("upfrom") || w.equals("upto_") || w.equals("upfrom_")) {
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
        if (!noRange && (w.equals("to") || w.equals("_to") || w.equals("to_") || w.equals("_to_"))) {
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
        while (peek().is("*") || peek().is("/")) {
            String op = next().text;
            l = binary(op, l, unary());
        }
        return l;
    }

    private Node unary() {
        Token t = peek();
        if (t.is("-") || t.is("+") || word(t).equals("not")) {
            next();
            Node e = unary();
            Node n = new Node(Node.K.UNARY, t.start, e.end).add(e);
            n.op = t.is("-") || t.is("+") ? t.text : "not";
            return n;
        }
        return power();
    }

    /** a ^ b: the right side takes no prefix (2 ^ -1 does not parse). */
    private Node power() {
        Node l = postfix();
        if (peek().is("^")) {
            next();
            l = binary("^", l, power());
        }
        return l;
    }

    /** An index in parentheses on what comes before: "abc"(1), ("abc")(2), {T.F}(1), Array(1, 2)(2). */
    private Node postfix() {
        Node e = primary();
        while (peek().is("(") && e.kind != Node.K.NAME) {
            Node idx = new Node(Node.K.CALL, e.start, e.end);
            arguments(idx);
            if (idx.kids.size() != 1) throw new ParseError(CrystalParser.REMAINING, idx.start, src.length());
            Node sub = new Node(Node.K.SUBSCRIPT, e.start, idx.end).add(e, idx.kid(0));
            sub.end = idx.end;
            e = sub;
        }
        return e;
    }

    private Node primary() {
        Token t = peek();
        switch (t.kind) {
            case NUMBER: case STRING: case DATE: case FIELD: {
                next();
                Node.K k = t.kind == Kind.NUMBER ? Node.K.NUMBER : t.kind == Kind.STRING ? Node.K.STRING
                        : t.kind == Kind.DATE ? Node.K.DATE : Node.K.FIELD;
                Node n = new Node(k, t.start, t.end);
                n.text = t.text;
                return n;
            }
            case BAD:
                throw new ParseError(t.error, t.start, t.end);
            case OP:
                if (t.is("(")) {
                    next();
                    boolean save = noRange;
                    noRange = false;
                    Node e = expr();
                    noRange = save;
                    Token close = expect(")", "The ) is missing.");
                    Node b = new Node(Node.K.BLOCK, t.start, close.end).add(e);
                    b.end = close.end;
                    b.text = "(";
                    return b;
                }
                throw new ParseError(CrystalParser.EXPECTED, t.start, t.end);
            case IDENT: {
                String w = word(t);
                if (w.equals("true") || w.equals("false")) {
                    next();
                    Node n = new Node(Node.K.BOOL, t.start, t.end);
                    n.text = w;
                    return n;
                }
                if (RESERVED.contains(w)) throw new ParseError(CrystalParser.EXPECTED, t.start, t.end);
                next();
                if (peek().is("(")) {
                    Node call = new Node(Node.K.CALL, t.start, t.end);
                    call.text = t.text;
                    arguments(call);
                    return call;
                }
                Node n = new Node(Node.K.NAME, t.start, t.end);
                n.text = t.text;
                return n;
            }
            default:
                throw new ParseError(CrystalParser.EXPECTED, t.start, t.end);
        }
    }

    private void arguments(Node call) {
        next();
        boolean save = noRange;
        noRange = false;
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
        noRange = save;
        Token close = expect(")", "The ) is missing.");
        call.end = close.end;
    }

    private Node binary(String op, Node l, Node r) {
        Node n = new Node(Node.K.BINARY, l.start, r.end).add(l, r);
        n.op = op;
        return n;
    }

    private Token peek() {
        return toks.get(p);
    }

    private Token next() {
        Token t = toks.get(p);
        if (t.kind != Kind.EOF) p++;
        return t;
    }

    private Token expect(String op, String message) {
        Token t = peek();
        if (!(t.kind == Kind.OP && t.text.equals(op))) {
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

    private static String word(Token t) {
        return t.kind == Kind.IDENT ? t.text.toLowerCase(Locale.ROOT) : t.kind == Kind.OP ? t.text : "";
    }
}
