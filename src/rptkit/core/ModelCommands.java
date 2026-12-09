package rptkit.core;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import rptkit.core.Json.Obj;
import rptkit.core.model.ModelReader;
import rptkit.core.model.Rec;
import rptkit.core.model.Report;
import rptkit.core.model.Source;

/**
 * The model commands of rptkit-core: the report read into a model, printed as RptKit's inspect prints it.
 *
 * <pre>
 * rptkit-core inspect &lt;report.rpt&gt; [&lt;target&gt; [&lt;depth&gt;]]
 * rptkit-core inspect-all &lt;report.rpt&gt; [&lt;depth&gt;] outline and every target
 * rptkit-core streams &lt;report.rpt&gt;            the streams and their decoded sizes
 * rptkit-core records &lt;report.rpt&gt; [&lt;stream&gt;] the record tree of a stream (Contents by default)
 * rptkit-core check &lt;report.rpt&gt;...         decode every stream, parse every Contents, read the model, check its formulas
 * </pre>
 */
final class ModelCommands {
	private ModelCommands() {}

	static final java.util.Set<String> COMMANDS = new java.util.HashSet<>(java.util.Arrays.asList("inspect", "inspect-all", "streams", "records", "check"));

	/** Runs one of {@link #COMMANDS}; returns the exit code. */
	static int run(String[] args, PrintStream out) {
		if (args.length < 2) {
			System.err.println("missing arguments for " + args[0]);
			CoreMain.usage();
			return 2;
		}
		if (args[0].equals("check")) return check(out, args);
		try {
			Path file = Paths.get(args[1]);
			switch (args[0]) {
			case "inspect": {
				Report r = ModelReader.read(file);
				if (args.length == 2) {
					out.println(Json.write(Inspect.outline(r)));
				} else {
					Object o = Inspect.targetAny(r, args[2]);
					if (o == null) {
						System.err.println("error: no " + args[2]);
						return 1;
					}
					if (o instanceof String) out.print((String) o); // a chart template's XML
					else out.println(Json.write(o, args.length > 3 ? depth(args[3]) : 3));
				}
				break;
			}
			case "inspect-all":
				out.println(inspectAll(ModelReader.read(file), args.length > 2 ? depth(args[2]) : 3));
				break;
			case "streams": {
				Source src = Source.open(file);
				for (String path : src.paths()) {
					byte[] p = null;
					String err = "";
					try {
						p = src.plain(path);
					} catch (IOException x) {
						err = " error: " + x.getMessage();
					}
					out.println(path + "\t" + src.raw(path).length + "\t" + (p == null ? "-" : p.length) + err);
				}
				break;
			}
			case "records": {
				Source src = Source.open(file);
				String stream = args.length > 2 ? args[2] : "Contents";
				byte[] p = src.plain(stream);
				if (p == null) {
					System.err.println("error: no decodable stream " + stream);
					return 1;
				}
				if (args.length > 3) Files.write(Paths.get(args[3]), p);
				else {
					Tslv.Stream st = src.records(stream);
					String base = stream.substring(stream.lastIndexOf('/') + 1).split(" ")[0];
					for (Rec r : Rec.tree(st.tree(base))) dump(out, r, "");
				}
				break;
			}
			default:
				CoreMain.usage();
				return 2;
			}
			return 0;
		} catch (java.nio.file.NoSuchFileException e) {
			System.err.println("error: no such file: " + args[1]);
			return 1;
		} catch (IOException | IllegalArgumentException e) {
			String m = String.valueOf(e.getMessage());
			System.err.println("error: " + (e instanceof IOException && !m.contains(args[1]) ? args[1] + ": " : "") + m);
			if (System.getenv("RPT_DEBUG") != null) e.printStackTrace();
			return 1;
		} catch (RuntimeException e) {
			System.err.println("error: " + args[1] + ": could not read it (" + e + "); RPT_DEBUG=1 shows where");
			if (System.getenv("RPT_DEBUG") != null) e.printStackTrace();
			return 1;
		}
	}

	/**
	 * For each file: every stream the model reads decodes (through the codec), every TSLV stream frames as records exactly
	 * to its end, the model reads, and its formulas are checked (formula texts with errors are counted, not failed: a
	 * report may hold a broken formula). One line per file; 1 if any file failed.
	 */
	static int check(PrintStream out, String[] args) {
		int bad = 0, files = 0, streams = 0, decoded = 0, formulas = 0, formulaErrors = 0;
		for (int i = 1; i < args.length; i++) {
			Path file = Paths.get(args[i]);
			files++;
			String problem = null;
			int fs = 0, fd = 0, contents = 0, fn = 0, fe = 0;
			try {
				Source src = Source.open(file);
				for (String path : src.paths()) {
					String name = path.substring(path.lastIndexOf('/') + 1);
					fs++;
					rptkit.core.Report.Part part = src.codec.part(path);
					if (part.decoded()) fd++;
					String why = src.problem(path);
					if (why != null && problem == null) problem = path + ": " + why;
					if (part.decoded() && Source.expectedKind(name) != null && name.equals("Contents")) {
						contents++;
						try {
							src.records(path);
						} catch (IOException e) {
							if (problem == null) problem = e.getMessage();
						}
					}
				}
				Report r = ModelReader.read(file);
				if (r.areas.isEmpty() && problem == null) problem = "no areas";
				for (FormulaReport.Checked c : FormulaReport.check(r)) {
					fn++;
					if (!c.result.noErrors()) fe++;
				}
			} catch (IOException | RuntimeException e) {
				if (problem == null) problem = e.toString();
			}
			streams += fs;
			decoded += fd;
			formulas += fn;
			formulaErrors += fe;
			if (problem != null) bad++;
			out.println((problem == null ? "OK   " : "FAIL ") + file.getFileName() + "  streams " + fs + ", decoded " + fd
					+ ", Contents " + contents + ", formulas " + fn + (fe > 0 ? " (" + fe + " with errors)" : "")
					+ (problem == null ? "" : "  " + problem));
		}
		out.println("files " + files + ", failed " + bad + ", streams " + streams + ", decoded " + decoded + ", formulas " + formulas
				+ ", formulas with errors " + formulaErrors);
		return bad == 0 ? 0 : 1;
	}

	static String inspectAll(Report r, int depth) {
		Obj all = new Obj(null);
		all.put("outline", Inspect.outline(r));
		Obj t = new Obj(null);
		List<Report> scopes = new ArrayList<>();
		scopes.add(r);
		scopes.addAll(r.subreports);
		for (Report s : scopes) {
			String pre = s == r ? "" : "subreport:" + s.name + "/";
			for (Report.Area a : s.areas) {
				t.put(pre + "area:" + a.name, Inspect.target(r, pre + "area:" + a.name));
				for (Report.Section sec : a.sections) {
					t.put(pre + "section:" + sec.name, Inspect.target(r, pre + "section:" + sec.name));
					for (Report.Obj o : sec.objects) t.put(pre + "object:" + o.name, Inspect.target(r, pre + "object:" + o.name));
				}
			}
			for (Report.Formula f : s.userFormulas()) t.put(pre + "formula:" + f.name, Inspect.target(r, pre + "formula:" + f.name));
			for (Report.Parameter p : s.parameters) t.put(pre + "parameter:" + p.name, Inspect.target(r, pre + "parameter:" + p.name));
			// the report logic and data targets too (verifier round 3: inspect-all listed only the layout and formulas)
			List<String> more = new ArrayList<>();
			for (Report.RunningTotal x : s.runningTotals) more.add("runningtotal:" + x.name);
			for (int i = 1; i <= s.groups.size(); i++) more.add("group:" + i);
			for (int i = 0; i < s.groups.size(); i++) if (LogicInspect.groupSortOf(s, i) != null) more.add("groupsort:" + (i + 1));
			for (int i = 1; i <= s.sorts.size(); i++) more.add("sort:" + i);
			for (int i = 1; i <= LogicInspect.shown(s).size(); i++) more.add("summary:" + i);
			for (Report.SqlExpression x : s.sqlExpressions) more.add("sqlexpression:" + x.name);
			for (Report.Table x : s.tables) more.add("table:" + x.alias);
			for (Report.Alert x : s.alerts) more.add("alert:" + x.name);
			for (String m : more) {
				Object v = Inspect.target(r, pre + m);
				if (v != null) t.put(pre + m, v);
			}
		}
		all.put("targets", t);
		// every target at the given depth (3, as the default inspect prints them)
		StringBuilder sb = new StringBuilder("{\"outline\": ").append(Json.write(all.get("outline"))).append(", \"targets\": {");
		int i = 0;
		for (Map.Entry<String, Object> e : t.entrySet()) {
			if (i++ > 0) sb.append(",\n");
			StringBuilder k = new StringBuilder();
			Json.str(k, e.getKey());
			sb.append(k).append(": ").append(Json.write(e.getValue(), depth));
		}
		return sb.append("}}").toString();
	}

	static int depth(String s) {
		try {
			int d = Integer.parseInt(s);
			if (d >= 0) return d;
		} catch (NumberFormatException e) {
			// below
		}
		throw new IllegalArgumentException("the depth must be a whole number 0 or more, not " + s);
	}

	static void dump(PrintStream out, Rec r, String ind) {
		out.println(ind + r.tag + (r.schema >= 0 ? " s" + Integer.toHexString(r.schema) : "") + " @" + r.offset + " " + chain(r)
				+ " own=" + hex(r.body, r.own, Math.min(r.body.length, r.own + 96)) + (r.body.length - r.own > 96 ? "..." : ""));
		for (Rec k : r.kids) dump(out, k, ind + "  ");
	}

	static String chain(Rec r) {
		StringBuilder b = new StringBuilder();
		for (Rec x = r.base; x != null; x = x.base) b.append('^').append(x.tag);
		return b.toString();
	}

	static String hex(byte[] b, int from, int to) {
		StringBuilder s = new StringBuilder();
		for (int i = from; i < to; i++) s.append(String.format("%02x", b[i] & 0xff));
		return s.toString();
	}
}
