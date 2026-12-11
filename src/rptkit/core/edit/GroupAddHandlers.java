package rptkit.core.edit;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import rptkit.core.Tslv;
import rptkit.core.formula.FormulaChecker;
import rptkit.core.model.GroupRecord;
import rptkit.core.model.Rec;
import rptkit.core.model.Report;

/**
 * add group[:&lt;n&gt;] (ConditionField, Sort.Direction), as the runtime's GroupController.Add saves it (oracle: groups added
 * first, last and between others, on database fields read or not, a formula, a date and a number, descending, beside
 * a chart, summaries and running totals on the later groups, and a record sort on the field).
 *
 * The group's area pair (136 own: [4..7] its indent, then the report pair's own (130) after 8 zero bytes) goes before
 * the pair of the group it comes before, or before the detail pair (134): 155 (3, the group from 0), its header and
 * footer areas (138 named after the field, "&lt;Field&gt;Header" and "&lt;Field&gt;Footer" with a number when taken),
 * each with one section of 250 twips ("&lt;area&gt;Section1"), and its 229. The 229 names a new group name record (121
 * own [0] 0, [1..2] the group from 0; a string as long as the field's but at least 16 characters, or 64 characters for
 * a field of another type; last in the 121 list) and a new hidden "Group #n Order" formula (last in the formula list).
 * Later groups count from one more: their 155s, summaries, running totals, name records, "Group #k Name" and "@Group
 * #k Order". A record sort on the field goes.
 */
public final class GroupAddHandlers {
	private GroupAddHandlers() {}

	public static void register(Registry r) {
		r.verb("add", "group", GroupAddHandlers::add);
	}

	static final String ADDED = "save: the report's saved data was not kept: a group was added, and its saved records are not grouped "
			+ "by RptKit. The report shows data again once it is refreshed in the designer or on the server";

	static final String SLOTS = "000000010000ffff";

	static final String AREA254 = "0300010000000100010000000000000000000000000000ffffffff0001000000000000000000010000000000000000000000000000";

	static final String SECTION254 = "0300010001000100010000000000010000000000000000ffffffff0001000000000000000000010000000000000000000000000000";

	static final String GROUP229 = "0000000f4f72646572732e436f756e74727900000000000000000000074f74686572730000000001000000074f7468657273000000000e47726f7570"
			+ "202331204e616d6500040000000000104047726f7570202331204f7264657200010001ffff00000000000000000000000000010000ffff0000000000"
			+ "010000ffff000000010000ffff00000000000000000000000000000000010000ffff0000000000010000ffff00000000000000000000000000";

	static void add(Edit e) throws EditError {
		Report r = e.scope();
		Map<String, Object> values = e.values();
		for (String k : Edit.hashOrder(values.keySet()))
			if (!k.equals("ConditionField") && !k.equals("Sort.Direction") && !k.equals(GroupDates.KEY))
				throw new EditError(e.label() + ": a new group takes ConditionField, Sort.Direction and " + GroupDates.KEY + "; set " + k + " on group:<n> once it is added");
		Object fo = values.get("ConditionField");
		if (!(fo instanceof String) || ((String) fo).trim().isEmpty())
			throw new EditError(e.label() + ": ConditionField: the field to group on, in formula form ({Table.Field}, {@Formula})");
		String form = ((String) fo).trim();
		int d = 0;
		if (values.containsKey("Sort.Direction")) {
			d = SortHandlers.code(Val.enumeration(new Path("Sort.Direction"), values.get("Sort.Direction"), SortHandlers.DIRECTIONS));
			if (d < 0) throw new EditError(e.label() + ": a new group is in ascending or descending order; set its other orders on group:<n> once it is added");
		}
		int count = r.groups.size();
		int n = e.name.isEmpty() ? count + 1 : SortHandlers.number(e, count + 1, "place");
		int gi = n - 1;
		for (int k = gi; k < count; k++) {
			GroupRecord gr = r.groups.get(k).record;
			if (gr == null) throw new EditError(e.label() + ": group " + (k + 1) + " is not one RptKit reads whole: adding a group before it is not possible here (use the Crystal Reports designer)");
			if (!gr.count.empty() || !gr.nameFormula.empty() || !gr.sortFormula.empty() || gr.topN != 0)
				throw new EditError(e.label() + ": group " + (k + 1) + " has a formula of its own (Top N, group name or sort), which RptKit cannot renumber: "
						+ "adding a group before it is not possible in RptKit (add it after, or use the Crystal Reports designer)");
		}
		for (Report.GroupSort gs : r.groupSorts) {
			if (gs.summaryIndex < 0 || gs.summaryIndex >= r.summaries.size()) continue;
			Report.Summary s = r.summaries.get(gs.summaryIndex);
			if (s.owner == 1 && s.group >= gi)
				throw new EditError(e.label() + ": group " + (s.group + 1) + " is sorted by a summary, which RptKit cannot renumber: adding a group before it is not "
						+ "possible in RptKit (add it after, or use the Crystal Reports designer)");
		}
		NewObjects.FieldRef f;
		try {
			f = NewObjects.fieldOrNew(e, r, form);
		} catch (EditError x) {
			throw new EditError(e.label() + ": " + x.getMessage());
		}
		if (f == null) throw new EditError(e.label() + ": no field " + form);
		boolean groupable = (f.kind == 0 || f.kind == 1 || f.kind == 10) && (f.valueType < 12 || f.valueType == 15);
		if (groupable && f.kind == 1) groupable = rptkit.core.FormulaReport.symbols(r).recurs(f.ref.substring(1));
		if (!groupable) throw new EditError(e.label() + ": Cannot group on the given group condition field.");
		for (Report.Group g : r.groups) if (g.field != null && g.field.equalsIgnoreCase(f.ref)) throw new EditError(e.label() + ": The grouping already exists.");
		int condition = values.containsKey(GroupDates.KEY) ? GroupDates.code(e, f.valueType, values.get(GroupDates.KEY)) : 0;

		if (e.doc.hasSavedData()) e.doc.dropSavedDataAs(ADDED);
		if (f.newDbField != null) {
			NewObjects.addDbField(e, r, f, false);
			NewDbFields.added(e, f.ref);
			NewObjects.reload(e);
			f = NewObjects.field(e, e.scope(), form);
		}
		if (f.kind == 1) use(e, f.ref.substring(1));
		r = e.scope();
		f = NewObjects.field(e, r, form);
		try {
			Records rs = e.doc.contents(r);
			for (Report.Sort s : r.sorts) if (s.field.equalsIgnoreCase(f.ref)) rs.removeGroup(s.rec.src);
			SortHandlers.count(rs);
			NewObjects.reload(e);
			r = e.scope();
			int[] lengths = lengths(r, f);
			renumber(e, gi);
			r = e.scope();
			rs = e.doc.contents(r);

			int h = edge(r, gi < count ? "GroupHeader" : "Detail", gi < count ? gi + 1 : 0, true);
			int ft = edge(r, gi < count ? "GroupFooter" : "Detail", gi < count ? gi + 1 : 0, false) + 1;
			NewObjects.shiftSectionIndexes(e, ft, 1);
			NewObjects.shiftSectionIndexes(e, h, 1);

			int formula = r.formulas.size(), name = r.groupNames.size();
			Rec last119 = null, last115 = null, lastBefore121 = null;
			for (Rec k : r.fieldBlock.kids) {
				if (k.tag == 119) last119 = k;
				if (k.tag == 115) last115 = k;
				if (k.tag == 115 || k.tag == 119 || k.tag == 120 || k.tag == 127 || k.tag == 121) lastBefore121 = k;
			}
			int at121 = lastBefore121 == null ? rs.indexOf(r.fieldBlock.src) + 1 : rs.end(lastBefore121.src) + 1;
			rs.insert(at121, new ArrayList<>(List.of(name121(gi, lengths))));
			if (last119 == null) last119 = last115;
			int at119 = last119 == null ? rs.indexOf(r.fieldBlock.src) + 1 : rs.end(last119.src) + 1;
			rs.insert(at119, new ArrayList<>(List.of(ChartNew.order119("Group #" + n + " Order", f, ChartNew.clockFlag(r, f)))));
			SummaryHandlers.count(r.fieldBlock, 4, 1);
			SummaryHandlers.count(r.fieldBlock, 10, 1);

			GroupRecord g = GroupRecord.parse(NewObjects.hex(GROUP229));
			g.field = f.ref;
			g.kind = f.kind;
			g.index = f.index;
			g.dateCondition = condition;
			g.direction = d;
			g.direction2 = d;
			g.direction3 = d;
			g.groupNameField.name = "Group #" + n + " Name";
			g.groupNameField.index = name;
			g.order.name = "@Group #" + n + " Order";
			g.order.index = formula;
			int pos = gi < count ? rs.indexOf(r.groups.get(gi).pair.src) : rs.indexOf(detailPair(rs));
			rs.insert(pos, block(r, gi, g, base(r, f)));
			GroupRemoveHandlers.pairCount(e, r, 1);
		} catch (IOException x) {
			throw new EditError(e.label() + ": " + x.getMessage());
		}
		NewObjects.reload(e);
		e.change(e.label() + ": added");
	}

	/** A formula a group is on is in use, with what it reads: the database fields join the field block, and each is compiled. */
	static void use(Edit e, String name) throws EditError {
		Deque<String> todo = new ArrayDeque<>(List.of(name));
		Set<String> seen = new HashSet<>();
		while (!todo.isEmpty()) {
			String n = todo.poll();
			if (!seen.add(n.toLowerCase(Locale.ROOT))) continue;
			Report r = e.scope();
			Report.Formula fo = r.formula(n);
			if (fo == null || fo.kind != 0) continue;
			FormulaChecker.Result c = Fx.check(r, fo.text, fo.basic, FormulaChecker.Context.FORMULA);
			for (String db : c.references().get("fields")) {
				if (ObjectAddHandlers.listed(r, db)) continue;
				NewObjects.FieldRef x = NewObjects.fieldOrNew(e, r, "{" + db + "}");
				if (x == null || x.newDbField == null) continue;
				NewObjects.addDbField(e, r, x, false);
				NewDbFields.added(e, x.ref);
				NewObjects.reload(e);
				r = e.scope();
			}
			todo.addAll(c.references().get("formulas"));
			fo = r.formula(n);
			if (!fo.dependencies.isEmpty()) continue;
			Layered before = new Layered(fo.rec.src);
			byte[] type = before.own(before.level(113));
			Fx.write(r, fo.rec.src, fo.text, fo.basic, fo.defaultForNulls, 0, FormulaChecker.Context.FORMULA, true, FormulaHandlers.evaluates(e));
			// the type the file has is the runtime's, which works out a string's length from its parts (Fx gives 255)
			Layered l = new Layered(fo.rec.src);
			int l113 = l.level(113);
			if (type.length > 0 && Bytes.strSize(type, 0) < type.length && l.own(l113)[Bytes.strSize(type, 0)] == type[Bytes.strSize(type, 0)]) {
				l.setOwn(l113, type);
				l.commit();
			}
			FormulaHandlers.reload(e);
		}
	}

	/** The length of the group's name: the string field's own (u16 characters, s32 bytes from its 113) but at least 16 characters, else 64. */
	static int[] lengths(Report r, NewObjects.FieldRef f) {
		if (f.valueType != 11) return new int[] {64, 128};
		Rec rec = null;
		if (f.kind == 1 && f.index >= 0 && f.index < r.formulas.size()) rec = r.formulas.get(f.index).rec;
		if (f.kind == 0) {
			int i = 0;
			for (Rec k : r.fieldBlock.kids) if (k.tag == 115 && i++ == f.index) rec = k;
		}
		Rec t = rec == null ? null : rec.self(113);
		if (t == null) return new int[] {64, 128};
		byte[] own = Arrays.copyOfRange(t.body, t.own, t.body.length);
		int q = Bytes.strSize(own, 0);
		int chars = Bytes.u16(own, q + 1);
		return chars < 16 ? new int[] {16, 32} : new int[] {chars, Bytes.s32(own, q + 3 + Bytes.strSize(own, q + 3))};
	}

	static Tslv.Record name121(int gi, int[] len) {
		byte[] own113 = Bytes.cat(Bytes.str(""), new byte[] {11, (byte) (len[0] >> 8), (byte) len[0]}, Bytes.str(""), SummaryHandlers.int32(len[1]));
		return NewObjects.rec(121, NewObjects.rec(113, own113), new byte[] {0, (byte) (gi >> 8), (byte) gi, 0, 0, 0, 1, 0});
	}

	/** The groups from gi on count from one more: their pairs' 155s, summaries, running totals, name records and names. */
	static void renumber(Edit e, int gi) throws IOException, EditError {
		Report r = e.scope();
		int count = r.groups.size();
		if (gi >= count) return;
		Records rs = e.doc.contents(r);
		for (int k = gi; k < count; k++)
			for (Tslv.Record x : rs.group(r.groups.get(k).pair.src)) shift155(x, k);
		// a chart's 284 names the group of its section, from 1 (SDK: a chart in group 1's header reads 2 after a group goes before)
		for (Tslv.Record x : rs.list()) {
			if (x.tag() != 284 || x.length() == 0) continue;
			Layered l = new Layered(x);
			byte[] b = l.own(0);
			if (b.length < 2 || Bytes.u16(b, 0) <= gi) continue;
			b = Bytes.copy(b);
			Bytes.put16(b, 0, Bytes.u16(b, 0) + 1);
			l.setOwn(0, b);
			l.commit();
		}
		for (Report.Summary s : r.summaries) {
			if (s.owner != 1 || s.group < gi) continue;
			Layered l = new Layered(s.rec.src);
			byte[] b = Bytes.copy(l.own(0));
			Bytes.put16(b, 2, s.group + 2);
			l.setOwn(0, b);
			l.commit();
		}
		for (Report.RunningTotal t : r.runningTotals) {
			Layered l = new Layered(t.rec.src);
			byte[] b = Bytes.copy(l.own(0));
			boolean any = false;
			int q = 0;
			for (int part = 0; part < 2 && q < b.length; part++) {
				int type = b[q] & 0xff;
				if (type == 2 && q + 3 <= b.length) {
					int g = Bytes.u16(b, q + 1);
					if (g > gi) { Bytes.put16(b, q + 1, g + 1); any = true; }
					q += 3;
				} else if (type == 1 || type == 3) q += 1 + Bytes.strSize(b, q + 1) + 3;
				else q += 1;
			}
			if (any) { l.setOwn(0, b); l.commit(); }
		}
		Map<Integer, Integer> names = new HashMap<>();
		int i = 0;
		for (Rec k : r.fieldBlock.kids) {
			if (k.tag != 121) continue;
			Layered l = new Layered(k.src);
			byte[] own = l.own(0);
			if (own.length >= 3 && own[0] == 0 && Bytes.u16(own, 1) >= gi) {
				int g = Bytes.u16(own, 1);
				byte[] b = Bytes.copy(own);
				Bytes.put16(b, 1, g + 1);
				l.setOwn(0, b);
				l.commit();
				names.put(i, g + 1);
			}
			i++;
		}
		if (!names.isEmpty()) Refs.each(Refs.streams(e.doc, r), (tag, own) -> rename(own, names));
		for (int k = count; k > gi; k--) {
			String old = "Group #" + k + " Order", nu = "Group #" + (k + 1) + " Order";
			for (int j = 0; j < r.formulas.size(); j++) {
				Report.Formula fo = r.formulas.get(j);
				if (fo.kind == 0 || !fo.name.equals(old)) continue;
				Layered l = new Layered(fo.rec.src);
				int l113 = l.level(113);
				l.setOwn(l113, Bytes.setStr(l.own(l113), 0, nu));
				l.commit();
				int idx = j;
				Refs.each(Refs.streams(e.doc, r), (tag, own) -> Refs.rename(own, "@" + old, "@" + nu, idx));
			}
		}
		NewObjects.reload(e);
	}

	static void shift155(Tslv.Record x, int k) {
		if (x.length() == 0) return;
		Layered l = new Layered(x);
		int lv = l.level(155);
		if (lv < 0) return;
		byte[] b = Bytes.copy(l.own(lv));
		if (b.length < 3 || (b[0] & 0xff) != 3 || Bytes.u16(b, 1) != k) return;
		Bytes.put16(b, 1, k + 1);
		l.setOwn(lv, b);
		l.commit();
	}

	/** "Group #k Name" (or the designer's "Group #k") naming a name record whose group moves to number to. */
	static byte[] rename(byte[] own, Map<Integer, Integer> names) {
		byte[] b = own;
		List<int[]> at = Refs.names(own);
		for (int i = at.size() - 1; i >= 0; i--) {
			int q = at.get(i)[0], len = at.get(i)[1], end = q + 4 + len;
			Matcher m = GroupRemoveHandlers.NAME.matcher(Refs.text(b, q, len));
			if (!m.matches()) continue;
			int ip;
			if (end + 3 <= b.length && (b[end] & 0xff) == 4) ip = end + 1;
			else if (end + 4 <= b.length && b[end] == 0 && (b[end + 1] & 0xff) == 4) ip = end + 2;
			else continue;
			Integer to = names.get(Bytes.u16(b, ip));
			if (to == null || Integer.parseInt(m.group(1)) != to) continue;
			b = Bytes.splice(b, q, 4 + len, Bytes.str("Group #" + (to + 1) + (m.group(2) == null ? "" : " Name")));
		}
		return b == own ? null : b;
	}

	/** The first (or last) print-order index of the sections of an area kind (a group's: number from 1). */
	static int edge(Report r, String kind, int group, boolean first) {
		int v = first ? Integer.MAX_VALUE : -1;
		for (Report.Area a : r.areas) {
			if (!a.kind.equals(kind) || (group > 0 && a.groupNumber != group)) continue;
			for (Report.Section s : a.sections) v = first ? Math.min(v, s.globalIndex) : Math.max(v, s.globalIndex);
		}
		return v;
	}

	static Tslv.Record detailPair(Records rs) throws IOException {
		for (Tslv.Record x : rs.list()) if (x.tag() == 134) return x;
		throw new IOException("the report has no detail area");
	}

	/** The name the runtime gives the group's areas: the field's name, its letters and digits only. */
	static String base(Report r, NewObjects.FieldRef f) {
		String s = f.ref;
		int dot = s.lastIndexOf('.');
		if (f.kind == 0 && dot >= 0) s = s.substring(dot + 1);
		StringBuilder b = new StringBuilder();
		s.codePoints().filter(Character::isLetterOrDigit).forEach(b::appendCodePoint);
		return b.length() == 0 ? "Group" : b.toString();
	}

	static String free(Report r, String name) {
		for (int k = 0;; k++) {
			String c = k == 0 ? name : name + k;
			if (Parts.area(r, c) == null && Parts.section(r, c) == null && Parts.object(r, c) == null && Parts.section(r, c + "Section1") == null) return c;
		}
	}

	/** The group's pair: 136, 155, the header area and its section, the footer area and its section, 229. */
	static List<Tslv.Record> block(Report r, int gi, GroupRecord g, String base) {
		byte[] style = new byte[0], areaTail = NewObjects.hex("ffffffff"), sectionTail = areaTail;
		for (Report.Area a : r.areas) {
			if (a.pair != null && a.pair.tag == 130) style = Arrays.copyOfRange(a.pair.body, a.pair.own, a.pair.body.length);
			if (!a.kind.equals("Detail")) continue;
			byte[] own = Arrays.copyOfRange(a.rec.body, a.rec.own, a.rec.body.length);
			areaTail = Arrays.copyOfRange(own, 6 + Bytes.strSize(own, 6), own.length);
			Rec s140 = a.sections.get(0).rec.self(140);
			byte[] o140 = Arrays.copyOfRange(s140.body, s140.own, s140.body.length);
			sectionTail = Arrays.copyOfRange(o140, 8 + Bytes.strSize(o140, 8), o140.length);
		}
		byte[] own136 = r.groups.isEmpty() ? Bytes.cat(new byte[8], style, NewObjects.hex("00000000000000010000ffff"))
				: Bytes.copy(Arrays.copyOfRange(r.groups.get(0).pair.body, r.groups.get(0).pair.own, r.groups.get(0).pair.body.length));
		if (!r.groups.isEmpty()) Arrays.fill(own136, 0, Math.min(8, own136.length), (byte) 0);
		byte[] own155 = {3, (byte) (gi >> 8), (byte) gi};
		List<Tslv.Record> out = new ArrayList<>();
		out.add(NewObjects.rec(136, own136));
		out.add(NewObjects.rec(155, own155));
		String head = free(r, base + "Header"), foot = free(r, base + "Footer");
		for (int header = 1; header >= 0; header--) {
			String area = header == 1 ? head : foot;
			int tag = header == 1 ? 151 : 153;
			byte[] own138 = Bytes.cat(new byte[2], SummaryHandlers.int32(1), Bytes.str(area), areaTail);
			out.add(NewObjects.rec(138, own138));
			byte[] own156 = {0, (byte) header};
			out.add(NewObjects.rec(156, NewObjects.rec(155, own155), own156));
			out.add(expert(AREA254, header));
			byte[] own140 = Bytes.cat(SummaryHandlers.int32(250), new byte[4], Bytes.str(area + "Section1"), sectionTail);
			out.add(NewObjects.rec(tag, NewObjects.rec(140, own140), new byte[0]));
			out.add(NewObjects.rec(157, NewObjects.rec(156, NewObjects.rec(155, own155), own156), new byte[2]));
			out.add(expert(SECTION254, header));
			out.add(NewObjects.close(tag));
			out.add(NewObjects.close(138));
		}
		out.add(NewObjects.rec(229, g.encode()));
		out.add(NewObjects.close(229));
		out.add(NewObjects.close(136));
		return out;
	}

	static Tslv.Record expert(String own254, int header) {
		byte[] b = NewObjects.hex(own254);
		b[2] = (byte) header;
		return NewObjects.rec(255, NewObjects.rec(254, b), NewObjects.hex(SLOTS.repeat(14)));
	}
}
