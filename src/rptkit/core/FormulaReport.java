package rptkit.core;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import rptkit.core.formula.Diagnostic;
import rptkit.core.formula.FormulaChecker;
import rptkit.core.formula.Symbols;
import rptkit.core.model.ModelReader;
import rptkit.core.model.Report;

/**
 * Checks every formula of a report with the formula checker, against the report's own names: the symbols of each scope
 * (main report, each subreport) come from the model read from the file (its tables' fields, formulas with their texts,
 * parameters, running totals, SQL expressions and groups), so no symbols file is needed.
 *
 * The formulas are the report's formula records: user formulas (checked as formulas), the rest of the field block's
 * formula records, which are the condition formulas of the x+2 buttons and the like (as condition formulas), and the
 * record and group selection (as selection formulas). Each is checked in its own syntax (Crystal or Basic).
 */
public final class FormulaReport {
	private FormulaReport() {}

	/** One checked formula. */
	public static final class Checked {
		public final String scope, kind, name, syntax, text;
		public final FormulaChecker.Result result;

		Checked(String scope, String kind, String name, String syntax, String text, FormulaChecker.Result result) {
			this.scope = scope;
			this.kind = kind;
			this.name = name;
			this.syntax = syntax;
			this.text = text;
			this.result = result;
		}
	}

	/** Every formula of the report and its subreports, checked. Runs on a thread with a large stack, as checkformula does. */
	public static List<Checked> check(Report main) {
		List<Checked> out = new ArrayList<>();
		RuntimeException[] failed = {null};
		Thread t = new Thread(null, () -> {
			try {
				checkHere(main, out);
			} catch (RuntimeException e) {
				failed[0] = e;
			}
		}, "checkformulas", 1L << 29);
		t.start();
		try {
			t.join();
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
		if (failed[0] != null) throw failed[0];
		return out;
	}

	private static void checkHere(Report main, List<Checked> out) {
		List<Report> scopes = new ArrayList<>();
		scopes.add(main);
		scopes.addAll(main.subreports);
		for (Report r : scopes) {
			String scope = r == main ? "(main report)" : "subreport:" + r.name;
			Symbols sym = symbols(r);
			for (Report.Formula f : r.formulas) {
				if (f.text == null || f.text.trim().isEmpty()) continue;
				String kind;
				FormulaChecker.Context ctx;
				if (f.kind == 0) {
					kind = "formula";
					ctx = FormulaChecker.Context.FORMULA;
				} else if (f.kind == 1 || f.kind == 2) {
					kind = f.kind == 1 ? "selection:record" : "selection:group";
					ctx = FormulaChecker.Context.SELECTION;
				} else {
					kind = "condition";
					ctx = FormulaChecker.Context.CONDITION;
				}
				FormulaChecker.Result res = FormulaChecker.check(f.text, f.basic ? FormulaChecker.Syntax.BASIC : FormulaChecker.Syntax.CRYSTAL, ctx, sym);
				out.add(new Checked(scope, kind, f.name, f.basic ? "Basic" : "Crystal", f.text, res));
			}
			// the selection formulas are kept beside the field block, not among the formulas above
			String[][] sel = {{"selection:record", r.recordSelection, String.valueOf(r.recordSelectionBasic)},
					{"selection:group", r.groupSelection, String.valueOf(r.groupSelectionBasic)}};
			for (String[] x : sel) {
				if (x[1] == null || x[1].trim().isEmpty()) continue;
				boolean basic = Boolean.parseBoolean(x[2]);
				FormulaChecker.Result res = FormulaChecker.check(x[1], basic ? FormulaChecker.Syntax.BASIC : FormulaChecker.Syntax.CRYSTAL,
						FormulaChecker.Context.SELECTION, sym);
				out.add(new Checked(scope, x[0], x[0].substring(10), basic ? "Basic" : "Crystal", x[1], res));
			}
		}
	}

	/** The symbols of one scope, from the model, in the checker's symbols form. */
	public static Symbols symbols(Report r) {
		return Symbols.fromJson(Json.write(symbolsMap(r)));
	}

	/** The symbols of one scope as a map (what a symbols file holds). */
	public static Map<String, Object> symbolsMap(Report r) {
		Map<String, Object> m = new LinkedHashMap<>();
		Map<String, Object> fields = new LinkedHashMap<>();
		for (Report.Table t : r.tables) {
			for (Report.DbField f : t.fields) fields.put(t.alias + "." + f.name, Inspect.valueType(f.valueType));
		}
		m.put("fields", fields);
		List<Object> formulas = new ArrayList<>();
		for (Report.Formula f : r.userFormulas()) {
			Map<String, Object> x = new LinkedHashMap<>();
			x.put("name", f.name);
			x.put("type", Inspect.valueType(f.valueType));
			x.put("text", f.text);
			x.put("syntax", f.basic ? "Basic" : "Crystal");
			formulas.add(x);
		}
		m.put("formulas", formulas);
		Map<String, Object> params = new LinkedHashMap<>();
		for (Report.Parameter p : r.parameters) params.put(p.name, (p.multiValue ? "array:" : "") + Inspect.valueType(p.valueType));
		m.put("parameters", params);
		Map<String, Object> rts = new LinkedHashMap<>();
		for (Report.RunningTotal t : r.runningTotals) rts.put(t.name, Inspect.valueType(t.valueType));
		m.put("runningtotals", rts);
		Map<String, Object> sql = new LinkedHashMap<>();
		for (Report.SqlExpression e : r.sqlExpressions) sql.put(e.name, Inspect.valueType(e.valueType));
		m.put("sqlexpressions", sql);
		List<Object> groups = new ArrayList<>();
		for (Report.Group g : r.groups) {
			int c = LogicInspect.condition(r, g);
			groups.add(Inspect.fieldRef(r, g.field) + (c < 0 ? "" : ", \"" + Report.Group.CONDITIONS[c] + "\""));
		}
		m.put("groups", groups);
		List<Object> cfs = new ArrayList<>();
		for (Report.CustomFunction f : r.customFunctions) {
			Map<String, Object> x = new LinkedHashMap<>();
			x.put("name", f.name);
			x.put("text", f.text);
			x.put("syntax", f.basic ? "Basic" : "Crystal");
			cfs.add(x);
		}
		m.put("customfunctions", cfs);
		return m;
	}

	/**
	 * checkformulas &lt;rpt&gt;... [--all]: one JSON line per formula with an error or a warning (every formula with --all),
	 * then a summary line per file. Exit 0 when every formula is ok, 3 with warnings only, 1 with errors or an unreadable file.
	 */
	static int run(String[] args, PrintStream out) {
		boolean all = false;
		List<String> files = new ArrayList<>();
		for (String a : args) {
			if (a.equals("--all")) all = true;
			else files.add(a);
		}
		if (files.isEmpty()) {
			System.err.println("missing arguments for checkformulas");
			CoreMain.usage();
			return 2;
		}
		int rc = 0;
		for (String file : files) {
			Path p = Paths.get(file);
			List<Checked> res;
			try {
				res = check(ModelReader.read(p));
			} catch (java.nio.file.NoSuchFileException e) {
				System.err.println("error: no such file: " + file);
				rc = 1;
				continue;
			} catch (IOException | RuntimeException e) {
				String m = String.valueOf(e.getMessage());
				System.err.println("error: " + (m.contains(file) ? "" : file + ": ") + m);
				rc = 1;
				continue;
			}
			int errors = 0, warnings = 0;
			for (Checked c : res) {
				boolean err = !c.result.noErrors(), warn = !err && !c.result.ok();
				if (err) errors++;
				if (warn) warnings++;
				if (!all && !err && !warn) continue;
				Map<String, Object> line = new LinkedHashMap<>();
				line.put("file", file);
				line.put("scope", c.scope);
				line.put("kind", c.kind);
				line.put("name", c.name);
				line.put("syntax", c.syntax);
				line.put("ok", c.result.ok());
				line.put("type", c.result.type());
				line.put("errors", diagnostics(c.result.errors()));
				line.put("warnings", diagnostics(c.result.warnings()));
				line.put("text", c.text);
				out.println(oneLine(line));
			}
			Map<String, Object> sum = new LinkedHashMap<>();
			sum.put("file", file);
			sum.put("formulas", res.size());
			sum.put("withErrors", errors);
			sum.put("withWarnings", warnings);
			out.println(oneLine(sum));
			if (errors > 0) rc = 1;
			else if (warnings > 0 && rc == 0) rc = 3;
		}
		return rc;
	}

	private static List<Object> diagnostics(List<Diagnostic> ds) {
		List<Object> l = new ArrayList<>();
		for (Diagnostic d : ds) l.add(d.toMap());
		return l;
	}

	/** A map as JSON on one line. */
	private static String oneLine(Object v) {
		StringBuilder sb = new StringBuilder();
		oneLine(sb, v);
		return sb.toString();
	}

	private static void oneLine(StringBuilder sb, Object v) {
		if (v instanceof Map) {
			sb.append('{');
			int i = 0;
			for (Map.Entry<?, ?> e : ((Map<?, ?>) v).entrySet()) {
				if (i++ > 0) sb.append(',');
				Json.str(sb, String.valueOf(e.getKey()));
				sb.append(':');
				oneLine(sb, e.getValue());
			}
			sb.append('}');
		} else if (v instanceof List) {
			sb.append('[');
			int i = 0;
			for (Object x : (List<?>) v) {
				if (i++ > 0) sb.append(',');
				oneLine(sb, x);
			}
			sb.append(']');
		} else if (v == null || v instanceof Boolean || v instanceof Integer || v instanceof Long) {
			sb.append(v);
		} else {
			Json.str(sb, String.valueOf(v));
		}
	}
}
