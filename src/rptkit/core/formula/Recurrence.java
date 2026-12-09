package rptkit.core.formula;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Whether a formula recurs, as the runtime decides when another formula summarizes it or asks for
 * its previous or next value. Measured on the runtime (by adding a formula and then giving
 * Count({@it}) and Previous({@it})):
 * <ul>
 * <li>a formula worked out while printing has no previous or next value and cannot be summarized:
 * one that uses a running total, a summary of a field, Previous, Next and their IsNull forms,
 * PageNumber, TotalPageCount, PageNofM, RecordNumber, GroupNumber, GroupName, OnFirstRecord,
 * OnLastRecord, InRepeatedGroupHeader, WhilePrintingRecords, a shared variable, or such a formula;</li>
 * <li>otherwise a formula that uses a database field (or SQL expression, or a recurring formula)
 * recurs: WhileReadingRecords, EvaluateAfter, local and global variables do not change that;</li>
 * <li>otherwise it is constant (only literals, parameters, global variables, CurrentDate,
 * PrintDate, DataDate, summaries of arrays, ...): it has a previous value, but cannot be
 * summarized.</li>
 * </ul>
 */
final class Recurrence {

    enum Kind { RECURRING, CONSTANT, PRINT_TIME, UNKNOWN }

    /** Functions and special fields whose value is known only while printing. */
    static final Set<String> PRINT_TIME = new HashSet<>(Arrays.asList(
            "previous", "next", "previousisnull", "nextisnull", "pagenumber",
            "totalpagecount", "pagenofm", "recordnumber", "groupnumber", "groupname", "onfirstrecord", "onlastrecord",
            "inrepeatedgroupheader", "whileprintingrecords", "horizontalpagenumber", "drilldowngrouplevel"));

    private boolean print, db, unknown;
    private final Symbols sym;
    private final boolean basic;

    private Recurrence(Symbols sym, boolean basic) {
        this.sym = sym;
        this.basic = basic;
    }

    static Kind of(String text, boolean basic, Symbols sym) {
        Node root;
        try {
            root = basic ? BasicParser.of(text).formula(false) : CrystalParser.of(text).formula(false);
        } catch (RuntimeException e) {
            return Kind.UNKNOWN;
        }
        Recurrence r = new Recurrence(sym, basic);
        r.walk(root);
        if (r.print) return Kind.PRINT_TIME;
        if (r.db) return Kind.RECURRING;
        return r.unknown ? Kind.UNKNOWN : Kind.CONSTANT;
    }

    private void walk(Node n) {
        if (n == null) return;
        switch (n.kind) {
            case FIELD: {
                char k = Symbols.kindOf(n.text);
                String name = Symbols.nameOf(n.text);
                if (k == 'd' || k == '%') db = true;
                else if (k == '#') print = true;
                else if (k == '@') {
                    switch (sym.recurrence(name)) {
                        case PRINT_TIME: print = true; break;
                        case RECURRING: db = true; break;
                        case UNKNOWN: unknown = true; break;
                        default:
                    }
                }
                return;
            }
            case NAME: case CALL: {
                String k = n.text == null ? "" : n.text.toLowerCase(Locale.ROOT);
                // Basic's PreviousValue and NextValue are Crystal's Previous and Next
                if (PRINT_TIME.contains(k) || (basic && (k.equals("previousvalue") || k.equals("nextvalue")))) print = true;
                if (n.kind == Node.K.CALL && Builtins.SUMMARIES.contains(k))
                    for (Node a : n.kids) if (a != null && a.kind == Node.K.FIELD) print = true;
                break;
            }
            case DECL:
                if ("shared".equals(n.scope)) print = true;
                break;
            default:
        }
        for (Node k : n.kids) walk(k);
    }
}
