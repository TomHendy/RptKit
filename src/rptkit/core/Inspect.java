package rptkit.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import rptkit.core.Json.Obj;
import rptkit.core.model.Report;
import rptkit.core.model.Report.Area;
import rptkit.core.model.Report.Element;
import rptkit.core.model.Report.Formula;
import rptkit.core.model.Report.Paragraph;
import rptkit.core.model.Report.Section;

/** The JSON shape of RptKit's inspect, built from the runtime-free model. */
public final class Inspect {
	private Inspect() {}

	// ---- outline ---------------------------------------------------------------------

	public static Obj outline(Report main) {
		Obj o = new Obj(null);
		o.put("Report", main.name);
		List<String> subs = new ArrayList<>();
		for (Report s : main.subreports) subs.add(s.name);
		o.put("Subreports", subs);
		List<Object> scopes = new ArrayList<>();
		scopes.add(scope(main, "(main report)", main));
		for (Report s : main.subreports) scopes.add(scope(s, "subreport:" + s.name, main));
		o.put("Scopes", scopes);
		List<String> cf = new ArrayList<>();
		for (Report.CustomFunction f : main.customFunctions) cf.add(f.name);
		o.put("CustomFunctions", cf);
		o.put("Fonts", main.fonts);
		return o;
	}

	static Obj scope(Report r, String label, Report main) {
		Obj s = new Obj(null);
		s.put("Scope", label);
		List<Object> areas = new ArrayList<>();
		for (Area a : r.areas) {
			Obj ao = new Obj(null);
			ao.put("Area", a.name);
			List<Object> secs = new ArrayList<>();
			for (Section sec : a.sections) {
				Obj so = new Obj(null);
				so.put("Section", sec.name);
				so.put("Height", sec.height);
				List<String> objs = new ArrayList<>();
				for (Report.Obj ob : sec.objects) objs.add(ob.name + " (" + ob.kind + ")");
				so.put("Objects", objs);
				secs.add(so);
			}
			ao.put("Sections", secs);
			areas.add(ao);
		}
		s.put("Areas", areas);
		List<String> f = new ArrayList<>();
		for (Formula x : r.userFormulas()) f.add(x.name);
		s.put("Formulas", f);
		List<String> p = new ArrayList<>();
		for (Report.Parameter x : r.parameters) p.add(shownName(x));
		s.put("Parameters", p);
		List<String> rt = new ArrayList<>();
		for (Report.RunningTotal x : r.runningTotals) rt.add(x.name);
		s.put("RunningTotals", rt);
		List<String> g = new ArrayList<>();
		for (int i = 0; i < r.groups.size(); i++) g.add(LogicInspect.groupLine(r, i));
		s.put("Groups", g);
		List<String> so = new ArrayList<>();
		for (Report.Sort x : r.sorts) so.add(fieldRef(r, x.field) + " " + direction(x.direction));
		s.put("Sorts", so);
		List<String> sm = new ArrayList<>();
		for (int i : LogicInspect.shown(r)) sm.add(summaryText(r, r.summaries.get(i)));
		s.put("Summaries", sm);
		List<String> t = new ArrayList<>();
		for (Report.Table x : r.tables) t.add(x.alias.equals(x.qualifiedName) || x.qualifiedName.isEmpty() ? x.alias : x.alias + " = " + x.qualifiedName);
		s.put("Tables", t);
		List<String> l = new ArrayList<>();
		for (Report.Link x : r.links) l.add(linkText(x));
		s.put("Links", l);
		if (!r.alerts.isEmpty()) {
			List<String> al = new ArrayList<>();
			for (Report.Alert x : r.alerts) al.add(x.name);
			s.put("Alerts", al);
		}
		if (r != main) s.put("SubreportLinks", r.subreportLinks);
		if (!r.sqlExpressions.isEmpty()) {
			List<String> sq = new ArrayList<>();
			for (Report.SqlExpression x : r.sqlExpressions) sq.add(x.name);
			s.put("SQLExpressions", sq);
		}
		if (!r.recordSelection.isEmpty()) s.put("Selection record", r.recordSelection);
		if (!r.groupSelection.isEmpty()) s.put("Selection group", r.groupSelection);
		if (!r.savedDataSelection.isEmpty()) s.put("Selection saveddata", r.savedDataSelection);
		return s;
	}

	/** The QESession's join codes (one bit each), in the runtime's order (TableJoinOperator). */
	public static final String[] JOINS = {"Inner", "LeftOuter", "RightOuter", "FullOuter", "Union", "Cross", "Parallel", "Series", "Product", "TableRelation"};
	/** Link operators by bit: And 1, Or 2, Equal 4, NotEqual 8, LessThan 16, LessOrEqual 32, GreaterThan 64, GreaterOrEqual 128, then
	 * Plus, Minus, Multiply, Divide (FieldLinkOperator). */
	public static final String[] LINK_OPS_BY_BIT = {"And", "Or", "Equal", "NotEqual", "LessThan", "LessOrEqual", "GreaterThan", "GreaterOrEqual", "Plus", "Minus", "Multiply", "Divide"};
	public static final String[] ENFORCE = {"NotEnforced", "From", "To", "Both"};

	static String bitName(String[] names, int code, String pre) {
		for (int i = 0; i < names.length; i++) if (code == 1 << i) return names[i];
		return pre + code;
	}

	static String join(int code) { return bitName(JOINS, code, "Join"); }

	static String linkOp(int code) { return bitName(LINK_OPS_BY_BIT, code, "Op"); }

	static String linkText(Report.Link x) {
		StringBuilder b = new StringBuilder();
		for (int i = 0; i < x.fieldLinks.size(); i++) {
			if (i > 0) b.append(" and ");
			String op = x.operators.get(i) == 4 ? "=" : linkOp(x.operators.get(i));
			b.append(x.fieldLinks.get(i)[0]).append(' ').append(op).append(' ').append(x.fieldLinks.get(i)[1]);
		}
		return b.append(" (").append(join(x.joinType)).append(")").toString();
	}

	static String direction(int d) {
		switch (d) {
		case 0: return "AscendingOrder";
		case 1: return "DescendingOrder";
		case 2: return "OriginalOrder";
		case 3: return "SpecifiedOrder";
		default: return "Order" + d;
		}
	}

	/** A field name as records store it ("Table.Field", "@formula") in its formula form. */
	static String fieldRef(Report r, String f) {
		if (f == null) return "";
		if (f.startsWith("{")) return f;
		return "{" + f + "}";
	}

	static final String[] OPS = {"Sum", "Average", "SampleVariance", "SampleStandardDeviation", "Maximum", "Minimum", "Count",
			"PopulationVariance", "PopulationStandardDeviation", "DistinctCount", "Correlation", "Covariance",
			"WeightedAverage", "Median", "Percentile", "NthLargest", "NthSmallest", "Mode", "NthMostFrequent", "PercentOfSum",
			"PercentOfAverage", "PercentOfMaximum", "PercentOfMinimum", "PercentOfCount", "PercentOfDistinctCount"};

	static String op(int code) { return code >= 0 && code < OPS.length ? OPS[code] : "Op" + code; }

	public static String summaryText(Report r, Report.Summary s) { return LogicInspect.summaryText(r, s); }

	// ---- targets ---------------------------------------------------------------------

	/** The part a target names, or null. */
	/** A target's inspect value: an object, or for some kinds (template:) a string; null when there is no such target. */
	public static Object targetAny(Report main, String target) {
		Object x = ChartInspect.special(main, target);
		if (x != null) return x;
		// the font table is the whole file's (a subreport's font: lists the same faces)
		String t = target;
		if (t.regionMatches(true, 0, "subreport:", 0, 10) && t.indexOf('/') > 0) t = t.substring(t.indexOf('/') + 1);
		if (t.regionMatches(true, 0, "font:", 0, 5)) return ReportSettings.fonts(main, t.substring(5));
		return target(main, target);
	}

	public static Obj target(Report main, String target) {
		Report r = main;
		String t = target;
		if (t.regionMatches(true, 0, "subreport:", 0, 10)) {
			int slash = t.indexOf('/');
			String name = slash < 0 ? t.substring(10) : t.substring(10, slash);
			r = null;
			for (Report s : main.subreports) if (s.name.equalsIgnoreCase(name)) r = s;
			if (r == null) return null;
			if (slash < 0) {
				Obj o = new Obj(null);
				o.put("Scopes", List.of(scope(r, "subreport:" + r.name, main)));
				return o;
			}
			t = t.substring(slash + 1);
		}
		int colon = t.indexOf(':');
		String kind = lower(colon < 0 ? t : t.substring(0, colon));
		String name = colon < 0 ? "" : t.substring(colon + 1);
		switch (kind) {
		case "object":
			for (Section s : r.sections()) for (Report.Obj o : s.objects) if (o.name.equalsIgnoreCase(name)) return object(r, s, o);
			return CrossTabInspect.target(r, name);
		case "options":
			return r == main ? ReportSettings.options(main) : null;
		case "printoptions":
			return r == main ? ReportSettings.printOptions(main) : null;
		case "summaryinfo":
			return r == main ? ReportSettings.summaryInfo(main) : null;
		case "customfunction":
			return r == main ? ReportSettings.customFunction(main, name) : null;
		case "alert":
			for (Report.Alert a : r.alerts) {
				if (!a.name.equalsIgnoreCase(name)) continue;
				Obj o = new Obj(null);
				o.put("Name", a.name);
				o.put("Enabled", a.enabled);
				o.put("Message", a.message == null ? "" : a.message);
				o.put("Condition", a.condition >= 0 && a.condition < r.formulas.size() ? r.formulas.get(a.condition).text : "");
				o.put("MessageFormula", a.messageFormula >= 0 && a.messageFormula < r.formulas.size() ? r.formulas.get(a.messageFormula).text : "");
				return o;
			}
			return null;
		case "sqlexpression":
			for (Report.SqlExpression x : r.sqlExpressions) {
				if (!x.name.equalsIgnoreCase(name)) continue;
				Obj o = new Obj(null);
				o.put("Name", x.name);
				o.put("FormulaForm", "{%" + x.name + "}");
				o.put("Text", x.text == null ? "" : x.text);
				o.put("Type", valueType(x.valueType));
				o.put("Length", x.length);
				List<Object> f = new ArrayList<>();
				for (String d : x.fields) f.add("{" + d + "}");
				o.put("DatabaseFields", f);
				return o;
			}
			return null;
		case "section":
			for (Area a : r.areas) for (Section s : a.sections) if (s.name.equalsIgnoreCase(name)) return section(r, s);
			return null;
		case "area":
			for (Area a : r.areas) if (a.name.equalsIgnoreCase(name)) return area(r, a);
			return null;
		case "formula": {
			Formula f = r.formula(name);
			return f == null ? null : formula(f);
		}
		case "parameter":
			for (Report.Parameter p : r.parameters) if (p.name.equalsIgnoreCase(name)) return parameter(r, p);
			return null;
		case "selection": {
			Obj o = new Obj("(Selection " + name + ")");
			String n = lower(name);
			if (n.equals("record")) o.put("Text", r.recordSelection);
			else if (n.equals("group")) o.put("Text", r.groupSelection);
			else if (n.equals("saveddata")) o.put("Text", r.savedDataSelection);
			else return null;
			return o;
		}
		case "sort": {
			int i = number(name);
			if (i < 1 || i > r.sorts.size()) return null;
			Report.Sort x = r.sorts.get(i - 1);
			Obj o = new Obj("(Sort)");
			o.put("Direction", direction(x.direction));
			o.put("SortField", fieldObj(r, x.field));
			return o;
		}
		case "table":
			for (Report.Table x : r.tables) if (x.alias.equalsIgnoreCase(name)) return table(main, r, x);
			return null;
		case "link": {
			int n;
			try { n = Integer.parseInt(name.trim()); } catch (NumberFormatException e) { return null; }
			return n >= 1 && n <= r.links.size() ? link(r, r.links.get(n - 1)) : null;
		}
		case "subreportlink": {
			if (r != main) return null;
			int sl = name.lastIndexOf('/');
			if (sl < 0) return null;
			String sub = name.substring(0, sl);
			int n;
			try { n = Integer.parseInt(name.substring(sl + 1).trim()); } catch (NumberFormatException e) { return null; }
			for (Section s : r.sections()) for (Report.Obj o : s.objects) {
				if (o.subreportName == null || !o.subreportName.equalsIgnoreCase(sub)) continue;
				if (n < 1 || n > o.links.size()) return null;
				String[] l = o.links.get(n - 1);
				Obj x = new Obj("(SubreportLink)");
				x.put("LinkedParameterName", l[0]);
				x.put("MainReportFieldName", l[1]);
				x.put("SubreportFieldName", l[2]);
				return x;
			}
			return null;
		}
		default:
			return LogicInspect.target(main, r, kind, name);
		}
	}

	static int number(String s) {
		try {
			return Integer.parseInt(s.trim());
		} catch (NumberFormatException e) {
			return -1;
		}
	}

	/** A field as inspect shows a sort's or group's field: its formula form and kind (the rest as far as known). */
	static Obj fieldObj(Report r, String f) {
		// a database field or formula the report knows: shown whole, as the runtime shows it (w3/cli: sort:1 on
		// AccountBalance lacked Attributes, Length, Type, ...)
		String n0 = f == null ? "" : f;
		if (n0.startsWith("@")) {
			Formula x = r.formula(n0.substring(1));
			if (x != null) return formula(x);
		} else {
			int dot = n0.lastIndexOf('.');
			if (dot > 0) {
				String ta = n0.substring(0, dot), fn = n0.substring(dot + 1);
				for (Report.Table t : r.tables) {
					if (!t.alias.equalsIgnoreCase(ta)) continue;
					for (Report.DbField d : t.fields) if (d.name.equalsIgnoreCase(fn)) return dbField(d);
				}
				for (Report.DbField d : r.dbFields) {
					if (d.table.equalsIgnoreCase(ta) && d.name.equalsIgnoreCase(fn)) return dbField(d);
				}
			}
		}
		Obj o = new Obj("(Field)");
		String form = fieldRef(r, f);
		o.put("FormulaForm", form);
		String n = f == null ? "" : f;
		if (n.startsWith("@")) {
			o.put("Kind", "FormulaField");
			o.put("Name", n.substring(1));
		} else {
			o.put("Kind", "DatabaseField");
			int dot = n.lastIndexOf('.');
			o.put("Name", dot < 0 ? n : n.substring(dot + 1));
			if (dot >= 0) o.put("TableAlias", n.substring(0, dot));
		}
		return o;
	}

	/** A database field as inspect shows it. */
	static Obj dbField(Report.DbField f) {
		Obj j = new Obj("(DBField " + f.name + ")");
		j.put("Attributes", new LinkedHashMap<>());
		j.put("Description", "");
		j.put("FormulaForm", "{" + f.table + "." + f.name + "}");
		j.put("HeadingText", "");
		j.put("IsPrintTime", false);
		j.put("IsRecurring", true);
		j.put("Kind", "DatabaseField");
		int vt = qeType(f.valueType);
		int len = vt == 11 ? f.length : typeLength(vt, f.length);
		// a whole number field stored with length 0 shows its type's size (oracle: 3 balance sheet, FINANCIALS)
		if (len == 0 && vt >= 0 && vt <= 5) len = new int[] {1, 1, 2, 2, 4, 4}[vt];
		j.put("Length", len);
		j.put("Name", f.name);
		j.put("TableAlias", f.table);
		j.put("Type", valueType(vt));
		return j;
	}

	/** A QESession field type as a field definition's value type (16 is a number as well). */
	public static int qeType(int t) { return t == 16 ? 6 : t; }

	/** The connection's attributes as the runtime lists them (a java.util.HashMap's order). */
	static Map<String, Object> attributes(Report.Table t) { return attributes(t, t.database); }

	public static Map<String, Object> attributes(Report.Table t, String server) {
		Map<String, Object> m = new LinkedHashMap<>();
		for (Object[] p : t.properties) {
			String n = (String) p[0];
			if (n.equals("User ID") || n.equals("Password") || !Boolean.TRUE.equals(p[2])) continue;
			m.put(n, p[1] == null ? "" : p[1]);
		}
		// the data source's own strings win over logon properties of the same name (a runtime-written file can
		// carry "Database DLL" and "PreQEServerName" among them; the runtime shows and changes the data source's)
		m.put("Database DLL", t.driver == null ? "" : t.driver);
		m.put("Server Type", t.databaseType == null ? "" : t.databaseType);
		m.put("Server Name", server == null ? "" : server);
		m.put("PreQEServerName", server == null ? "" : server);
		String db = databaseName(t);
		if (db != null) m.put("Database Name", db);
		Map<String, Object> out = new LinkedHashMap<>();
		for (String k : hashOrder(m.keySet())) out.put(k, m.get(k));
		return out;
	}

	public static String databaseName(Report.Table t) {
		for (String n : new String[] {"Database", "Initial Catalog", "Database Name"})
			for (Object[] p : t.properties) if (n.equalsIgnoreCase((String) p[0]) && p[1] instanceof String) return (String) p[1];
		return null;
	}

	/** Keys in the order a java.util.HashMap filled with them iterates. */
	public static List<String> hashOrder(java.util.Collection<String> keys) {
		int cap = 16;
		while (keys.size() > cap * 3 / 4) cap *= 2;
		List<List<String>> buckets = new ArrayList<>();
		for (int i = 0; i < cap; i++) buckets.add(new ArrayList<>());
		for (String k : keys) {
			int h = k.hashCode();
			buckets.get((h ^ (h >>> 16)) & (cap - 1)).add(k);
		}
		List<String> out = new ArrayList<>();
		for (List<String> b : buckets) out.addAll(b);
		return out;
	}

	static String user(Report.Table t) {
		String user = "";
		for (Object[] p : t.properties) if ("User ID".equals(p[0]) && p[1] instanceof String) user = (String) p[1];
		return user;
	}

	/** A connection's properties other than its logon (User ID, Password) and server, with its driver and type. */
	public static String connKey(Report.Table t) {
		StringBuilder b = new StringBuilder().append(t.driver).append('\0').append(t.databaseType);
		for (Object[] p : t.properties) {
			if ("User ID".equals(p[0]) || "Password".equals(p[0])) continue;
			b.append('\0').append(p[0]).append('=').append(p[1]);
		}
		return b.toString();
	}

	static final java.util.Set<String> DB_PROPS = new java.util.HashSet<>(java.util.Arrays.asList("Database", "Initial Catalog", "Database Name"));

	/**
	 * connKey without the database: the runtime shows connections that differ only in logon, server and database as
	 * one (oracle: m6b.rpt, whose subreports' "SBODemoUS" connections show the main report's "Other").
	 */
	public static String displayKey(Report.Table t) {
		StringBuilder b = new StringBuilder().append(t.driver).append('\0').append(t.databaseType);
		for (Object[] p : t.properties) {
			if ("User ID".equals(p[0]) || "Password".equals(p[0]) || DB_PROPS.contains(p[0])) continue;
			b.append('\0').append(p[0]).append('=').append(p[1]);
		}
		return b.toString();
	}

	/** The first table of the report (main report, then the subreports) on the connection the runtime shows t on. */
	public static Report.Table firstOnConnection(Report main, Report.Table t) {
		if (main == null) return t;
		String key = displayKey(t);
		List<Report> scopes = new ArrayList<>();
		scopes.add(main);
		scopes.addAll(main.subreports);
		for (Report s : scopes) for (Report.Table x : s.tables) if (displayKey(x).equals(key)) return x;
		return t;
	}

	/** The database the runtime shows for a table: the first's on its connection (see displayKey). */
	public static String shownDatabase(Report main, Report.Table t) { return databaseName(firstOnConnection(main, t)); }

	/**
	 * The user name the runtime shows for a table: connections that differ only in their logon and server are one
	 * connection to it, and it shows the logon of the last of them in the report (main report, then the subreports
	 * in order) and the server of the first that has one. Learned from the oracle: the invoice's main tables show the user of its
	 * updatesql.rpt subreport's connection, and its subreports the main report's server (Payments.rpt likewise).
	 */
	public static String serverName(Report main, Report.Table t) {
		if (main == null) return t.database;
		String key = displayKey(t);
		List<Report> scopes = new ArrayList<>();
		scopes.add(main);
		scopes.addAll(main.subreports);
		// an empty server does not count (Payments.rpt with the main report's PreQEServerName set to "": the runtime
		// shows the subreports' ".")
		for (Report s : scopes) for (Report.Table x : s.tables) if (displayKey(x).equals(key) && x.database != null && !x.database.isEmpty()) return x.database;
		return t.database;
	}

	public static String userName(Report main, Report.Table t) {
		String key = displayKey(t), user = user(t);
		if (main == null) return user;
		List<Report> scopes = new ArrayList<>();
		scopes.add(main);
		scopes.addAll(main.subreports);
		for (Report s : scopes) for (Report.Table x : s.tables) if (displayKey(x).equals(key)) user = user(x);
		return user;
	}

	static Obj table(Report main, Report r, Report.Table t) {
		boolean cmd = t.kind == 7;
		Obj j = new Obj("(" + (cmd ? "CommandTable" : "Table") + " " + t.alias + ")");
		j.put("Alias", t.alias);
		if (cmd) {
			j.put("CommandText", t.commandText == null ? "" : t.commandText);
			j.put("Connected", false);
		}
		Obj c = new Obj("(ConnectionInfo)");
		Map<String, Object> attrs = attributes(t, serverName(main, t));
		Report.Table first = firstOnConnection(main, t);
		if (first != t) {
			for (Object[] p : first.properties) if (DB_PROPS.contains(p[0]) && attrs.containsKey(p[0])) attrs.put((String) p[0], p[1] == null ? "" : p[1]);
			String fdb = databaseName(first);
			if (fdb != null && attrs.containsKey("Database Name")) attrs.put("Database Name", fdb);
		}
		c.put("Attributes", attrs);
		String db = databaseName(first);
		c.put("DatabaseName", db == null ? "" : db);
		c.put("DetailAttributes", null);
		c.put("Kind", "SQL");
		c.put("Password", "");
		{ String sv = serverName(main, t); c.put("ServerName", sv == null ? "" : sv); }
		c.put("UserName", userName(main, t));
		j.put("ConnectionInfo", c);
		List<Object> fs = new ArrayList<>();
		for (Report.DbField f : t.fields) fs.add(dbField(f));
		j.put("DataFields", fs);
		j.put("Description", t.description == null ? "" : t.description);
		j.put("Indexes", new ArrayList<>());
		if (cmd) j.put("LinkedURI", null);
		j.put("Name", t.name);
		if (cmd || t.kind == 5) {
			if (cmd) j.put("ParameterFormulas", new ArrayList<>());
			List<Object> ps = new ArrayList<>();
			// the command's parameters (QESession), as report parameters, sorted by name ignoring case
			List<Report.Parameter> cps = new ArrayList<>();
			for (String qn : t.commandParameters) {
				Report.Parameter hit = null;
				for (Report.Parameter p : r.parameters) if ((p.storedProcedure || p.parameterType == 2) && (qn.equalsIgnoreCase(p.name) || qn.equalsIgnoreCase(p.originalName) || qn.equalsIgnoreCase(p.storedName))) { hit = p; break; }
				if (hit != null && !cps.contains(hit)) cps.add(hit);
			}
			// a procedure's in its own order, as Parameters is given
			if (cmd) cps.sort((a, b) -> String.CASE_INSENSITIVE_ORDER.compare(shownName(a), shownName(b)));
			for (Report.Parameter p : cps) {
				Obj x = parameter(r, p);
				x.remove("DynamicPickList"); // not listed for a command's parameter
				ps.add(x);
			}
			j.put("Parameters", ps);
		}
		j.put("QualifiedName", t.qualifiedName);
		if (cmd) j.put("Version", -1);
		return j;
	}

	static Report.DbField dbFieldOf(Report r, String tf) {
		int dot = tf.indexOf('.');
		if (dot < 0) return null;
		for (Report.Table t : r.tables) if (t.alias.equalsIgnoreCase(tf.substring(0, dot)))
			for (Report.DbField f : t.fields) if (f.name.equalsIgnoreCase(tf.substring(dot + 1))) return f;
		return null;
	}

	static Obj link(Report r, Report.Link l) {
		Obj j = new Obj("(TableJoin)");
		j.put("EnforceJoin", bitName(ENFORCE, l.enforce, "Enforce"));
		List<Object> fl = new ArrayList<>();
		for (int i = 0; i < l.fieldLinks.size(); i++) {
			Obj x = new Obj("(FieldLink)");
			Report.DbField a = dbFieldOf(r, l.fieldLinks.get(i)[0]), b = dbFieldOf(r, l.fieldLinks.get(i)[1]);
			x.put("FromField", a == null ? l.fieldLinks.get(i)[0] : dbField(a));
			x.put("LinkOperator", linkOp(l.operators.get(i)));
			x.put("ToField", b == null ? l.fieldLinks.get(i)[1] : dbField(b));
			fl.add(x);
		}
		j.put("FieldLinks", fl);
		j.put("JoinOperator", join(l.joinType));
		j.put("SourceTableAlias", l.fromTable);
		j.put("TargetTableAlias", l.toTable);
		return j;
	}

	static String color(int c) {
		if (c == -1) return "#FFFFFF";
		int rr = c & 0xff, g = (c >> 8) & 0xff, b = (c >> 16) & 0xff;
		return String.format("#%02X%02X%02X", rr, g, b);
	}

	static Obj area(Report r, Area a) {
		Obj o = new Obj("(Area " + a.name + ")");
		Obj f = new Obj(areaFormatLabel(a.kind));
		f.put("BackgroundColor", color(a.format.backgroundColor));
		f.put("ConditionFormulas", new LinkedHashMap<>(a.format.conditionFormulas));
		if (a.kind.equals("Detail")) {
			f.put("DetailPrintDirection", a.downThenAcross ? "DownThenAcross" : "AcrossThenDown");
			f.put("DetailWidth", a.detailWidth);
			f.put("EnableFormatGroupWithMultipleColumn", a.formatGroupWithMultipleColumn);
		}
		f.put("EnableHideForDrillDown", a.format.hideForDrillDown);
		boolean group = a.kind.equals("GroupHeader") || a.kind.equals("GroupFooter");
		if (group) f.put("EnableKeepGroupTogether", a.format.keepGroupTogether);
		f.put("EnableKeepTogether", a.format.keepTogether);
		if (a.kind.equals("Detail")) f.put("EnableMultipleColumnFormatting", a.multipleColumns);
		f.put("EnableNewPageAfter", a.format.newPageAfter);
		f.put("EnableNewPageBefore", a.format.newPageBefore);
		f.put("EnablePrintAtBottomOfPage", a.format.printAtBottomOfPage);
		if (group) f.put("EnableRepeatGroupHeader", a.format.repeatGroupHeader);
		if (a.kind.equals("PageHeader") || a.kind.equals("PageFooter")) f.put("EnableReserveMinimumPageFooter", false);
		f.put("EnableResetPageNumberAfter", a.format.resetPageNumberAfter);
		f.put("EnableSuppress", a.format.suppress);
		if (a.kind.equals("Detail")) {
			f.put("HorizontalGap", a.horizontalGap);
			f.put("VerticalGap", a.verticalGap);
		}
		o.put("Format", f);
		o.put("Kind", a.kind);
		o.put("Name", a.name);
		List<Object> secs = new ArrayList<>();
		for (Section s : a.sections) secs.add(section(r, s));
		o.put("Sections", secs);
		return o;
	}

	/** The label an area's format prints as below the depth limit. */
	static String areaFormatLabel(String kind) {
		switch (kind) {
		case "Detail": return "(DetailAreaFormat)";
		case "GroupHeader": case "GroupFooter": return "(GroupAreaFormat)";
		case "PageHeader": case "PageFooter": return "(PageAreaFormat)";
		default: return "(AreaFormat)";
		}
	}

	static Obj section(Report r, Section s) {
		Obj o = new Obj("(Section " + s.name + ")");
		Obj f = new Obj("(SectionFormat)");
		f.put("BackgroundColor", color(s.format.backgroundColor));
		f.put("BackgroundColorValue", s.format.backgroundColor);
		f.put("ConditionFormulas", new LinkedHashMap<>(s.format.conditionFormulas));
		f.put("CssClass", s.format.cssClass);
		f.put("EnableKeepTogether", s.format.keepTogether);
		f.put("EnableNewPageAfter", s.format.newPageAfter);
		f.put("EnableNewPageBefore", s.format.newPageBefore);
		f.put("EnablePrintAtBottomOfPage", s.format.printAtBottomOfPage);
		f.put("EnableRelativePositions", s.format.relativePositions);
		f.put("EnableResetPageNumberAfter", s.format.resetPageNumberAfter);
		f.put("EnableSuppress", s.format.suppress);
		f.put("EnableSuppressIfBlank", s.format.suppressIfBlank);
		f.put("EnableUnderlaySection", s.format.underlay);
		o.put("Format", f);
		o.put("Height", s.height);
		o.put("Kind", s.kind);
		o.put("Name", s.name);
		List<Object> objs = new ArrayList<>();
		for (Report.Obj ob : s.objects) {
			Obj j = object(r, s, ob);
			// a cross-tab's rows, columns and cells are shown only when it is the target (oracle: B1Budget_Q
			// section:ReportHeaderSection1 at depth 3 and 6)
			if (ob.kind.equals("Crosstab")) { j.remove("Rows"); j.remove("Columns"); j.remove("Cells"); }
			objs.add(j);
		}
		o.put("ReportObjects", objs);
		o.put("SectionCode", 0);
		o.put("Width", s.width);
		return o;
	}

	static final String[] LINE = {"NoLine", "Single", "Double", "Dashed", "Dotted"};
	static final String[] ALIGN = {"Default", "Left", "HorizontalCenter", "Right", "Justified", "Decimal"};

	static String line(int s) { return s >= 0 && s < LINE.length ? LINE[s] : "Line" + s; }

	static String align(int a) { return a >= 0 && a < ALIGN.length ? ALIGN[a] : "Align" + a; }

	static String rotation(int r) {
		switch (r) {
		case 90: return "Rotate90";
		case 270: return "Rotate270";
		default: return "Rotate0";
		}
	}

	static String typeName(Report.Obj o) {
		switch (o.kind) {
		case "Text": return "TextObject";
		case "Field": return "FieldObject";
		case "FieldHeading": return "FieldHeadingObject";
		case "Box": return "BoxObject";
		case "Line": return "LineObject";
		case "Picture": return "PictureObject";
		case "Chart": return "ChartObject";
		case "Crosstab": return "CrossTabObject";
		case "Subreport": return "SubreportObject";
		case "BlobField": return "BlobFieldObject";
		default: return o.kind + "Object";
		}
	}

	static Obj font(Report.Font fn, int color, Map<String, ?> formulas) {
		Obj fc = new Obj("(FontColor)");
		fc.put("Color", color(color == -1 ? 0 : color));
		fc.put("ColorValue", color);
		fc.put("ConditionFormulas", new LinkedHashMap<>(formulas));
		Obj f = new Obj(null); // the runtime prints it in full at any depth
		f.put("Name", fn.name);
		f.put("Size", fn.size);
		f.put("Bold", fn.weight >= 600);
		f.put("Italic", fn.italic);
		f.put("Underline", fn.underline);
		f.put("Strikethrough", fn.strikeout);
		fc.put("Font", f);
		Obj i = new Obj("(Font " + fn.name + ")");
		i.put("Bold", fn.weight >= 600);
		i.put("Charset", 0);
		String style = fn.weight >= 600 ? (fn.italic ? "BoldItalic" : "Bold") : (fn.italic ? "Italic" : "Normal");
		i.put("FontStyle", style);
		i.put("Italic", fn.italic);
		i.put("Name", fn.name);
		i.put("Size", fn.size);
		i.put("Strikethrough", fn.strikeout);
		i.put("Underline", fn.underline);
		i.put("Weight", fn.weight);
		fc.put("IFont", i);
		return fc;
	}

	static Obj object(Report r, Section s, Report.Obj o) {
		if (o.kind.equals("Flash")) return flash(r, o);
		Obj j = new Obj("(" + typeName(o) + " " + o.name + ")");
		boolean lineBox = o.kind.equals("Line") || o.kind.equals("Box");
		if (o.kind.equals("Box")) j.put("AlwaysCloseBorder", o.closeBorder);
		Obj b = new Obj("(Border)");
		int back = o.kind.equals("Box") && o.backColor == -1 ? 0xFF000000 : o.backColor;
		b.put("BackgroundColor", color(back));
		b.put("BackgroundColorValue", back);
		b.put("BorderColor", color(o.borderColor));
		b.put("BorderColorValue", o.borderColor);
		b.put("BottomLineStyle", line(o.bottomLine));
		b.put("ConditionFormulas", new LinkedHashMap<>(o.borderFormulas));
		b.put("EnableTightHorizontal", o.tightHorizontal);
		b.put("HasDropShadow", o.dropShadow);
		b.put("LeftLineStyle", line(o.leftLine));
		b.put("RightLineStyle", line(o.rightLine));
		b.put("TopLineStyle", line(o.topLine));
		j.put("Border", b);
		j.put("BorderMargins", borderMargins(o));
		if (lineBox) j.put("Bottom", o.bottom);
		if (o.kind.equals("Box")) {
			j.put("CornerEllipseHeight", o.cornerHeight);
			j.put("CornerEllipseWidth", o.cornerWidth);
		}
		if (o.kind.equals("Field")) {
			String ds = o.dataSource;
			if (o.refKind == 2 && o.refIndex >= 0 && o.refIndex < r.summaries.size()) ds = summaryText(r, r.summaries.get(o.refIndex));
			j.put("DataSource", ds);
			j.put("DataSourceName", ds);
		}
		if (lineBox) {
			j.put("EnableExtendToBottomOfSection", o.extendToBottom);
			j.put("EndSectionName", o.endSectionName);
		}
		if (o.kind.equals("Box")) {
			// A box's fill is its border background; with none the runtime gives opaque black.
			int fill = o.backColor == -1 ? 0xFF000000 : o.backColor;
			j.put("FillColor", color(fill));
			j.put("FillColorValue", fill);
		}
		boolean texty = o.kind.equals("Text") || o.kind.equals("FieldHeading") || o.kind.equals("Field");
		boolean text = o.kind.equals("Text") || o.kind.equals("FieldHeading");
		// Not in the records: the runtime gives false for every text, heading and picture.
		if (text || o.kind.equals("Picture")) j.put("Connected", false);
		if (o.kind.equals("Subreport")) j.put("EnableOnDemand", o.onDemand);
		if (texty) j.put("EmbeddedContentType", "None");
		if (text) j.put("EnableSuppressIfDuplicated", o.textSuppressIfDuplicated);
		if (text && o.fieldObjectName != null) j.put("FieldObjectName", o.fieldObjectName);
		if (o.fieldFormat != null) j.put("FieldFormat", fieldFormat(o.fieldFormat, o.valueType));
		if (o.kind.equals("Field")) j.put("FieldValueType", valueType(o.valueType));
		if (o.font != null) j.put("FontColor", font(o.font, o.fontColor, o.fontFormulas));
		Obj f = new Obj("(ObjectFormat)");
		f.put("ConditionFormulas", new LinkedHashMap<>(o.formatFormulas));
		f.put("CssClass", o.cssClass);
		f.put("EnableCanGrow", o.canGrow);
		f.put("EnableCloseAtPageBreak", o.closeAtPageBreak);
		f.put("EnableKeepTogether", o.keepTogether);
		f.put("EnableRepeatOnHorizontalPages", o.repeatOnHorizontalPages);
		f.put("EnableSuppress", o.suppress);
		f.put("HorizontalAlignment", align(textAlignment(o)));
		f.put("HyperlinkText", o.hyperlinkText);
		f.put("HyperlinkType", name(HYPERLINK, o.hyperlinkType));
		f.put("TextRotationAngle", rotation(o.rotation));
		f.put("ToolTipText", o.toolTip);
		j.put("Format", f);
		if (o.kind.equals("Picture")) {
			j.put("GraphicLocation", null);
			Formula gl = o.graphicLocation;
			if (gl == null) j.put("GraphicLocationFormula", null);
			else {
				// rptkit shows the formula as the runtime's condition formula object (oracle probe pc4)
				Obj g = new Obj("(ConditionFormula)");
				g.put("ConditionFormulaType", "Location");
				g.put("FormulaNullTreatment", gl.defaultForNulls ? "Default" : "Exception");
				g.put("Syntax", gl.basic ? "Basic" : "Crystal");
				g.put("Text", gl.text);
				j.put("GraphicLocationFormula", g);
			}
		}
		j.put("Height", o.height);
		if (o.kind.equals("Subreport")) j.put("ImportLocation", o.importLocation);
		j.put("Kind", o.kind);
		j.put("Left", o.left);
		if (lineBox) {
			j.put("LineColor", color(o.borderColor));
			j.put("LineColorValue", o.borderColor);
			j.put("LineStyle", line(o.lineStyle));
			j.put("LineThickness", o.lineThickness);
		}
		boolean uri = o.kind.equals("Text") || o.kind.equals("FieldHeading") || o.kind.equals("Picture");
		j.put("LinkedURI", uri ? "" : null);
		if (text) j.put("MaxNumberOfLines", o.maxLines);
		j.put("Name", o.name);
		if (o.kind.equals("Subreport")) j.put("OnDemandCaption", o.onDemandCaption.isEmpty() ? o.subreportName : o.onDemandCaption);
		if (o.kind.equals("Text") || o.kind.equals("FieldHeading")) {
			List<Object> ps = new ArrayList<>();
			for (Paragraph p : o.paragraphs) ps.add(paragraph(p, o));
			j.put("Paragraphs", ps);
		}
		if (o.kind.equals("Picture")) {
			// Record 9 keeps the scale in thousandths of the cropped size; the original size
			// adds the cropping back (probes e2 and p6). [P]
			int cw = o.scaleX > 0 ? (int) Math.round(o.width * 1000.0 / o.scaleX) : o.width;
			int ch = o.scaleY > 0 ? (int) Math.round(o.height * 1000.0 / o.scaleY) : o.height;
			int ow = cw + o.cropLeft + o.cropRight, oh = ch + o.cropTop + o.cropBottom;
			j.put("OriginalHeight", oh);
			j.put("OriginalWidth", ow);
			if (o.pictureBytes >= 0) j.put("PictureData", new Obj("(ByteArray)").put2("Bytes", "(" + o.pictureBytes + " bytes)"));
			Obj pf = new Obj("(PictureFormat)");
			pf.put("BottomCropping", o.cropBottom);
			pf.put("IsPreserveAspectRatio", false); // not kept in the file: the runtime reads it back false
			pf.put("LeftCropping", o.cropLeft);
			pf.put("RightCropping", o.cropRight);
			pf.put("TopCropping", o.cropTop);
			j.put("PictureFormat", pf);
			if (o.pictureType != null) j.put("PictureType", o.pictureType);
		}
		if (o.kind.equals("Subreport")) j.put("PreviewTabCaption", o.previewTabCaption);
		if (text) j.put("ReadingOrder", o.paragraphs.isEmpty() ? "LeftToRight" : name(READING_ORDER, o.paragraphs.get(0).readingOrder));
		j.put("ReplacementConditionFormulas", new LinkedHashMap<>());
		j.put("ReportPartBookmark", null);
		if (lineBox) j.put("Right", o.right);
		if (!o.kind.equals("Chart")) j.put("SectionCode", 0);
		j.put("SectionName", o.sectionName);
		if (o.kind.equals("Subreport")) {
			List<Object> ls = new ArrayList<>();
			for (String[] l : o.links) {
				Obj x = new Obj("(SubreportLink)");
				x.put("LinkedParameterName", l[0]);
				x.put("MainReportFieldName", l[1]);
				x.put("SubreportFieldName", l[2]);
				ls.add(x);
			}
			j.put("SubreportLinks", ls);
			j.put("SubreportName", o.subreportName);
			j.put("SubreportObjectConditionFormulas", new LinkedHashMap<>(o.subreportFormulas));
			j.put("SuppressBlankSubreport", o.suppressBlank);
		}
		if (text) j.put("SuppressEmbeddedFieldBlankLines", o.suppressEmbeddedBlankLines);
		if (text) j.put("Text", plainText(o));
		j.put("Top", o.top);
		j.put("Version", -1);
		j.put("Width", o.width);
		if (o.kind.equals("Picture")) {
			// the scale against the cropped size
			int cw = o.scaleX > 0 ? (int) Math.round(o.width * 1000.0 / o.scaleX) : o.width;
			int ch = o.scaleY > 0 ? (int) Math.round(o.height * 1000.0 / o.scaleY) : o.height;
			j.put("Xscaling", cw > 0 ? (double) o.width / cw : 1.0);
			j.put("Yscaling", ch > 0 ? (double) o.height / ch : 1.0);
		}
		if (o.kind.equals("Chart")) return ChartInspect.extend(r, s, o, j);
		if (o.kind.equals("Crosstab")) return CrossTabInspect.extend(r, s, o, j);
		return j;
	}

	/**
	 * A Flash object as the runtime shows it (oracle probes f1, f2, f13, f14). Its SwfURL is a temporary file the runtime
	 * writes the movie to while the report is open (a new name each time): the core shows null there.
	 */
	static Obj flash(Report r, Report.Obj o) {
		Obj j = new Obj("(FlashObject " + o.name + ")");
		// the runtime numbers the movies as it reads them, in the order of the objects' records (probes f4, two3), whatever
		// stream number the record names
		int id = 0;
		for (Report.Section x : r.sections()) for (Report.Obj y : x.objects) if (y.tag == 386 && y.rec != null && o.rec != null && y.rec.offset < o.rec.offset) id++;
		Obj b = new Obj("(Border)");
		b.put("BackgroundColor", color(o.backColor));
		b.put("BackgroundColorValue", o.backColor);
		b.put("BorderColor", color(o.borderColor));
		b.put("BorderColorValue", o.borderColor);
		b.put("BottomLineStyle", line(o.bottomLine));
		b.put("ConditionFormulas", new LinkedHashMap<>(o.borderFormulas));
		b.put("EnableTightHorizontal", o.tightHorizontal);
		b.put("HasDropShadow", o.dropShadow);
		b.put("LeftLineStyle", line(o.leftLine));
		b.put("RightLineStyle", line(o.rightLine));
		b.put("TopLineStyle", line(o.topLine));
		j.put("Border", b);
		j.put("BorderMargins", borderMargins(o));
		j.put("CrossTab", null);
		j.put("EmbedFile", true);
		j.put("FallBackImage", new Obj("(ByteArray)").put2("Bytes", "(" + Math.max(0, o.pictureBytes) + " bytes)"));
		j.put("FallBackImageLocation", null);
		j.put("FallBackImageType", o.pictureType == null ? "Bitmap" : o.pictureType);
		j.put("FlashDataBindingList", new ArrayList<>());
		Obj f = new Obj("(ObjectFormat)");
		f.put("ConditionFormulas", new LinkedHashMap<>(o.formatFormulas));
		f.put("CssClass", o.cssClass);
		f.put("EnableCanGrow", o.canGrow);
		f.put("EnableCloseAtPageBreak", o.closeAtPageBreak);
		f.put("EnableKeepTogether", o.keepTogether);
		f.put("EnableRepeatOnHorizontalPages", o.repeatOnHorizontalPages);
		f.put("EnableSuppress", o.suppress);
		f.put("HorizontalAlignment", align(textAlignment(o)));
		f.put("HyperlinkText", o.hyperlinkText);
		f.put("HyperlinkType", name(HYPERLINK, o.hyperlinkType));
		f.put("TextRotationAngle", rotation(o.rotation));
		f.put("ToolTipText", o.toolTip);
		j.put("Format", f);
		j.put("Height", o.height);
		j.put("InternalXTab", false);
		j.put("Kind", "Flash");
		j.put("Left", o.left);
		j.put("LinkedURI", null);
		j.put("Name", o.name);
		j.put("OleItemId", o.embedding);
		j.put("OriginalHeight", o.originalHeight);
		j.put("OriginalWidth", o.originalWidth);
		Obj pf = new Obj("(PictureFormat)");
		pf.put("BottomCropping", o.cropBottom);
		pf.put("IsPreserveAspectRatio", false);
		pf.put("LeftCropping", o.cropLeft);
		pf.put("RightCropping", o.cropRight);
		pf.put("TopCropping", o.cropTop);
		j.put("PictFormat", pf);
		j.put("ReplacementConditionFormulas", new LinkedHashMap<>());
		j.put("ReportPartBookmark", null);
		j.put("SectionCode", 0);
		j.put("SectionName", o.sectionName);
		j.put("SwfDataBlockLength", o.swfSize);
		j.put("SwfFile", new Obj("(ByteArray)").put2("Bytes", "(" + o.swfSize + " bytes)"));
		j.put("SwfFileLocation", "");
		j.put("SwfStreamID", id);
		j.put("SwfURL", null);
		j.put("Top", o.top);
		j.put("Version", -1);
		j.put("Width", o.width);
		j.put("XCDataBindingCol", null);
		j.put("XCDataBindingData", null);
		j.put("XCDataBindingRow", null);
		return j;
	}

	static String name(String[] names, int i) { return i >= 0 && i < names.length ? names[i] : "Value" + i; }

	static final String[] HYPERLINK = {"Website", "Email", "Html", "CrystalReport", "WebsiteFieldValue", "EmailFieldValue",
			"Undefined", "Drilldown", "ReportObjectDisabled", "ReportObjectAbsolute", "ReportObjectRelative", "ReportObject"};
	static final String[] READING_ORDER = {"LeftToRight", "RightToLeft"};

	/**
	 * The space the runtime keeps inside the border (no record holds it; inferred from the
	 * corpus and probes e1): each side with a line gets 40 twips (80 for a double line) on
	 * texts, fields and subreports, 20 (60) on lines and pictures, none on boxes. A drop shadow
	 * adds to the right and bottom: 60 when that side has a line, otherwise 80 for text-like
	 * objects and 60 for pictures and boxes. [D] [P]
	 */
	static Obj borderMargins(Report.Obj o) {
		boolean box = o.kind.equals("Box"), thin = o.kind.equals("Line") || o.kind.equals("Picture");
		Obj bm = new Obj("(BorderMargins)");
		int b = margin(o.bottomLine, box, thin), l = margin(o.leftLine, box, thin);
		int rr = margin(o.rightLine, box, thin), t = margin(o.topLine, box, thin);
		if (o.dropShadow) {
			int plain = box || thin ? 60 : 80;
			b += o.bottomLine != 0 ? 60 : plain;
			rr += o.rightLine != 0 ? 60 : plain;
		}
		bm.put("Bottom", b);
		bm.put("Left", l);
		bm.put("Right", rr);
		bm.put("Top", t);
		return bm;
	}

	static int margin(int line, boolean box, boolean thin) {
		if (line == 0 || box) return 0;
		boolean dbl = line == 2;
		return thin ? (dbl ? 60 : 20) : (dbl ? 80 : 40);
	}

	static final String[] NEGATIVE = {"NotNegative", "LeadingMinus", "TrailingMinus", "Bracketed"};
	static final String[] ROUNDING = {"NoRounding", "TenBillionth", "Billionth", "HundredMillionth", "TenMillionth", "Millionth",
			"HundredThousandth", "TenThousandth", "Thousandth", "Hundredth", "Tenth", "Unit", "Ten", "Hundred", "Thousand",
			"TenThousand", "HundredThousand", "Million"};
	static final String[] CURRENCY = {"NoSymbol", "FixedSymbol", "FloatingSymbol"};
	static final String[] DATE_ORDER = {"YearMonthDay", "DayMonthYear", "MonthDayYear"};
	static final String[] YEAR = {"ShortYear", "LongYear", "NoYear"};
	static final String[] MONTH = {"NumericMonth", "LeadingZeroNumericMonth", "ShortMonth", "LongMonth", "NoMonth"};
	static final String[] DAY = {"NumericDay", "LeadingZeroNumericDay", "NoDay"};
	static final String[] DATE_SYSTEM = {"LongDate", "ShortDate", "NotUsingDefaults"};
	static final String[] TIME_BASE = {"12Hour", "24Hour"};
	static final String[] AMPM = {"Before", "After"};
	static final String[] HOUR = {"NumericHour", "NoLeadingZeroNumericHour", "NoHour"};
	static final String[] MINUTE = {"NumericMinute", "NoLeadingZeroNumericMinute", "NoMinute"};
	static final String[] SECOND = {"NumericSecond", "NoLeadingZeroNumericSecond", "NoSecond"};
	static final String[] DATE_TIME = {"DateThenTime", "TimeThenDate", "DateOnly", "TimeOnly"};
	static final String[] TEXT_FORMAT = {"StandardText", "RTFText", "HTMLText"};
	/** The runtime's order; 0 and 2 seen (e3, e5), the rest assumed. [U] */
	static final String[] BOOLEAN_OUTPUT = {"TrueOrFalse", "TOrF", "YesOrNo", "YOrN", "OneOrZero"};
	/** Stored orders, from probes p1 (the names are the runtime's). */
	static final String[] CURRENCY_POSITION = {"LeadingCurrencyOutsideNegative", "LeadingCurrencyInsideNegative",
			"TrailingCurrencyOutsideNegative", "TrailingCurrencyInsideNegative"};
	static final String[] CALENDAR = {"GregorianCalendar", "GregorianUSCalendar", "JapaneseCalendar", "TaiwaneseCalendar",
			"KoreanCalendar", "HijriCalendar", "ThaiCalendar", "HebrewCalendar", "GregorianMEFrenchCalendar",
			"GregorianArabicCalendar", "GregorianXlitEnglishCalendar", "GregorianXlitFrenchCalendar"};
	static final String[] ENCLOSURE = {"none", "inParentheses", "inFWParentheses", "inSquareBrackets", "inFWSquareBrackets"};
	static final String[] DOW_TYPE = {"ShortType", "LongType", "NoType"};
	static final String[] ERA = {"ShortEra", "LongEra", "NoEra"};

	/**
	 * A field object's FieldFormat. Which parts are present follows the value type. With the
	 * system default on, the date and time parts show the runtime's locale (en_US here), not
	 * the stored values.
	 */
	static Obj fieldFormat(Report.FieldFormat f, int vt) {
		boolean number = vt >= 0 && vt <= 7, date = vt == 9 || vt == 15, time = vt == 10 || vt == 15;
		boolean string = vt == 11 || vt == 12 || vt == 13;
		Obj j = new Obj("(FieldFormat)");
		if (vt == 8) {
			Obj bf = new Obj("(BooleanFieldFormat)");
			bf.put("ConditionFormulas", new LinkedHashMap<>());
			bf.put("OutputFormat", name(BOOLEAN_OUTPUT, f.booleanFormat));
			j.put("BooleanFormat", bf);
		} else j.put("BooleanFormat", null);
		Obj c = new Obj("(CommonFieldFormat)");
		c.put("ConditionFormulas", new LinkedHashMap<>(f.commonFormulas));
		c.put("EnableSuppressIfDuplicated", f.suppressIfDuplicated);
		c.put("EnableSystemDefault", f.systemDefault);
		j.put("CommonFormat", c);
		boolean sys = f.systemDefault;
		if (date) {
			Obj d = new Obj("(DateFieldFormat)");
			d.put("CalendarType", name(CALENDAR, f.calendar - 1));
			d.put("ConditionFormulas", new LinkedHashMap<>());
			d.put("DateFirstSeparator", sys ? "/" : f.dateFirst);
			d.put("DateOrder", sys ? "MonthDayYear" : name(DATE_ORDER, f.dateOrder));
			d.put("DatePrefixSeparator", sys ? "" : f.datePrefix);
			d.put("DateSecondSeparator", sys ? "/" : f.dateSecond);
			d.put("DateSuffixSeparator", sys ? "" : f.dateSuffix);
			d.put("DayFormat", sys ? "NumericDay" : name(DAY, f.day));
			d.put("DayOfWeekEnclosure", name(ENCLOSURE, f.dayOfWeekEnclosure));
			d.put("DayOfWeekPosition", f.dayOfWeekPosition == 1 ? "TrailingPosition" : "LeadingPosition");
			d.put("DayOfWeekSeparator", f.dayOfWeekSeparator);
			d.put("DayOfWeekType", name(DOW_TYPE, f.dayOfWeekType));
			d.put("EraType", name(ERA, f.era));
			d.put("MonthFormat", sys ? "NumericMonth" : name(MONTH, f.month));
			d.put("SystemDefaultType", name(DATE_SYSTEM, f.dateSystemType));
			d.put("YearFormat", sys ? "ShortYear" : name(YEAR, f.year));
			j.put("DateFormat", d);
		} else j.put("DateFormat", null);
		if (vt == 15) {
			Obj d = new Obj("(DateTimeFieldFormat)");
			d.put("ConditionFormulas", new LinkedHashMap<>());
			d.put("DateTimeOrder", name(DATE_TIME, f.dateTimeOrder));
			d.put("DateTimeSeparator", f.dateTimeSeparator);
			j.put("DateTimeFormat", d);
		} else j.put("DateTimeFormat", null);
		if (number) {
			Obj n = new Obj("(NumericFieldFormat)");
			n.put("AllowFieldClipping", f.allowClipping);
			n.put("ConditionFormulas", new LinkedHashMap<>());
			// Without a currency symbol the stored position is 0 and the runtime reports its
			// default (400 of 400 in the corpus and new files). [D]
			n.put("CurrencyPosition", f.currencyFormat == 0 ? "LeadingCurrencyInsideNegative" : name(CURRENCY_POSITION, f.currencyPosition));
			n.put("CurrencySymbol", f.currencyFormat == 0 ? "" : f.currencySymbol);
			n.put("CurrencySymbolFormat", name(CURRENCY, f.currencyFormat));
			// With the system default on, the separators are the runtime locale's (en_US here).
			n.put("DecimalSymbol", f.systemDefault ? "." : f.decimalSymbol);
			n.put("DisplayReverseSign", f.reverseSign);
			n.put("EnableSuppressIfZero", f.suppressIfZero);
			n.put("EnableUseLeadZero", f.leadZero);
			n.put("NDecimalPlaces", f.decimals);
			n.put("NegativeFormat", name(NEGATIVE, f.negative));
			n.put("OneCurrencySymbolPerPage", f.oneSymbolPerPage);
			n.put("RoundingFormat", name(ROUNDING, f.rounding));
			n.put("ThousandSymbol", f.systemDefault ? "," : f.thousandSymbol);
			n.put("ThousandsSeparator", f.thousands);
			n.put("UseAccountingFormat", f.accounting);
			n.put("ZeroValueString", f.zeroValue);
			j.put("NumericFormat", n);
		} else j.put("NumericFormat", null);
		if (string) {
			Obj s = new Obj("(StringFieldFormat)");
			s.put("CharacterSpacing", f.stringCharSpacing);
			s.put("ConditionFormulas", new LinkedHashMap<>());
			s.put("EnableWordWrap", false);
			s.put("IndentAndSpacingFormat", indentAndSpacing(0, 0, 0, 0x10000, 0));
			s.put("MaxNumberOfLines", f.stringMaxLines);
			s.put("ReadingOrder", name(READING_ORDER, f.stringReadingOrder));
			s.put("TextFormat", name(TEXT_FORMAT, f.textFormat));
			j.put("StringFormat", s);
		} else j.put("StringFormat", null);
		if (time) {
			Obj t = new Obj("(TimeFieldFormat)");
			t.put("AMPMFormat", sys ? "After" : name(AMPM, f.ampm));
			t.put("AMString", sys ? "AM" : f.am);
			t.put("ConditionFormulas", new LinkedHashMap<>());
			t.put("HourFormat", sys ? "NoLeadingZeroNumericHour" : name(HOUR, f.hour));
			t.put("HourMinuteSeparator", sys ? ":" : f.hourMinute);
			t.put("MinuteFormat", sys ? "NumericMinute" : name(MINUTE, f.minute));
			t.put("MinuteSecondSeparator", sys ? "\u202f" : f.minuteSecond);
			t.put("PMString", sys ? "PM" : f.pm);
			t.put("SecondFormat", sys ? "NoSecond" : name(SECOND, f.second));
			t.put("TimeBase", sys ? "12Hour" : name(TIME_BASE, f.timeBase));
			j.put("TimeFormat", t);
		} else j.put("TimeFormat", null);
		return j;
	}

	/** A text object's alignment is its paragraphs' one alignment, or Default when they differ. */
	static int textAlignment(Report.Obj o) {
		if (o.alignment != 0 || o.paragraphs.isEmpty()) return o.alignment;
		int a = o.paragraphs.get(0).alignment;
		for (Paragraph p : o.paragraphs) if (p.alignment != a) return 0;
		return a;
	}

	static String plainText(Report.Obj o) {
		StringBuilder b = new StringBuilder();
		for (int i = 0; i < o.paragraphs.size(); i++) {
			if (i > 0) b.append("\n");
			for (Element e : o.paragraphs.get(i).elements) b.append(e.text != null ? e.text : e.shown != null ? e.shown : e.field);
		}
		return b.toString();
	}

	static Obj paragraph(Paragraph p, Report.Obj o) {
		Obj j = new Obj("(Paragraph)");
		j.put("Alignment", align(p.alignment));
		Report.Font fn = o.font;
		int col = o.fontColor;
		if (!p.elements.isEmpty() && p.elements.get(0).font != null) {
			fn = p.elements.get(0).font;
			col = p.elements.get(0).color;
		}
		if (fn != null) j.put("FontColor", font(fn, col, Map.of()));
		j.put("IndentAndSpacingFormat", indentAndSpacing(p.firstLineIndent, p.leftIndent, p.spacingType, p.spacing, p.rightIndent));
		List<Object> els = new ArrayList<>();
		for (Element e : p.elements) {
			Obj x = new Obj(e.text != null ? "(ParagraphTextElement)" : "(ParagraphFieldElement)");
			x.put("CharacterSpacing", e.charSpacing);
			if (e.text == null) {
				x.put("DataSource", e.shown != null ? e.shown : e.field);
				x.put("FieldFormat", fieldFormat(e.fieldFormat != null ? e.fieldFormat : new Report.FieldFormat(), e.valueType));
				x.put("FieldKind", fieldKind(e.refKind));
			}
			Report.Font ef = e.font != null ? e.font : o.font;
			if (ef != null) x.put("FontColor", font(ef, e.font != null ? e.color : o.fontColor, Map.of()));
			x.put("Kind", e.text != null ? "Text" : "Field");
			if (e.text != null) x.put("Text", e.text);
			els.add(x);
		}
		j.put("ParagraphElements", els);
		j.put("ReadingOrder", name(READING_ORDER, p.readingOrder));
		j.put("TabStops", List.of());
		return j;
	}

	/** Line spacing: a multiple is kept in 1/65536 of a line, an exact spacing in twips (probe p2). */
	static Obj indentAndSpacing(int first, int left, int type, int spacing, int right) {
		Obj j = new Obj("(IndentAndSpacingFormat)");
		j.put("FirstLineIndent", first);
		j.put("LeftIndent", left);
		j.put("LineSpacing", type == 1 ? (Object) spacing : (Object) (spacing / 65536.0));
		j.put("LineSpacingType", type == 1 ? "Exact" : "Multiple");
		j.put("RightIndent", right);
		return j;
	}

	static final String[] FIELD_KINDS = {"DatabaseField", "FormulaField", "SummaryField", "SpecialField", "GroupNameField",
			"ParameterField", null, null, null, "RunningTotalField"};

	static String fieldKind(int k) {
		return k >= 0 && k < FIELD_KINDS.length && FIELD_KINDS[k] != null ? FIELD_KINDS[k] : "Field" + k;
	}

	public static String valueType(int vt) {
		switch (vt) {
		case 0: return "xsd:byte";
		case 1: return "xsd:unsignedByte";
		case 2: return "xsd:short";
		case 3: return "xsd:unsignedShort";
		case 4: return "xsd:long";
		case 5: return "xsd:unsignedLong";
		case 6: return "xsd:decimal";
		case 7: return "currency";
		case 8: return "xsd:boolean";
		case 9: return "xsd:date";
		case 10: return "xsd:time";
		case 11: return "xsd:string";
		case 12: case 13: return "persistentMemo";
		case 14: return "blob";
		case 15: return "xsd:dateTime";
		default: return "type" + vt;
		}
	}

	static int typeLength(int vt, int stored) {
		switch (vt) {
		case 6: case 7: return 8;
		case 8: return 1;
		case 9: return 4;
		case 10: return 8;
		case 11: case 12: case 13: return 131070;
		case 15: return 14;
		default: return stored;
		}
	}

	static Obj formula(Formula f) {
		Obj j = new Obj("(FormulaField " + f.name + ")");
		j.put("Attributes", new LinkedHashMap<>());
		j.put("Description", "");
		j.put("FormulaForm", "{@" + f.name + "}");
		j.put("FormulaNullTreatment", f.defaultForNulls ? "Default" : "Exception");
		j.put("HeadingText", "");
		j.put("IsPrintTime", false);
		// Recurring (evaluated per record): worked out from the text by model.Recurring.
		boolean recurring = f.recurring != null ? f.recurring : f.options[3] != 0 && f.options[5] == 0 && f.options[7] == 0;
		j.put("IsRecurring", recurring);
		j.put("Kind", "FormulaField");
		j.put("Length", typeLength(f.valueType, f.length));
		j.put("Name", f.name);
		j.put("Options", recurring ? 2 : 0);
		j.put("Syntax", f.basic ? "Basic" : "Crystal");
		j.put("Text", f.text);
		j.put("Type", valueType(f.valueType));
		return j;
	}

	static final String[] PARAMETER_TYPES = {"ReportParameter", "ConnectionParameter", "StoredProcedureParameter"};

	/**
	 * A parameter's Usage, as the runtime's bits: 1 in use, 2 not in use, 8 + 16 shown and editable on the viewer's panel,
	 * 32 used to fetch the data (the record selection, a command or stored procedure). In use: a formula (any, hidden
	 * ones too), a selection formula, a field object or a text's field names it, or a command takes it. (w4/logic sweep:
	 * 772 parameters of 214 reports.)
	 */
	public static int usage(Report r, Report.Parameter p) {
		String key = "{?" + lower(p.name) + "}";
		String dep = "?" + lower(p.name);
		boolean fetch = p.parameterType == 2 || p.storedProcedure || lower(r.recordSelection).contains(key);
		for (Report.Table t : r.tables) if (t.commandText != null && lower(t.commandText).contains(key)) fetch = true;
		boolean used = fetch || lower(r.groupSelection).contains(key) || lower(r.savedDataSelection).contains(key);
		for (Formula f : r.formulas) {
			if (used) break;
			if (f.text != null && lower(f.text).contains(key)) used = true;
			for (String d : f.dependencies) if (d != null && lower(d).equals(dep)) used = true;
		}
		int pi = r.parameters.indexOf(p);
		for (Section s : r.sections()) for (Report.Obj o : s.objects) {
			if (used) break;
			if (o.refKind == 5 && o.refIndex == pi) used = true;
			for (Paragraph g : o.paragraphs) for (Element el : g.elements) if (el.field != null && lower(el.field).equals(key)) used = true;
		}
		int u = used ? 1 : 2;
		if (p.showOnPanel > 0) u |= 24;
		if (fetch) u |= 32;
		return u;
	}

	/**
	 * A parameter's name as the runtime shows it: a report parameter that a command names in another spelling is taken as
	 * the command's parameter, with the command's spelling (AccountBalance.rpt: the prompt "cardCode", the command
	 * {?CardCode}); a parameter of the command itself keeps its own name (CustomerEquipmentCard.rpt: DocKey@, the command
	 * {?DOCKEY@}).
	 */
	public static String shownName(Report.Parameter p) {
		return renamedByCommand(p) ? p.originalName : p.name;
	}

	static boolean renamedByCommand(Report.Parameter p) {
		if (!p.storedProcedure || p.originalName == null || p.originalName.equals(p.name)) return false;
		// a command's own parameter keeps its name unless its stored name is the command's in another spelling
		return p.parameterType != 2 || p.storedName != null && !p.storedName.equals(p.originalName) && p.storedName.equalsIgnoreCase(p.originalName);
	}

	static Obj parameter(Report r, Report.Parameter p) {
		Obj j = new Obj("(ParameterField " + p.name + ")");
		String nm = shownName(p);
		// a boolean parameter takes only its two values: the runtime reports false (p3, e1) [P]
		j.put("AllowCustomCurrentValues", p.valueType != 8 && p.allowCustomValues);
		if (p.decoded) {
			j.put("AllowMultiValue", p.multiValue);
			j.put("AllowNullValue", p.allowNull);
		}
		Map<String, Object> attrs = new LinkedHashMap<>();
		boolean sp = p.parameterType == 2 || renamedByCommand(p);
		if (sp) attrs.put("OriginalName", p.originalName != null ? p.originalName : p.storedName);
		j.put("Attributes", attrs);
		j.put("BrowseField", null);
		j.put("CurrentValues", values(p.currentValues));
		j.put("DefaultValueDisplayType", p.descriptionOnly ? "DescriptionOnly" : "DescriptionAndValue");
		j.put("DefaultValueSortMethod", "BasedOnValue");
		// Not found in the records: the runtime's order for the value type (the corpus agrees).
		String sort = p.valueType == 8 ? "NoSort" : p.valueType == 11 ? "AlphabeticalAscending" : p.valueType == 9 || p.valueType == 10 || p.valueType == 15
				? "DateTimeAscending" : "NumericalAscending";
		// a dynamic pick list sorted descending sorts its values so (inv5.rpt CopyOverride)
		if (p.dynamic != null && "Descending".equals(p.dynamic[2])) sort = sort.replace("Ascending", "Descending");
		j.put("DefaultValueSortOrder", sort);
		List<Object> dv = new ArrayList<>();
		for (Object[] d : p.defaults) dv.add(value(d[0], d[1] == null ? "" : (String) d[1]));
		j.put("DefaultValues", dv);
		j.put("Description", p.prompt);
		if (p.decoded) j.put("EditMask", p.editMask);
		j.put("FormulaForm", "{?" + nm + "}");
		j.put("HeadingText", nm);
		j.put("Id", nm);
		List<Object> init = values(p.initialValues);
		// a string parameter of a command starts as "" when the prompt has no initial value, unless the prompt spells
		// its name otherwise than the command (w4/logic sweep: 41 of 45 such parameters; AccountBalance.rpt, p3N2: none)
		if (init.isEmpty() && p.parameterType == 2 && p.valueType == 11 && (p.originalName == null || p.originalName.equals(p.name))) init.add(value("", null));
		j.put("InitialValues", init);
		j.put("IsAutoCreated", p.autoCreated);
		if (p.showOnPanel >= 0) {
			j.put("IsEditableOnPanel", p.showOnPanel != 0);
			j.put("IsShownOnPanel", p.showOnPanel != 0);
		}
		j.put("IsMemberField", false);
		if (p.decoded) j.put("IsOptionalPrompt", p.optional);
		j.put("IsPrintTime", false);
		j.put("IsRecurring", false);
		j.put("Kind", "ParameterField");
		j.put("LOVInfo", null);
		j.put("Length", typeLength(p.valueType, p.length));
		if (p.decoded) {
			j.put("MaximumValue", p.hasLimits ? value(p.maximum, null) : null);
			j.put("MinimumValue", p.hasLimits ? value(p.minimum, null) : null);
		}
		j.put("Name", nm);
		j.put("ParameterType", name(PARAMETER_TYPES, sp ? 2 : p.parameterType));
		j.put("PromptWithDescriptionOnlyEnabled", false);
		j.put("RangeInfo", new Obj("(RangeInfo)"));
		j.put("ReportName", p.reportName);
		j.put("Type", valueType(p.valueType));
		j.put("Usage", usage(r, p));
		if (p.decoded) j.put("ValueRangeKind", p.range ? (p.discrete ? "DiscreteAndRange" : "Range") : "Discrete");
		// The values the runtime would prompt with: the current ones, else the defaults, else none.
		List<Object> cur = values(p.currentValues);
		j.put("Values", !cur.isEmpty() ? cur : !dv.isEmpty() ? dv : null);
		if (p.dynamic == null) j.put("DynamicPickList", null);
		else {
			Map<String, Object> d = new LinkedHashMap<>(); // the runtime's order
			d.put("Parent", p.dynamic[4]);
			d.put("SortBy", p.dynamic[3]);
			d.put("DescriptionField", p.dynamic[1]);
			d.put("Sort", p.dynamic[2]);
			d.put("ValueField", p.dynamic[0]);
			j.put("DynamicPickList", d);
		}
		return j;
	}

	static Obj value(Object v, String description) {
		Obj o = new Obj("(ParameterFieldDiscreteValue)");
		o.put("Ancestors", List.of());
		o.put("Description", description);
		o.put("DisplayValue", null);
		o.put("Value", v);
		return o;
	}

	static List<Object> values(List<Object> vs) {
		List<Object> r = new ArrayList<>();
		for (Object v : vs) r.add(value(v, null));
		return r;
	}

	static String lower(String s) { return s.toLowerCase(Locale.ROOT); }
}
