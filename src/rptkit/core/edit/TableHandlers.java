package rptkit.core.edit;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import rptkit.core.Inspect;
import rptkit.core.formula.FormulaChecker;
import rptkit.core.Tslv;
import rptkit.core.model.QeSession;
import rptkit.core.model.QeTree;
import rptkit.core.model.Rec;
import rptkit.core.model.Report;

/**
 * Tables without the runtime: add (a table or a command, new or copied, on a given, named, copied or the first
 * table's connection), remove, Alias, DataFields (Verify Database). Learned from the oracle (see notes.txt):
 *   - a new table goes last on its connection (QESession 3 under 2), and Contents 351 lists its id after the others;
 *   - a connection equal to one of the same report (driver, server and database) is joined, else a new one is made
 *     as the runtime builds it (QeSession.newDs);
 *   - the runtime numbers the session's records afresh on save, so every edit here numbers them again and the field
 *     block's 115s and 351 follow.
 */
public final class TableHandlers {
	private TableHandlers() {}

	public static void register(Registry r) {
		r.verb("add", "table", TableHandlers::add);
		r.verb("remove", "table", TableHandlers::remove);
	}

	/** FieldValueType names in their order (the index is the value type), and the SDK's. */
	static final String[] TYPES = {"xsd:byte", "xsd:unsignedByte", "xsd:short", "xsd:unsignedShort", "xsd:long", "xsd:unsignedLong", "xsd:decimal", "currency", "xsd:boolean", "xsd:date", "xsd:time", "xsd:string", "transientMemo", "persistentMemo", "blob", "xsd:dateTime", "bitmap", "icon", "picture", "ole", "chart", "sameAsInputField", "unknown"};
	static final String[] SDK = {"int8sField", "int8uField", "int16sField", "int16uField", "int32sField", "int32uField", "numberField", "currencyField", "booleanField", "dateField", "timeField", "stringField", "transientMemoField", "persistentMemoField", "blobField", "dateTimeField", "bitmapField", "iconField", "pictureField", "oleField", "chartField", "sameAsInputField", "unknownField"};
	/** A type's fixed length (0: given). */
	static final int[] LENGTHS = {1, 1, 2, 2, 4, 4, 8, 8, 1, 4, 8, 0, 0, 0, 0, 14};

	static int typeCode(Object v) throws EditError {
		String s = v == null ? "null" : Val.show(v);
		for (int i = 0; i < TYPES.length; i++) if (TYPES[i].equalsIgnoreCase(s) || SDK[i].equalsIgnoreCase(s)) return i;
		throw new EditError(s + " is not a FieldValueType (" + String.join(", ", TYPES) + ")");
	}

	/** A field as given: name, and type, length, description, Unicode when given (null otherwise). */
	static final class FieldSpec {
		String name, desc;
		Integer type, length;
		Boolean unicode;
	}

	static final String FIELDS_HINT = "{\"Name\": ..., \"Type\": ..., \"Length\": ...}";

	@SuppressWarnings("unchecked")
	static List<FieldSpec> fields(Object v) throws EditError {
		if (!(v instanceof List) || ((List<?>) v).isEmpty()) throw new EditError("DataFields is a list of fields: " + FIELDS_HINT);
		List<FieldSpec> out = new ArrayList<>();
		java.util.Set<String> seen = new java.util.HashSet<>();
		for (Object o : (List<Object>) v) {
			FieldSpec f = new FieldSpec();
			if (o instanceof String) f.name = (String) o;
			else if (o instanceof Map) {
				Map<String, Object> m = (Map<String, Object>) o;
				for (Map.Entry<String, Object> x : m.entrySet()) {
					String k = x.getKey();
					Object w = x.getValue();
					if (k.equalsIgnoreCase("Name")) f.name = w == null ? null : Val.show(w);
					else if (k.equalsIgnoreCase("Type")) f.type = typeCode(w);
					else if (k.equalsIgnoreCase("Length")) f.length = Val.integer(new Path("Length"), w);
					else if (k.equalsIgnoreCase("Description")) f.desc = w == null ? null : Val.show(w);
					else if (k.equalsIgnoreCase("Unicode")) f.unicode = Val.bool(new Path("Unicode"), w);
					else throw new EditError("DataFields is a list of fields: " + FIELDS_HINT);
				}
			} else throw new EditError("DataFields is a list of fields: " + FIELDS_HINT);
			if (f.name == null || f.name.isEmpty()) throw new EditError("DataFields is a list of fields: " + FIELDS_HINT);
			if (f.name.indexOf('{') >= 0 || f.name.indexOf('}') >= 0) throw new EditError("field " + f.name + ": a field's name has no braces");
			if (f.length != null && f.length <= 0) throw new EditError("a Length is a number of bytes above 0, not " + f.length);
			if (!seen.add(f.name.toLowerCase(Locale.ROOT))) throw new EditError("field " + f.name + " is given twice");
			if (f.type != null) {
				int t = f.type;
				if (t == 12 || t > 15) throw new EditError("a database field's Type is xsd:string, a number type (xsd:long, xsd:decimal, currency, ...), xsd:boolean, xsd:date, xsd:time, xsd:dateTime, persistentMemo or blob, not " + TYPES[t]);
				if ((t == 11 || t == 13 || t == 14) && f.length == null) throw new EditError("field " + f.name + " needs a Length (as inspect shows it: a string's is in bytes, with room for the end)");
			}
			out.add(f);
		}
		return out;
	}

	static final String TYPE_HINT = "(xsd:string, xsd:long, xsd:decimal, currency, xsd:boolean, xsd:date, xsd:dateTime, ...)";

	/** A field record from a spec, on the record of a field of that name when there is one. */
	static QeTree.Node fieldNode(FieldSpec f, QeTree.Node have) throws EditError {
		if (have == null) {
			if (f.type == null) throw new EditError("field " + f.name + " needs a Type " + TYPE_HINT);
			int t = f.type;
			int len = f.length != null ? f.length : LENGTHS[t];
			return QeSession.newField(0, f.name, f.desc, t, len, Boolean.TRUE.equals(f.unicode) ? 2 : 0);
		}
		QeTree.Node n = have.copy();
		byte[] b = n.head().clone();
		QeTree.Cur c = new QeTree.Cur(b, 4);
		c.skipStr();
		int dAt = c.p;
		c.skipStr();
		int tAt = c.p;
		int oldType = QeTree.B.s32(b, tAt);
		if (f.type != null && f.type != oldType && !(f.type == 6 && oldType == 16)) {
			QeTree.B.put32(b, tAt, f.type);
			QeTree.B.put32(b, tAt + 4, f.length != null ? f.length : LENGTHS[f.type]);
			QeTree.B.put32(b, tAt + 12, 0);
		} else if (f.length != null) QeTree.B.put32(b, tAt + 4, f.length);
		if (f.unicode != null) QeTree.B.put32(b, tAt + 8, f.unicode ? 2 : 0);
		if (f.desc != null) b = QeTree.B.cat(java.util.Arrays.copyOf(b, dAt), QeTree.str(f.desc), java.util.Arrays.copyOfRange(b, tAt, b.length));
		n.setHead(b);
		return n;
	}

	/** The removed field a table link joins on. */
	static QeTree.Node qeField(List<QeTree.Node> fields, QeTree.Node link, java.util.Set<Integer> gone) {
		byte[] h = link.head();
		int id = gone.contains(QeTree.B.s32(h, 4)) ? QeTree.B.s32(h, 4) : QeTree.B.s32(h, 8);
		for (QeTree.Node f : fields) if (QeTree.B.s32(f.head(), 0) == id) return f;
		return fields.get(0);
	}

	static String fieldName(QeTree.Node f) { return new QeTree.Cur(f.head(), 4).str(); }

	// ---- add ----------------------------------------------------------------------------------------------

	static final String TABLE_KEYS = DataHandlers.TABLE_KEYS, COMMAND_KEYS = DataHandlers.COMMAND_KEYS;

	/** The number the next new connection's "Connection Name" takes: the report's connections, then one per add. */
	static int connectionNumber(Doc doc) throws EditError {
		Object o = doc.state.get("connections");
		int n;
		if (o == null) {
			java.util.Set<String> keys = new java.util.HashSet<>();
			List<Report> scopes = new ArrayList<>();
			scopes.add(doc.model);
			scopes.addAll(doc.model.subreports);
			for (Report s : scopes) for (Report.Table t : s.tables) keys.add(Inspect.connKey(t));
			n = keys.size();
		} else n = (Integer) o;
		doc.state.put("connections", n + 1);
		return n;
	}

	static QeSession session(Edit e, Report scope) throws EditError {
		try {
			return QeSession.open(e.doc.src.codec, scope);
		} catch (IOException x) {
			throw new EditError(x.getMessage());
		}
	}

	/** A table named as "table:<alias>" or "subreport:<Name>/table:<alias>": {scope, table}. */
	static Object[] named(Edit e, Object v) throws EditError {
		String s = v == null ? "" : Val.show(v);
		Report scope = e.scope();
		String rest = s;
		if (s.regionMatches(true, 0, "subreport:", 0, 10)) {
			int slash = s.indexOf('/');
			String sub = slash < 0 ? s.substring(10) : s.substring(10, slash);
			scope = e.doc.scope(sub);
			if (scope == null) {
				List<String> names = new ArrayList<>();
				for (Report r : e.doc.model.subreports) names.add(r.name);
				throw new EditError("no subreport " + sub + " (there are: " + String.join(", ", names) + ")");
			}
			rest = slash < 0 ? "" : s.substring(slash + 1);
		}
		String alias = rest.regionMatches(true, 0, "table:", 0, 6) ? rest.substring(6) : rest;
		for (Report.Table t : scope.tables) if (t.alias.equalsIgnoreCase(alias)) return new Object[] {scope, t};
		throw new EditError("no table " + alias);
	}

	static boolean same(Report a, Report b) { return (a.storage == null ? "" : a.storage).equals(b.storage == null ? "" : b.storage); }

	/** The connection of a session equal to the given one (see QeSession.connKey), or null. */
	static QeSession.Ds equal(QeSession qe, String key) {
		if (qe == null) return null;
		for (QeSession.Ds d : qe.sources) if (qe.key(d).equals(key)) return d;
		return null;
	}

	@SuppressWarnings("unchecked")
	static void add(Edit e) throws EditError {
		Report scope = e.scope();
		String alias = e.name;
		for (Report.Table t : scope.tables) if (t.alias.equalsIgnoreCase(alias)) throw new EditError(e.label() + ": there is already a table " + t.alias);
		if (alias.indexOf('.') >= 0 || alias.indexOf('{') >= 0 || alias.indexOf('}') >= 0) throw new EditError(e.label() + ": a table's alias is a name without dots or braces");
		Object kindO = e.json.get("kind"), copyO = e.json.get("copy"), connO = e.json.get("connection");
		Map<String, Object> values = e.values();
		Object[] copy = copyO == null ? null : named(e, copyO);
		Report.Table src = copy == null ? null : (Report.Table) copy[1];
		boolean cmd, proc;
		if (kindO == null) { cmd = src != null && src.kind == 7; proc = src != null && src.kind == 5; }
		else {
			String k = Val.show(kindO);
			cmd = k.equalsIgnoreCase("command");
			proc = k.equalsIgnoreCase("procedure");
			if (!cmd && !proc && !k.equalsIgnoreCase("table")) throw new EditError("kind is table, command or procedure, not " + k);
			if (src != null && (cmd != (src.kind == 7) || proc != (src.kind == 5))) throw new EditError("a copy is of the kind of table it copies: leave kind out");
		}
		String name = null, qualified = null, text = null;
		Object dataFields = null, conn = null, params = null;
		boolean hasConn = false;
		for (Map.Entry<String, Object> x : values.entrySet()) {
			String k = x.getKey();
			Object v = x.getValue();
			if (k.equalsIgnoreCase("Name")) name = v == null ? null : Val.show(v);
			else if (k.equalsIgnoreCase("QualifiedName")) qualified = v == null ? null : Val.show(v);
			else if (k.equalsIgnoreCase("DataFields")) dataFields = v;
			else if (k.equalsIgnoreCase("ConnectionInfo")) { conn = v; hasConn = true; }
			else if (k.equalsIgnoreCase("CommandText") && cmd) text = v == null ? null : Val.show(v);
			else if (k.equalsIgnoreCase("Parameters") && proc) params = v;
			else if (k.equalsIgnoreCase("Description") || k.equalsIgnoreCase("Alias")) continue;
			else throw new EditError((cmd ? "CommandTable" : proc ? "Procedure" : "Table") + " has no property " + k + " that can be set (it has " + (cmd ? COMMAND_KEYS : proc ? ProcedureParts.KEYS : TABLE_KEYS) + ")");
		}
		if (params != null && src != null) throw new EditError("a copy keeps the procedure's parameters: set Parameters on it in an edit after the copy");
		List<ProcedureParts.Spec> pspecs = new ArrayList<>();
		if (params != null) {
			pspecs = ProcedureParts.specs(params);
			for (ProcedureParts.Spec s : pspecs) if (s.type == null) throw new EditError("parameter " + s.name + " needs a Type (xsd:string, xsd:long, xsd:decimal, currency, xsd:boolean, xsd:date, xsd:dateTime, ...)");
		}
		if (cmd && src == null && (text == null || text.trim().isEmpty())) throw new EditError("a command needs CommandText, its SQL");
		if (src != null && src.kind == 7 && !same((Report) copy[0], scope)) {
			QeSession sq = session(e, (Report) copy[0]);
			QeSession.Table st = sq == null ? null : sq.table(src.alias);
			if (st != null && !st.node.kids(7).isEmpty()) throw new EditError("a command with parameters is copied only within its own report (main report or subreport)");
		}
		List<FieldSpec> specs = null;
		if (dataFields != null) specs = fields(dataFields);
		else if (src == null) throw new EditError("a new table needs DataFields, its fields: [" + FIELDS_HINT + ", ...]");
		// the connection: the one named, values.ConnectionInfo, the copied table's, or the first table's
		Map<String, Object> attrs = null;
		String user = null;
		Object[] from = null;
		if (connO != null) from = named(e, connO);
		else if (hasConn) {
			if (!(conn instanceof Map)) throw new EditError("ConnectionInfo.Attributes needs Database DLL (crdb_odbc.dll, crdb_ado.dll, crdb_jdbc.dll, ...), with Server Type, Server Name and the logon properties, as inspect shows them on a table that uses that kind of connection");
			for (Map.Entry<String, Object> x : ((Map<String, Object>) conn).entrySet()) {
				if (x.getKey().equalsIgnoreCase("UserName")) user = x.getValue() == null ? null : Val.show(x.getValue());
				else if (x.getKey().equalsIgnoreCase("Attributes") && x.getValue() instanceof Map) attrs = new LinkedHashMap<>((Map<String, Object>) x.getValue());
				else throw new EditError("ConnectionInfo has UserName and Attributes, not " + x.getKey());
			}
			boolean dll = false;
			if (attrs != null) for (String k : attrs.keySet()) if (k.equalsIgnoreCase("Database DLL")) dll = true;
			if (!dll) throw new EditError("ConnectionInfo.Attributes needs Database DLL (crdb_odbc.dll, crdb_ado.dll, crdb_jdbc.dll, ...), with Server Type, Server Name and the logon properties, as inspect shows them on a table that uses that kind of connection");
		} else if (copy != null) from = copy;
		else if (!scope.tables.isEmpty()) from = new Object[] {scope, scope.tables.get(0)};
		else throw new EditError("the report has no table to take the connection from: give ConnectionInfo, or \"connection\": \"table:<alias>\"");
		int connNo = connectionNumber(e.doc);
		QeSession qe = session(e, scope);
		if (qe == null) throw new EditError("the report has no QESession");
		QeSession.Ds ds = null;
		if (from != null) {
			Report fs = (Report) from[0];
			Report.Table ft = (Report.Table) from[1];
			if (same(fs, scope)) ds = qe.dsOf(qe.table(ft.alias));
			else {
				// a table of another report: its connection as inspect shows it, and "database"
				attrs = new LinkedHashMap<>(Inspect.attributes(ft, Inspect.serverName(e.doc.model, ft)));
				String db = Inspect.databaseName(ft);
				attrs.put("database", db == null ? "" : db);
				user = Inspect.userName(e.doc.model, ft);
			}
		}
		boolean joined = ds != null;
		if (ds == null) {
			ds = equal(qe, QeSession.connKey((String) attrsGet(attrs, "Database DLL"), QeSession.serverOf(attrs), attrs));
			if (ds == null) {
				ds = QeSession.newDs(attrs, user, connNo);
				qe.addDs(ds);
			} else joined = true;
		}
		// the table record
		QeSession.Table t;
		if (src != null) {
			QeSession sq = session(e, (Report) copy[0]);
			QeSession.Table st = sq.table(src.alias);
			t = QeSession.copyTable(st, alias);
			t.id = 0;
			if (specs != null) {
				List<QeTree.Node> have = st.node.kids(4);
				List<QeTree.Node> fs = new ArrayList<>();
				for (FieldSpec f : specs) {
					QeTree.Node h = null;
					for (QeTree.Node n : have) if (fieldName(n).equalsIgnoreCase(f.name)) h = n;
					fs.add(fieldNode(f, h == null ? null : QeSession.field7(h)));
				}
				t.setFields(fs);
			}
			if (name != null) t.name = name;
			if (qualified != null) setQualified(t, qualified);
			// qualifiers only for a qualified name that ends in the name (oracle: copy named Other keeps the qualified
			// name and loses its qualifiers)
			String[] qp = t.qualified == null ? new String[0] : t.qualified.split("\\.", -1);
			if (qp.length == 0 || !qp[qp.length - 1].equals(t.name)) t.qualifiers.clear();
			if (text != null) t.setCommandText(text);
			for (QeTree.Node f : t.node.kids(4)) zeroId(f);
			for (QeTree.Node f : t.node.kids(7)) zeroId(f);
			if (proc) for (QeTree.Node p : t.node.kids(7)) {
				Object[] r = ProcedureParts.read(p);
				if ((Boolean) r[4]) continue;
				ProcedureParts.Spec s = new ProcedureParts.Spec();
				s.name = (String) r[0];
				s.type = (Integer) r[1];
				pspecs.add(s);
			}
		} else if (proc) {
			List<QeTree.Node> fs = new ArrayList<>();
			for (FieldSpec f : specs) fs.add(fieldNode(f, null));
			String nm = procName(name != null ? name : alias);
			String q = qualified != null ? procName(qualified) : nm;
			List<String> quals = new ArrayList<>();
			String[] parts = q.split("\\.", -1);
			if (parts[parts.length - 1].equals(nm)) for (int i = 0; i < parts.length - 1; i++) quals.add(parts[i]);
			List<QeTree.Node> ps = new ArrayList<>();
			ps.add(QeSession.newProcParam(0, ProcedureParts.RETURN, true, 4, 4, false));
			for (ProcedureParts.Spec s : pspecs) ps.add(ProcedureParts.node(s, null));
			t = QeSession.newProcedure(0, nm, q, quals, alias, fs, ps);
		} else {
			List<QeTree.Node> fs = new ArrayList<>();
			for (FieldSpec f : specs) fs.add(fieldNode(f, null));
			String nm = cmd ? "Command" : name != null ? name : alias;
			String q = cmd ? "Command" : qualified != null ? qualified : nm;
			List<String> quals = new ArrayList<>();
			if (!cmd) {
				// the qualifiers are the parts before the name; a qualified name that does not end in the name has none
				// (oracle: alias Shop, QualifiedName Shop.dbo.Orders)
				String[] parts = q.split("\\.", -1);
				if (parts[parts.length - 1].equals(nm)) for (int i = 0; i < parts.length - 1; i++) quals.add(parts[i]);
			}
			t = QeSession.newTable(0, nm, q, quals, cmd, alias, fs, text == null ? "" : text);
		}
		ds.tables.add(t);
		// a connection shared with other reports (subreports) gets its logon written afresh in each of them (oracle:
		// 4 invoice); one of a single report only takes the user given (1 chart, Activity)
		if (joined) {
			String key = qe.key(ds);
			String u = hasConn ? (user == null ? "" : user) : null;
			List<Report> scopes = new ArrayList<>();
			scopes.add(e.doc.model);
			scopes.addAll(e.doc.model.subreports);
			List<QeSession> on = new ArrayList<>();
			for (Report s : scopes) {
				QeSession q = same(s, scope) ? qe : session(e, s);
				if (q == null) continue;
				for (QeSession.Ds d : q.sources) if (q.key(d).equals(key)) { on.add(q); break; }
			}
			for (QeSession q : on) {
				for (QeSession.Ds d : q.sources) {
					if (!q.key(d).equals(key)) continue;
					if (on.size() > 1) QeSession.freshLogon(d, u);
					else if (u != null) QeSession.setUser(d, u);
				}
				if (q != qe) q.commit();
			}
		}
		commit(e, scope, qe);
		if (proc) {
			// a parameter of the same name another table of the report has is shared, so a copy within its own report adds none
			List<String> added = ProcedureParts.addReportParameters(e, e.scope(), pspecs, e.label());
			if (!added.isEmpty()) e.change(e.label() + ": parameter" + (added.size() > 1 ? "s " : " ") + String.join(", ", added) + " added");
		}
		e.change(e.label() + ": added");
	}

	/** A procedure's name as the database gives it, with its number (";1"). */
	static String procName(String n) { return n.indexOf(';') >= 0 ? n : n + ";1"; }

	static Object attrsGet(Map<String, Object> m, String k) {
		if (m == null) return null;
		for (Map.Entry<String, Object> x : m.entrySet()) if (x.getKey().equalsIgnoreCase(k)) return x.getValue() == null ? null : Val.show(x.getValue());
		return null;
	}

	static void zeroId(QeTree.Node f) {
		byte[] b = f.head().clone();
		QeTree.B.put32(b, 0, 0);
		f.setHead(b);
	}

	static void setQualified(QeSession.Table t, String q) {
		t.qualified = q;
		t.qualifiers.clear();
		String[] parts = q.split("\\.", -1);
		for (int i = 0; i < parts.length - 1; i++) t.qualifiers.add(parts[i]);
	}

	// ---- writing the session back ---------------------------------------------------------------------------

	/**
	 * Gives the new records their ids (the links numbered after them), makes Contents 351 list the tables (the ones it
	 * listed that are still there, then the new ones) and the links, and writes the session.
	 */
	static void commit(Edit e, Report scope, QeSession qe) throws EditError {
		Map<Integer, Integer> map = qe.renumber();
		try {
			Records rs = e.doc.contents(scope);
			for (Tslv.Record r : rs.list()) {
				if (r.tag() != 351) continue;
				byte[] b = r.body();
				int o = 0;
				int nt = QeTree.B.u16(b, o);
				List<Integer> ts = new ArrayList<>();
				for (int i = 0; i < nt; i++) {
					int m = map.getOrDefault(QeTree.B.s32(b, 2 + 4 * i), QeTree.B.s32(b, 2 + 4 * i));
					if (!ts.contains(m)) ts.add(m);
				}
				o += 2 + 4 * nt;
				java.util.Set<Integer> now = new java.util.HashSet<>();
				for (QeSession.Table t : qe.tables()) now.add(t.id);
				ts.removeIf(x -> !now.contains(x));
				for (QeSession.Table t : qe.tables()) if (!ts.contains(t.id)) ts.add(t.id);
				int nl = QeTree.B.u16(b, o);
				int end = o + 2 + 4 * nl;
				List<Integer> ls = new ArrayList<>();
				for (QeTree.Node n : qe.links()) ls.add(QeTree.B.s32(n.head(), 0));
				java.util.Collections.sort(ls);
				byte[] ids = new byte[4 + 4 * ts.size() + 4 * ls.size()];
				int p = 0;
				ids[p++] = (byte) (ts.size() >> 8);
				ids[p++] = (byte) ts.size();
				for (int x : ts) { QeTree.B.put32(ids, p, x); p += 4; }
				ids[p++] = (byte) (ls.size() >> 8);
				ids[p++] = (byte) ls.size();
				for (int x : ls) { QeTree.B.put32(ids, p, x); p += 4; }
				r.setBody(QeTree.B.cat(ids, java.util.Arrays.copyOfRange(b, end, b.length)));
				rs.changed();
				break;
			}
			// the field block's 115s name their fields by id
			if (scope.fieldBlock != null) for (Rec k : scope.fieldBlock.kids) {
				if (k.tag != 115) continue;
				Layered l = new Layered(k.src);
				byte[] own = l.own(0).clone();
				int was = QeTree.B.s32(own, 0);
				Integer m = map.get(was);
				if (m == null || m == was) continue;
				QeTree.B.put32(own, 0, m);
				l.setOwn(0, own);
				l.commit();
				rs.changed();
			}
		} catch (IOException x) {
			throw new EditError(x.getMessage());
		}
		qe.commit();
	}

	// ---- Alias ----------------------------------------------------------------------------------------------

	/**
	 * Renames a table in its report: the session's alias, and every "Alias.Field" that names one of its fields (formula
	 * texts and dependencies, field objects, summaries and their names, sorts, groups, the DataSourceManager). The
	 * runtime then reads the records again, so the saved data goes (oracle: 4 invoice, "Database connectivity is
	 * unsupported.").
	 */
	static void alias(Edit e, Report.Table t, Object v) throws EditError {
		String nu = v == null ? "" : Val.show(v);
		Report scope = e.scope();
		String old = t.alias;
		if (nu.equals(old)) { e.change(e.label("table", t.alias) + ": set Alias"); return; }
		if (nu.trim().isEmpty()) throw new EditError(e.label("table", t.alias) + ": Alias cannot be empty");
		// the runtime takes an alias of letters, digits and underscores that no table has, itself in another case
		// included (oracle: "A.B", "My Inv", "Inv{x}", "electric_invoicing" refused; "123", "Électrique" taken)
		if (!validAlias(nu)) throw new EditError(e.label("table", t.alias) + ": The table alias is not valid.");
		for (Report.Table x : scope.tables) if (x.alias.equalsIgnoreCase(nu)) throw new EditError(e.label("table", t.alias) + ": The table alias is not valid.");
		boolean read = readsAny(scope, old);
		QeSession qe = session(e, scope);
		QeSession.Table qt = qe.table(old);
		read |= joined(qe, qt);
		qt.alias = nu;
		qe.commit();
		java.util.regex.Pattern p = java.util.regex.Pattern.compile("\\{" + java.util.regex.Pattern.quote(old) + "\\.", java.util.regex.Pattern.CASE_INSENSITIVE);
		String rep = java.util.regex.Matcher.quoteReplacement("{" + nu + ".");
		java.util.Set<Tslv.Record> rewritten = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
		try {
			for (Tslv.Record r : e.doc.contents(scope).list()) {
				if (r.tag() != 119) continue;
				Layered l = new Layered(r);
				int l118 = l.level(118);
				if (l118 < 0) continue;
				byte[] own = l.own(l118);
				int n = Bytes.u16(own, 0), q = 2;
				List<Object[]> deps = new ArrayList<>();
				boolean ch = false;
				for (int i = 0; i < n; i++) {
					String dn = Bytes.str(own, q);
					int sz = Bytes.strSize(own, q);
					int kind = Bytes.u8(own, q + sz), idx = Bytes.u16(own, q + sz + 1);
					String r2 = renamed(dn, kind, old, nu);
					if (r2 != null) { dn = r2; ch = true; }
					deps.add(new Object[] {dn, kind, idx});
					q += sz + 3;
				}
				String text = Bytes.str(own, q);
				q += Bytes.strSize(own, q);
				byte[] opt = java.util.Arrays.copyOfRange(own, q, own.length);
				String t2 = text == null ? null : p.matcher(text).replaceAll(rep);
				if (!ch && (t2 == null || t2.equals(text))) continue;
				l.setOwn(l118, FormulaHandlers.ownWith(deps, t2, opt));
				int l113 = l.level(113);
				if (l113 >= 0 && Bytes.u8(l.own(l113), Bytes.strSize(l.own(l113), 0)) == 11 && (Fx.options(own)[0] & 0xff) == 0) l.setOwn(l113, Fx.type113(l.own(l113), 11, 255, 131070));
				l.commit();
				if (t2 != null && !t2.equals(text)) rewritten.add(r);
			}
			List<Tslv.Stream> ss = Refs.streams(e.doc, scope);
			Refs.each(ss, (tag, own) -> tag == 118 ? null : renameRefs(own, old, nu, tag == 113));
			// the runtime compiles a renamed formula again: the dependencies a fresh compile finds that the formula
			// lacks join it (a summary's field just before the summary), and its flags are the compile's (oracle: 4
			// invoice, "Max of EI.MeterReading" gains "EI.MeterReading" and the print-time flag); the order and the
			// other option bytes stay (oracle: 4 invoice's Usage subreport, arrowDisp)
			FormulaHandlers.reload(e);
			// only the formulas the report uses (oracle: Documents_HANA, alias Header: an unused formula gains nothing)
			java.util.Set<String> usedF = FormulaHandlers.usedFormulas(e, e.scope());
			for (Report.Formula g : new ArrayList<>(e.scope().userFormulas())) {
				if (!rewritten.contains(g.rec.src) || !usedF.contains(g.name.toLowerCase(Locale.ROOT))) continue;
				Fx.Compiled c = Fx.compile(e.scope(), g.text, g.basic, FormulaChecker.Context.FORMULA);
				if (!c.ok) continue;
				Layered l = new Layered(g.rec.src);
				int l118 = l.level(118);
				byte[] own = l.own(l118);
				int n = Bytes.u16(own, 0), q = 2;
				List<Object[]> deps = new ArrayList<>();
				java.util.Set<String> have = new java.util.HashSet<>();
				for (int i = 0; i < n; i++) {
					String dn = Bytes.str(own, q);
					int sz = Bytes.strSize(own, q);
					deps.add(new Object[] {dn, Bytes.u8(own, q + sz), Bytes.u16(own, q + sz + 1)});
					have.add(String.valueOf(dn).toLowerCase(Locale.ROOT));
					q += sz + 3;
				}
				String text = Bytes.str(own, q);
				q += Bytes.strSize(own, q);
				byte[] opt = java.util.Arrays.copyOfRange(own, q, own.length);
				boolean ch = false;
				for (Object[] d : c.deps) {
					String dn = String.valueOf(d[0]);
					if (have.contains(dn.toLowerCase(Locale.ROOT))) continue;

					int at = deps.size();
					if ((int) d[1] == 0) for (int i = 0; i < deps.size(); i++) {
						String x = String.valueOf(deps.get(i)[0]);
						if ((int) deps.get(i)[1] == 2 && x.toLowerCase(Locale.ROOT).endsWith(" of " + dn.toLowerCase(Locale.ROOT))) { at = i; break; }
					}
					deps.add(at, d);
					have.add(dn.toLowerCase(Locale.ROOT));
					ch = true;
				}
				for (int i : new int[] {3, 5, 7, 9}) if (opt.length > i && c.flags[i] != 0 && opt[i] == 0) { opt[i] = c.flags[i]; ch = true; }
				if (!ch) continue;
				l.setOwn(l118, FormulaHandlers.ownWith(deps, text, opt));
				l.commit();
			}
			FormulaHandlers.reload(e);
		} catch (IOException x) {
			throw new EditError(x.getMessage());
		}
		// the saved data goes only when it holds fields of the table or a join links it (oracle: ox1, Payments, read by
		// nothing and not joined: kept; 1 chart, SalesOrderDetail, joined: dropped)
		if (read) dropData(e, "Database connectivity is unsupported.");
		e.change(e.label("table", old) + ": set Alias");
	}

	static boolean validAlias(String a) {
		for (int i = 0; i < a.length(); i++) {
			char c = a.charAt(i);
			if (!(Character.isLetterOrDigit(c) || c == '_')) return false;
		}
		return !a.isEmpty();
	}

	/** A reference's new name after the table's rename ("Old.F" kind 0, "Sum of Old.F" kind 2), or null. */
	static String renamed(String s, int kind, String old, String nu) {
		if (s == null) return null;
		if (kind == 0 && s.regionMatches(true, 0, old + ".", 0, old.length() + 1)) return nu + s.substring(old.length());
		if (kind == 2) {
			int at = s.indexOf(" of ");
			if (at > 0 && s.regionMatches(true, at + 4, old + ".", 0, old.length() + 1)) return s.substring(0, at + 4) + nu + s.substring(at + 4 + old.length());
		}
		return null;
	}

	static byte[] renameRefs(byte[] own, String old, String nu, boolean def113) {
		List<int[]> at = Refs.names(own);
		byte[] b = own;
		for (int i = at.size() - 1; i >= 0; i--) {
			int q = at.get(i)[0], n = at.get(i)[1];
			if (q + 4 + n > b.length) continue;
			String s = Refs.text(b, q, n);
			String r = null;
			if (def113 && i == 0 && q == 0) r = renamed(s, 2, old, nu);
			else if (Refs.isRef(b, q, n, 0, -1)) r = renamed(s, 0, old, nu);
			else if (Refs.isRef(b, q, n, 2, -1)) r = renamed(s, 2, old, nu);
			if (r == null) continue;
			b = Bytes.splice(b, q, 4 + n, Bytes.str(r));
		}
		return b == own ? null : b;
	}

	// ---- DataFields ------------------------------------------------------------------------------------------

	/** A type and length as inspect shows them. */
	static String typeText(int qeType, int len) {
		int vt = Inspect.qeType(qeType);
		int shown;
		switch (vt) {
		case 6: case 7: shown = 8; break;
		case 8: shown = 1; break;
		case 9: shown = 4; break;
		case 10: shown = 8; break;
		case 12: case 13: shown = 131070; break;
		case 15: shown = 14; break;
		default: shown = len;
		}
		return Inspect.valueType(vt) + " " + shown;
	}

	/** {type, length} of a field record. */
	static int[] typeOf(QeTree.Node f) {
		QeTree.Cur c = new QeTree.Cur(f.head(), 4);
		c.skipStr();
		c.skipStr();
		return new int[] {c.s32(), c.s32()};
	}

	/**
	 * Verify Database: the table's fields become the list given. A field it has keeps its record (a Type or Length
	 * given changes it; its Description and Unicode stay, as the runtime leaves them: "fields unchanged"); a new one
	 * is made; one left out is removed with what shows it. The change line lists, in the list's order, the fields
	 * changed and added, then the ones removed, then "order changed" (oracle: 4 invoice).
	 */
	static void dataFields(Edit e, Report.Table t, Object v) throws EditError {
		Report scope = e.scope();
		String lbl = e.label("table", t.alias);
		List<FieldSpec> specs = fields(v);
		QeSession qe = session(e, scope);
		QeSession.Table qt = qe.table(t.alias);
		List<QeTree.Node> old = qt.node.kids(4);
		Map<String, QeTree.Node> byName = new LinkedHashMap<>();
		for (QeTree.Node f : old) byName.put(fieldName(f).toLowerCase(Locale.ROOT), f);
		List<QeTree.Node> nu = new ArrayList<>();
		List<String> parts = new ArrayList<>(), keptOrder = new ArrayList<>();
		Map<String, int[]> retyped = new LinkedHashMap<>(); // field name -> {type, length}
		List<String> retypedKind = new ArrayList<>(); // the ones whose value type changes
		java.util.Set<String> given = new java.util.HashSet<>();
		for (FieldSpec f : specs) {
			String k = f.name.toLowerCase(Locale.ROOT);
			given.add(k);
			QeTree.Node h = byName.get(k);
			if (h == null) {
				nu.add(fieldNode(f, null));
				parts.add("added " + f.name);
				continue;
			}
			keptOrder.add(k);
			FieldSpec g = new FieldSpec();
			g.name = f.name;
			g.type = f.type;
			g.length = f.length;
			QeTree.Node n = fieldNode(g, h);
			int[] a = typeOf(h), b = typeOf(n);
			String ta = typeText(a[0], a[1]), tb = typeText(b[0], b[1]);
			if (!ta.equals(tb)) parts.add(fieldName(h) + " " + ta + " -> " + tb);
			if (Inspect.qeType(a[0]) != Inspect.qeType(b[0]) || a[1] != b[1]) retyped.put(fieldName(h), b);
			// a date where a date-time was still fits a formula's saved value (oracle: cec_ic_tree, ServiceContracts,
			// StartDate xsd:dateTime -> xsd:date kept the saved data)
			if (Inspect.qeType(a[0]) != Inspect.qeType(b[0]) && !dateKinds(Inspect.qeType(a[0]), Inspect.qeType(b[0]))) retypedKind.add(fieldName(h));
			nu.add(Inspect.qeType(a[0]) != Inspect.qeType(b[0]) || a[1] != b[1] ? n : h);
		}
		List<String> removed = new ArrayList<>(), origKept = new ArrayList<>();
		for (QeTree.Node f : old) {
			String k = fieldName(f).toLowerCase(Locale.ROOT);
			if (!given.contains(k)) { removed.add(fieldName(f)); parts.add("removed " + fieldName(f)); }
			else origKept.add(k);
		}
		if (!origKept.equals(keptOrder)) parts.add("order changed");
		// a removed field a table link joins on: left to the runtime (oracle: 1 chart original, SalesOrderID: its save
		// fails; c1, Usage2, CustomerID: the subreport is lost from the file it writes)
		java.util.Set<Integer> gone = new java.util.HashSet<>();
		for (QeTree.Node f : old) if (!given.contains(fieldName(f).toLowerCase(Locale.ROOT))) gone.add(QeTree.B.s32(f.head(), 0));
		for (QeTree.Node l : qe.links()) {
			byte[] h = l.head();
			if (gone.contains(QeTree.B.s32(h, 4)) || gone.contains(QeTree.B.s32(h, 8))) {
				throw runtime(e, "it removes field " + fieldName(qeField(old, l, gone)) + ", which a table link joins on");
			}
		}
		// what shows a removed field goes with it; the formulas that use one are compiled again
		Dropped d = dropFields(e, scope, t.alias, removed, lbl + ": the fields removed also removed", false);
		// a field the report reads with a new type: its 115 follows
		boolean readRetyped = false;
		if (!retyped.isEmpty()) readRetyped = retype115(e, scope, t.alias, retyped);
		qe = session(e, scope);
		qt = qe.table(t.alias);
		qt.setFields(nu);
		commit(e, scope, qe);
		FormulaHandlers.reload(e);
		java.util.Set<String> refs = new java.util.HashSet<>();
		for (String r : removed) refs.add((t.alias + "." + r).toLowerCase(Locale.ROOT));
		for (String r : retyped.keySet()) refs.add((t.alias + "." + r).toLowerCase(Locale.ROOT));
		// in a subreport a new length alone keeps the saved data; a new type does not when a formula uses the field
		// (its saved value no longer fits: oracle m6b ServiceCalls, subject 510 -> 520 kept, CallStatus -> long dropped)
		if (readRetyped && !e.scopePrefix.isEmpty()) {
			boolean used = false;
			for (String r : retypedKind) for (Report.Formula f : scope.userFormulas())
				if (f.text != null && f.text.toLowerCase(Locale.ROOT).contains("{" + (t.alias + "." + r).toLowerCase(Locale.ROOT) + "}")) used = true;
			readRetyped = used;
		}
		if (readRetyped) dropData(e, "Database connectivity is unsupported.");
		recompile(e, lbl, refs, !retyped.isEmpty(), d);
		java.util.Set<String> gone2 = new java.util.HashSet<>();
		for (String r : removed) gone2.add((t.alias + "." + r).toLowerCase(Locale.ROOT));
		failConditions(e, gone2);
		e.change(parts.isEmpty() ? lbl + ": fields unchanged" : lbl + ": fields: " + String.join(", ", parts));
	}

	/** Sets the type and length of the 115s of retyped fields (113: str name, u8 type, u16 characters, str heading, s32 bytes). */
	static boolean retype115(Edit e, Report scope, String alias, Map<String, int[]> retyped) throws EditError {
		boolean any = false;
		if (scope.fieldBlock == null) return false;
		for (int i = 0; i < scope.dbFields.size(); i++) {
			Report.DbField f = scope.dbFields.get(i);
			int[] nt = null;
			for (Map.Entry<String, int[]> x : retyped.entrySet()) if (x.getKey().equalsIgnoreCase(f.name) && ownerOf(scope, f).equalsIgnoreCase(alias)) nt = x.getValue();
			if (nt == null) continue;
			Rec k = null;
			int n = 0;
			for (Rec r : scope.fieldBlock.kids) if (r.tag == 115) { if (n == i) { k = r; break; } n++; }
			if (k == null) continue;
			Layered l = new Layered(k.src);
			int lv = l.level(113);
			byte[] own = Bytes.copy(l.own(lv));
			int q = Bytes.strSize(own, 0);
			int vt = Inspect.qeType(nt[0]);
			int bytes = vt == 11 ? nt[1] : vt == 13 || vt == 14 ? nt[1] : contentsLength(vt);
			int chars = vt == 11 ? Math.min(255, bytes / 2) : vt == 13 ? Math.min(255, bytes / 2) : bytes;
			own[q] = (byte) vt;
			Bytes.put16(own, q + 1, chars);
			int h = q + 3;
			h += Bytes.strSize(own, h);
			Bytes.put32(own, h, bytes);
			l.setOwn(lv, own);
			l.commit();
			any = true;
		}
		return any;
	}

	/** The bytes a value of a type takes in the report (a date-time 8, ...). */
	static int contentsLength(int vt) {
		switch (vt) {
		case 0: case 1: case 8: return 1;
		case 2: case 3: return 2;
		case 4: case 5: case 9: return 4;
		default: return 8;
		}
	}

	/** The answer for an edit the engine leaves to the runtime: "<verb> is not possible on table without the runtime yet". */
	static EditError runtime(Edit e, String why) {
		return new EditError(e.verb + " is not possible on table in RptKit (use the Crystal Reports designer; " + why + ")");
	}

	/** What a record that names a field is, in words. */
	static String user(int tag) {
		switch (tag) {
		case 262: return "a subreport link";
		case 127: case 128: return "a chart's or cross-tab's summary";
		case 129: case 229: return "a chart, cross-tab or map";
		default: return "another part of the report";
		}
	}

	static boolean dateKinds(int a, int b) { return (a == 9 || a == 15) && (b == 9 || b == 15); }

	/**
	 * Makes the scope read a field of one of its tables: a new 115 after the last (113: str name, u8 value type, u16
	 * characters, str heading "", s32 bytes; own: the QESession field id), the field block's 110 count (s32 at [0])
	 * one up. Returns its index. (Oracle: c1, a link on Usage's {Electric_Invoicing.RowNum}: 115 RowNum, type 04,
	 * 0004, 4 bytes, the 262 selecting index 5.)
	 */
	static int read115(Edit e, Report scope, String alias, String field) throws EditError {
		Report.Table t = null;
		for (Report.Table x : scope.tables) if (x.alias.equalsIgnoreCase(alias)) t = x;
		Report.DbField f = null;
		if (t != null) for (Report.DbField x : t.fields) if (x.name.equalsIgnoreCase(field)) f = x;
		if (f == null || scope.fieldBlock == null) throw new EditError("no field {" + alias + "." + field + "}");
		Rec last = null;
		int n = 0;
		for (Rec k : scope.fieldBlock.kids) if (k.tag == 115) { last = k; n++; }
		if (last == null) throw new EditError("a field the report does not read yet, in a report that reads none, is not possible in RptKit (use the Crystal Reports designer)");
		Records rs = FormulaHandlers.contents(e, scope);
		Tslv.Record rec = Records.copy(last.src);
		Layered l = new Layered(rec);
		int vt = Inspect.qeType(f.valueType);
		int bytes = vt == 11 || vt == 13 || vt == 14 ? f.length : contentsLength(vt);
		int chars = vt == 11 || vt == 13 ? Math.min(255, bytes / 2) : bytes;
		l.setOwn(l.level(113), Bytes.cat(Bytes.str(f.name), new byte[] {(byte) vt, (byte) (chars >> 8), (byte) chars}, Bytes.str(""),
				new byte[] {(byte) (bytes >>> 24), (byte) (bytes >> 16), (byte) (bytes >> 8), (byte) bytes}));
		byte[] own = Bytes.copy(l.own(0));
		Bytes.put32(own, 0, f.id);
		l.setOwn(0, own);
		l.commit();
		List<Tslv.Record> one = new ArrayList<>();
		one.add(rec);
		rs.insert(rs.end(last.src) + 1, one);
		Layered fb = new Layered(scope.fieldBlock.src);
		int lv = fb.level(110);
		byte[] b = Bytes.copy(fb.own(lv));
		Bytes.put32(b, 0, Bytes.s32(b, 0) + 1);
		fb.setOwn(lv, b);
		fb.commit();
		rs.changed();
		FormulaHandlers.reload(e);
		return n;
	}

	/** Whether a join links the table (oracle: 1 chart, SalesOrderDetail, read by nothing but joined: saved data goes). */
	static boolean joined(QeSession qe, QeSession.Table qt) {
		java.util.Set<Integer> ids = new java.util.HashSet<>();
		for (QeTree.Node f : qt.node.kids(4)) ids.add(QeTree.B.s32(f.head(), 0));
		for (QeTree.Node l : qe.links()) {
			byte[] h = l.head();
			if (ids.contains(QeTree.B.s32(h, 4)) || ids.contains(QeTree.B.s32(h, 8))) return true;
		}
		return false;
	}

	/** Whether the scope reads a field of the table (a 115 of it). */
	static boolean readsAny(Report scope, String alias) {
		for (Report.DbField f : scope.dbFields) if (ownerOf(scope, f).equalsIgnoreCase(alias)) return true;
		return false;
	}

	/** The table a 115 field is in, through the tables' field ids. */
	static String ownerOf(Report scope, Report.DbField f) {
		for (Report.Table t : scope.tables) for (Report.DbField x : t.fields) if (x.id == f.id) return t.alias;
		return "";
	}

	/** What removing fields did: the objects removed and whether the report read any of the fields. */
	static final class Dropped {
		final List<String> objects = new ArrayList<>();
		boolean read;
	}

	/**
	 * Removes what shows the fields of a table (field objects; a summary, group, sort, running total, chart, cross-tab
	 * or text element on one is not done without the runtime yet) and their 115s, the later 115s' references moving
	 * down. One warning lists the objects removed.
	 */
	static Dropped dropFields(Edit e, Report scope, String alias, List<String> names, String warn) throws EditError {
		return dropFields(e, scope, alias, names, warn, true);
	}

	static Dropped dropFields(Edit e, Report scope, String alias, List<String> names, String warn, boolean table) throws EditError {
		Dropped d = new Dropped();
		if (names.isEmpty()) return d;
		java.util.Set<String> refs = new java.util.HashSet<>();
		for (String n : names) refs.add((alias + "." + n).toLowerCase(Locale.ROOT));
		String why = null;
		// summaries on the fields go quietly (a shown one is not done yet); sorts on them go, listed
		List<Rec> sums = new ArrayList<>();
		Map<String, int[]> sumMoves = new java.util.HashMap<>();
		if (scope.fieldBlock != null) {
			int si = 0, sg = 0;
			for (Rec k : scope.fieldBlock.kids) {
				if (k.tag != 127) continue;
				Report.Summary x = si < scope.summaries.size() ? scope.summaries.get(si) : null;
				String nm = Bytes.str(new Layered(k.src).ownOf(113), 0);
				if (x != null && (refs.contains(strip(x.field)) || refs.contains(strip(x.field2)))) {
					if (x.used) why = "a summary shown by an object";
					sums.add(k);
					sg++;
				} else if (sg > 0) sumMoves.put(nm + "\0" + si, new int[] {si, si - sg});
				si++;
			}
		}
		for (Report.Group x : scope.groups) if (x.field != null && refs.contains(strip(x.field))) why = "a group";
		// a subreport's selection on them: the runtime takes the link clauses out with them (not done yet)
		// (removing the table takes those links away first and leaves the rest of the selection as it is, no longer
		// compiling: oracle c1, remove Usage's Electric_Invoicing)
		if (!table && !e.scopePrefix.isEmpty() && names(scope.recordSelection, java.util.Collections.emptyList(), refs)) why = "the subreport's selection";
		List<Rec> sorts = new ArrayList<>();
		List<String> sortNames = new ArrayList<>();
		if (scope.body != null) {
			int i = 0;
			for (Rec k : scope.body.kids) {
				if (k.tag != 41) continue;
				Report.Sort x = i < scope.sorts.size() ? scope.sorts.get(i) : null;
				if (x != null && refs.contains(strip(x.field))) { sorts.add(k); sortNames.add("sort {" + x.field + "}"); }
				i++;
			}
		}
		for (Report.RunningTotal x : scope.runningTotals) if (x.field != null && refs.contains(strip(x.field))) why = "a running total";
		List<Report.Obj> shown = new ArrayList<>();
		for (Report.Section sec : scope.sections()) for (Report.Obj o : sec.objects) {
			if (o.tag == 159 && o.rec != null && o.refKind == 0 && o.dataSource != null && refs.contains(strip(o.dataSource))) shown.add(o);
			for (Report.Paragraph p : o.paragraphs) for (Report.Element el : p.elements) if (el.field != null && refs.contains(strip(el.field))) why = "a text object";
		}
		// the 115s of the fields and every other record that names one (charts, cross-tabs, links, ...)
		List<Rec> recs115 = new ArrayList<>();
		Map<String, int[]> moves = new java.util.HashMap<>();
		int idx = 0, gone = 0;
		if (scope.fieldBlock != null) for (Rec k : scope.fieldBlock.kids) {
			if (k.tag != 115) continue;
			Report.DbField f = scope.dbFields.get(idx);
			String ref = ownerOf(scope, f) + "." + f.name;
			if (refs.contains(ref.toLowerCase(Locale.ROOT))) { recs115.add(k); gone++; }
			else if (gone > 0) moves.put(ref + "\0" + idx, new int[] {idx, idx - gone});
			idx++;
		}
		d.read = !recs115.isEmpty();
		Records rs = FormulaHandlers.contents(e, scope);
		java.util.Set<Tslv.Record> skip = new java.util.HashSet<>();
		for (Report.Obj o : shown) {
			int a = rs.indexOf(o.rec.src), b = rs.end(o.rec.src);
			skip.addAll(rs.stream.records.subList(a, b + 1));
		}
		for (Rec k : recs115) skip.add(k.src);
		for (Rec k : sums) skip.add(k.src);
		try {
			for (Tslv.Stream st : Refs.streams(e.doc, scope)) {
				if (st != rs.stream) continue;
				for (Tslv.Record r : st.records) {
					// a summary of the field list is handled above; one in a chart or cross-tab is not (oracle: 1 chart, remove
					// SalesOrderHeader: the runtime takes the chart's data field away)
					if (r.tag() == 119 || r.tag() == 115 || r.tag() == 41 || skip.contains(r) || r.length() == 0) continue;
					for (String ref : refs) {
						int i = indexOf(scope, ref);
						if (i >= 0 && Refs.refers(r, ref, 0, i)) { if (why == null) why = user(r.tag()); break; }
					}
				}
			}
		} catch (IOException x) {
			throw new EditError(x.getMessage());
		}
		if (why != null) throw runtime(e, "it removes a field that " + why + " uses");
		List<Report.Obj> order = new ArrayList<>(shown);
		order.sort((x, y) -> x.section != y.section ? Integer.compare(x.section.globalIndex, y.section.globalIndex)
				: Integer.compare(y.section.objects.indexOf(y), x.section.objects.indexOf(x)));
		Map<Report.Section, Integer> count = new java.util.IdentityHashMap<>();
		for (Report.Obj o : order) {
			FormulaHandlers.detachGuidelines(scope, rs, o);
			rs.removeGroup(o.rec.src);
			count.merge(o.section, 1, Integer::sum);
		}
		for (Map.Entry<Report.Section, Integer> g : count.entrySet()) {
			Layered sl = new Layered(g.getKey().rec.src);
			int lv = sl.level(140);
			if (lv < 0) continue;
			byte[] so = Bytes.copy(sl.own(lv));
			if (so.length >= 8 && Bytes.u16(so, 6) >= g.getValue()) {
				Bytes.put16(so, 6, Bytes.u16(so, 6) - g.getValue());
				sl.setOwn(lv, so);
				sl.commit();
			}
		}
		for (Report.Obj o : shown) d.objects.add("object " + o.name);
		d.objects.addAll(sortNames);
		for (Rec k : sorts) rs.removeGroup(k.src);
		if (!sorts.isEmpty()) {
			// the report's 102 keeps its sort count in the u16 at [37] (oracle: 4 invoice, 1 -> 0)
			Layered pl = new Layered(scope.body.src);
			byte[] po = Bytes.copy(pl.own(0));
			if (po.length > 40 && Bytes.u16(po, 37) == scope.sorts.size()) {
				Bytes.put16(po, 37, scope.sorts.size() - sorts.size());
				pl.setOwn(0, po);
				pl.commit();
			}
		}
		for (Rec k : sums) rs.removeGroup(k.src);
		if (!sums.isEmpty()) {
			try {
				Refs.each(Refs.streams(e.doc, scope), (tag, own) -> Refs.renumber(own, sumMoves, 2, tag));
			} catch (IOException x) {
				throw new EditError(x.getMessage());
			}
			Layered fb = new Layered(scope.fieldBlock.src);
			int lv = fb.level(110);
			byte[] b = Bytes.copy(fb.own(lv));
			Bytes.put16(b, 8, Bytes.u16(b, 8) - sums.size());
			fb.setOwn(lv, b);
			fb.commit();
		}
		// Verify Database (DataFields) does not list the field objects it removes (oracle: Documents_HANA,
		// SerialNumbers without ExpDate: ExpDate1 goes, no warning); removing the table does
		List<String> listed = new ArrayList<>(d.objects);
		if (!table) for (Report.Obj o : shown) listed.remove("object " + o.name);
		if (!listed.isEmpty()) e.warn(warn + " " + String.join(", ", listed));
		remove115(e, scope, rs, recs115, moves);
		rs.changed();
		return d;
	}

	/** Removes 115s, the later 115s' references moving down, and the field block's count. */
	static void remove115(Edit e, Report scope, Records rs, List<Rec> recs115, Map<String, int[]> moves) throws EditError {
		for (Rec k : recs115) rs.removeGroup(k.src);
		if (recs115.isEmpty()) return;
		try {
			Refs.each(Refs.streams(e.doc, scope), (tag, own) -> Refs.renumber(own, moves, 0, tag));
		} catch (IOException x) {
			throw new EditError(x.getMessage());
		}
		Layered fb = new Layered(scope.fieldBlock.src);
		int lv = fb.level(110);
		byte[] b = Bytes.copy(fb.own(lv));
		Bytes.put32(b, 0, Bytes.s32(b, 0) - recs115.size());
		fb.setOwn(lv, b);
		fb.commit();
	}

	/**
	 * The database fields that only formulas which no longer compile read: the runtime stops reading them, so their
	 * 115s go (oracle: AccountBalance, Primo.Primo after Primo.PrimoFc was removed). A field is still read when a
	 * formula or selection depends on it or any other record names it.
	 */
	static void pruneUnread(Edit e, java.util.Set<String> candidates) throws EditError {
		if (candidates.isEmpty()) return;
		FormulaHandlers.reload(e);
		Report scope = e.scope();
		if (scope.fieldBlock == null) return;
		Records rs = FormulaHandlers.contents(e, scope);
		java.util.Set<String> gone = new java.util.HashSet<>();
		for (String c : candidates) {
			String ref = c.toLowerCase(Locale.ROOT);
			int i = indexOf(scope, ref);
			if (i >= 0 && !read(scope, rs, ref, i)) gone.add(ref);
		}
		if (gone.isEmpty()) return;
		List<Rec> recs115 = new ArrayList<>();
		Map<String, int[]> moves = new java.util.HashMap<>();
		int idx = 0, n = 0;
		for (Rec k : scope.fieldBlock.kids) {
			if (k.tag != 115) continue;
			Report.DbField f = scope.dbFields.get(idx);
			String ref = ownerOf(scope, f) + "." + f.name;
			if (gone.contains(ref.toLowerCase(Locale.ROOT))) { recs115.add(k); n++; }
			else if (n > 0) moves.put(ref + "\0" + idx, new int[] {idx, idx - n});
			idx++;
		}
		remove115(e, scope, rs, recs115, moves);
		rs.changed();
		FormulaHandlers.reload(e);
	}

	/** Whether a formula's dependencies or a record other than a formula's or the 115 name the field ("table.field", lower case). */
	static boolean read(Report scope, Records rs, String ref, int i) {
		java.util.Set<String> one = java.util.Collections.singleton(ref);
		List<Rec> f119 = new ArrayList<>(scope.body.kids);
		f119.addAll(scope.fieldBlock.kids);
		for (Rec k : f119) {
			if (k.tag != 119) continue;
			Rec b = k.self(118);
			if (b != null && depsName(b, one)) return true;
		}
		for (Tslv.Record r : rs.list()) {
			if (r.tag() == 119 || r.tag() == 115 || r.length() == 0) continue;
			if (Refs.refers(r, ref, 0, i)) return true;
		}
		return false;
	}

	/** The fields ("table.field", lower case) something in the scope reads. */
	static java.util.Set<String> readFields(Edit e) throws EditError {
		Report scope = e.scope();
		java.util.Set<String> out = new java.util.LinkedHashSet<>();
		if (scope.fieldBlock == null) return out;
		Records rs = FormulaHandlers.contents(e, scope);
		for (int i = 0; i < scope.dbFields.size(); i++) {
			Report.DbField f = scope.dbFields.get(i);
			String ref = (ownerOf(scope, f) + "." + f.name).toLowerCase(Locale.ROOT);
			if (read(scope, rs, ref, i)) out.add(ref);
		}
		return out;
	}

	static String strip(String f) {
		if (f == null) return "";
		String x = f.trim();
		if (x.startsWith("{") && x.endsWith("}")) x = x.substring(1, x.length() - 1);
		return x.toLowerCase(Locale.ROOT);
	}

	/** The index in the 115 list of "Table.Field" (lower case), or -1. */
	static int indexOf(Report scope, String ref) {
		for (int i = 0; i < scope.dbFields.size(); i++) {
			Report.DbField f = scope.dbFields.get(i);
			if ((ownerOf(scope, f) + "." + f.name).equalsIgnoreCase(ref)) return i;
		}
		return -1;
	}

	/**
	 * Compiles again the formulas that name one of the fields (and, after a type change, the formulas that use those),
	 * in the report's order: one that no longer compiles warns (five by name, then the rest in one line) and loses its
	 * dependencies; the selections follow without a warning. The saved data goes when a formula the report uses no
	 * longer compiles, or when fields it showed were removed.
	 */
	static void recompile(Edit e, String lbl, java.util.Set<String> refs, boolean cascade, Dropped d) throws EditError {
		recompile(e, lbl, refs, cascade, d, true);
	}

	/** charts false: a chart or cross-tab on a formula that stops compiling is not refused (a link's parameter going: the runtime keeps them). */
	static void recompile(Edit e, String lbl, java.util.Set<String> refs, boolean cascade, Dropped d, boolean charts) throws EditError {
		if (refs.isEmpty()) return;
		Report scope = e.scope();
		java.util.Set<String> todo = new java.util.LinkedHashSet<>();
		for (Report.Formula f : scope.userFormulas()) if (names(f.text, f.dependencies, refs)) todo.add(f.name.toLowerCase(Locale.ROOT));
		if (cascade) {
			boolean grew = true;
			while (grew) {
				grew = false;
				for (Report.Formula g : scope.userFormulas()) {
					String k = g.name.toLowerCase(Locale.ROOT);
					if (todo.contains(k)) continue;
					for (String r : FormulaHandlers.refsOf(g.text)) if (todo.contains(r)) { todo.add(k); grew = true; break; }
				}
			}
		}
		List<String> failed = new ArrayList<>();
		java.util.Set<String> unread = new java.util.LinkedHashSet<>();
		String firstUsed = null;
		java.util.Set<String> used = FormulaHandlers.usedFormulas(e, scope);
		for (int round = 0; round < 4; round++) {
			boolean again = false;
			for (Report.Formula g0 : new ArrayList<>(e.scope().userFormulas())) {
				String k = g0.name.toLowerCase(Locale.ROOT);
				if (!todo.contains(k) || failed.contains(g0.name)) continue;
				Report.Formula g = e.scope().formula(g0.name);
				Fx.Compiled c = Fx.compile(e.scope(), g.text, g.basic, FormulaChecker.Context.FORMULA);
				boolean direct = names(g.text, g.dependencies, refs);
				if (c.ok && !direct && c.valueType == g.valueType) continue;
				if (c.ok && round > 0 && c.valueType == g.valueType && !direct) continue;
				List<String> before = new ArrayList<>(g.dependencies);
				byte[] oldOpt;
				{
					Layered ol = new Layered(g.rec.src);
					oldOpt = Fx.options(ol.own(ol.level(118)));
				}
				c = Fx.write(e.scope(), g.rec.src, g.text, g.basic, g.defaultForNulls, 0, FormulaChecker.Context.FORMULA, used.contains(k), FormulaHandlers.evaluates(e));
				if (!c.ok) for (String x : before) if (x.indexOf('.') > 0 && !x.startsWith("@")) unread.add(x);
				// the option bytes the checker does not work out stay as they were (oracle: Activity, [11] kept)
				if (c.ok) keepOptions(g.rec.src, oldOpt);
				FormulaHandlers.reload(e);
				if (!c.ok) {
					defaultString(e.scope().formula(g.name).rec.src);
					failed.add(g.name);
					if (firstUsed == null && used.contains(k)) firstUsed = "Exception in formula '{@" + g.name + "}' " + Fx.atMessage(c.error);
					if (failed.size() <= 5) e.warn(lbl + ": formula " + g.name + " no longer compiles: The formula could not be parsed properly. " + Fx.atMessage(c.error).replace("':\n", "': "));
				} else if (c.valueType != g.valueType) again = true;
			}
			if (!again) break;
		}
		if (failed.size() > 5) e.warn(lbl + ": " + (failed.size() - 5) + " more formula(s) no longer compile: " + String.join(", ", failed.subList(5, failed.size())));
		if (charts && !failed.isEmpty()) chartsUse(e, failed);
		// the selections: compiled again, quietly
		for (Rec k : e.scope().body.kids) {
			if (k.tag != 119) continue;
			Rec b = k.self(118);
			if (b == null) continue;
			byte[] opt = Fx.options(java.util.Arrays.copyOfRange(b.body, b.own, b.body.length));
			int kind = opt[0] & 0xff;
			if (kind != 1 && kind != 2) continue;
			String text = kind == 1 ? e.scope().recordSelection : e.scope().groupSelection;
			if (text == null || !names(text, java.util.Collections.emptyList(), refs) && !depsName(b, refs)) continue;
			Fx.write(e.scope(), k.src, text, opt[16] != 0, false, kind, FormulaChecker.Context.SELECTION);
		}
		FormulaHandlers.reload(e);
		pruneUnread(e, unread);
		// a removed field the report read, that nothing shows and no formula failing on it: the runtime keeps the
		// saved data and takes the field out of its field list and records (oracle: 2 cities, id); not done here
		if (d != null && d.read && d.objects.isEmpty() && firstUsed == null && e.doc.hasSavedData() && !e.doc.savedDataDropped)
			throw runtime(e, "it removes a field the report reads, with its saved data kept: Crystal Reports takes the field out of the saved records");
		// (a link removal decides the saved data at the save itself)
		if (firstUsed != null && !e.doc.state.containsKey("link drop at save")) dropData(e, firstUsed);
		// a removed field the report read and nothing shows keeps the saved data (oracle: 2 cities, id)
		if (d != null && !d.objects.isEmpty()) dropData(e, "Database connectivity is unsupported.");
	}

	/**
	 * A string formula the runtime compiles again without its saved data has the default length, 255 characters
	 * (131070 bytes) (oracle: formulas of a renamed table, formulas that no longer compile).
	 */
	static void defaultString(Tslv.Record rec119) {
		Layered l = new Layered(rec119);
		int l113 = l.level(113);
		if (l113 < 0) return;
		byte[] own = l.own(l113);
		if (Bytes.u8(own, Bytes.strSize(own, 0)) != 11) return;
		l.setOwn(l113, Fx.type113(own, 11, 255, 131070));
		l.commit();
	}

	/** Puts back the option bytes Fx.write does not decide ([1], [2], [4], [6], [8], [10]..[15], [18], [19]). */
	static void keepOptions(Tslv.Record rec119, byte[] old) {
		Layered l = new Layered(rec119);
		int lv = l.level(118);
		byte[] own = Bytes.copy(l.own(lv));
		int n = Bytes.u16(own, 0), q = 2;
		for (int i = 0; i < n; i++) q += Bytes.strSize(own, q) + 3;
		q += Bytes.strSize(own, q);
		boolean ch = false;
		for (int i : new int[] {1, 2, 4, 6, 8, 10, 11, 12, 13, 14, 15, 18, 19}) {
			if (q + i < own.length && own[q + i] != old[i]) { own[q + i] = old[i]; ch = true; }
		}
		if (!ch) return;
		l.setOwn(lv, own);
		l.commit();
	}

	static boolean names(String text, List<String> deps, java.util.Set<String> refs) {
		for (String x : deps) if (refs.contains(x.toLowerCase(Locale.ROOT))) return true;
		if (text == null) return false;
		String low = text.toLowerCase(Locale.ROOT);
		for (String r : refs) if (low.contains("{" + r + "}")) return true;
		return false;
	}

	/**
	 * A condition formula that names a removed field no longer compiles: the runtime keeps its text and its first two
	 * option bytes and clears its dependencies and flags (oracle: m6b, remove Header, -suppressObject-9). Left with
	 * them, the runtime cannot open the file (an index past the end of the field list).
	 */
	static void failConditions(Edit e, java.util.Set<String> refs) throws EditError {
		Report scope = e.scope();
		if (refs.isEmpty() || scope.fieldBlock == null) return;
		boolean any = false;
		for (Rec k : scope.fieldBlock.kids) {
			if (k.tag != 119) continue;
			Rec b = k.self(118);
			if (b == null) continue;
			byte[] opt = Fx.options(java.util.Arrays.copyOfRange(b.body, b.own, b.body.length));
			int kind = opt[0] & 0xff;
			if (kind == 0 || kind == 1 || kind == 2 || !depsName(b, refs)) continue;
			Layered l = new Layered(k.src);
			int lv = l.level(118);
			byte[] own = l.own(lv);
			// deps: u16 count, then (str name, u8 kind, u16 index) each; then the text and the options
			int n = Bytes.u16(own, 0), q = 2;
			for (int i = 0; i < n; i++) q += Bytes.strSize(own, q) + 3;
			byte[] rest = java.util.Arrays.copyOfRange(own, q, own.length);
			int ts = Bytes.strSize(rest, 0);
			byte[] o = java.util.Arrays.copyOfRange(rest, ts, rest.length);
			for (int i = 2; i < Math.min(16, o.length); i++) o[i] = 0;
			for (int i = 18; i < o.length; i++) o[i] = 0;
			l.setOwn(lv, Bytes.cat(new byte[] {0, 0}, java.util.Arrays.copyOfRange(rest, 0, ts), o));
			l.commit();
			any = true;
		}
		if (any) FormulaHandlers.reload(e);
	}

	/**
	 * A chart or cross-tab on a formula that no longer compiles (or one that uses it): the runtime rebuilds the object's
	 * summaries and groups (oracle: 3 balance sheet, remove FINANCIALS); not done here.
	 */
	static void chartsUse(Edit e, List<String> failed) throws EditError {
		Report scope = e.scope();
		java.util.Set<String> bad = new java.util.HashSet<>();
		for (String f : failed) bad.add(f.toLowerCase(Locale.ROOT));
		boolean grew = true;
		while (grew) {
			grew = false;
			for (Report.Formula g : scope.userFormulas()) {
				String k = g.name.toLowerCase(Locale.ROOT);
				if (bad.contains(k)) continue;
				for (String r : FormulaHandlers.refsOf(g.text)) if (bad.contains(r)) { bad.add(k); grew = true; break; }
			}
		}
		Records rs = FormulaHandlers.contents(e, scope);
		for (Report.Section sec : scope.sections()) for (Report.Obj o : sec.objects) {
			if ((o.tag != 180 && o.tag != 185) || o.rec == null) continue;
			int a = rs.indexOf(o.rec.src), b = rs.end(o.rec.src);
			if (a < 0) continue;
			for (Tslv.Record r : rs.stream.records.subList(a, b + 1)) {
				if (r.length() == 0) continue;
				for (Report.Formula g : scope.userFormulas())
					if (bad.contains(g.name.toLowerCase(Locale.ROOT)) && Refs.refers(r, "@" + g.name, 1, -1))
						throw runtime(e, "a " + (o.tag == 180 ? "chart" : "cross-tab") + " uses formula " + g.name + ", which would no longer compile, and Crystal Reports rebuilds the object");
			}
		}
	}

	/**
	 * Drops the saved data for an edit in this scope. A subreport without saved records of its own (an on-demand or
	 * never-run subreport: no SavedRecordsStream or TotallerStream in its storage) keeps the report's (oracle:
	 * 4 invoice, updatesql.rpt: Alias, remove Command).
	 */
	static void dropData(Edit e, String reason) {
		if (!e.scopePrefix.isEmpty()) {
			String st = e.scope().storage == null ? "" : e.scope().storage;
			boolean own = false;
			for (rptkit.core.Report.Part p : e.doc.src.codec.parts) {
				String path = p.path();
				int slash = path.lastIndexOf('/');
				String ps = slash < 0 ? "" : path.substring(0, slash);
				if (ps.equals(st) && (p.base().equals("SavedRecordsStream") || p.base().equals("TotallerStream"))) own = true;
			}
			if (!own) return;
		}
		e.doc.dropSavedData(reason);
	}

	static boolean depsName(Rec b118, java.util.Set<String> refs) {
		byte[] own = java.util.Arrays.copyOfRange(b118.body, b118.own, b118.body.length);
		for (int[] at : Refs.names(own)) if (refs.contains(Refs.text(own, at[0], at[1]).toLowerCase(Locale.ROOT))) return true;
		return false;
	}

	// ---- remove ---------------------------------------------------------------------------------------------

	/**
	 * The subreport links from a field of a main report table that goes: the runtime takes each away with the
	 * parameter it made and its selection clause, with no change line (oracle: c1, remove Electric_Customers). A link
	 * to a parameter the subreport had stops the removal (oracle: Documents_HANA, Lines: "Unable to delete database
	 * table because it is still in use by report.").
	 */
	static void unlink(Edit e, String alias, String inSub) throws EditError {
		Report main = e.doc.model;
		List<String[]> gone = new ArrayList<>(); // subreport, link number
		for (Report.Section sec : main.sections()) for (Report.Obj o : sec.objects) {
			if (!"Subreport".equals(o.kind) || o.subreportName == null) continue;
			if (inSub != null && !inSub.equals(o.subreportName)) continue;
			Report sub = e.doc.scope(o.subreportName);
			if (sub == null) continue;
			for (int i = 0; i < o.links.size(); i++) {
				// a main report table: the links from its fields; a subreport's: the links that select on its fields
				// (oracle: c1, remove Usage2's Electric_Customers: link 1 goes, quietly)
				String mf = LinkHandlers.strip(o.links.get(i)[inSub == null ? 1 : 2] == null ? "" : o.links.get(i)[inSub == null ? 1 : 2]);
				int dot = mf.lastIndexOf('.');
				if (mf.startsWith("@") || mf.startsWith("?") || dot < 0 || !mf.substring(0, dot).equalsIgnoreCase(alias)) continue;
				Rec p122 = LinkHandlers.param122(sub, o.links.get(i)[0]);
				if (p122 == null || !LinkHandlers.linkMade(p122)) throw new EditError("Unable to delete database table because it is still in use by report.");
				gone.add(new String[] {o.subreportName, String.valueOf(i + 1)});
			}
		}
		// the last first, so the numbers of the others hold
		for (int i = gone.size() - 1; i >= 0; i--) {
			String tg = "subreportlink:" + gone.get(i)[0] + "/" + gone.get(i)[1];
			Map<String, Object> js = new LinkedHashMap<>();
			js.put("remove", tg);
			Edit q = new Edit(e.doc, e.number, js, "remove", tg, e.doc.model, "", "subreportlink", gone.get(i)[0] + "/" + gone.get(i)[1]);
			e.doc.state.put("unlink lf", Boolean.TRUE);
			try {
				LinkHandlers.remove(q);
			} finally {
				e.doc.state.remove("unlink lf");
			}
		}
		if (!gone.isEmpty()) FormulaHandlers.reload(e);
	}

	/**
	 * Removes a table: what shows its fields, its 115s, its links and its record (and its connection when no table is
	 * left on it); the formulas that used it no longer compile (warned). The saved data always goes (oracle: 4 invoice,
	 * main report and subreport).
	 */
	static void remove(Edit e) throws EditError {
		Report scope = e.scope();
		Report.Table t = null;
		for (Report.Table x : scope.tables) if (x.alias.equalsIgnoreCase(e.name)) t = x;
		if (t == null) throw new EditError(e.label() + ": no table " + e.name);
		String lbl = e.label("table", t.alias);
		List<String> names = new ArrayList<>();
		for (Report.DbField f : t.fields) names.add(f.name);
		boolean read = readsAny(scope, t.alias);
		unlink(e, t.alias, e.scopePrefix.isEmpty() ? null : scope.name);
		scope = e.scope();
		for (Report.Table x : scope.tables) if (x.alias.equalsIgnoreCase(t.alias)) t = x;
		Dropped d = dropFields(e, scope, t.alias, names, lbl + ": removing it also removed");
		QeSession qe = session(e, scope);
		QeSession.Table qt = qe.table(t.alias);
		read |= joined(qe, qt);
		java.util.Set<Integer> ids = new java.util.HashSet<>();
		for (QeTree.Node f : qt.node.kids(4)) ids.add(QeTree.B.s32(f.head(), 0));
		for (QeTree.Node l : new ArrayList<>(qe.links())) {
			byte[] h = l.head();
			if (ids.contains(QeTree.B.s32(h, 4)) || ids.contains(QeTree.B.s32(h, 8))) qe.removeLink(l);
		}
		List<String> params = new ArrayList<>();
		for (QeTree.Node p : qt.node.kids(7)) params.add((String) ProcedureParts.read(p)[0]);
		QeSession.Ds ds = qe.dsOf(qt);
		ds.tables.remove(qt);
		if (ds.tables.isEmpty()) qe.removeDs(ds);
		commit(e, scope, qe);
		FormulaHandlers.reload(e);
		List<String> gone = ProcedureParts.dropReportParameters(e, e.scope(), params, lbl, true);
		if (!gone.isEmpty()) e.change(lbl + ": parameter" + (gone.size() > 1 ? "s " : " ") + String.join(", ", gone) + " removed with it");
		java.util.Set<String> refs = new java.util.HashSet<>();
		for (String n : names) refs.add((t.alias + "." + n).toLowerCase(Locale.ROOT));
		// a formula naming a field of the table that its field list lacks fails as well (oracle: BOM, Lines.UoM)
		java.util.regex.Pattern any = java.util.regex.Pattern.compile("\\{\\s*" + java.util.regex.Pattern.quote(t.alias) + "\\.([^{}]+)\\}", java.util.regex.Pattern.CASE_INSENSITIVE);
		for (Report.Formula f : e.scope().formulas) {
			if (f.text == null) continue;
			java.util.regex.Matcher m = any.matcher(f.text);
			while (m.find()) refs.add((t.alias + "." + m.group(1).trim()).toLowerCase(Locale.ROOT));
		}
		recompile(e, lbl, refs, false, null);
		failConditions(e, refs);
		// the saved data goes only when it holds fields of the table or a join links it (oracle: ox1, Payments, read by
		// nothing and not joined: kept; 1 chart, SalesOrderDetail, joined: dropped)
		if (read) dropData(e, "Database connectivity is unsupported.");
		e.change(lbl + ": removed");
	}
}
