package rptkit.core.edit;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import rptkit.core.model.QeSession;
import rptkit.core.model.QeTree;
import rptkit.core.model.Report;

/**
 * Stored procedures (QESession table kind 5): their parameters, given by hand since the database is not read.
 *
 * A procedure's record holds its fields, then @RETURN_VALUE and its parameters (QeSession.newProcParam), then a fixed
 * end. Each parameter but @RETURN_VALUE is also a report parameter (a 122 of parameter type 2, see
 * ParameterAddHandlers.addStored), one for each name in the report or subreport: procedures and commands with a
 * parameter of the same name share it (oracle: sp_Sales and sp_Sales2 both taking @Country).
 *
 * Changing the location of a procedure in the runtime reads the new procedure's parameters: the ones it lacks go with
 * their 122s and prompts, its new ones are added, the fields stay (oracle: sp_Sales to sp_Sales2, to sp_Totals).
 * Parameters given whole on "set table" do the same. Removing a procedure or command takes the parameters no other
 * table has (oracle: RemoveTable on sp_Sales;1 and on a command with two parameters, a formula using one).
 */
final class ProcedureParts {
	private ProcedureParts() {}

	static final String KEYS = "Alias, ConnectionInfo, DataFields, Description, Indexes, Name, Parameters, QualifiedName";
	static final String RETURN = "@RETURN_VALUE";
	static final String HINT = "{\"Name\": ..., \"Type\": ..., \"Length\": ...}";

	/** A parameter's length by type, where it is fixed (oracle: the runtime's Procedure on a live connection). */
	static final int[] LENGTHS = {1, 1, 2, 2, 4, 4, 8, 8, 2, 12, 0, 0, 0, 0, 0, 12};

	static final class Spec {
		String name;
		Integer type, length;
		Boolean unicode, nulls;
	}

	@SuppressWarnings("unchecked")
	static List<Spec> specs(Object v) throws EditError {
		if (!(v instanceof List)) throw new EditError("Parameters is a list of parameters: " + HINT);
		List<Spec> out = new ArrayList<>();
		java.util.Set<String> seen = new java.util.HashSet<>();
		for (Object o : (List<Object>) v) {
			Spec s = new Spec();
			if (o instanceof String) s.name = (String) o;
			else if (o instanceof Map) {
				for (Map.Entry<String, Object> x : ((Map<String, Object>) o).entrySet()) {
					String k = x.getKey();
					Object w = x.getValue();
					if (k.equalsIgnoreCase("Name")) s.name = w == null ? null : Val.show(w);
					else if (k.equalsIgnoreCase("Type")) s.type = TableHandlers.typeCode(w);
					else if (k.equalsIgnoreCase("Length")) s.length = Val.integer(new Path("Length"), w);
					else if (k.equalsIgnoreCase("Unicode")) s.unicode = Val.bool(new Path("Unicode"), w);
					else if (k.equalsIgnoreCase("AllowNullValue")) s.nulls = Val.bool(new Path("AllowNullValue"), w);
					else throw new EditError("Parameters is a list of parameters: " + HINT + " (and Unicode, AllowNullValue)");
				}
			} else throw new EditError("Parameters is a list of parameters: " + HINT);
			if (s.name == null || s.name.trim().isEmpty()) throw new EditError("Parameters is a list of parameters: " + HINT);
			if (s.name.indexOf('{') >= 0 || s.name.indexOf('}') >= 0) throw new EditError("parameter " + s.name + ": the name of a parameter cannot include { and }");
			if (s.name.equalsIgnoreCase(RETURN)) throw new EditError("parameter " + s.name + " is the procedure's return value, which every procedure has: leave it out");
			if (!seen.add(s.name.toLowerCase(Locale.ROOT))) throw new EditError("parameter " + s.name + " is given twice");
			if (s.length != null && s.length <= 0) throw new EditError("a Length is a number of bytes above 0, not " + s.length);
			if (s.type != null) {
				int t = s.type;
				if (t == 10) throw new EditError("parameter " + s.name + ": a time parameter is not possible (Crystal Reports does not add a procedure that has one)");
				if (t > 11 && t != 15) throw new EditError("parameter " + s.name + ": a stored procedure parameter's Type is xsd:string, a number type (xsd:long, xsd:decimal, currency, ...), xsd:boolean, xsd:date or xsd:dateTime, not " + TableHandlers.TYPES[t]);
				if (t == 11 && s.length == null) throw new EditError("parameter " + s.name + " needs a Length: a string's is in bytes, two for each character and two for the end (102 for a varchar(50))");
			}
			out.add(s);
		}
		return out;
	}

	/** The report parameter's value type for a procedure parameter's: every number type is a Number. */
	static int valueType(int type) { return type <= 6 ? 6 : type; }

	static String typeName(int vt) { return ParameterHandlers.TYPE_XML[ParameterHandlers.typeIndex(vt)]; }

	/** {name, type, length, unicode, return value} of a parameter record. */
	static Object[] read(QeTree.Node p) {
		QeTree.Cur c = new QeTree.Cur(p.body(), 4);
		String name = c.str();
		c.skipStr();
		int dir = c.s32(), type = c.s32(), len = c.s32();
		c.s32();
		c.p += QeSession.PARAM_VALUE_LENGTH;
		int uni = c.s32();
		return new Object[] {name, type, len, uni == 2, dir == 4};
	}

	static QeTree.Node node(Spec s, QeTree.Node have) throws EditError {
		if (have == null) {
			if (s.type == null) throw new EditError("parameter " + s.name + " needs a Type (xsd:string, xsd:long, xsd:decimal, currency, xsd:boolean, xsd:date, xsd:dateTime, ...)");
			int len = s.length != null ? s.length : LENGTHS[s.type];
			return QeSession.newProcParam(0, s.name, false, s.type, len, Boolean.TRUE.equals(s.unicode));
		}
		Object[] h = read(have);
		int type = (Integer) h[1], len = (Integer) h[2];
		boolean uni = (Boolean) h[3];
		if (s.type != null && s.type != type) {
			if (valueType(s.type) != valueType(type))
				throw new EditError("parameter " + h[0] + ": a Type that makes the report parameter a " + typeName(valueType(s.type)) + " (it is a " + typeName(valueType(type))
						+ ") is not possible in RptKit (use the Crystal Reports designer)");
			type = s.type;
			len = LENGTHS[type] != 0 ? LENGTHS[type] : len;
		}
		if (s.length != null) len = s.length;
		if (s.unicode != null) uni = s.unicode;
		QeTree.Node n = QeSession.newProcParam(QeTree.B.s32(have.body(), 0), (String) h[0], false, type, len, uni);
		return n;
	}

	/** The parameters of the scope's other tables, by name in lower case. */
	static java.util.Set<String> othersHave(QeSession qe, String alias) {
		java.util.Set<String> out = new java.util.HashSet<>();
		for (QeSession.Table t : qe.tables()) {
			if (t.alias.equalsIgnoreCase(alias)) continue;
			for (QeTree.Node p : t.node.kids(7)) out.add(((String) read(p)[0]).toLowerCase(Locale.ROOT));
		}
		return out;
	}

	static Report.Parameter parameter(Report scope, String name) {
		for (Report.Parameter p : scope.parameters) if (p.name.equalsIgnoreCase(name)) return p;
		return null;
	}

	/**
	 * The report parameters of a procedure's new parameters: one of that name already there is shared when it is a
	 * procedure's or command's of the same type; a new one is added.
	 */
	static List<String> addReportParameters(Edit e, Report scope, List<Spec> specs, String lbl) throws EditError {
		List<String> added = new ArrayList<>();
		for (Spec s : specs) {
			Report.Parameter p = parameter(scope, s.name);
			int vt = valueType(s.type);
			if (p != null) {
				if (p.parameterType != 2 && !p.storedProcedure)
					throw new EditError(lbl + ": parameter " + s.name + ": the report already has a parameter " + p.name + " of its own; a stored procedure's parameter takes the name from the procedure");
				if (p.valueType != vt)
					throw new EditError(lbl + ": parameter " + s.name + " is a " + typeName(p.valueType) + " in another table of the report, not a " + typeName(vt));
				continue;
			}
			ParameterAddHandlers.addStored(e, scope, s.name, vt, s.nulls == null || s.nulls);
			added.add(s.name);
		}
		return added;
	}

	/**
	 * Takes away the report parameters of the given names that no table of the scope has any more (a subreport link to
	 * one stops it: "Unable to delete database table because it is still in use by report."), and compiles again what
	 * used them: a formula that no longer compiles warns.
	 */
	static List<String> dropReportParameters(Edit e, Report scope, List<String> names, String lbl, boolean tableGoes) throws EditError {
		QeSession qe = TableHandlers.session(e, scope);
		java.util.Set<String> still = new java.util.HashSet<>();
		if (qe != null) for (QeSession.Table t : qe.tables()) for (QeTree.Node p : t.node.kids(7)) still.add(((String) read(p)[0]).toLowerCase(Locale.ROOT));
		List<Report.Parameter> gone = new ArrayList<>();
		for (String n : names) {
			if (n.equalsIgnoreCase(RETURN) || still.contains(n.toLowerCase(Locale.ROOT))) continue;
			Report.Parameter p = parameter(scope, n);
			if (p == null || (p.parameterType != 2 && !p.storedProcedure)) continue;
			if (ParameterAddHandlers.linked(e, scope, p))
				throw new EditError(tableGoes ? "Unable to delete database table because it is still in use by report." : lbl + ": parameter " + p.name + " is linked from the main report; take the subreport link away first");
			gone.add(p);
		}
		java.util.Set<String> refs = new java.util.HashSet<>();
		List<String> out = new ArrayList<>();
		for (Report.Parameter p : gone) {
			Report s = e.scope();
			Report.Parameter now = parameter(s, p.name);
			rptkit.core.model.Rec rec = now == null ? null : LinkHandlers.param122(s, now.name);
			if (rec == null) continue;
			ParameterAddHandlers.drop(e, s, now, rec);
			refs.add(("?" + now.name).toLowerCase(Locale.ROOT));
			out.add(now.name);
		}
		if (!refs.isEmpty()) {
			TableHandlers.recompile(e, lbl, refs, false, null);
			TableHandlers.failConditions(e, refs);
		}
		return out;
	}

	/**
	 * "set table:<alias>" with Parameters on a stored procedure: its parameters become the list given, as the runtime
	 * reads them when the procedure's location changes. A parameter the procedure has keeps its type, length and
	 * Unicode unless they are given.
	 */
	static void setParameters(Edit e, Report.Table t, Object v) throws EditError {
		Report scope = e.scope();
		String lbl = e.label("table", t.alias);
		List<Spec> specs = specs(v);
		QeSession qe = TableHandlers.session(e, scope);
		QeSession.Table qt = qe.table(t.alias);
		List<QeTree.Node> have = qt.node.kids(7);
		QeTree.Node ret = null;
		for (QeTree.Node p : have) if ((Boolean) read(p)[4]) ret = p;
		List<QeTree.Node> out = new ArrayList<>();
		out.add(ret != null ? ret : QeSession.newProcParam(0, RETURN, true, 4, 4, false));
		List<Spec> fresh = new ArrayList<>();
		List<String> changed = new ArrayList<>();
		for (Spec s : specs) {
			QeTree.Node h = null;
			for (QeTree.Node p : have) if (p != ret && ((String) read(p)[0]).equalsIgnoreCase(s.name)) h = p;
			QeTree.Node n;
			try {
				n = node(s, h);
			} catch (EditError x) {
				throw new EditError(lbl + ": " + x.getMessage());
			}
			if (h == null) fresh.add(s);
			else {
				if (!java.util.Arrays.equals(n.body(), h.body())) changed.add((String) read(h)[0]);
				else n = h;
				s.type = (Integer) read(n)[1];
			}
			out.add(n);
		}
		List<String> removed = new ArrayList<>();
		for (QeTree.Node p : have) {
			if (p == ret) continue;
			String n = (String) read(p)[0];
			boolean kept = false;
			for (Spec s : specs) if (s.name.equalsIgnoreCase(n)) kept = true;
			if (!kept) removed.add(n);
		}
		for (Spec s : fresh) {
			Report.Parameter p = parameter(scope, s.name);
			if (p != null && p.parameterType != 2 && !p.storedProcedure)
				throw new EditError(lbl + ": parameter " + s.name + ": the report already has a parameter " + p.name + " of its own; a stored procedure's parameter takes the name from the procedure");
			if (p != null && p.valueType != valueType(s.type))
				throw new EditError(lbl + ": parameter " + s.name + " is a " + typeName(p.valueType) + " in another table of the report, not a " + typeName(valueType(s.type)));
		}
		boolean order = false;
		{
			List<String> was = new ArrayList<>(), now = new ArrayList<>();
			for (QeTree.Node p : have) if (p != ret) was.add(((String) read(p)[0]).toLowerCase(Locale.ROOT));
			for (Spec s : specs) now.add(s.name.toLowerCase(Locale.ROOT));
			was.removeIf(x -> !now.contains(x));
			now.removeIf(x -> !was.contains(x));
			order = !was.equals(now);
		}
		e.change(lbl + ": set Parameters");
		if (fresh.isEmpty() && removed.isEmpty() && changed.isEmpty() && !order) return;
		qt.setParams(out);
		TableHandlers.commit(e, scope, qe);
		List<String> added = addReportParameters(e, e.scope(), fresh, lbl);
		List<String> dropped = dropReportParameters(e, e.scope(), removed, lbl, false);
		List<String> parts = new ArrayList<>();
		if (!fresh.isEmpty()) parts.add("added " + names(fresh));
		if (!removed.isEmpty()) parts.add("removed " + String.join(", ", removed));
		if (!changed.isEmpty()) parts.add("changed " + String.join(", ", changed));
		if (order) parts.add("order changed");
		e.change(lbl + ": parameters " + String.join("; ", parts)
				+ (added.size() < fresh.size() ? " (" + (fresh.size() - added.size()) + " shared with another table)" : "")
				+ (dropped.size() < removed.size() ? " (" + (removed.size() - dropped.size()) + " kept for another table)" : ""));
		if (TableHandlers.readsAny(e.scope(), t.alias)) TableHandlers.dropData(e, "Database connectivity is unsupported.");
	}

	static String names(List<Spec> specs) {
		List<String> n = new ArrayList<>();
		for (Spec s : specs) n.add(s.name);
		return String.join(", ", n);
	}
}
