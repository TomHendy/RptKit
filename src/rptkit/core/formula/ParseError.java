package rptkit.core.formula;

/** A syntax error: where it is, and the reason in the runtime's words where they are known. */
final class ParseError extends RuntimeException {

    final int start;
    final int end;

    ParseError(String message, int start, int end) {
        super(message, null, false, false);
        this.start = start;
        this.end = end;
    }
}
