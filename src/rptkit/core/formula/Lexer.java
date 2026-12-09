package rptkit.core.formula;

import java.util.ArrayList;
import java.util.List;

/**
 * Splits formula text into tokens, for Crystal syntax and Basic syntax.
 *
 * Both syntaxes share field references ({Table.Field}, {@formula}, {?parameter},
 * {#running total}, {%SQL expression}), numbers, double-quoted strings with "" for a quote,
 * and date-time literals between #. Crystal syntax adds single-quoted strings and // comments;
 * Basic syntax uses ' and Rem for comments, ends statements at line ends unless a line ends
 * in " _", and treats ':' as a statement separator.
 */
final class Lexer {

    enum Kind { NUMBER, STRING, DATE, FIELD, IDENT, OP, NEWLINE, EOF, BAD }

    static final class Token {
        final Kind kind;
        final String text;   // the token as written (for STRING: its value, quotes removed)
        final int start;     // offset of its first character
        final int end;       // offset after its last character
        final String error;  // for BAD: why

        Token(Kind kind, String text, int start, int end, String error) {
            this.kind = kind;
            this.text = text;
            this.start = start;
            this.end = end;
            this.error = error;
        }

        boolean is(String op) {
            return (kind == Kind.OP || kind == Kind.IDENT) && text.equalsIgnoreCase(op);
        }

        @Override
        public String toString() {
            return kind + "(" + text + ")@" + start;
        }
    }

    private static final String[] OPS = {":=", "<=", ">=", "<>", "=", "<", ">", "+", "-", "*", "/", "\\",
            "^", "%", "&", "(", ")", "[", "]", ",", ";", ":", "$"};

    static List<Token> crystal(String s) {
        return lex(s, false);
    }

    static List<Token> basic(String s) {
        return lex(s, true);
    }

    private static List<Token> lex(String s, boolean basic) {
        List<Token> out = new ArrayList<>();
        int i = 0, n = s.length();
        while (i < n) {
            char c = s.charAt(i);
            if (c == '\n' || c == '\r') {
                if (basic) {
                    int st = i;
                    if (c == '\r' && i + 1 < n && s.charAt(i + 1) == '\n') i++;
                    i++;
                    out.add(new Token(Kind.NEWLINE, "\n", st, i, null));
                } else {
                    i++;
                }
                continue;
            }
            if (Character.isWhitespace(c)) {
                i++;
                continue;
            }
            if (!basic && c == '/' && i + 1 < n && s.charAt(i + 1) == '/') {
                while (i < n && s.charAt(i) != '\n' && s.charAt(i) != '\r') i++;
                continue;
            }
            if (basic && c == '\'') {
                while (i < n && s.charAt(i) != '\n' && s.charAt(i) != '\r') i++;
                continue;
            }
            if (basic && c == '_' && lineContinuation(s, i)) {
                // " _" at a line end joins the next line to this one
                i++;
                while (i < n && s.charAt(i) != '\n' && s.charAt(i) != '\r') i++;
                if (i < n && s.charAt(i) == '\r') i++;
                if (i < n && s.charAt(i) == '\n') i++;
                continue;
            }
            int st = i;
            if (Character.isDigit(c) || (c == '.' && i + 1 < n && Character.isDigit(s.charAt(i + 1)))) {
                while (i < n && Character.isDigit(s.charAt(i))) i++;
                if (i < n && s.charAt(i) == '.') {
                    i++;
                    while (i < n && Character.isDigit(s.charAt(i))) i++;
                }
                out.add(new Token(Kind.NUMBER, s.substring(st, i), st, i, null));
                continue;
            }
            if (c == '"' || (c == '\'' && !basic)) {
                StringBuilder v = new StringBuilder();
                i++;
                boolean closed = false;
                while (i < n) {
                    char d = s.charAt(i);
                    if (d == '\n' || d == '\r') break;
                    if (d == c) {
                        if (i + 1 < n && s.charAt(i + 1) == c) {
                            v.append(c);
                            i += 2;
                            continue;
                        }
                        i++;
                        closed = true;
                        break;
                    }
                    v.append(d);
                    i++;
                }
                if (!closed) {
                    out.add(new Token(Kind.BAD, s.substring(st, i), st, i,
                            "The matching " + c + " for this string is missing."));
                    return end(out, s);
                }
                out.add(new Token(Kind.STRING, v.toString(), st, i, null));
                continue;
            }
            if (c == '#') {
                int j = i + 1;
                while (j < n && s.charAt(j) != '#' && s.charAt(j) != '\n' && s.charAt(j) != '\r') j++;
                if (j >= n || s.charAt(j) != '#') {
                    out.add(new Token(Kind.BAD, s.substring(st, j), st, j,
                            "The matching # for this date-time literal is missing."));
                    return end(out, s);
                }
                out.add(new Token(Kind.DATE, s.substring(i + 1, j), st, j + 1, null));
                i = j + 1;
                continue;
            }
            if (c == '{') {
                int j = i + 1;
                while (j < n && s.charAt(j) != '}' && s.charAt(j) != '\n' && s.charAt(j) != '\r') j++;
                if (j >= n || s.charAt(j) != '}') {
                    out.add(new Token(Kind.BAD, s.substring(st, j), st, j,
                            "The matching } for this field name is missing."));
                    return end(out, s);
                }
                out.add(new Token(Kind.FIELD, s.substring(st, j + 1), st, j + 1, null));
                i = j + 1;
                continue;
            }
            if (Character.isLetter(c) || c == '_') {
                while (i < n && (Character.isLetterOrDigit(s.charAt(i)) || s.charAt(i) == '_')) i++;
                // Basic's type-suffixed names such as Mid$ are not taken; neither syntax needs them.
                out.add(new Token(Kind.IDENT, s.substring(st, i), st, i, null));
                if (basic && s.substring(st, i).equalsIgnoreCase("rem") && startOfStatement(out)) {
                    out.remove(out.size() - 1);
                    while (i < n && s.charAt(i) != '\n' && s.charAt(i) != '\r') i++;
                }
                continue;
            }
            String op = null;
            for (String o : OPS) {
                if (s.startsWith(o, i)) {
                    op = o;
                    break;
                }
            }
            if (op == null) {
                out.add(new Token(Kind.BAD, s.substring(st), st, n,
                        "The remaining text does not appear to be part of the formula."));
                return end(out, s);
            }
            i += op.length();
            out.add(new Token(Kind.OP, op, st, i, null));
        }
        return end(out, s);
    }

    private static boolean lineContinuation(String s, int i) {
        if (i == 0 || !Character.isWhitespace(s.charAt(i - 1))) return false;
        int j = i + 1;
        while (j < s.length() && (s.charAt(j) == ' ' || s.charAt(j) == '\t')) j++;
        return j >= s.length() || s.charAt(j) == '\n' || s.charAt(j) == '\r';
    }

    private static boolean startOfStatement(List<Token> out) {
        if (out.size() < 2) return true;
        Token prev = out.get(out.size() - 2);
        return prev.kind == Kind.NEWLINE || prev.is(":");
    }

    private static List<Token> end(List<Token> out, String s) {
        out.add(new Token(Kind.EOF, "", s.length(), s.length(), null));
        return out;
    }
}
