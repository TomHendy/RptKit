package rptkit.core.formula;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** A node of a parsed formula. One class for all kinds; what each field holds depends on the kind. */
final class Node {

    enum K {
        BLOCK,      // statements; value of the last
        EMPTY,      // an empty statement
        NUMBER, CURRENCY, STRING, DATE, BOOL,   // literals: text holds the literal
        FIELD,      // {..}: text is the whole reference with braces
        NAME,       // an identifier with no arguments: variable, constant or function called bare
        CALL,       // name(args)
        ARRAY,      // [a, b, ...]
        UNARY,      // op kid0  (-, +, not, $)
        BINARY,     // kid0 op kid1
        RANGE,      // kid0 op kid1, op one of to _to to_ _to_; or prefix op (upto ...) with kid0 null
        IS,         // case "is <op> kid0"
        SUBSCRIPT,  // kid0 [ kid1 ]
        ASSIGN,     // kid0 := kid1
        IF,         // if kid0 then kid1 [else kid2]
        SELECT,     // select kid0, then CASE nodes; a default is a CASE with no values (op "default")
        CASE,       // values..., body last
        FOR,        // name := kid0 to kid1 [step kid2] do kid3
        WHILE,      // while kid0 do kid1
        DOWHILE,    // do kid0 while kid1
        EXIT,       // exit <op>
        DECL,       // [scope] type name [:= kid0]
        REDIM,      // redim [preserve] name [ kid0 ]
        FORMULA     // Basic: an assignment to formula (kid0 the value)
    }

    final K kind;
    final int start;
    int end;
    String text;    // literal text, name, or operator
    String op;
    String scope;   // DECL: local, global, shared
    Type declared;  // DECL: the variable's type
    final List<Node> kids = new ArrayList<>();
    Type type = Type.UNKNOWN;   // set by the checker

    Node(K kind, int start, int end) {
        this.kind = kind;
        this.start = start;
        this.end = end;
    }

    Node add(Node... ns) {
        kids.addAll(Arrays.asList(ns));
        if (ns.length > 0 && ns[ns.length - 1] != null && ns[ns.length - 1].end > end) end = ns[ns.length - 1].end;
        return this;
    }

    Node kid(int i) {
        return i < kids.size() ? kids.get(i) : null;
    }

    @Override
    public String toString() {
        StringBuilder b = new StringBuilder();
        b.append('(').append(kind);
        if (text != null) b.append(' ').append(text);
        if (op != null) b.append(" op=").append(op);
        for (Node k : kids) b.append(' ').append(k);
        return b.append(')').toString();
    }
}
