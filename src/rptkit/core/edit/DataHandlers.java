package rptkit.core.edit;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import rptkit.core.Inspect;
import rptkit.core.Tslv;
import rptkit.core.model.QeSession;
import rptkit.core.model.QeTree;
import rptkit.core.model.Report;

/**
 * Tables, connections and table links, in the QESession (see {@link QeSession} for the layouts).
 *
 * set table: as the runtime-based RptKit does it, an edit only records what is asked ("table X: set ..."); the
 * save then checks and makes the changes, connection by connection: every table on a connection must be given the
 * same connection change, a table's qualified name must end in its Name, and the change lines name the connection's
 * properties that changed ("table X: connection DSN, Database changed (every table on this connection)") and each
 * new location ("table X: location A -> B"). Connection and location changes keep the saved data.
 *
 * Links: a link (link:N) is the table join between two tables, all the link records of that pair; set, add and
 * remove change those records, and drop the saved data when they change anything (the runtime then reads the
 * database again on save, which it never can here).
 */
public final class DataHandlers {
	private DataHandlers() {}

	public static void register(Registry r) {
		r.verb("set", "table", DataHandlers::setTable);
		r.verb("set", "link", Links::set);
		r.verb("add", "link", Links::add);
		r.verb("remove", "link", Links::remove);
	}

	// ---- pending table changes ----------------------------------------------------------------------------

	/** What the edits ask of one table, made at the save. */
	static final class TableEdit {
		Report scope;
		String scopeName; // "" for the main report
		String alias;
		final Map<String, Object> conn = new LinkedHashMap<>(); // the runtime's property names -> value
		final List<String> connGiven = new ArrayList<>(); // the names as given (for case clashes)
		boolean nameSet, qualifiedSet, commandSet;
		String name, qualified, commandText;
	}

	@SuppressWarnings("unchecked")
	static Map<String, TableEdit> pending(Doc doc) {
		Object o = doc.state.get("tables");
		if (o == null) {
			o = new LinkedHashMap<String, TableEdit>();
			doc.state.put("tables", o);
			doc.saveHooks.put("tables", DataHandlers::save);
		}
		return (Map<String, TableEdit>) o;
	}

	static String key(Report scope, String alias) { return (scope.storage == null ? "" : scope.storage) + "\0" + alias.toLowerCase(Locale.ROOT); }

	static final String TABLE_KEYS = "Alias, ConnectionInfo, DataFields, Description, Indexes, Name, QualifiedName";
	static final String COMMAND_KEYS = "Alias, CommandText, Connected, ConnectionInfo, DataFields, Description, Indexes, LinkedURI, Name, ParameterFormulas, Parameters, QualifiedName, Version";
	static final String CONN_KEYS = "Attributes, DatabaseName, DetailAttributes, Kind, Password, ServerName, UserName";

	static final String COMMAND_DROPPED = "save: the report's saved data was not kept: a command's SQL changed, and the database is never read. "
			+ "The report shows data again once it is refreshed in the designer or on the server";

	static void setTable(Edit e) throws EditError {
		Report scope = e.scope();
		List<Report.Table> tables = new ArrayList<>();
		if (e.name.equals("*")) tables.addAll(scope.tables);
		else for (Report.Table t : scope.tables) if (t.alias.equalsIgnoreCase(e.name)) { tables.add(t); break; }
		if (tables.isEmpty()) throw new EditError(e.label() + ": no table " + e.name);
		Object vals = e.json.get("values");
		Map<String, Object> values = e.values();
		String pk = null;
		for (String k : values.keySet()) if (k.equalsIgnoreCase("Parameters")) pk = k;
		if (pk != null) {
			if (e.name.equals("*")) throw new EditError(e.label() + ": set the Parameters of one stored procedure at a time");
			Report.Table t = tables.get(0);
			if (t.kind == 7) throw new EditError(e.label() + ": a command's parameters are the ones its CommandText names ({?name}); a new command parameter is not possible in RptKit (use the Crystal Reports designer)");
			if (t.kind != 5) throw new EditError(e.label() + ": Table has no property Parameters that can be set (it has " + TABLE_KEYS + "); a stored procedure has Parameters");
			values = new java.util.LinkedHashMap<>(values);
			for (String k : values.keySet()) if (k.equalsIgnoreCase("Alias") || k.equalsIgnoreCase("DataFields")) throw new EditError(e.label() + ": set " + k + " in an edit of its own");
			ProcedureParts.setParameters(e, t, values.remove(pk));
			if (values.isEmpty()) return;
		}
		// Alias and DataFields alone are made here (TableHandlers)
		if (values.size() == 1 && !e.name.equals("*")) {
			String only = values.keySet().iterator().next();
			if (only.equalsIgnoreCase("Alias")) { TableHandlers.alias(e, tables.get(0), values.get(only)); return; }
			if (only.equalsIgnoreCase("DataFields")) { TableHandlers.dataFields(e, tables.get(0), values.get(only)); return; }
		}
		List<String> keys = Edit.hashOrder(values.keySet());
		// the checks the edit makes (on each table, as the runtime does)
		for (Report.Table t : tables) {
			boolean cmd = t.kind == 7;
			for (String k : keys) {
				Object v = values.get(k);
				Path p = new Path(k);
				String top = p.name(0);
				if (p.size() == 1 && p.key(0) == null) {
					if (top.equalsIgnoreCase("Name") || top.equalsIgnoreCase("QualifiedName") || top.equalsIgnoreCase("Description")) continue;
					if (top.equalsIgnoreCase("CommandText") && cmd) {
						if (e.name.equals("*")) throw new EditError(e.label() + ": set the CommandText of one command at a time");
						continue;
					}
					if (top.equalsIgnoreCase("DataFields")) {
						if (e.name.equals("*")) throw new EditError(e.label() + ": set the DataFields of one table at a time");
						throw new EditError(e.label() + ": set DataFields in an edit of its own");
					}
					if (top.equalsIgnoreCase("Alias")) throw new EditError(e.label() + ": set Alias in an edit of its own");
					if (top.equalsIgnoreCase("Indexes")) throw new EditError(e.label() + ": Indexes: a Indexes cannot be given as a value; set its properties instead");
					if (top.equalsIgnoreCase("ConnectionInfo")) throw new EditError(e.label() + ": ConnectionInfo: a IConnectionInfo cannot be given as a value; set its properties instead");
					throw new EditError(e.label() + ": " + (cmd ? "CommandTable" : "Table") + " has no property " + top + " that can be set (it has " + (cmd ? COMMAND_KEYS : TABLE_KEYS) + ")");
				}
				if (!top.equalsIgnoreCase("ConnectionInfo") || p.key(0) != null) {
					throw new EditError(e.label() + ": " + (cmd ? "CommandTable" : "Table") + " has no property " + top + " that can be set (it has " + (cmd ? COMMAND_KEYS : TABLE_KEYS) + ")");
				}
				String sub = p.name(1);
				if (p.size() == 2 && sub.equalsIgnoreCase("Attributes") && p.key(1) != null) {
					Object[] prop = property(t, p.key(1));
					if (prop != null && prop[1] instanceof Boolean && !(v instanceof Boolean)) {
						String s = v instanceof String ? ((String) v).trim().toLowerCase(Locale.ROOT) : null;
						if (!"true".equals(s) && !"false".equals(s) && v != null) throw new EditError(e.label() + ": true or false is needed, not " + Val.show(v));
					}
					continue;
				}
				if (p.size() == 2 && p.key(1) == null) {
					if (sub.equalsIgnoreCase("UserName") || sub.equalsIgnoreCase("Password") || sub.equalsIgnoreCase("Kind") || sub.equalsIgnoreCase("DetailAttributes")) continue;
					if (sub.equalsIgnoreCase("Attributes")) throw new EditError(e.label() + ": Attributes: a PropertyBag cannot be given as a value; set its properties instead");
				}
				throw new EditError(e.label() + ": ConnectionInfo has no property " + sub + " that can be set (it has " + CONN_KEYS + ")");
			}
		}
		Map<String, TableEdit> pend = pending(e.doc);
		for (Report.Table t : tables) {
			TableEdit te = pend.computeIfAbsent(key(scope, t.alias), x -> new TableEdit());
			te.scope = scope;
			te.scopeName = e.scopePrefix.isEmpty() ? "" : scope.name;
			te.alias = t.alias;
			for (String k : keys) {
				Object v = values.get(k);
				Path p = new Path(k);
				String top = p.name(0);
				if (top.equalsIgnoreCase("Name")) { te.nameSet = true; te.name = v == null ? null : Val.show(v); }
				else if (top.equalsIgnoreCase("QualifiedName")) { te.qualifiedSet = true; te.qualified = v == null ? null : Val.show(v); }
				else if (top.equalsIgnoreCase("CommandText")) { te.commandSet = true; te.commandText = v == null ? null : Val.show(v); }
				else if (top.equalsIgnoreCase("ConnectionInfo")) {
					String sub = p.name(1);
					if (sub.equalsIgnoreCase("Attributes")) { te.conn.put(p.key(1), v); te.connGiven.add(p.key(1)); }
					else if (sub.equalsIgnoreCase("UserName")) te.conn.put("User ID", v);
				}
			}
			e.change(e.label("table", t.alias) + ": set" + (vals == null ? "" : " " + String.join(", ", keys)));
		}
	}

	/** The connection property of a table by name (case ignored): {name, value}, or null. */
	static Object[] property(Report.Table t, String name) {
		for (Object[] p : t.properties) if (((String) p[0]).equalsIgnoreCase(name)) return p;
		return null;
	}

	static String show(Object v) {
		if (v == null) return "null";
		return Val.show(v);
	}

	/** java.util.AbstractMap's text of a map, in HashMap order. */
	static String mapText(Map<String, Object> m) {
		StringBuilder b = new StringBuilder("{");
		for (String k : Edit.hashOrder(m.keySet())) {
			if (b.length() > 1) b.append(", ");
			b.append(k).append('=').append(show(m.get(k)));
		}
		return b.append('}').toString();
	}

	// ---- the save -----------------------------------------------------------------------------------------

	static void save(Doc doc, List<String> changes, List<String> warnings, List<String> errors) {
		Map<String, TableEdit> pend = pending(doc);
		List<Report> scopes = new ArrayList<>();
		scopes.add(doc.model);
		scopes.addAll(doc.model.subreports);
		for (Report scope : scopes) {
			QeSession qe;
			try {
				qe = QeSession.open(doc.src.codec, scope);
			} catch (IOException x) {
				errors.add("save: " + x.getMessage());
				continue;
			}
			if (qe == null) continue;
			String sname = scope == doc.model ? "" : scope.name;
			String pre = scope == doc.model ? "" : "subreport " + scope.name + ": ";
			boolean touched = false;
			// connections
			for (QeSession.Ds ds : qe.sources) {
				List<QeSession.Table> ts = new ArrayList<>(ds.tables);
				ts.sort((a, b) -> Integer.compare(a.id, b.id));
				List<TableEdit> withConn = new ArrayList<>();
				List<String> without = new ArrayList<>();
				for (QeSession.Table t : ts) {
					TableEdit te = pend.get(key(scope, t.alias));
					if (te != null && !te.conn.isEmpty()) withConn.add(te);
					else without.add(sname + "/" + t.alias);
				}
				if (withConn.isEmpty()) continue;
				TableEdit first = withConn.get(0);
				if (!ok(ds, first, ts, withConn, without, sname, pre, errors)) continue;
				// case clash: the runtime's save cannot change a property given in another case
				boolean clash = false;
				for (String g : first.connGiven) {
					QeSession.Prop p = ds.prop(g);
					if (p != null && !p.name.equals(g)) clash = true;
				}
				if (clash) {
					warnings.add("save: the connection already has a property named '"
							+ first.connGiven.stream().filter(g -> ds.prop(g) != null && !ds.prop(g).name.equals(g)).findFirst().get() + "' (in another case): Crystal Reports' save does not take the change");
					for (TableEdit te : withConn) errors.add(pre + "table " + te.alias + ": location or connection not changed (Crystal Reports' save cannot make the change)");
					continue;
				}
				List<String> names = new ArrayList<>();
				for (String k : Edit.hashOrder(first.conn.keySet())) {
					Object v = first.conn.get(k);
					if (v == null) {
						errors.add(pre + "table " + first.alias + ": connection property " + k + ": removing a property is not supported, kept");
						continue;
					}
					String s = v instanceof String ? (String) v : Val.show(v);
					switch (k) {
					case "Database DLL":
						if (!s.equals(ds.dll)) { ds.dll = s; names.add(k); }
						break;
					case "Server Type":
						if (!s.equals(ds.type)) { ds.type = s; names.add(k); }
						break;
					case "Server Name": case "PreQEServerName":
						if (!s.equals(ds.server == null ? "" : ds.server)) { names.add(k); }
						// "" as the Server Name is listed as a change and leaves the server as it was; "" as the
						// PreQEServerName empties it (learned from the oracle: Payments.rpt)
						if (!(s.isEmpty() && k.equals("Server Name"))) ds.server = s;
						break;
					case "PreQEServerType":
						// accepted, and the runtime's save changes nothing (7l invoice: the data source's type stays)
						break;
					case "Database Name": {
						String db = null;
						for (String n : new String[] {"Database", "Initial Catalog"}) { QeSession.Prop p = ds.prop(n); if (db == null && p != null && p.value instanceof String) db = (String) p.value; }
						if (!s.equals(db)) names.add(k); // the runtime lists it; the file has no place for it
						break;
					}
					default: {
						QeSession.Prop p = ds.prop(k);
						// a password is never stored in the report (API.md): the property is listed as changed, and
						// keeps (or, new, gets) no value, as the designer saves it (the runtime's save leaves an existing
						// Password empty; it would store a new one, which RptKit does not follow)
						boolean secret = k.equalsIgnoreCase("Password");
						if (p == null) {
							Object nv = v instanceof Boolean ? v : s;
							QeSession.Prop np = ds.addLogon(k, secret ? "" : nv);
							if (secret) np.clear();
							names.add(k + " (added)");
							break;
						}
						if (secret) {
							Object cur = p.vt == 8 ? p.value : "\u0000";
							if (!s.equals(cur)) names.add(k);
							if (p.vt == 8 && p.value != null && !((String) p.value).isEmpty()) p.set(""); // never kept either
							break;
						}
						Object nv;
						if (p.value instanceof Boolean) nv = v instanceof Boolean ? v : Boolean.valueOf(s.trim().equalsIgnoreCase("true"));
						else nv = s;
						Object cur = p.vt == 8 || p.vt == 11 ? p.value : "\u0000";
						if (k.equals("User ID") && p.vt == 8) {
							// connections that differ only in their logon are one connection to the runtime: it compares
							// with the user name it shows (the last such connection's, see Inspect.userName), not this
							// one's (learned from the oracle: a main-report-only user name set before, then set back)
							for (Report.Table rt : scope.tables) if (rt.alias.equalsIgnoreCase(first.alias)) cur = Inspect.userName(doc.model, rt);
						}
						if (nv == null ? cur != null : !nv.equals(cur)) { p.set(nv); names.add(k); }
					}
					}
				}
				if (!names.isEmpty()) {
					changes.add(pre + "table " + first.alias + ": connection " + String.join(", ", names) + " changed (every table on this connection)");
					touched = true;
				}
			}
			// locations and command texts
			for (QeSession.Table t : qe.tables()) {
				TableEdit te = pend.get(key(scope, t.alias));
				if (te == null) continue;
				if (te.nameSet || te.qualifiedSet) {
					String nn = te.nameSet ? te.name : t.name, nq = te.qualifiedSet ? te.qualified : t.qualified;
					if (nn == null) nn = "";
					if (nq == null) nq = "";
					if (t.kind() == 5) {
						if (!nn.isEmpty()) nn = TableHandlers.procName(nn);
						if (!nq.isEmpty()) nq = TableHandlers.procName(nq);
					}
					String oq = t.qualified == null ? "" : t.qualified;
					if (nn.equals(t.name) && nq.equals(oq)) continue;
					if (!(nq.equals(nn) || nq.endsWith("." + nn))) {
						errors.add(pre + "table " + t.alias + ": location " + oq + " -> " + nq + ": not made, the qualified name must be the qualifiers then the table's Name, separated by dots, as in the base report");
						continue;
					}
					t.name = nn;
					t.qualified = nq;
					t.qualifiers.clear();
					String q = nq.length() > nn.length() ? nq.substring(0, nq.length() - nn.length() - 1) : "";
					if (!q.isEmpty()) for (String x : q.split("\\.", -1)) t.qualifiers.add(x);
					changes.add(pre + "table " + t.alias + ": location " + oq + " -> " + nq);
					touched = true;
				}
				if (te.commandSet && t.kind() == 7) {
					String text = te.commandText;
					if (text == null || text.trim().isEmpty()) {
						errors.add(pre + "table " + t.alias + ": a command needs CommandText, its SQL");
						continue;
					}
					List<String> params = new ArrayList<>();
					for (QeTree.Node p : t.node.kids(7)) params.add(new QeTree.Cur(p.body(), 4).str());
					List<String> unknown = new ArrayList<>();
					java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\{\\?([^}]*)\\}").matcher(text);
					while (m.find()) if (!params.contains(m.group(1)) && !unknown.contains(m.group(1))) unknown.add(m.group(1));
					if (!unknown.isEmpty()) {
						errors.add(pre + "table " + t.alias + ": command text: {?" + String.join("}, {?", unknown) + "} is not one of the command's parameters ("
								+ (params.isEmpty() ? "it has none" : String.join(", ", params)) + "); a new command parameter is not possible in RptKit (use the Crystal Reports designer)");
						continue;
					}
					if (text.equals(t.commandText())) continue;
					t.setCommandText(text);
					changes.add(pre + "table " + t.alias + ": command text changed");
					doc.dropSavedDataAs(COMMAND_DROPPED);
					touched = true;
				}
			}
			if (touched) qe.commit();
		}
	}

	/** Every table of a connection must be given the same change. */
	static boolean ok(QeSession.Ds ds, TableEdit first, List<QeSession.Table> ts, List<TableEdit> withConn, List<String> without, String sname, String pre, List<String> errors) {
		if (!without.isEmpty()) {
			errors.add(pre + "table " + first.alias + ": connection " + mapText(first.conn) + ": not made, the connection also serves " + String.join(", ", without)
					+ ", which the edits leave on the old one; change the connection of every table on it (the main report's and the subreports')");
			return false;
		}
		for (TableEdit te : withConn) {
			if (!sameMap(te.conn, first.conn)) {
				List<String> all = new ArrayList<>();
				for (QeSession.Table t : ts) all.add(sname + "/" + t.alias);
				errors.add(pre + "table " + first.alias + ": connection " + mapText(first.conn) + ": not made, the tables on this connection (" + String.join(", ", all)
						+ ") are given different changes; give them all the same connection");
				return false;
			}
		}
		return true;
	}

	static boolean sameMap(Map<String, Object> a, Map<String, Object> b) {
		if (!a.keySet().equals(b.keySet())) return false;
		for (String k : a.keySet()) if (!show(a.get(k)).equals(show(b.get(k)))) return false;
		return true;
	}

	// ---- links ----------------------------------------------------------------------------------------------

	static final class Links {
		private Links() {}

		static final String[] JOIN_TYPE = Val.type(Inspect.JOINS.clone(), "TableJoinOperator");
		static final String[] ENFORCE = Val.type(Inspect.ENFORCE.clone(), "TableJoinEnforced");
		/** FieldLinkOperator, in the runtime's order, with each one's code. */
		static final String[] OPS = {"Equal", "GreaterThan", "LessThan", "GreaterOrEqual", "LessOrEqual", "NotEqual", "And", "Or", "Plus", "Minus", "Multiply", "Divide"};
		static final int[] OP_CODES = {4, 64, 16, 128, 32, 8, 1, 2, 256, 512, 1024, 2048};

		/**
		 * A join code by name or code number. As the runtime-based RptKit answers: null is nullError; a JSON number that
		 * is no code is "path: type: java.lang.reflect.InvocationTargetException" (the runtime's enumeration refuses it);
		 * an unknown name lists the names.
		 */
		static int code(String[] names, int[] codes, Object v, String path, String type, String nullError) throws EditError {
			if (v == null) throw new EditError(nullError);
			if (v instanceof JsonIn.Num) {
				String t = Val.show(v).trim();
				if (t.matches("-?\\d+")) {
					long n = Long.parseLong(t);
					for (int c : codes) if (c == n) return c;
				}
				throw new EditError(path + ": " + type + ": java.lang.reflect.InvocationTargetException");
			}
			if (v instanceof String && ((String) v).trim().matches("-?\\d+")) {
				long n = Long.parseLong(((String) v).trim());
				for (int c : codes) if (c == n) return c;
			}
			if (v instanceof String) {
				String s = ((String) v).trim();
				for (int i = 0; i < names.length; i++) if (names[i].equalsIgnoreCase(s)) return codes[i];
			}
			throw new EditError(path + ": " + Val.show(v) + " is not a " + type + " (" + String.join(", ", names) + ")");
		}

		static int[] bits(int n) {
			int[] r = new int[n];
			for (int i = 0; i < n; i++) r[i] = 1 << i;
			return r;
		}

		static int joinCode(Object v) throws EditError { return code(Inspect.JOINS, bits(Inspect.JOINS.length), v, "JoinOperator", "TableJoinOperator", "IllegalArgumentException"); }

		static int enforceCode(Object v) throws EditError { return code(Inspect.ENFORCE, bits(Inspect.ENFORCE.length), v, "EnforceJoin", "TableJoinEnforced", "Invalid argument"); }

		static int opCode(Object v, String nullError) throws EditError { return code(OPS, OP_CODES, v, "LinkOperator", "FieldLinkOperator", nullError); }

		/** The link a target names (link:N). */
		static Report.Link link(Edit e) throws EditError {
			Report scope = e.scope();
			int n;
			try {
				n = Integer.parseInt(e.name.trim());
			} catch (NumberFormatException x) {
				throw new EditError(e.label() + ": link is named by its number, from 1 (link:1)");
			}
			int c = scope.links.size();
			if (n < 1 || n > c) throw new EditError(e.label() + ": there " + (c == 1 ? "is 1 link" : "are " + c + " links") + ", numbered from 1");
			return scope.links.get(n - 1);
		}

		static QeSession session(Edit e) throws EditError {
			try {
				QeSession q = QeSession.open(e.doc.src.codec, e.scope());
				if (q == null) throw new EditError(e.label() + ": the report has no tables");
				return q;
			} catch (IOException x) {
				throw new EditError(e.label() + ": " + x.getMessage());
			}
		}

		// ---- the edit session's state: the base report's joins, the FieldLinks lists the session holds ----------

		/**
		 * One scope's link state over the edit list. The runtime-based RptKit holds each join as an object of its edit
		 * session: a set replaces that object (a set FieldLinks list leaves only the given items in it, and a later
		 * FieldLinks[i] counts from those), while the runtime's own document merges every change into the join at once.
		 * Whether the saved data goes is judged at the save on the net change against the base report (a chain of edits
		 * that ends where it started keeps it), and a join given the other way round is checked against the base
		 * report's joins only.
		 */
		static final class State {
			/** The base report's joins: pair key -> signature (join type, enforcement, field links by name). */
			final Map<String, String> base = new LinkedHashMap<>();
			/** The base report's field links per join: pair key -> "from field\0to field" (names, lower case). */
			final Map<String, java.util.Set<String>> basePairs = new java.util.HashMap<>();
			/** The base report's table graph (aliases, lower case). */
			final Map<String, java.util.Set<String>> graph = new java.util.HashMap<>();
			/** The session's FieldLinks list of a join (pair key -> {from id, to id}) after a set; absent = its records. */
			final Map<String, List<int[]>> views = new java.util.HashMap<>();
		}

		static String key(String from, String to) { return from.toLowerCase(Locale.ROOT) + "\0" + to.toLowerCase(Locale.ROOT); }

		@SuppressWarnings("unchecked")
		static State state(Edit e, QeSession qe) {
			Map<String, State> all = (Map<String, State>) e.doc.state.get("links");
			if (all == null) {
				all = new LinkedHashMap<>();
				e.doc.state.put("links", all);
				e.doc.saveHooks.put("links", Links::save);
			}
			String sk = e.scope().storage == null ? "" : e.scope().storage;
			State s = all.get(sk);
			if (s == null) {
				s = new State();
				for (List<QeTree.Node> j : joins(qe, e.scope())) {
					if (j.isEmpty()) continue;
					String[] tt = tables(qe, j);
					if (tt == null) continue;
					String k = key(tt[0], tt[1]);
					s.base.put(k, signature(qe, j));
					java.util.Set<String> ps = new java.util.HashSet<>();
					for (QeTree.Node n : j) ps.add(pairName(qe, values(n)));
					s.basePairs.put(k, ps);
					s.graph.computeIfAbsent(tt[0].toLowerCase(Locale.ROOT), x -> new java.util.HashSet<>()).add(tt[1].toLowerCase(Locale.ROOT));
					s.graph.computeIfAbsent(tt[1].toLowerCase(Locale.ROOT), x -> new java.util.HashSet<>()).add(tt[0].toLowerCase(Locale.ROOT));
				}
				all.put(sk, s);
			}
			return s;
		}

		/** The two tables of a join (from its first record), or null. */
		static String[] tables(QeSession qe, List<QeTree.Node> j) {
			int[] v = values(j.get(0));
			Object[] a = qe.field(v[1]), b = qe.field(v[2]);
			if (a == null || b == null) return null;
			return new String[] {(String) a[0], (String) b[0]};
		}

		static String fieldName(QeSession qe, int id) {
			Object[] f = qe.field(id);
			return f == null ? "#" + id : ((String) f[1]).toLowerCase(Locale.ROOT);
		}

		static String pairName(QeSession qe, int[] v) { return fieldName(qe, v[1]) + "\0" + fieldName(qe, v[2]); }

		/** A join as the save compares it: join type, enforcement and its field links (by name, with operators) in order. */
		static String signature(QeSession qe, List<QeTree.Node> j) {
			StringBuilder b = new StringBuilder();
			int[] v0 = values(j.get(0));
			b.append(v0[4]).append('/').append(v0[5]);
			for (QeTree.Node n : j) {
				int[] v = values(n);
				b.append('|').append(pairName(qe, v)).append('@').append(v[3]);
				if (v[4] != v0[4] || v[5] != v0[5]) b.append('/').append(v[4]).append('/').append(v[5]);
			}
			return b.toString();
		}

		/**
		 * The save: the saved data goes when the joins differ from the base report's. A new join between tables that the
		 * base report's joins already connect keeps it when it is Inner, else the runtime's save drops it "(Join type
		 * changed.)"; any other change drops it "(Database connectivity is unsupported.)". (Learned from the oracle:
		 * Payments.rpt, chains that end where they started keep the saved data.)
		 */
		@SuppressWarnings("unchecked")
		static void save(Doc doc, List<String> changes, List<String> warnings, List<String> errors) {
			Map<String, State> all = (Map<String, State>) doc.state.get("links");
			if (all == null) return;
			List<Report> scopes = new ArrayList<>();
			scopes.add(doc.model);
			scopes.addAll(doc.model.subreports);
			String reason = null;
			for (Report scope : scopes) {
				State s = all.get(scope.storage == null ? "" : scope.storage);
				if (s == null) continue;
				QeSession qe;
				try {
					qe = QeSession.open(doc.src.codec, scope);
				} catch (IOException x) {
					errors.add("save: " + x.getMessage());
					continue;
				}
				if (qe == null) continue;
				Map<String, String> now = new LinkedHashMap<>();
				Map<String, Integer> joinType = new java.util.HashMap<>();
				Map<String, String[]> pair = new java.util.HashMap<>();
				for (List<QeTree.Node> j : joins(qe, scope)) {
					if (j.isEmpty()) continue;
					String[] tt = tables(qe, j);
					if (tt == null) continue;
					String k = key(tt[0], tt[1]);
					now.put(k, signature(qe, j));
					joinType.put(k, values(j.get(0))[4]);
					pair.put(k, tt);
				}
				for (Map.Entry<String, String> b : s.base.entrySet()) {
					if (!b.getValue().equals(now.get(b.getKey()))) reason = "Database connectivity is unsupported.";
				}
				for (Map.Entry<String, String> n : now.entrySet()) {
					if (s.base.containsKey(n.getKey())) continue;
					String[] tt = pair.get(n.getKey());
					boolean connected = reach(s.graph, tt[0]).contains(tt[1].toLowerCase(Locale.ROOT));
					if (!connected) reason = "Database connectivity is unsupported.";
					else if (joinType.get(n.getKey()) != 1 && reason == null) reason = "Join type changed.";
				}
			}
			if (reason != null) doc.dropSavedData(reason);
		}

		/** The tables joined to a table in a graph, directly or through others. */
		static java.util.Set<String> reach(Map<String, java.util.Set<String>> graph, String from) {
			java.util.Set<String> seen = new java.util.HashSet<>();
			java.util.ArrayDeque<String> q = new java.util.ArrayDeque<>();
			q.add(from.toLowerCase(Locale.ROOT));
			while (!q.isEmpty()) {
				String t = q.poll();
				if (!seen.add(t)) continue;
				q.addAll(graph.getOrDefault(t, java.util.Collections.emptySet()));
			}
			return seen;
		}

		// ---- fields and records ---------------------------------------------------------------------------------

		/**
		 * A field given as {Table.Field} (the braces are needed): its id. what is the message's start ("FromField: ",
		 * "FieldLinks: ToField: ").
		 */
		static int ref(QeSession qe, Object v, String what) throws EditError {
			String s = v instanceof String ? ((String) v).trim() : null;
			int id = -1;
			if (s != null && s.startsWith("{") && s.endsWith("}")) {
				String in = s.substring(1, s.length() - 1);
				int dot = in.indexOf('.');
				if (dot > 0) id = qe.fieldId(in.substring(0, dot), in.substring(dot + 1));
			}
			if (id < 0) throw new EditError(what + "no field " + (v == null ? "null" : Val.show(v)));
			return id;
		}

		static int type(QeSession qe, int id) { return Inspect.qeType((Integer) qe.field(id)[2]); }

		static int typeClass(int vt) {
			switch (vt) {
			case 0: case 1: case 2: case 3: case 4: case 5: case 6: case 7: return 1;
			case 11: case 12: case 13: return 2;
			default: return 100 + vt;
			}
		}

		/**
		 * The runtime's checks of a join's field links, in its order: each from field is taken by its name in the source
		 * table (whatever table it was given with), then each to field in the target table, then the value types; the
		 * items get the source and target tables' field ids. (Learned from the oracle: {CreditCards.DocEntry} as a from
		 * field of Lines -> Header is Lines.DocEntry; one the source table lacks is "invalid source field name".)
		 */
		static void validate(QeSession qe, List<int[]> items, String src, String dst) throws EditError {
			for (int[] it : items) {
				String n = (String) qe.field(it[0])[1];
				int m = qe.fieldId(src, n);
				if (m < 0) throw new EditError("The new table join has an invalid source field name \"" + n + "\".");
				it[0] = m;
			}
			for (int[] it : items) {
				int m = qe.fieldId(dst, (String) qe.field(it[1])[1]);
				if (m < 0) throw new EditError("The new table link contains TargetFieldNames that are not valid.");
				it[1] = m;
			}
			for (int[] it : items) {
				if (typeClass(type(qe, it[0])) != typeClass(type(qe, it[1]))) throw new EditError("The from and to field of a FieldLink must have the compatible value type.");
			}
		}

		static int[] values(QeTree.Node n) {
			byte[] b = n.head();
			int[] v = new int[6];
			for (int i = 0; i < 6; i++) v[i] = QeTree.B.s32(b, i * 4);
			return v;
		}

		static void put(QeTree.Node n, int i, int v) {
			byte[] b = n.head().clone();
			QeTree.B.put32(b, i * 4, v);
			n.setHead(b);
		}

		static QeTree.Node make(QeSession qe, int id, int from, int to, int op, int join, int enforce) {
			int flag = 0xf0;
			if (!qe.links().isEmpty()) flag = qe.links().get(0).flag;
			else if (!qe.sources.isEmpty()) flag = qe.sources.get(0).node.flag & 0xf8;
			QeTree.Node n = new QeTree.Node(flag, 10, 0x0901);
			byte[] b = new byte[24];
			int[] v = {id, from, to, op, join, enforce};
			for (int i = 0; i < 6; i++) QeTree.B.put32(b, i * 4, v[i]);
			n.items.add(b);
			return n;
		}

		/** A FieldLinks list as given: {from id, to id, operator} per item (the fields not yet taken to the join's tables). */
		@SuppressWarnings("unchecked")
		static List<int[]> fieldLinks(QeSession qe, Edit e, Object v) throws EditError {
			if (!(v instanceof List)) throw new EditError(e.label() + ": FieldLinks: a list of {\"FromField\", \"ToField\"} is needed");
			List<int[]> out = new ArrayList<>();
			for (Object o : (List<Object>) v) {
				if (!(o instanceof Map)) throw new EditError(e.label() + ": FieldLinks: a list of {\"FromField\", \"ToField\"} is needed");
				Map<String, Object> m = (Map<String, Object>) o;
				Object f = null, t = null, op = null;
				boolean hasOp = false;
				for (Map.Entry<String, Object> x : m.entrySet()) {
					if (x.getKey().equalsIgnoreCase("FromField")) f = x.getValue();
					else if (x.getKey().equalsIgnoreCase("ToField")) t = x.getValue();
					else if (x.getKey().equalsIgnoreCase("LinkOperator")) { op = x.getValue(); hasOp = true; }
				}
				int a = ref(qe, f, "FieldLinks: FromField: "), b = ref(qe, t, "FieldLinks: ToField: ");
				int c = 4;
				if (hasOp) {
					try {
						c = opCode(op, "null");
					} catch (EditError x) {
						throw new EditError("FieldLinks: " + x.getMessage());
					}
				}
				out.add(new int[] {a, b, c});
			}
			return out;
		}

		/** The joins of a scope as their link records, in the runtime's order (by lowest id; within a join, by id). */
		static List<List<QeTree.Node>> joins(QeSession qe, Report scope) {
			Map<Integer, QeTree.Node> byId = new java.util.HashMap<>();
			for (QeTree.Node n : qe.links()) byId.put(QeTree.B.s32(n.head(), 0), n);
			List<List<QeTree.Node>> out = new ArrayList<>();
			for (Report.Link l : scope.links) {
				List<QeTree.Node> j = new ArrayList<>();
				for (int id : l.ids) if (byId.containsKey(id)) j.add(byId.get(id));
				out.add(j);
			}
			return out;
		}

		/**
		 * Writes the joins back: every link record anew, numbered after the tables and fields in the joins' order (the
		 * runtime numbers them afresh on each save, so only their order counts: the outline lists the joins by their
		 * lowest id and a join's field links by id), and Contents 351 lists them.
		 */
		static void write(Edit e, QeSession qe, List<List<QeTree.Node>> joins) throws EditError {
			List<QeTree.Node> all = new ArrayList<>();
			for (List<QeTree.Node> j : joins) all.addAll(j);
			qe.setLinks(all);
			sync351(e, qe);
			qe.commit();
		}

		static boolean samePair(int[] a, QeTree.Node n) { int[] v = values(n); return v[1] == a[0] && v[2] == a[1]; }

		/** The values of records, without their ids (to tell a change). */
		static List<String> snapshot(List<QeTree.Node> recs) {
			List<String> out = new ArrayList<>();
			for (QeTree.Node n : recs) { int[] v = values(n); out.add(v[1] + "," + v[2] + "," + v[3] + "," + v[4] + "," + v[5]); }
			return out;
		}

		/**
		 * A join's field links after a set of its FieldLinks: the old ones the new list does not hold, then the new
		 * list's in its order (an old pair keeps its record, with the new list's operator; a new one takes the join's
		 * type and enforcement). Learned from the oracle: Documents.rpt, Payments.rpt (FieldLinks[0].FromField set keeps
		 * the old field link and adds the new one), invoice.
		 */
		static List<QeTree.Node> merge(QeSession qe, List<QeTree.Node> recs, List<int[]> work) {
			int[] v0 = values(recs.get(0));
			List<QeTree.Node> keep = new ArrayList<>(), given = new ArrayList<>();
			for (QeTree.Node n : recs) {
				boolean in = false;
				for (int[] w : work) if (samePair(w, n)) in = true;
				if (!in) keep.add(n);
			}
			for (int[] w : work) {
				QeTree.Node have = null;
				for (QeTree.Node n : recs) if (have == null && samePair(w, n)) have = n;
				for (QeTree.Node n : given) if (have == null && samePair(w, n)) have = n;
				if (have == null) given.add(make(qe, 0, w[0], w[1], w[2], v0[4], v0[5]));
				else {
					if (values(have)[3] != w[2]) put(have, 3, w[2]);
					if (!given.contains(have)) given.add(have);
				}
			}
			List<QeTree.Node> out = new ArrayList<>(keep);
			out.addAll(given);
			return out;
		}

		static void set(Edit e) throws EditError {
			Report.Link l = link(e);
			QeSession qe = session(e);
			State st = state(e, qe);
			List<List<QeTree.Node>> joins = joins(qe, e.scope());
			int li = e.scope().links.indexOf(l);
			List<QeTree.Node> recs = joins.get(li);
			String jk = key(l.fromTable, l.toTable);
			// the session's FieldLinks: what a set left there, else the join's records
			List<int[]> work = new ArrayList<>();
			List<int[]> view = st.views.get(jk);
			if (view == null) for (QeTree.Node n : recs) { int[] v = values(n); work.add(new int[] {v[1], v[2], v[3]}); }
			else for (int[] p : view) {
				int op = 4;
				for (QeTree.Node n : recs) if (samePair(p, n)) op = values(n)[3];
				work.add(new int[] {p[0], p[1], op});
			}
			Map<String, Object> values = e.values();
			List<String> keys = Edit.hashOrder(values.keySet());
			Integer join = null, enforce = null;
			boolean links = false;
			for (String k : keys) {
				Object v = values.get(k);
				Path p = new Path(k);
				String top = p.name(0);
				if (p.size() == 1 && p.key(0) == null) {
					if (top.equalsIgnoreCase("JoinOperator")) join = joinCode(v);
					else if (top.equalsIgnoreCase("EnforceJoin")) enforce = enforceCode(v);
					else if (top.equalsIgnoreCase("FieldLinks")) {
						List<int[]> given = fieldLinks(qe, e, v);
						if (given.isEmpty()) throw new EditError("The new table join contains no field links.");
						work = given;
						links = true;
					} else if (top.equalsIgnoreCase("SourceTableAlias") || top.equalsIgnoreCase("TargetTableAlias")) {
						String want = top.equalsIgnoreCase("SourceTableAlias") ? l.fromTable : l.toTable;
						if (v == null || !Val.show(v).equalsIgnoreCase(want)) throw new EditError("The new table link must have the same source and target table alias as the old table link.");
					} else throw new EditError("TableJoin has no property " + top + " that can be set (it has EnforceJoin, FieldLinks, JoinOperator, SourceTableAlias, TargetTableAlias)");
					continue;
				}
				if (top.equalsIgnoreCase("FieldLinks") && p.key(0) != null) {
					int i;
					try {
						i = Integer.parseInt(p.key(0));
					} catch (NumberFormatException x) {
						throw new EditError(x.getMessage());
					}
					if (i < 0 || i >= work.size()) throw new EditError("[" + i + "]: there are " + work.size() + " items");
					if (p.size() == 1) throw new EditError("a FieldLink cannot be given as a value; set its properties instead");
					if (p.size() > 2) throw new EditError("FieldLink has no property " + p.name(1) + " that can be set (it has FromField, LinkOperator, ToField)");
					String what = p.name(1);
					int[] it = work.get(i).clone();
					if (what.equalsIgnoreCase("LinkOperator")) it[2] = opCode(v, "IllegalArgumentException");
					else if (what.equalsIgnoreCase("FromField")) it[0] = ref(qe, v, "FromField: ");
					else if (what.equalsIgnoreCase("ToField")) it[1] = ref(qe, v, "ToField: ");
					else throw new EditError("FieldLink has no property " + what + " that can be set (it has FromField, LinkOperator, ToField)");
					work = new ArrayList<>(work);
					work.set(i, it);
					links = true;
					continue;
				}
				if (top.equalsIgnoreCase("FieldLinks")) throw new EditError("FieldLinks has no property " + p.name(1) + " that can be set (it has Empty)");
				throw new EditError("TableJoin has no property " + top + " that can be set (it has EnforceJoin, FieldLinks, JoinOperator, SourceTableAlias, TargetTableAlias)");
			}
			List<String> before = snapshot(recs);
			List<QeTree.Node> out = recs;
			if (links) {
				validate(qe, work, l.fromTable, l.toTable);
				out = merge(qe, recs, work);
			}
			for (QeTree.Node n : out) {
				int[] v = values(n);
				if (join != null && v[4] != join) put(n, 4, join);
				if (enforce != null && v[5] != enforce) put(n, 5, enforce);
			}
			e.change(e.label() + ": set" + (e.json.get("values") == null ? "" : " " + String.join(", ", keys)));
			if (links) {
				List<int[]> pairs = new ArrayList<>();
				for (int[] w : work) pairs.add(new int[] {w[0], w[1]});
				st.views.put(jk, pairs);
			}
			if (!snapshot(out).equals(before)) {
				joins.set(li, out);
				write(e, qe, joins);
			}
		}

		/**
		 * Contents record 351 (under 102) lists the database's tables and links by QESession id: u16 count, s32 table
		 * ids, u16 count, s32 link ids (ascending), then the rest. The runtime reads the joins through it, so it follows
		 * the link records.
		 */
		static void sync351(Edit e, QeSession qe) throws EditError {
			try {
				Records rs = e.doc.contents(e.scope());
				for (Tslv.Record r : rs.list()) {
					if (r.tag() != 351) continue;
					byte[] b = r.body();
					int o = 0;
					int nt = QeTree.B.u16(b, o);
					o += 2 + 4 * nt;
					int nl = QeTree.B.u16(b, o);
					int end = o + 2 + 4 * nl;
					List<Integer> ls = new ArrayList<>();
					for (QeTree.Node n : qe.links()) ls.add(QeTree.B.s32(n.head(), 0));
					java.util.Collections.sort(ls);
					byte[] ids = new byte[2 + 4 * ls.size()];
					ids[0] = (byte) (ls.size() >> 8);
					ids[1] = (byte) ls.size();
					for (int i = 0; i < ls.size(); i++) QeTree.B.put32(ids, 2 + 4 * i, ls.get(i));
					r.setBody(QeTree.B.cat(java.util.Arrays.copyOf(b, o), ids, java.util.Arrays.copyOfRange(b, end, b.length)));
					rs.changed();
					return;
				}
			} catch (IOException x) {
				throw new EditError(e.label() + ": " + x.getMessage());
			}
		}

		static void remove(Edit e) throws EditError {
			Report.Link l = link(e);
			QeSession qe = session(e);
			State st = state(e, qe);
			List<List<QeTree.Node>> joins = joins(qe, e.scope());
			joins.remove(e.scope().links.indexOf(l));
			write(e, qe, joins);
			st.views.remove(key(l.fromTable, l.toTable));
			e.change(e.label() + ": removed");
		}

		static void add(Edit e) throws EditError {
			QeSession qe = session(e);
			State st = state(e, qe);
			Map<String, Object> values = e.values();
			String src = null, dst = null;
			Integer join = null, enforce = null;
			Object fl = null;
			for (Map.Entry<String, Object> x : values.entrySet()) {
				String k = x.getKey();
				if (k.equalsIgnoreCase("SourceTableAlias")) src = x.getValue() == null ? null : Val.show(x.getValue());
				else if (k.equalsIgnoreCase("TargetTableAlias")) dst = x.getValue() == null ? null : Val.show(x.getValue());
				else if (k.equalsIgnoreCase("JoinOperator")) join = joinCode(x.getValue());
				else if (k.equalsIgnoreCase("EnforceJoin")) enforce = enforceCode(x.getValue());
				else if (k.equalsIgnoreCase("FieldLinks")) fl = x.getValue();
				else throw new EditError(e.label() + ": TableJoin has no property " + k + " that can be set (it has EnforceJoin, FieldLinks, JoinOperator, SourceTableAlias, TargetTableAlias)");
			}
			if (src == null || qe.table(src) == null) throw new EditError(e.label() + ": The table \"" + src + "\" does not exist in the document.");
			if (dst == null || qe.table(dst) == null) throw new EditError(e.label() + ": The table \"" + dst + "\" does not exist in the document.");
			src = qe.table(src).alias;
			dst = qe.table(dst).alias;
			boolean self = src.equalsIgnoreCase(dst);
			if (fl == null || fl instanceof List && ((List<?>) fl).isEmpty()) {
				// no field links: the runtime lists the change and makes none (Payments.rpt, 1 chart original.rpt); a
				// table joined to itself is refused
				if (self) throw new EditError("The new table join contains no field links.");
				e.change(e.label() + ": added");
				return;
			}
			List<int[]> pairs = fieldLinks(qe, e, fl);
			validate(qe, pairs, src, dst);
			if (self) throw new EditError("Cannot link fields in the same table");
			int j = join == null ? 1 : join, en = enforce == null ? 1 : enforce;
			Report scope = e.scope();
			List<List<QeTree.Node>> joins = joins(qe, scope);
			int same = -1;
			for (int i = 0; i < scope.links.size(); i++) {
				Report.Link l = scope.links.get(i);
				if (l.fromTable.equalsIgnoreCase(src) && l.toTable.equalsIgnoreCase(dst)) same = i;
				else if (l.fromTable.equalsIgnoreCase(dst) && l.toTable.equalsIgnoreCase(src)) {
					// the other way round: only field links the base report's join has (reversed) are taken, as a change
					// of its join type and enforcement; anything else is "Invalid argument" (1 chart original.rpt,
					// Payments.rpt; a join added or given new field links in the same edit list is refused too)
					java.util.Set<String> base = st.basePairs.get(key(dst, src));
					for (int k = 0; k < pairs.size(); k++) {
						int[] p = pairs.get(k);
						int[] r = {p[1], p[0], p[2]};
						QeTree.Node have = null;
						for (QeTree.Node n : joins.get(i)) if (have == null && samePair(r, n)) have = n;
						if (have == null || base == null || !base.contains(fieldName(qe, r[0]) + "\0" + fieldName(qe, r[1]))) throw new EditError(e.label() + ": Invalid argument");
						r[2] = values(have)[3];
						pairs.set(k, r);
					}
					same = i;
				}
			}
			List<String> before = null;
			if (same >= 0) {
				// merged into the join: the field links not there yet go after its own, and every one takes the join
				// type and enforcement given (or Inner and NotEnforced)
				List<QeTree.Node> recs = joins.get(same);
				before = snapshot(recs);
				for (int[] p : pairs) {
					QeTree.Node have = null;
					for (QeTree.Node n : recs) if (have == null && samePair(p, n)) have = n;
					if (have == null) recs.add(make(qe, 0, p[0], p[1], p[2], j, en));
					else if (values(have)[3] != p[2]) put(have, 3, p[2]);
				}
				for (QeTree.Node n : recs) {
					int[] v = values(n);
					if (v[4] != j || v[5] != en) { put(n, 4, j); put(n, 5, en); }
				}
				Report.Link l = scope.links.get(same);
				st.views.remove(key(l.fromTable, l.toTable));
				if (snapshot(recs).equals(before)) {
					// the field links are there already, of the same kind: nothing changes (Payments.rpt)
					e.change(e.label() + ": added");
					return;
				}
			} else {
				List<QeTree.Node> recs = new ArrayList<>();
				for (int[] p : pairs) recs.add(make(qe, 0, p[0], p[1], p[2], j, en));
				joins.add(recs);
				st.views.remove(key(src, dst));
			}
			write(e, qe, joins);
			e.change(e.label() + ": added");
		}
	}
}
