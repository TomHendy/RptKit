package rptkit.core.edit;

import java.util.List;
import java.util.Map;
import rptkit.core.Tslv;
import rptkit.core.model.GroupRecord;
import rptkit.core.model.Rec;
import rptkit.core.model.Report;

/**
 * Record sorts and groups: "add sort[:<n>]" (SortField, Direction), "remove sort:<n>", "set sort:<n>" (Direction) and
 * "set group:<n>" (Sort.Direction ascending or descending).
 *
 * A record sort is a 41 in the report body, before the group sorts: str field, u8 kind, u16 index, u8 direction (0
 * ascending, 1 descending); the body's 102 counts them at own [38]. A group is a
 * 229 in its group header/footer pair (136): str field, 6 bytes, [4] and [5] the direction (also the record's last byte;
 * 3 is specified order, whose 231/233 children and order formula the engine does not rewrite yet). Learned from the oracle (a sort's
 * Direction changes only that byte; its SortField cannot be changed: "Unable to change the sorting field of a sort
 * object").
 */
public final class SortHandlers {
	private SortHandlers() {}

	public static void register(Registry r) {
		r.verb("set", "sort", SortHandlers::sort);
		r.verb("add", "sort", SortHandlers::add);
		r.verb("remove", "sort", SortHandlers::remove);
		r.verb("set", "group", SortHandlers::group);
	}

	static void add(Edit e) throws EditError {
		Report scope = e.scope();
		Map<String, Object> values = e.values();
		List<String> keys = Edit.hashOrder(values.keySet());
		for (String k : keys)
			if (!k.equals("Direction") && !k.equals("SortField")) throw new EditError(e.label() + ": Sort has no property " + k + " that can be set (it has Direction, SortField)");
		if (!(values.get("SortField") instanceof String) || ((String) values.get("SortField")).trim().isEmpty())
			throw new EditError(e.label() + ": SortField: the field to sort on, in formula form ({Table.Field}, {@Formula})");
		String form = ((String) values.get("SortField")).trim();
		int d = values.containsKey("Direction") ? code(Val.enumeration(new Path("Direction"), values.get("Direction"), DIRECTIONS)) : 0;
		if (d < 0) throw new EditError(e.label() + ": The sort direction is not valid.");
		int at = e.name.isEmpty() ? scope.sorts.size() + 1 : number(e, scope.sorts.size() + 1, "place");
		NewObjects.FieldRef f;
		try {
			f = NewObjects.fieldOrNew(e, scope, form);
		} catch (EditError x) {
			throw new EditError(e.label() + ": " + x.getMessage());
		}
		if (f == null) throw new EditError(e.label() + ": no field " + form);
		boolean sortable = (f.kind == 0 || f.kind == 1 || f.kind == 10) && (f.valueType < 12 || f.valueType == 15);
		if (sortable && f.kind == 1) sortable = rptkit.core.FormulaReport.symbols(scope).recurs(f.ref.substring(1));
		if (!sortable) throw new EditError(e.label() + ": Cannot sort on the field.");
		for (Report.Sort s : scope.sorts) if (s.field.equalsIgnoreCase(f.ref)) throw new EditError(e.label() + ": The sorting already exists");
		for (Report.Group g : scope.groups) if (g.field != null && g.field.equalsIgnoreCase(f.ref)) throw new EditError(e.label() + ": The sorting already exists");
		if (f.newDbField != null) {
			NewObjects.addDbField(e, scope, f, false);
			NewDbFields.added(e, f.ref);
			NewObjects.reload(e);
			scope = e.scope();
			f = NewObjects.field(e, scope, form);
		}
		Records rs = FormulaHandlers.contents(e, scope);
		int pos = -1;
		if (at <= scope.sorts.size()) pos = rs.indexOf(scope.sorts.get(at - 1).rec.src);
		else if (!scope.sorts.isEmpty()) pos = rs.end(scope.sorts.get(scope.sorts.size() - 1).rec.src) + 1;
		else if (!scope.groupSorts.isEmpty()) pos = rs.indexOf(scope.groupSorts.get(0).rec.src);
		else {
			// the first goes after the 108 and the 119s that follow it
			Rec after = null;
			for (Rec k : scope.body.kids) {
				if (k.tag == 108) after = k;
				else if (after != null && k.tag == 119) after = k;
				else if (after != null) break;
			}
			pos = after != null ? rs.end(after.src) + 1 : GroupSortHandlers.position41(scope, rs, Integer.MAX_VALUE);
		}
		byte[] b = Bytes.cat(Bytes.str(f.ref), new byte[] {(byte) f.kind, (byte) (f.index >> 8), (byte) f.index, (byte) d});
		rs.insert(pos, new java.util.ArrayList<>(List.of(ConditionHandlers.make(41, b))));
		count(rs);
		staleChart(e);
		FormulaHandlers.reload(e);
		e.change(e.label() + ": added");
	}

	static void remove(Edit e) throws EditError {
		Report scope = e.scope();
		int n = number(e, scope.sorts.size(), "sort");
		Records rs = FormulaHandlers.contents(e, scope);
		rs.removeGroup(scope.sorts.get(n - 1).rec.src);
		count(rs);
		staleChart(e);
		FormulaHandlers.reload(e);
		e.change(e.label() + ": removed");
	}

	/** 102 own [38]: the number of record sorts. */
	static void count(Records rs) {
		int c = 0;
		for (Tslv.Record r : rs.list()) if (r.tag() == 41 && r.length() > 0 && !SummaryHandlers.summarySort(r)) c++;
		for (Tslv.Record r : rs.list()) {
			if (r.tag() != 102) continue;
			Layered l = new Layered(r);
			byte[] own = Bytes.copy(l.own(0));
			if (own.length > 38 && (own[38] & 0xff) != c) { own[38] = (byte) c; l.setOwn(0, own); l.commit(); }
			return;
		}
	}

	/** The runtime's SortDirection names, in its message's order; the records hold 0 ascending, 1 descending. */
	static final String[] DIRECTIONS = Val.type(new String[] {"NoSort", "AscendingOrder", "DescendingOrder", "TopNOrder", "BottomNOrder", "TopNPercentage", "BottomNPercentage"}, "SortDirection");

	/** The record's direction byte for a SortDirection, or -1 when the engine does not set that one. */
	static int code(int d) { return d == 1 ? 0 : d == 2 ? 1 : -1; }

	static int number(Edit e, int count, String what) throws EditError {
		int n;
		try {
			n = Integer.parseInt(e.name.trim());
		} catch (NumberFormatException x) {
			throw new EditError(e.label() + ": " + what + " is a number, from 1");
		}
		if (n < 1 || n > count) throw new EditError(e.label() + (count == 1 ? ": there is 1 " + what : ": there are " + count + " " + what + "s") + ", numbered from 1");
		return n;
	}

	static void sort(Edit e) throws EditError {
		Report scope = e.scope();
		// the record sorts (a 41 on a summary sorts a group's groups: groupsort:<n>)
		List<Rec> recs = new java.util.ArrayList<>();
		for (Report.Sort x : scope.sorts) recs.add(x.rec);
		int n = number(e, recs.size(), "sort");
		Map<String, Object> values = e.values();
		List<String> keys = Edit.hashOrder(values.keySet());
		for (String k : keys) {
			if (k.equals("SortField")) throw new EditError(e.label() + ": Unable to change the sorting field of a sort object");
			if (!k.equals("Direction")) throw new EditError(e.label() + ": Sort has no property " + k + " that can be set (it has Direction, SortField)");
		}
		if (values.containsKey("Direction")) {
			int d = code(Val.enumeration(new Path("Direction"), values.get("Direction"), DIRECTIONS));
			// the runtime takes only ascending and descending on a record sort (oracle: NoSort, TopNOrder)
			if (d < 0) throw new EditError(e.label() + ": The sort direction is not valid.");
			Tslv.Record r = recs.get(n - 1).src;
			byte[] b = Bytes.copy(r.body());
			int at = Bytes.strSize(b, 0) + 3;
			if (b[at] != (byte) d) staleChart(e);
			b[at] = (byte) d;
			r.setBody(b);
		}
		e.change(e.label() + ": set " + String.join(", ", keys));
	}

	/**
	 * A chart keeps its values, in the records' order, in the saved data: the runtime works them out again on save, the
	 * engine cannot, so after a change of order the saved data would show the old chart (pdf). It goes, with the warning.
	 */
	static void staleChart(Edit e) {
		for (Report.Section sec : e.scope().sections())
			for (Report.Obj o : sec.objects)
				if ("Chart".equals(o.kind)) {
					e.doc.dropSavedData("a chart shows the records in their old order, and saved values are not worked out again by RptKit");
					return;
				}
	}

	static void group(Edit e) throws EditError {
		Report scope = e.scope();
		List<Rec> recs = new java.util.ArrayList<>();
		for (Rec k : scope.body.kids) if (k.tag == 136) for (Rec g : k.kids) if (g.tag == 229) recs.add(g);
		int n = number(e, recs.size(), "group");
		Map<String, Object> values = e.values();
		List<String> keys = Edit.hashOrder(values.keySet());
		if (values.containsKey(GroupDates.KEY) && !values.containsKey("ConditionField")) {
			GroupDates.set(e, n, values.get(GroupDates.KEY));
			Map<String, Object> rest = new java.util.LinkedHashMap<>(values);
			rest.remove(GroupDates.KEY);
			if (!rest.isEmpty()) {
				Map<String, Object> j = new java.util.LinkedHashMap<>(e.json);
				j.put("values", rest);
				Edit sub = new Edit(e.doc, e.number, j, e.verb, e.target, e.scope, e.scopePrefix, e.kind, e.name);
				group(sub);
				e.warnings.addAll(sub.warnings);
			}
			e.change(e.label() + ": set " + String.join(", ", keys));
			return;
		}
		if (values.containsKey("ConditionField")) {
			for (String k : keys)
				if (!k.equals("ConditionField") && !k.equals("Sort.Direction") && !k.equals(GroupDates.KEY))
					throw new EditError(e.label() + ": set " + k + " with ConditionField is not possible in RptKit (set them one edit at a time)");
			regroup(e, n, values.get("ConditionField"), values.containsKey(GroupDates.KEY), values.get(GroupDates.KEY));
			if (!values.containsKey("Sort.Direction")) {
				e.change(e.label() + ": set " + String.join(", ", keys));
				return;
			}
			scope = e.scope();
			recs.clear();
			for (Rec k : scope.body.kids) if (k.tag == 136) for (Rec g : k.kids) if (g.tag == 229) recs.add(g);
		}
		{
			byte[] b0 = recs.get(n - 1).body;
			int dir0 = b0[Bytes.strSize(b0, 0) + 4] & 0xff;
			int gi = scope.groups.indexOf(null);
			for (int i = 0; i < scope.groups.size(); i++) if (scope.groups.get(i).rec == recs.get(n - 1)) gi = i;
			if (gi >= 0 && GroupOptions.handles(values, dir0)) {
				GroupOptions.set(e, scope, gi, recs.get(n - 1));
				return;
			}
		}
		for (String k : keys) {
			if (!k.equals("Sort.Direction") && !k.equals("ConditionField"))
				throw new EditError(e.label() + ": set " + k + " on a group is not possible in RptKit (use the Crystal Reports designer)");
		}
		int d = code(Val.enumeration(new Path("Sort.Direction"), values.get("Sort.Direction"), DIRECTIONS));
		if (d < 0) throw new EditError(e.label() + ": set Sort.Direction " + values.get("Sort.Direction") + " is not possible on group in RptKit (use the Crystal Reports designer)");
		Tslv.Record r = recs.get(n - 1).src;
		byte[] b = Bytes.copy(r.body());
		int at = Bytes.strSize(b, 0) + 4;
		if ((b[at] & 0xff) > 2) throw new EditError(e.label() + ": the group is in specified order; setting its Sort.Direction is not possible in RptKit (use the Crystal Reports designer)");
		// the direction is kept three times: [4], [5] and the record's last byte
		if (b[at] != (byte) d) staleChart(e);
		b[at] = (byte) d;
		b[at + 1] = (byte) d;
		b[b.length - 1] = (byte) d;
		r.setBody(b);
		e.change(e.label() + ": set " + String.join(", ", keys));
	}

	static final String REGROUP = "save: the report's saved data was not kept: a group's field changed, and its saved records are not grouped "
			+ "again by RptKit. The report shows data again once it is refreshed in the designer or on the server";

	/** A group's field, as the SDK changes it: a record sort on the new field goes, and the group's options stay. */
	static void regroup(Edit e, int n, Object value, boolean dated, Object date) throws EditError {
		if (!(value instanceof String) || ((String) value).trim().isEmpty())
			throw new EditError(e.label() + ": ConditionField: the field to group on, in formula form ({Table.Field}, {@Formula})");
		String form = ((String) value).trim();
		Report scope = e.scope();
		GroupRecord gr = groupRecord(e, scope, n);
		if (gr.direction == 3)
			throw new EditError(e.label() + ": the group is in specified order, and its named groups belong to its field; change its field in the Crystal Reports designer");
		if (gr.hierarchical != 0)
			throw new EditError(e.label() + ": the group is hierarchical, and its parent field belongs to its field; change its field in the Crystal Reports designer");
		NewObjects.FieldRef f;
		try {
			f = NewObjects.fieldOrNew(e, scope, form);
		} catch (EditError x) {
			throw new EditError(e.label() + ": " + x.getMessage());
		}
		if (f == null) throw new EditError(e.label() + ": no field " + form);
		boolean groupable = (f.kind == 0 || f.kind == 1 || f.kind == 10) && (f.valueType < 12 || f.valueType == 15);
		if (groupable && f.kind == 1) groupable = rptkit.core.FormulaReport.symbols(scope).recurs(f.ref.substring(1));
		if (!groupable) throw new EditError(e.label() + ": Cannot group on the given group condition field.");
		if (f.ref.equals(gr.field)) {
			if (dated) GroupDates.set(e, n, date);
			return;
		}
		NewObjects.FieldRef old = NewObjects.field(e, scope, "{" + gr.field + "}");
		int code = 0;
		if (dated) code = GroupDates.code(e, f.valueType, date);
		else if (isDate(f.valueType)) {
			// the condition stays when the new field takes it, else the new field's first (daily, by second)
			int c = Report.Group.condition(old == null ? -1 : old.valueType, gr.dateCondition == 0 ? 0 : 6, gr.dateCondition);
			if (c >= 0 && (f.valueType == 15 || f.valueType == 9 && c < 8 || f.valueType == 10 && c >= 8)) code = f.valueType == 10 ? c - 8 : c;
		}
		Map<String, String> before = compiles(e);
		GroupRemoveHandlers.Uses used;
		try {
			used = GroupRemoveHandlers.uses(e, scope);
		} catch (java.io.IOException x) {
			throw new EditError(e.label() + ": " + x.getMessage());
		}
		java.util.Set<String> read = TableHandlers.readFields(e);
		if (f.newDbField != null) {
			NewObjects.addDbField(e, scope, f, false);
			NewDbFields.added(e, f.ref);
			NewObjects.reload(e);
			scope = e.scope();
			f = NewObjects.field(e, scope, form);
			gr = groupRecord(e, scope, n);
		}
		Records rs = FormulaHandlers.contents(e, scope);
		for (Report.Sort s : scope.sorts) if (s.field.equalsIgnoreCase(f.ref)) rs.removeGroup(s.rec.src);
		count(rs);
		gr.field = f.ref;
		gr.kind = f.kind;
		gr.index = f.index;
		gr.dateCondition = code;
		group229(scope, n).src.setBody(gr.encode());
		if (e.doc.hasSavedData()) e.doc.dropSavedDataAs(REGROUP);
		FormulaHandlers.reload(e);
		scope = e.scope();
		f = NewObjects.field(e, scope, form);
		order(scope, gr, f);
		name121(scope, n - 1, GroupAddHandlers.lengths(scope, f));
		rs.changed();
		FormulaHandlers.reload(e);
		if (f.kind == 1) GroupAddHandlers.use(e, f.ref.substring(1));
		try {
			GroupRemoveHandlers.prune(e, used);
		} catch (java.io.IOException x) {
			throw new EditError(e.label() + ": " + x.getMessage());
		}
		TableHandlers.pruneUnread(e, read);
		FormulaHandlers.reload(e);
		Map<String, String> after = compiles(e);
		for (Map.Entry<String, String> x : after.entrySet())
			if (!x.getValue().isEmpty() && "".equals(before.get(x.getKey())))
				e.warn(e.label() + ": " + x.getKey() + " no longer compiles: " + x.getValue());
	}

	/** The group's hidden order formula ("@Group #n Order") on the new field, as the runtime writes it again. */
	static void order(Report scope, GroupRecord gr, NewObjects.FieldRef f) {
		if (gr.order.empty()) return;
		String name = gr.order.name.replaceFirst("^@", "");
		for (Report.Formula fo : scope.formulas) {
			if (fo.kind == 0 || fo.rec == null || !fo.name.equals(name)) continue;
			Layered l = new Layered(fo.rec.src);
			int l118 = l.level(118);
			if (l118 < 0) continue;
			byte[] o118 = l.own(l118);
			int q = 2;
			for (int i = 0, k = Bytes.u16(o118, 0); i < k; i++) q += Bytes.strSize(o118, q) + 3;
			q += Bytes.strSize(o118, q);
			byte[] opts = java.util.Arrays.copyOfRange(o118, q, o118.length);
			if (opts.length > 9) opts[9] = ChartNew.clockFlag(scope, f);
			String dep = f.kind == 1 ? "@" + f.ref.replaceFirst("^@", "") : f.ref;
			l.setOwn(l118, Bytes.cat(new byte[] {0, 1}, Bytes.str(dep), new byte[] {(byte) f.kind, (byte) (f.index >> 8), (byte) f.index},
					Bytes.str("if IsNull ({" + dep + "})\r\nthen 2\r\nelse 2"), opts));
			l.commit();
		}
	}

	/** The group's name record (121) takes the length of a name on the new field: 113 own u16 characters, s32 bytes. */
	static void name121(Report scope, int gi, int[] len) {
		for (Rec k : scope.fieldBlock.kids) {
			if (k.tag != 121) continue;
			Layered l = new Layered(k.src);
			byte[] own = l.own(0);
			int l113 = l.level(113);
			if (own.length < 3 || own[0] != 0 || Bytes.u16(own, 1) != gi || l113 < 0) continue;
			byte[] t = Bytes.copy(l.own(l113));
			int q = Bytes.strSize(t, 0);
			Bytes.put16(t, q + 1, len[0]);
			Bytes.put32(t, q + 3 + Bytes.strSize(t, q + 3), len[1]);
			l.setOwn(l113, t);
			l.commit();
		}
	}

	static GroupRecord groupRecord(Edit e, Report scope, int n) throws EditError {
		try {
			return GroupRecord.parse(group229(scope, n).src.body());
		} catch (RuntimeException x) {
			throw new EditError(e.label() + ": set ConditionField is not possible on group in RptKit (use the Crystal Reports designer; its group record does not read)");
		}
	}

	static Rec group229(Report scope, int n) {
		int i = 0;
		for (Rec k : scope.body.kids) if (k.tag == 136) for (Rec g : k.kids) if (g.tag == 229 && ++i == n) return g;
		return null;
	}

	static boolean isDate(int valueType) { return valueType == 9 || valueType == 10 || valueType == 15; }

	/** The scope's formulas by kind and name: "" when one compiles, else its first error. */
	static Map<String, String> compiles(Edit e) {
		Map<String, String> out = new java.util.LinkedHashMap<>();
		String label = e.scopePrefix.isEmpty() ? "(main report)" : "subreport:" + e.scope().name;
		for (rptkit.core.FormulaReport.Checked c : rptkit.core.FormulaReport.check(e.doc.model)) {
			if (!c.scope.equals(label)) continue;
			out.put(c.kind + " " + c.name, c.result.noErrors() ? "" : c.result.errors().get(0).message);
		}
		return out;
	}
}
