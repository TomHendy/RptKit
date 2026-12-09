package rptkit.core.formula;

import java.util.LinkedHashMap;
import java.util.Map;

/** An error or warning about a formula, with where it is: offsets from 0, line and column from 1. */
public final class Diagnostic {

    /** syntax, type, unknown-field, unknown-function, unknown-name, context, value */
    public final String code;
    public final String message;
    public final int start;
    public final int end;
    public final int line;
    public final int column;
    /** The text from the error's position, at most a line of it (as the runtime's message quotes it). */
    public final String at;

    Diagnostic(String code, String message, int start, int end, String text) {
        this.code = code;
        this.message = message;
        this.start = Math.max(0, Math.min(start, text.length()));
        this.end = Math.max(this.start, Math.min(end, text.length()));
        int l = 1, c = 1;
        for (int i = 0; i < this.start; i++) {
            char ch = text.charAt(i);
            if (ch == '\n') {
                l++;
                c = 1;
            } else if (ch != '\r') {
                c++;
            }
        }
        this.line = l;
        this.column = c;
        this.at = text.substring(this.start, this.end);
    }

    public Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("code", code);
        m.put("message", message);
        m.put("offset", start);
        m.put("length", end - start);
        m.put("line", line);
        m.put("column", column);
        m.put("at", at);
        return m;
    }

    @Override
    public String toString() {
        return line + ":" + column + ": " + message + (at.isEmpty() ? "" : " (at '" + at + "')");
    }
}
