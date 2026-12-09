package rptkit.core.edit;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import rptkit.core.Tslv;
import rptkit.core.model.GroupRecord;
import rptkit.core.model.Rec;
import rptkit.core.model.Report;

/**
 * "set group:<n>" with the Change Group Options settings: a group in specified order (named groups) and hierarchical
 * grouping. SortHandlers.group sends a set here when it names an Options path or SpecifiedOrder, or the group is in
 * specified order already.
 *
 * Learned from the oracle (w3/logic x/oc/p3 gp00-gp23, notes in NOTES.txt):
 *   specified order: 229 direction bytes 3 (all three), the others' group name (default "Others"), s32 1 after the
 *   order slot; a 231 group under the 229 (own u8 others 0 merge, 1 discard, 2 apart; u16 named groups) holding a 233
 *   per named group (str name, str the condition). Back to a direction: the 231 goes, the name and the s32 are cleared.
 *   hierarchical: 229 u16 1, the parent and instance slots (the parent ID field, the group's own field); 136 own [4..7]
 *   the indent. The runtime builds a hierarchical group from the database only: turning it on drops the saved data.
 */
final class GroupOptions {
	private GroupOptions() {}

	static final String[] UNSPECIFIED = Val.type(new String[] {"MergeValues", "DiscardValues", "SeparateValues"}, "UnspecifiedValuesType");
	static final String HIER = "Options.HierarchicalOptions";

	static boolean handles(Map<String, Object> values, int direction) {
		if (direction == 3) return true;
		for (String k : values.keySet()) if (k.startsWith("Options.")) return true;
		Object d = values.get("Sort.Direction");
		return d instanceof String && ((String) d).equalsIgnoreCase("SpecifiedOrder");
	}

	/** A named group: its name and condition. */
	static final class Named {
		String name, text;

		Named(String name, String text) { this.name = name; this.text = text; }
	}

	static void set(Edit e, Report scope, int gi, Rec g229) throws EditError {
		Map<String, Object> values = e.values();
		List<String> keys = Edit.hashOrder(values.keySet());
		Report.Group group = scope.groups.get(gi);
		GroupRecord gr = GroupRecord.parse(g229.body);
		List<Named> named = new ArrayList<>();
		for (String[] x : rptkit.core.LogicInspect.namedGroups(group)) named.add(new Named(x[0], x[1]));
		int others = unspecified(g229);
		boolean spec = gr.direction == 3, hier = gr.hierarchical != 0;
		int indent = group.indent;
		String parent = hier && !gr.parent.empty() ? gr.parent.name : null;
		int dir = -1; // a direction given (0 ascending, 1 descending, 2 original)
		boolean filtersGiven = false, hierChanged = false, parentGiven = false, indentGiven = false;
		String othersName = gr.unspecifiedName;
		String field = "{" + group.field + "}";
		for (String k : keys) {
			Object v = values.get(k);
			Path path = new Path(k);
			java.util.regex.Matcher m = java.util.regex.Pattern.compile("Options\\.SpecifiedValueFilters\\[(\\d+)\\]\\.(Name|Text)").matcher(k);
			if (k.equals("Sort.Direction") && v instanceof String && ((String) v).trim().equalsIgnoreCase("SpecifiedOrder")) {
				// below
			} else if (k.equals("Sort.Direction")) {
				int d = Val.enumeration(path, v, SortHandlers.DIRECTIONS);
				if (d == 0) dir = 2;
				else if (d == 1 || d == 2) dir = d - 1;
				else throw new EditError(e.label() + ": set Sort.Direction " + v + " is not possible on group in RptKit (use the Crystal Reports designer)");
			} else if (k.equals("Options.SpecifiedValueFilters")) {
				filtersGiven = true;
				named.clear();
				if (v != null && !(v instanceof List)) throw new EditError(e.label() + ": " + k + " is a list of named groups ({\"Name\": ..., \"Text\": ...})");
				if (v != null) for (Object o : (List<?>) v) {
					if (!(o instanceof Map)) throw new EditError(e.label() + ": " + k + " is a list of named groups ({\"Name\": ..., \"Text\": ...})");
					Map<?, ?> om = (Map<?, ?>) o;
					for (Object kk : om.keySet())
						if (!"Name".equals(kk) && !"Text".equals(kk)) throw new EditError(e.label() + ": a named group has Name and Text, not " + kk);
					Object n = om.get("Name"), t = om.get("Text");
					named.add(new Named(n == null ? "" : String.valueOf(n).trim(), t == null ? "" : String.valueOf(t)));
				}
			} else if (m.matches()) {
				int i = Integer.parseInt(m.group(1));
				// the runtime's list index message (oracle: fchier "[0]: there are 0 items")
				if (i >= named.size()) throw new EditError(e.label() + ": [" + i + "]: there are " + named.size() + " items");
				String s = Val.text(path, v);
				if (m.group(2).equals("Name")) named.get(i).name = s == null ? "" : s.trim();
				else named.get(i).text = s == null ? "" : s;
			} else if (k.equals("Options.UnspecifiedValuesType")) {
				// the runtime spells the last SeperateValues, as inspect shows it
				others = v instanceof String && ((String) v).trim().equalsIgnoreCase("SeperateValues") ? 2 : Val.enumeration(path, v, UNSPECIFIED);
			} else if (k.equals("Options.UnspecifiedValuesName")) {
				String s = Val.text(path, v);
				othersName = s == null ? "" : s;
			} else if (k.equals(HIER)) {
				if (v != null) throw new EditError(e.label() + ": " + HIER + " is null (not hierarchical); set " + HIER + ".ParentIDField and " + HIER + ".GroupIndent to make it hierarchical");
				hier = false;
				parent = null;
				hierChanged = true;
			} else if (k.equals(HIER + ".ParentIDField")) {
				String s = Val.text(path, v);
				if (s == null || s.trim().isEmpty()) { hier = false; parent = null; }
				else {
					parent = s.trim();
					if (parent.startsWith("{") && parent.endsWith("}")) parent = parent.substring(1, parent.length() - 1).trim();
					hier = true;
				}
				parentGiven = true;
				hierChanged = true;
			} else if (k.equals(HIER + ".GroupIndent")) {
				indent = Val.integer(path, v);
				indentGiven = true;
			} else {
				throw new EditError(e.label() + ": set " + k + " on a group is not possible in RptKit (use the Crystal Reports designer)");
			}
		}
		Object sd = values.get("Sort.Direction");
		if (sd instanceof String && ((String) sd).trim().equalsIgnoreCase("SpecifiedOrder")) spec = true;
		else if (dir >= 0) spec = false;
		else if (filtersGiven) spec = true;
		if (spec) {
			if (named.isEmpty())
				throw new EditError(e.label() + ": a group in specified order needs Options.SpecifiedValueFilters, a list of named groups ({\"Name\": ..., \"Text\": \"" + field + " = ...\"})");
			for (int i = 0; i < named.size(); i++) {
				Named x = named.get(i);
				if (x.name.isEmpty()) throw new EditError(e.label() + ": named group " + (i + 1) + " needs a Name");
				for (int j = 0; j < i; j++)
					if (named.get(j).name.equalsIgnoreCase(x.name)) throw new EditError(e.label() + ": two named groups are called " + x.name);
				String p = compiles(scope, x.text);
				if (p != null) throw new EditError(e.label() + ": named group " + x.name + ": Text is not a condition that compiles: " + p);
			}
			// the conditions are checked first (oracle: fchier, a condition that does not compile)
			if (hier || indentGiven) throw new EditError(e.label() + ": a group in specified order cannot be hierarchical");
		}
		// a GroupIndent alone needs a parent field (oracle: t3b), and the parent is another field (oracle: fchier, t3b)
		if (indentGiven && !hier)
			throw new EditError(e.label() + ": a hierarchical group needs " + HIER + ".ParentIDField, a field of the same type as the group's");
		if (hier && parentGiven && parent.equalsIgnoreCase(group.field))
			throw new EditError(e.label() + ": a hierarchical group's ParentIDField is another field than the group's own");
		if (indentGiven && (indent < 0 || indent > 5760))
			throw new EditError(e.label() + ": " + HIER + ".GroupIndent is from 0 to 5760 twips");
		if (hier && parentGiven) {
			int pi = ConditionHandlers.dbIndex(scope, parent);
			Report.DbField pf = tableField(scope, parent);
			Report.DbField gf = tableField(scope, group.field);
			if (pf == null) throw new EditError(e.label() + ": " + HIER + ".ParentIDField: no database field {" + parent + "}");
			if (gf == null || gf.valueType != pf.valueType)
				throw new EditError(e.label() + ": " + HIER + ".ParentIDField {" + parent + "} is not of the same type as the group's field " + field);
		}
		write(e, scope, gi, gr, spec, named, others, othersName, dir, hier, parent, indent, hierChanged);
		e.change(e.label() + ": set " + String.join(", ", keys));
	}

	/** Why a named group's condition does not compile, in the runtime's words, or null. */
	static String compiles(Report scope, String text) {
		if (text == null || text.trim().isEmpty()) return "The formula could not be parsed properly. at 'then':\nA number, currency amount, boolean, date, time, date-time, or string is expected here.";
		ConditionHandlers.Checked c = ConditionHandlers.check(scope, "if " + text + " then true else false", false, 0);
		if (c.problem == null) return null;
		return "The formula could not be parsed properly. at " + c.problem;
	}

	static Report.DbField tableField(Report scope, String tf) {
		if (tf == null) return null;
		int dot = tf.lastIndexOf('.');
		if (dot < 0) return null;
		String table = tf.substring(0, dot), field = tf.substring(dot + 1);
		for (Report.Table t : scope.tables) {
			if (!t.alias.equalsIgnoreCase(table)) continue;
			for (Report.DbField f : t.fields) if (f.name.equalsIgnoreCase(field)) return f;
		}
		return null;
	}

	/** 231 own [0]: what becomes of the other values. */
	static int unspecified(Rec g229) {
		for (Rec k : g229.kids) if (k.tag == 231 && k.body.length > k.own) return k.body[k.own] & 0xff;
		return 0;
	}

	static final String REGROUP = "save: the report's saved data was not kept: a group's named groups changed, and its saved groups are not "
			+ "made again by RptKit. The report shows data again once it is refreshed in the designer or on the server";

	static void write(Edit e, Report scope, int gi, GroupRecord gr, boolean spec, List<Named> named, int others, String othersName, int dir,
			boolean hier, String parent, int indent, boolean hierChanged) throws EditError {
		Report.Group group = scope.groups.get(gi);
		Tslv.Record r229 = group.rec.src;
		byte[] before = r229.body();
		boolean wasSpec = gr.direction == 3, wasHier = gr.hierarchical != 0;
		List<Named> old = new ArrayList<>();
		for (String[] x : rptkit.core.LogicInspect.namedGroups(group)) old.add(new Named(x[0], x[1]));
		int oldOthers = unspecified(group.rec);
		String[] oldParent = {gr.parent.name, String.valueOf(gr.parent.index)};
		try {
			Records rs = e.doc.contents(scope);
			// the parent ID field joins the field block when nothing used it yet
			int parentIndex = -1;
			String parentName = null;
			if (hier && parent != null) {
				NewObjects.FieldRef x = NewObjects.fieldOrNew(e, scope, "{" + parent + "}");
				if (x != null && x.newDbField != null) {
					NewObjects.addDbField(e, scope, x, false);
					scope = e.scope();
					group = scope.groups.get(gi);
					r229 = group.rec.src;
					rs = e.doc.contents(scope);
				}
				parentIndex = ConditionHandlers.dbIndex(scope, parent);
				parentName = Fx.dbName(scope, parentIndex, parent);
			}
			// 229
			if (spec) {
				gr.direction = gr.direction2 = gr.direction3 = 3;
				gr.specified = 1;
				if (othersName != null) gr.unspecifiedName = othersName;
				if (gr.unspecifiedName == null) gr.unspecifiedName = "Others";
			} else {
				if (dir >= 0) gr.direction = gr.direction2 = gr.direction3 = dir;
				else if (wasSpec) gr.direction = gr.direction2 = gr.direction3 = 0;
				gr.specified = 0;
				if (othersName != null) gr.unspecifiedName = othersName;
			}
			if (hier) {
				gr.hierarchical = 1;
				if (parentName != null) {
					gr.parent.name = parentName;
					gr.parent.kind = 0;
					gr.parent.index = parentIndex;
				}
				gr.instance.name = group.field;
				gr.instance.kind = gr.kind;
				gr.instance.index = gr.index;
			} else {
				gr.hierarchical = 0;
				gr.parent.clear();
				gr.instance.clear();
			}
			r229.setBody(gr.encode());
			// the named groups: a 231 group under the 229 (u8 others, u16 count), a 233 each (str name, str text)
			Tslv.Record old231 = null;
			for (Rec k : group.rec.kids) if (k.tag == 231) old231 = k.src;
			if (old231 != null) rs.removeGroup(old231);
			List<Tslv.Record> nu = spec ? named(named, others) : new ArrayList<>();
			if (spec) rs.insert(rs.indexOf(r229) + 1, nu);
			// the order formula the group sorts by
			order(e, scope, gr, group.field, spec ? named : new ArrayList<>(), spec ? others : 2);
			// the indent (136 own [4..7]); off when not hierarchical
			Tslv.Record pair = group.pair.src;
			byte[] pb = pair.body();
			int ind = hier ? indent : 0;
			if (pb.length >= 8 && Bytes.s32(pb, 4) != ind) {
				pb = Bytes.copy(pb);
				pb[4] = (byte) (ind >> 24); pb[5] = (byte) (ind >> 16); pb[6] = (byte) (ind >> 8); pb[7] = (byte) ind;
				pair.setBody(pb);
			}
			// the saved data: its groups follow the named groups. A changed name or condition is copied into the saved
			// data's copy of the group (oracle gp05, gp06); new or no named groups, or another kind of others, regroup
			// the saved records, which only the database gives (gp00, gp04, gp07): the saved data goes.
			boolean sameShape = spec && wasSpec && old.size() == named.size() && oldOthers == others;
			boolean anyNamed = spec || wasSpec;
			if (anyNamed && e.doc.hasSavedData()) {
				if (sameShape) mirror(e, scope, before, r229, nu);
				else e.doc.dropSavedDataAs(REGROUP);
			}
			hierState(e, scope, gi, hier && parentName != null && (!wasHier || hierChanged));
			if (!hier && wasHier) {
				FormulaHandlers.reload(e);
				dropUnused(e, e.scope(), oldParent[0], Integer.parseInt(oldParent[1]));
			}
		} catch (IOException x) {
			throw new EditError(e.label() + ": " + x.getMessage());
		}
		FormulaHandlers.reload(e);
	}

	static List<Tslv.Record> named(List<Named> named, int others) {
		List<Tslv.Record> out = new ArrayList<>();
		out.add(NewObjects.rec(231, new byte[] {(byte) others, (byte) (named.size() >> 8), (byte) named.size()}));
		for (Named n : named) out.add(NewObjects.rec(233, Bytes.cat(Bytes.str(n.name), Bytes.str(n.text))));
		out.add(NewObjects.close(231));
		return out;
	}

	/**
	 * The group's order formula ("Group #m Order"), which the runtime writes again from the named groups: the first of k
	 * named groups is -(k + 1), the last -2; null and the other values are the others' kind (0 merged, 1 discarded, 2
	 * apart), and an ordinary group's is "if IsNull ({f})\r\nthen 2\r\nelse 2" (oracle gp00-gp08, gp20).
	 */
	static void order(Edit e, Report scope, GroupRecord gr, String field, List<Named> named, int others) {
		int idx = GroupSortHandlers.slotFormula(scope, gr.order);
		if (idx < 0) return;
		StringBuilder t = new StringBuilder("if IsNull ({" + field + "})\r\nthen " + others);
		for (int i = 0; i < named.size(); i++) t.append("\r\nelse if ").append(named.get(i).text).append("\r\nthen -").append(named.size() + 1 - i);
		t.append("\r\nelse ").append(others);
		Tslv.Record rec = scope.formulas.get(idx).rec.src;
		Layered l = new Layered(rec);
		int l118 = l.level(118);
		byte[] own = l.own(l118);
		int n = Bytes.u16(own, 0), q = 2;
		for (int i = 0; i < n; i++) q += Bytes.strSize(own, q) + 3;
		if (q + 4 > own.length) return;
		String cur = new String(own, q + 4, Math.max(0, Bytes.s32(own, q) - 1), java.nio.charset.StandardCharsets.UTF_8);
		if (t.toString().equals(cur)) return;
		l.setOwn(l118, Bytes.splice(own, q, Bytes.strSize(own, q), Bytes.str(t.toString())));
		l.commit();
	}

	/** Copies the changed group into the saved data's copy of it (DataSourceManager: a 229 equal to the old one). */
	static void mirror(Edit e, Report scope, byte[] before, Tslv.Record r229, List<Tslv.Record> named) throws IOException {
		for (Tslv.Stream s : Refs.streams(e.doc, scope)) {
			if (s == e.doc.contents(scope).stream) continue;
			Records rs = new Records(s, "DataSourceManager");
			for (Tslv.Record r : new ArrayList<>(s.records)) {
				if (r.tag() != 229 || !java.util.Arrays.equals(r.body(), before)) continue;
				r.setBody(r229.body());
				int at = s.records.indexOf(r), end = rs.end(r);
				for (int i = at + 1; i < end; i++) {
					if (s.records.get(i).tag() != 231) continue;
					rs.removeGroup(s.records.get(i));
					break;
				}
				if (!named.isEmpty()) rs.insert(s.records.indexOf(r) + 1, Records.copy(named));
				return;
			}
		}
	}

	/**
	 * A group made hierarchical in this session: the runtime builds it from the database only, so the save drops the
	 * saved data; turned off again before the save, it keeps it (oracle gp12, gp13, gp23).
	 */
	@SuppressWarnings("unchecked")
	static void hierState(Edit e, Report scope, int gi, boolean on) {
		java.util.Set<String> s = (java.util.Set<String>) e.doc.state.get("hierarchical");
		if (s == null) {
			s = new java.util.HashSet<>();
			e.doc.state.put("hierarchical", s);
			e.doc.saveHooks.put("hierarchical", GroupOptions::save);
		}
		String key = (scope.storage == null ? "" : scope.storage) + "\0" + gi;
		if (on) s.add(key);
		else if (scope.groups.get(gi).record == null || scope.groups.get(gi).record.hierarchical == 0) s.remove(key);
	}

	@SuppressWarnings("unchecked")
	static void save(Doc doc, List<String> changes, List<String> warnings, List<String> errors) {
		java.util.Set<String> s = (java.util.Set<String>) doc.state.get("hierarchical");
		if (s == null || s.isEmpty()) return;
		for (String key : s) {
			int z = key.indexOf('\0');
			Report scope = doc.scope(key.substring(0, z));
			int gi = Integer.parseInt(key.substring(z + 1));
			if (scope == null || gi >= scope.groups.size()) continue;
			GroupRecord g = scope.groups.get(gi).record;
			if (g != null && g.hierarchical != 0) {
				doc.dropSavedData("Database connectivity is unsupported.");
				return;
			}
		}
	}

	/**
	 * The parent ID field leaves the field block when nothing else uses it (oracle gp15). Only the last 115 is taken
	 * away, as no other index moves then.
	 */
	static void dropUnused(Edit e, Report scope, String name, int index) throws IOException {
		if (name == null || name.isEmpty() || index < 0 || index != scope.dbFields.size() - 1) return;
		Rec r115 = null;
		int i = 0;
		for (Rec k : scope.fieldBlock.kids) if (k.tag == 115 && i++ == index) r115 = k;
		if (r115 == null) return;
		for (Tslv.Stream s : Refs.streams(e.doc, scope)) {
			for (Tslv.Record r : s.records) {
				if (r == r115.src || r.length() == 0) continue;
				for (byte[] own : Refs.levels(r)) {
					for (int[] at : Refs.names(own))
						if (Refs.text(own, at[0], at[1]).equalsIgnoreCase(name) && Refs.isRef(own, at[0], at[1], 0, -1)) return;
				}
			}
		}
		Records rs = e.doc.contents(scope);
		rs.removeGroup(r115.src);
		Layered l = new Layered(scope.fieldBlock.src);
		byte[] own = l.ownOf(110);
		Bytes.put16(own, 2, Bytes.u16(own, 2) - 1);
		l.setOwnOf(110, own);
		l.commit();
	}

	static String lower(String s) { return s.toLowerCase(Locale.ROOT); }
}
