package rptkit.core.model;

import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Works out whether each user formula is "recurring" (evaluated once per record, the
 * runtime's IsRecurring and Options 2). The runtime-written files leave the option bytes
 * clear, so the rule is taken from the formula text: a formula is recurring when it uses a
 * database field of the report, or a recurring formula, and nothing that is evaluated while
 * printing (summary functions, next/previous, page and record counters, group names,
 * running totals, WhilePrintingRecords, EvaluateAfter), directly or through a formula it
 * uses. Agrees with the oracle on 3623 of 3625 formulas in 80 files. [D]
 */
public final class Recurring {
	static final Pattern PRINT_TIME = Pattern.compile("\\b(whileprintingrecords|evaluateafter|previous|next|previousvalue|nextvalue"
			+ "|previousisnull|nextisnull|onfirstrecord|onlastrecord|pagenumber|totalpagecount|pagenofm|recordnumber|groupnumber"
			+ "|groupname|inrepeatedgroupheader|sum|maximum|minimum|count|average|distinctcount|nthlargest|nthsmallest"
			+ "|nthmostfrequent|stddev|popstddev|popvariance|variance|median|mode|percentofsum|percentofcount|percentofaverage"
			+ "|percentofmaximum|percentofminimum|percentofdistinctcount|correlation|covariance|weightedaverage|pthpercentile)\\b"
			+ "|\\{\\s*#", Pattern.CASE_INSENSITIVE);
	static final Pattern REF = Pattern.compile("\\{([^{}]*)\\}");

	final Report r;
	final Map<Report.Formula, Boolean> printTime = new HashMap<>(), recurring = new HashMap<>();
	final Map<Report.Formula, String> code = new HashMap<>();

	Recurring(Report r) { this.r = r; }

	/** Whether a formula is evaluated while printing records (a summary, next or previous, ...), itself or through one it uses. */
	public static boolean isPrintTime(Report r, Report.Formula f) { return new Recurring(r).printTime(f, 0); }

	void apply() {
		for (Report.Formula f : r.userFormulas()) f.recurring = recurring(f, 0);
	}

	String code(Report.Formula f) {
		return code.computeIfAbsent(f, k -> strip(k.text == null ? "" : k.text, k.basic));
	}

	boolean printTime(Report.Formula f, int depth) {
		Boolean b = printTime.get(f);
		if (b != null) return b;
		if (depth > 64) return false;
		printTime.put(f, false); // a cycle counts as not print-time
		String t = code(f);
		boolean pt = PRINT_TIME.matcher(t).find();
		Matcher m = REF.matcher(t);
		while (!pt && m.find()) {
			Report.Formula g = formulaRef(m.group(1));
			if (g != null && printTime(g, depth + 1)) pt = true;
		}
		printTime.put(f, pt);
		return pt;
	}

	boolean recurring(Report.Formula f, int depth) {
		Boolean b = recurring.get(f);
		if (b != null) return b;
		if (depth > 64) return false;
		recurring.put(f, false);
		boolean rec = false;
		if (!printTime(f, depth)) {
			Matcher m = REF.matcher(code(f));
			while (!rec && m.find()) {
				String ref = m.group(1).trim();
				if (ref.startsWith("@")) {
					Report.Formula g = formulaRef(ref);
					if (g != null && recurring(g, depth + 1)) rec = true;
				} else if (!ref.startsWith("?") && !ref.startsWith("%") && !ref.startsWith("#")) {
					rec = dbField(ref);
				}
			}
		}
		recurring.put(f, rec);
		return rec;
	}

	Report.Formula formulaRef(String ref) {
		ref = ref.trim();
		return ref.startsWith("@") ? r.formula(ref.substring(1).trim()) : null;
	}

	/** True for a database field of the report; when the tables are unknown, any Table.Field. */
	boolean dbField(String ref) {
		int dot = ref.lastIndexOf('.');
		if (dot <= 0) return false;
		String table = ref.substring(0, dot), field = ref.substring(dot + 1);
		if (r.tables.isEmpty()) return true;
		for (Report.Table t : r.tables) {
			if (!table.equalsIgnoreCase(t.alias) && !table.equalsIgnoreCase(t.name)) continue;
			if (t.fields.isEmpty()) return true;
			for (Report.DbField d : t.fields) if (field.equalsIgnoreCase(d.name)) return true;
		}
		return false;
	}

	/** The text with comments removed and string literals emptied. */
	static String strip(String t, boolean basic) {
		StringBuilder out = new StringBuilder();
		int n = t.length();
		for (int i = 0; i < n; ) {
			char c = t.charAt(i);
			boolean comment = basic ? c == '\'' || t.regionMatches(true, i, "rem ", 0, 4) && (i == 0 || !Character.isLetterOrDigit(t.charAt(i - 1)))
					: t.startsWith("//", i);
			if (comment) {
				int j = t.indexOf('\n', i);
				int k = t.indexOf('\r', i);
				if (j < 0 || (k >= 0 && k < j)) j = k;
				i = j < 0 ? n : j;
				continue;
			}
			if (c == '"' || (c == '\'' && !basic)) {
				int j = i + 1;
				while (j < n) {
					if (t.charAt(j) == c) {
						if (j + 1 < n && t.charAt(j + 1) == c) { j += 2; continue; }
						break;
					}
					j++;
				}
				out.append(" \"\"");
				i = j + 1;
				continue;
			}
			out.append(c);
			i++;
		}
		return out.toString();
	}
}
