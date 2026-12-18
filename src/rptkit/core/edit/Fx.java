package rptkit.core.edit;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import rptkit.core.FormulaReport;
import rptkit.core.Tslv;
import rptkit.core.formula.Diagnostic;
import rptkit.core.formula.FormulaChecker;
import rptkit.core.model.Report;

/**
 * A formula as the runtime compiles it into its records (learned from the oracle's saves, defs/notes.txt):
 *
 * 118 own: u16 dependency count; per dependency str name, u8 kind, u16 index (0 database field "Table.Field" in the 115
 * list, 1 formula "@x" in the 119 list, 2 summary "Sum of Table.Field" in the 127 list, 4 group name "Group #1 Name" in
 * the 121 list, 5 parameter "?x" in the 122 list, 9 running total "#x" in the 128 list; the runtime lists special
 * fields not at all, and its order changes from session to session); str text; 20 option bytes: [0] kind (0 user
 * formula, 1 record selection, 2 group selection, 0x17 saved data selection), [3] reads database fields, [5] uses a
 * summary, [7] is worked out while printing (summaries, Next/Previous, PageNumber, RecordNumber, GroupName,
 * WhilePrintingRecords, running totals), [9] uses the clock (CurrentDate, PrintDate, ...), [16] Basic syntax, [17]
 * default values for nulls; a formula takes the flags of the formulas it uses.
 *
 * 113 own: str name, u8 value type, u16 length, str heading, s32 bytes: number 6/8/8, currency 7/8/8, boolean 8/2/2,
 * date 9/4/4, time 10/8/8, date-time 15/8/8, string 11 with the length of its value plus one (and twice that in bytes)
 * when the formula is constant and its value is known, else 255/131070. A formula that does not compile is written
 * as a string (255/131070) with no dependencies and no flags.
 */
final class Fx {
	private Fx() {}

	static final class Compiled {
		boolean ok;
		Diagnostic error; // the first error (or unknown name) when not ok
		int valueType = 11, length = 255, bytes = 131070;
		final List<Object[]> deps = new ArrayList<>(); // name, kind, index
		final byte[] flags = new byte[20];
		String missing; // a dependency the engine cannot write (a summary the report lacks)
	}

	static final String[] SUMMARY_FUNCTIONS = {"sum", "average", "count", "distinctcount", "maximum", "minimum", "stddev", "popstddev",
			"variance", "popvariance", "median", "mode", "nthlargest", "nthsmallest", "nthmostfrequent", "pthpercentile", "percentofsum",
			"percentofaverage", "percentofmaximum", "percentofminimum", "percentofcount", "percentofdistinctcount", "correlation",
			"covariance", "weightedaverage"};
	static final String[] PRINT_FUNCTIONS = {"next", "previous", "nextisnull", "previousisnull", "nextvalue", "previousvalue",
			"whileprintingrecords", "groupname", "onfirstrecord", "onlastrecord", "inrepeatedgroupheader", "pagenumber", "totalpagecount",
			"pagenofm", "recordnumber", "groupnumber", "drilldowngrouplevel", "groupselection", "recordselection"};
	static final String[] CLOCK_FUNCTIONS = {"currentdate", "currentdatetime", "currenttime", "printdate", "printtime", "printtimezone",
			"datadate", "datatime", "datatimezone", "modificationdate", "modificationtime"};
	static final String[] CLOCK_FLAGGED = {"currentdate", "currentdatetime", "currenttime", "printdate", "printtime", "printtimezone"};

	static boolean any(Set<String> names, String[] list) {
		for (String n : names) for (String x : list) if (n.equalsIgnoreCase(x)) return true;
		return false;
	}

	static Set<String> lower(Set<String> s) {
		Set<String> o = new HashSet<>();
		for (String x : s) o.add(x.toLowerCase(Locale.ROOT));
		return o;
	}

	/** Compiles a formula's text against its scope (as user formula, selection, ...). */
	static Compiled compile(Report scope, String text, boolean basic, FormulaChecker.Context ctx) {
		Compiled c = new Compiled();
		if (text == null) text = "";
		FormulaChecker.Result r = check(scope, text, basic, ctx);
		if (!r.ok()) {
			c.ok = false;
			c.error = !r.errors().isEmpty() ? r.errors().get(0) : r.warnings().get(0);
			return c;
		}
		c.ok = true;
		String t = r.type();
		switch (t) {
		case "number": c.valueType = 6; c.length = 8; c.bytes = 8; break;
		case "currency": c.valueType = 7; c.length = 8; c.bytes = 8; break;
		case "boolean": c.valueType = 8; c.length = 2; c.bytes = 2; break;
		case "date": c.valueType = 9; c.length = 4; c.bytes = 4; break;
		case "time": c.valueType = 10; c.length = 4; c.bytes = 4; break; // 113 keeps 4 and 4 (oracle x/c14.json f_now: CurrentTime)
		case "dateTime": c.valueType = 15; c.length = 8; c.bytes = 8; break;
		default: c.valueType = 11; c.length = 255; c.bytes = 131070; break;
		}
		deps(scope, text, r, c);
		boolean[] f = flags(scope, text, basic, r, new HashMap<>(), new HashSet<>());
		if (f[0]) c.flags[3] = 1;
		if (f[1]) c.flags[5] = 1;
		if (f[2]) c.flags[7] = 1;
		if (f[3]) c.flags[9] = 1;
		if (r.comparesStrings()) c.flags[11] = 1;
		if (c.valueType == 11 && !f[0] && !f[1] && !f[2]) {
			int n = constantLength(scope, text, basic, 0);
			// the length is at most 255; the bytes are not capped (oracle: a 2,500-character literal is 255/5002)
			if (n >= 0) { c.length = Math.min(n + 1, 255); c.bytes = 2 * (n + 1); }
		}
		return c;
	}

	static FormulaChecker.Result check(Report scope, String text, boolean basic, FormulaChecker.Context ctx) {
		return checked(scope, text, basic, ctx).result;
	}

	/** The symbols a formula is checked with. */
	static rptkit.core.formula.Symbols symbols(Report scope, String text, boolean basic, FormulaChecker.Context ctx) {
		return checked(scope, text, basic, ctx, null).symbols;
	}

	/** The symbols, with the value types (table.field in lower case) of fields the report's lists do not type. */
	static rptkit.core.formula.Symbols symbols(Report scope, String text, boolean basic, FormulaChecker.Context ctx, Map<String, int[]> types) {
		return checked(scope, text, basic, ctx, types).symbols;
	}

	static final class Checked {
		FormulaChecker.Result result;
		rptkit.core.formula.Symbols symbols;
	}

	static Checked checked(Report scope, String text, boolean basic, FormulaChecker.Context ctx) {
		return checked(scope, text, basic, ctx, null);
	}

	static Checked checked(Report scope, String text, boolean basic, FormulaChecker.Context ctx, Map<String, int[]> types) {
		FormulaChecker.Syntax syn = basic ? FormulaChecker.Syntax.BASIC : FormulaChecker.Syntax.CRYSTAL;
		Map<String, Object> m = FormulaReport.symbolsMap(scope);
		Checked out = new Checked();
		out.symbols = rptkit.core.formula.Symbols.fromJson(rptkit.core.Json.write(m));
		FormulaChecker.Result r = FormulaChecker.check(text, syn, ctx, out.symbols);
		// a field the tables do not list (a command's fields, which the model does not know): its type from the report's
		// field list (115), by name, so a number stays a number (oracle: JournalEntry {Lines.FCCredit} + 1)
		@SuppressWarnings("unchecked")
		Map<String, Object> fields = (Map<String, Object>) m.get("fields");
		boolean added = false;
		for (String f : r.references().get("fields")) {
			String key = null;
			for (String k : fields.keySet()) if (k.equalsIgnoreCase(f)) key = k;
			// a type the formula language has no name for (a table field's 16, a decimal column): the field list's type
			if (key != null && !String.valueOf(fields.get(key)).startsWith("type")) continue;
			int dot = f.lastIndexOf('.');
			String table = dot < 0 ? "" : f.substring(0, dot), name = f.substring(dot + 1);
			boolean listed = false, exists = false;
			for (Report.Table t : scope.tables) if (t.alias.equalsIgnoreCase(table)) { exists = true; if (!t.fields.isEmpty()) listed = true; }
			if (listed && key == null) continue;
			// no table of that name (one just removed): unknown, even when another table reads a field so named
			// (oracle: SalesOpportunity, remove Lines: {Lines.CloseDate} beside Header's CloseDate)
			if (!exists && !table.isEmpty()) continue; // the table lists its fields and this is not one of them: unknown, as the runtime says
			for (Report.DbField d : scope.dbFields) {
				if (!d.name.equalsIgnoreCase(name)) continue;
				fields.put(key != null ? key : f, rptkit.core.Inspect.valueType(d.valueType));
				added = true;
				break;
			}
		}
		if (types != null)
			for (String f : r.references().get("fields")) {
				int[] t = types.get(f.toLowerCase(java.util.Locale.ROOT));
				if (t == null) continue;
				String key = null;
				for (String k : fields.keySet()) if (k.equalsIgnoreCase(f)) key = k;
				if (key != null && !String.valueOf(fields.get(key)).startsWith("type")) continue;
				if (key != null) fields.remove(key);
				fields.put(f, rptkit.core.Inspect.valueType(t[0]));
				added = true;
			}
		if (added) {
			out.symbols = rptkit.core.formula.Symbols.fromJson(rptkit.core.Json.write(m));
			r = FormulaChecker.check(text, syn, ctx, out.symbols);
		}
		out.result = r;
		return out;
	}

	/** The words of the runtime's message for a formula that does not compile (the edit's warning and the save's). */
	static String atMessage(Diagnostic d) {
		return "at '" + d.at + "':\n" + message(d);
	}

	static String message(Diagnostic d) {
		// the checker names the unknown field; Crystal Reports' message ends at "not known."
		return d.code.equals("unknown-field") ? "This field name is not known." : d.message;
	}

	static String editWarning(Diagnostic d) {
		return "the formula has an error " + atMessage(d);
	}

	/** db fields, the formula's own flags, then those of the formulas it uses: [db, summary, print time, clock]. */
	static boolean[] flags(Report scope, String text, boolean basic, FormulaChecker.Result r, Map<String, boolean[]> memo, Set<String> busy) {
		boolean[] f = new boolean[4];
		if (r == null || !r.noErrors()) return f;
		Set<String> fn = lower(r.references().get("functions"));
		fn.addAll(lower(r.references().get("specialfields")));
		if (!r.references().get("fields").isEmpty()) f[0] = true;
		if (any(fn, SUMMARY_FUNCTIONS)) { f[1] = true; f[2] = true; }
		if (any(fn, PRINT_FUNCTIONS) || !r.references().get("runningtotals").isEmpty()) f[2] = true;
		if (any(fn, CLOCK_FLAGGED)) f[3] = true;
		for (String n : r.references().get("formulas")) {
			Report.Formula d = scope.formula(n);
			if (d == null) continue;
			String key = d.name.toLowerCase(Locale.ROOT);
			boolean[] g = memo.get(key);
			if (g == null) {
				if (!busy.add(key)) continue;
				FormulaChecker.Result dr = check(scope, d.text, d.basic, FormulaChecker.Context.FORMULA);
				g = flags(scope, d.text, d.basic, dr, memo, busy);
				memo.put(key, g);
			}
			for (int i = 0; i < 4; i++) f[i] |= g[i];
		}
		return f;
	}

	static final Pattern SUMMARY = Pattern.compile("(?i)\\b(sum|average|count|distinctcount|maximum|minimum|stddev|popstddev|variance|popvariance|median|mode)\\s*\\(\\s*(\\{[^}]*\\})\\s*(?:,\\s*(\\{[^}]*\\})\\s*)?(?:,\\s*\"[^\"]*\"\\s*)?\\)");
	static final Pattern GROUPNAME = Pattern.compile("(?i)\\bgroupname\\s*\\(\\s*(\\{[^}]*\\})");
	static final Map<String, Integer> OP = new HashMap<>();
	static final Map<Integer, String> OP_NAME = new HashMap<>();

	static {
		String[][] ops = {{"sum", "0", "Sum"}, {"average", "1", "Avg"}, {"maximum", "4", "Max"}, {"minimum", "5", "Min"}, {"count", "6", "Count"},
				{"distinctcount", "9", "DistinctCount"}, {"median", "13", "Median"}, {"mode", "17", "Mode"}};
		for (String[] o : ops) { OP.put(o[0], Integer.parseInt(o[1])); OP_NAME.put(Integer.parseInt(o[1]), o[2]); }
	}

	/** The dependency list: database fields, formulas, parameters, running totals, summaries and group names. */
	static void deps(Report scope, String text, FormulaChecker.Result r, Compiled c) {
		Set<String> seen = new HashSet<>();
		for (String f : r.references().get("fields")) {
			int i = ConditionHandlers.dbIndex(scope, f);
			if (i >= 0 && seen.add("0" + f.toLowerCase(Locale.ROOT))) c.deps.add(new Object[] {dbName(scope, i, f), 0, i});
		}
		for (String f : r.references().get("formulas")) {
			for (int i = 0; i < scope.formulas.size(); i++) {
				Report.Formula x = scope.formulas.get(i);
				if (x.kind == 0 && x.name.equalsIgnoreCase(f)) { c.deps.add(new Object[] {"@" + x.name, 1, i}); break; }
			}
		}
		for (String f : r.references().get("parameters")) {
			for (int i = 0; i < scope.parameters.size(); i++) {
				if (scope.parameters.get(i).name.equalsIgnoreCase(f)) { c.deps.add(new Object[] {"?" + scope.parameters.get(i).name, 5, i}); break; }
			}
		}
		for (String f : r.references().get("runningtotals")) {
			for (int i = 0; i < scope.runningTotals.size(); i++) {
				if (scope.runningTotals.get(i).name.equalsIgnoreCase(f)) { c.deps.add(new Object[] {"#" + scope.runningTotals.get(i).name, 9, i}); break; }
			}
		}
		String plain = stripComments(text);
		Matcher m = SUMMARY.matcher(plain);
		while (m.find()) {
			Integer op = OP.get(m.group(1).toLowerCase(Locale.ROOT));
			String field = inner(m.group(2)), group = m.group(3) == null ? null : inner(m.group(3));
			int gi = -1;
			if (group != null) {
				for (int i = 0; i < scope.groups.size(); i++) if (scope.groups.get(i).field != null && scope.groups.get(i).field.equalsIgnoreCase(group)) gi = i;
				if (gi < 0) continue; // not a group of this report: the checker says so
			}
			int found = -1;
			// 127 own: u16 1 (a report's summary; 2 a chart's), then its group from 1; the same group first, then any
			for (int pass = 0; pass < 2 && found < 0; pass++) {
				for (int i = 0; i < scope.summaries.size(); i++) {
					Report.Summary s = scope.summaries.get(i);
					if (op != null && s.operation == op && s.field != null && s.field.equalsIgnoreCase(field) && s.owner != 2 && (pass == 1 || s.group == gi)) { found = i; break; }
				}
			}
			if (found < 0) { c.missing = m.group(0); continue; }
			// the name its parts give (its 113 keeps the name it was made with: a table's new alias is not in it)
			String n = SummaryHandlers.partsLabel(scope.summaries.get(found));
			if (n.isEmpty()) n = scope.summaries.get(found).name;
			if (n == null || n.isEmpty()) {
				// the model leaves some unnamed: the records name a summary "<Op> of <Table.Field>"
				String pre = SUMMARY_PREFIX.get(m.group(1).toLowerCase(Locale.ROOT));
				if (pre != null) n = pre + " of " + field;
			}
			if (n == null) n = "";
			if (seen.add("2" + n)) c.deps.add(new Object[] {n, 2, found});
		}
		m = GROUPNAME.matcher(plain);
		while (m.find()) {
			String field = inner(m.group(1));
			for (int gi = 0; gi < scope.groups.size(); gi++) {
				if (scope.groups.get(gi).field == null || !scope.groups.get(gi).field.equalsIgnoreCase(field)) continue;
				for (int i = 0; i < scope.groupNames.size(); i++) {
					Report.GroupNameField g = scope.groupNames.get(i);
					if (g.group == gi && seen.add("4" + g.name)) c.deps.add(new Object[] {g.name, 4, i});
				}
			}
		}
	}

	static final Pattern SPECIAL_DEP = Pattern.compile("(?i)\\b(RecordNumber|PageNumber|GroupNumber|TotalPageCount)\\b");

	/** Designer files: the SDK also lists the print-state special fields (kind 3), and lists all in the order the text first names them. */
	static void sdkDeps(Report scope, String text, List<Object[]> deps) {
		String plain = blankStrings(stripComments(text)).toLowerCase(Locale.ROOT);
		Matcher m = SPECIAL_DEP.matcher(plain);
		Set<Integer> seen = new HashSet<>();
		Map<Object[], Integer> at = new java.util.IdentityHashMap<>();
		while (m.find()) {
			int code = -1;
			for (int i = 0; i < NewObjects.SPECIAL_NAMES.length; i++) if (NewObjects.SPECIAL_NAMES[i].equalsIgnoreCase(m.group(1))) code = i;
			int idx = -1;
			for (int i = 0; i < scope.specials.size(); i++) if (scope.specials.get(i).code == code) { idx = i; break; }
			if (code < 0 || idx < 0 || !seen.add(code)) continue;
			Object[] d = {NewObjects.SPECIAL_DISPLAY[code], 3, idx};
			deps.add(d);
			at.put(d, m.start());
		}
		for (Object[] d : deps) {
			if (at.containsKey(d)) continue;
			int k = (Integer) d[1];
			String n = ((String) d[0]).toLowerCase(Locale.ROOT);
			int p = k == 0 || k == 1 || k == 5 || k == 9 ? plain.indexOf("{" + n + "}") : -1;
			at.put(d, p < 0 ? Integer.MAX_VALUE : p);
		}
		deps.sort((x, y) -> Integer.compare(at.get(x), at.get(y)));
	}

	/** The text with the inside of its string literals blanked. */
	static String blankStrings(String t) {
		StringBuilder b = new StringBuilder(t);
		char q = 0;
		for (int i = 0; i < b.length(); i++) {
			char ch = b.charAt(i);
			if (q != 0) {
				if (ch == q) q = 0;
				else b.setCharAt(i, ' ');
			} else if (ch == '"' || ch == '\'') q = ch;
		}
		return b.toString();
	}

	static final Map<String, String> SUMMARY_PREFIX = Map.of("sum", "Sum", "average", "Avg", "count", "Count", "maximum", "Max", "minimum", "Min");

	static String inner(String braced) {
		String s = braced.trim();
		if (s.startsWith("{")) s = s.substring(1);
		if (s.endsWith("}")) s = s.substring(0, s.length() - 1);
		return s.trim();
	}

	/** A database field's name as the records write it: "Table.Field", with the table's and field's own spelling. */
	static String dbName(Report scope, int index, String asGiven) {
		int dot = asGiven.lastIndexOf('.');
		String table = dot < 0 ? "" : asGiven.substring(0, dot);
		for (Report.Table t : scope.tables) if (t.alias.equalsIgnoreCase(table)) table = t.alias;
		return table + "." + scope.dbFields.get(index).name;
	}

	static String stripComments(String t) {
		StringBuilder b = new StringBuilder();
		boolean inStr = false;
		char q = 0;
		for (int i = 0; i < t.length(); i++) {
			char ch = t.charAt(i);
			if (inStr) {
				b.append(ch);
				if (ch == q) inStr = false;
				continue;
			}
			if (ch == '"' || ch == '\'') { inStr = true; q = ch; b.append(ch); continue; }
			if (ch == '/' && i + 1 < t.length() && t.charAt(i + 1) == '/') {
				while (i < t.length() && t.charAt(i) != '\n') i++;
				b.append('\n');
				continue;
			}
			b.append(ch);
		}
		return b.toString();
	}

	// possessive runs: one regex step per run of plain characters, not one recursion per character (a literal of a few
	// thousand characters overflowed the stack)
	static final Pattern STRING_LITERAL = Pattern.compile("\\s*+(?:\"((?:[^\"]++|\"\")*+)\"|'((?:[^']++|'')*+)')\\s*+;?\\s*+");
	static final Pattern FORMULA_REF = Pattern.compile("\\s*\\{@([^}]*)\\}\\s*;?\\s*");
	static final Pattern BASIC_FORMULA = Pattern.compile("(?is)\\s*formula\\s*=\\s*(.*)");

	/** The length of a constant string formula's value, or -1 when it is not worked out. */
	static int constantLength(Report scope, String text, boolean basic, int depth) {
		if (depth > 20) return -1;
		String t = text;
		if (basic) {
			Matcher b = BASIC_FORMULA.matcher(t);
			if (!b.matches()) return -1;
			t = b.group(1);
		} else {
			// the value of the last statement (EvaluateAfter, BeforeReadingRecords and the like do not count)
			String[] parts = t.split(";");
			int last = parts.length - 1;
			while (last > 0 && parts[last].trim().isEmpty()) last--;
			boolean rest = true;
			for (int i = 0; i < last; i++) {
				String p = parts[i].trim().toLowerCase(Locale.ROOT);
				if (!(p.isEmpty() || p.startsWith("evaluateafter") || p.equals("beforereadingrecords") || p.equals("whilereadingrecords") || p.equals("whileprintingrecords"))) rest = false;
			}
			if (!rest) return -1;
			t = parts.length == 0 ? "" : parts[last];
		}
		if (t.trim().isEmpty()) return 0;
		Matcher m = STRING_LITERAL.matcher(t);
		if (m.matches()) {
			String s = m.group(1) != null ? m.group(1).replace("\"\"", "\"") : m.group(2).replace("''", "'");
			return s.length();
		}
		m = CLOCK_TEXT.matcher(t);
		if (m.matches()) return formatLength(m.group(1) != null ? m.group(1) : m.group(2));
		m = FORMULA_REF.matcher(t);
		if (m.matches()) {
			Report.Formula f = scope.formula(m.group(1).trim());
			if (f == null || f.valueType != 11) return -1;
			int n = constantLength(scope, f.text, f.basic, depth + 1);
			return n >= 0 ? n : f.length > 0 && f.length != 131070 ? f.length / 2 - 1 : -1;
		}
		return -1;
	}

	/** ToText of the clock with a format: the runtime evaluates it on save (Payments: ToText(CurrentDate, "yyyy") is 5/10). */
	static final java.util.regex.Pattern CLOCK_TEXT = java.util.regex.Pattern.compile(
			"\\s*(?i:totext|cstr)\\s*\\(\\s*(?i:currentdate|currentdatetime|currenttime|printdate|printtime)\\s*,\\s*(?:\"([^\"]*)\"|'([^']*)')\\s*\\)\\s*");

	/** The length of a date format's result when it is fixed (yyyy, yy, MM, MMM, dd, HH, hh, mm, ss and other characters), else -1. */
	static int formatLength(String f) {
		int n = 0;
		for (int i = 0; i < f.length();) {
			char c = f.charAt(i);
			int j = i;
			while (j < f.length() && f.charAt(j) == c) j++;
			int run = j - i;
			if (Character.isLetter(c)) {
				String tok = c + ":" + run;
				switch (tok) {
				case "y:4": n += 4; break;
				case "y:2": case "M:2": case "d:2": case "H:2": case "h:2": case "m:2": case "s:2": n += 2; break;
				case "M:3": n += 3; break;
				default: return -1;
				}
			} else n += run;
			i = j;
		}
		return n;
	}

	// ------------------------------------------------------------------------------------------------ records

	/** 118's own fields: dependencies, text, options. */
	static byte[] own118(List<Object[]> deps, String text, byte[] options) {
		ByteArrayOutputStream o = new ByteArrayOutputStream();
		o.write(deps.size() >> 8);
		o.write(deps.size());
		for (Object[] d : deps) {
			byte[] s = Bytes.str((String) d[0]);
			o.write(s, 0, s.length);
			o.write((Integer) d[1]);
			o.write((Integer) d[2] >> 8);
			o.write((Integer) d[2]);
		}
		byte[] t = Bytes.str(text);
		o.write(t, 0, t.length);
		o.write(options, 0, options.length);
		return o.toByteArray();
	}

	/** The option bytes a formula record holds now (20, after its text). */
	static byte[] options(byte[] own118) {
		int n = Bytes.u16(own118, 0), q = 2;
		for (int i = 0; i < n; i++) q += Bytes.strSize(own118, q) + 3;
		q += Bytes.strSize(own118, q);
		byte[] o = new byte[20];
		System.arraycopy(own118, q, o, 0, Math.min(20, own118.length - q));
		return o;
	}

	/** Sets 113's value type, length and bytes (the name and heading stay). */
	static byte[] type113(byte[] own113, int vt, int len, int bytes) {
		byte[] b = Bytes.copy(own113);
		int q = Bytes.strSize(b, 0);
		b[q] = (byte) vt;
		Bytes.put16(b, q + 1, len);
		int h = q + 3 + Bytes.strSize(b, q + 3);
		Bytes.put32(b, h, bytes);
		return b;
	}

	/**
	 * Writes a user or selection formula's text into its 119: dependencies, flags and (for a user formula) the type.
	 * kind and the syntax and null-treatment bytes come from the arguments.
	 */
	static Compiled write(Report scope, Tslv.Record rec119, String text, boolean basic, boolean defaultNulls, int kind, FormulaChecker.Context ctx) {
		return write(scope, rec119, text, basic, defaultNulls, kind, ctx, true);
	}

	/**
	 * used false: a formula nothing in the report uses. The runtime compiles it for its type only: no dependencies, no
	 * flags, and a string's length is the default 255/131070 (oracle: added formulas, and the unused formulas of its
	 * no-op saves).
	 */
	static Compiled write(Report scope, Tslv.Record rec119, String text, boolean basic, boolean defaultNulls, int kind, FormulaChecker.Context ctx,
			boolean used) {
		return write(scope, rec119, text, basic, defaultNulls, kind, ctx, used, true);
	}

	/**
	 * evaluate: the save works out a constant string's value (its length is the value's) only in a report that has
	 * saved data and keeps it; otherwise a string formula is 255/131070 (oracle: 4 invoice original against 4 invoice
	 * rebuilt, which has none, and edits that drop the saved data).
	 */
	static Compiled write(Report scope, Tslv.Record rec119, String text, boolean basic, boolean defaultNulls, int kind, FormulaChecker.Context ctx,
			boolean used, boolean evaluate) {
		Compiled c = compile(scope, text, basic, ctx);
		// designer files (the SDK): an unused formula keeps its flags, a constant string its length
		boolean sdk = scope.designerForm;
		if (sdk && used && c.ok) sdkDeps(scope, text, c.deps);
		if (!used && c.ok) {
			c.deps.clear();
			if (!sdk) java.util.Arrays.fill(c.flags, (byte) 0);
		}
		if (!sdk && (!used || !evaluate) && c.ok && c.valueType == 11) { c.length = 255; c.bytes = 131070; }
		Layered l = new Layered(rec119);
		int l118 = l.level(118), l113 = l.level(113);
		byte[] opt = new byte[20];
		opt[0] = (byte) kind;
		List<Object[]> deps = new ArrayList<>();
		if (ctx == FormulaChecker.Context.SELECTION) {
			// the record selection always reads the records (oracle: "5", "", "1 +" alike); the group selection has
			// the flags of what it uses
			if (kind == 1) opt[3] = 1;
			if (c.ok) deps.addAll(c.deps);
			if (sdk && kind == 1 && c.ok) opt[11] = c.flags[11];
			// the group selection keeps the option bytes it had (oracle: "true" and "1 +" on 3 balance sheet, c3)
			if (kind != 1) {
				byte[] old = options(l.own(l118));
				System.arraycopy(old, 0, opt, 0, Math.min(20, old.length));
			}
		} else if (c.ok) {
			deps.addAll(c.deps);
			for (int i : new int[] {3, 5, 7, 9}) opt[i] = c.flags[i];
			if (sdk) opt[11] = c.flags[11];
		}
		if (basic) opt[16] = 1;
		if (defaultNulls) opt[17] = 1;
		l.setOwn(l118, own118(deps, text, opt));
		// a formula that does not compile keeps its type (oracle: a number formula given "1 +" stays a number)
		// an empty text keeps the type and length the formula had (oracle: 4 invoice clientName "")
		if (ctx != FormulaChecker.Context.SELECTION && c.ok && !text.trim().isEmpty()) l.setOwn(l113, type113(l.own(l113), c.valueType, c.length, c.bytes));
		l.commit();
		return c;
	}
}
