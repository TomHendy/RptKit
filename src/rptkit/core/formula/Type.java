package rptkit.core.formula;

/** A formula value's type: a base type, as a single value, an array or a range. */
final class Type {

    enum Base { NUMBER, CURRENCY, STRING, BOOLEAN, DATE, TIME, DATETIME, UNKNOWN }

    static final int SCALAR = 0, ARRAY = 1, RANGE = 2;

    final Base base;
    final int shape;

    private Type(Base base, int shape) {
        this.base = base;
        this.shape = shape;
    }

    static final Type NUMBER = new Type(Base.NUMBER, SCALAR);
    static final Type CURRENCY = new Type(Base.CURRENCY, SCALAR);
    static final Type STRING = new Type(Base.STRING, SCALAR);
    static final Type BOOLEAN = new Type(Base.BOOLEAN, SCALAR);
    static final Type DATE = new Type(Base.DATE, SCALAR);
    static final Type TIME = new Type(Base.TIME, SCALAR);
    static final Type DATETIME = new Type(Base.DATETIME, SCALAR);
    static final Type UNKNOWN = new Type(Base.UNKNOWN, SCALAR);

    static Type of(Base b, int shape) {
        if (shape == SCALAR) {
            switch (b) {
                case NUMBER: return NUMBER;
                case CURRENCY: return CURRENCY;
                case STRING: return STRING;
                case BOOLEAN: return BOOLEAN;
                case DATE: return DATE;
                case TIME: return TIME;
                case DATETIME: return DATETIME;
                default: return UNKNOWN;
            }
        }
        return new Type(b, shape);
    }

    Type array() {
        return of(base, ARRAY);
    }

    Type range() {
        return of(base, RANGE);
    }

    Type element() {
        return of(base, SCALAR);
    }

    boolean unknown() {
        return base == Base.UNKNOWN;
    }

    boolean scalar() {
        return shape == SCALAR;
    }

    boolean is(Base b) {
        return base == b && shape == SCALAR;
    }

    /** Number or currency, as a single value. */
    boolean numeric() {
        return shape == SCALAR && (base == Base.NUMBER || base == Base.CURRENCY);
    }

    /** Date or date-time, as a single value. */
    boolean dateLike() {
        return shape == SCALAR && (base == Base.DATE || base == Base.DATETIME);
    }

    /** Whether two base types are of one family: number with currency, date with date-time. */
    static boolean sameFamily(Base a, Base b) {
        if (a == Base.UNKNOWN || b == Base.UNKNOWN || a == b) return true;
        if ((a == Base.NUMBER || a == Base.CURRENCY) && (b == Base.NUMBER || b == Base.CURRENCY)) return true;
        return (a == Base.DATE || a == Base.DATETIME) && (b == Base.DATE || b == Base.DATETIME);
    }

    /** The common type of two values of one family (currency over number, date-time over date). */
    static Type join(Type a, Type b) {
        if (a.unknown()) return b;
        if (b.unknown()) return a;
        Base r = a.base;
        if (a.base != b.base) {
            if (a.base == Base.CURRENCY || b.base == Base.CURRENCY) r = Base.CURRENCY;
            else if (a.base == Base.DATETIME || b.base == Base.DATETIME) r = Base.DATETIME;
        }
        return of(r, a.shape);
    }

    /** Whether a value of type v can be stored in a variable of type t. */
    static boolean assignable(Type t, Type v) {
        if (t.unknown() || v.unknown()) return true;
        if (t.shape != v.shape) return false;
        if (t.base == v.base) return true;
        if (t.base == Base.CURRENCY && v.base == Base.NUMBER) return true;
        return t.base == Base.DATETIME && v.base == Base.DATE;
    }

    /** The name the runtime's messages use: number, numberArray, dateRange, ... */
    String name() {
        String b;
        switch (base) {
            case NUMBER: b = "number"; break;
            case CURRENCY: b = "currency"; break;
            case STRING: b = "string"; break;
            case BOOLEAN: b = "boolean"; break;
            case DATE: b = "date"; break;
            case TIME: b = "time"; break;
            case DATETIME: b = "dateTime"; break;
            default: b = "unknown";
        }
        return shape == ARRAY ? b + "Array" : shape == RANGE ? b + "Range" : b;
    }

    /** As an English phrase for a message: "a number", "a string array". */
    String phrase() {
        String b;
        switch (base) {
            case NUMBER: b = "number"; break;
            case CURRENCY: b = "currency"; break;
            case STRING: b = "string"; break;
            case BOOLEAN: b = "boolean"; break;
            case DATE: b = "date"; break;
            case TIME: b = "time"; break;
            case DATETIME: b = "date-time"; break;
            default: b = "unknown";
        }
        return shape == ARRAY ? b + " array" : shape == RANGE ? b + " range" : b;
    }

    /** A type from the names the report model uses (xsd:decimal, xsd:string, currency, ...). */
    static Type fromModel(String s) {
        if (s == null) return UNKNOWN;
        String t = s.trim().toLowerCase();
        int shape = SCALAR;
        if (t.startsWith("array:")) {
            shape = ARRAY;
            t = t.substring(6);
        } else if (t.startsWith("range:")) {
            shape = RANGE;
            t = t.substring(6);
        }
        if (t.startsWith("xsd:")) t = t.substring(4);
        Base b;
        switch (t) {
            case "decimal": case "double": case "float": case "long": case "int": case "integer": case "short":
            case "byte": case "unsignedbyte": case "unsignedshort": case "unsignedint": case "unsignedlong":
            case "number": case "numeric":
                b = Base.NUMBER; break;
            case "currency":
                b = Base.CURRENCY; break;
            case "string": case "persistentmemo": case "transientmemo": case "memo":
                b = Base.STRING; break;
            case "boolean":
                b = Base.BOOLEAN; break;
            case "date":
                b = Base.DATE; break;
            case "time":
                b = Base.TIME; break;
            case "datetime":
                b = Base.DATETIME; break;
            default:
                b = Base.UNKNOWN;
        }
        return of(b, shape);
    }

    @Override
    public String toString() {
        return name();
    }
}
