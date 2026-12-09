package rptkit.core.edit;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import rptkit.core.LogicInspect;
import rptkit.core.Tslv;
import rptkit.core.formula.FormulaChecker;
import rptkit.core.model.GroupRecord;
import rptkit.core.model.Rec;
import rptkit.core.model.Report;

/**
 * set groupsort:n (the Group Sort Expert) without the runtime, as the runtime-based RptKit does it (oracle probes in
 * w3/logic x/oc/gsp; notes in w3/logic/NOTES.txt).
 *
 * A group sorted by a summary has a 41 in the report body, after the record sorts and in group order: str the
 * summary's name ("Sum of @Num"), u8 kind 2, u16 the summary's index among the 127s, u8 1 for top N, top percentage
 * and descending, 0 for the others. The body's 102 counts these 41s at own [40]. The rest is in the group's 229 (see
 * GroupRecord): N (and N2, which inspect shows), discard others, the others' name, with ties, the percentage (twice)
 * and its flag, and the slot of the N formula ConditionFormulas[Count], a hidden 119 "Group #{m} TopN Value" (or "...
 * TopN Percentage Value"), m the group from 0. A group sorted on its own field has no 41: its 229 holds the direction
 * three times.
 */
final class GroupSortHandlers {
	private GroupSortHandlers() {}

	public static void register(Registry r) {
		r.verb("set", "groupsort", GroupSortHandlers::set);
	}

	static final String[] KEYS = {"ConditionFormulas", "Direction", "DiscardOthers", "NIndividualGroups", "NotInTopBottomName", "PercentageValue", "SortField", "WithTies"};
	static final String COUNT = "ConditionFormulas[Count]";
	static final String NEEDS_SUMMARY = "a top or bottom N sort needs SortField, a summary of this group (\"Sum ({Orders.Amount}, {Customer.Country})\")";

	/** Direction names (SortHandlers.DIRECTIONS): 0 NoSort, 1 ascending, 2 descending, 3 top N, 4 bottom N, 5 top %, 6 bottom %. */
	static int mode(int dir) { return dir >= 5 ? 2 : dir >= 3 ? 1 : 0; }

	static boolean top(int dir) { return dir == 2 || dir == 3 || dir == 5; }

	static void set(Edit e) throws EditError {
		Report scope = e.scope();
		List<Rec> recs = new ArrayList<>();
		for (Rec k : scope.body.kids) if (k.tag == 136) for (Rec g : k.kids) if (g.tag == 229) recs.add(g);
		int n = SortHandlers.number(e, recs.size(), "group");
		int gi = n - 1;
		Report.Group g = scope.groups.get(gi);
		Tslv.Record rec229 = recs.get(gi).src;
		GroupRecord gr;
		try {
			gr = GroupRecord.parse(rec229.body());
		} catch (RuntimeException x) {
			throw new EditError(e.label() + ": set is not possible on groupsort in RptKit (use the Crystal Reports designer; its group record does not read)");
		}
		if (gr.direction == 3)
			throw new EditError(e.label() + ": group " + n + " is in specified order: its named groups set the order of its groups (set group:" + n + " Sort.Direction to change that)");
		Map<String, Object> v = e.values();
		List<String> keys = Edit.hashOrder(v.keySet());
		Report.GroupSort cur = LogicInspect.groupSortOf(scope, gi);
		// the keys: a summary sort is a TopNSort; on a field sort only Direction and SortField (oracle gs "err key")
		for (String k : keys) {
			String base = k.indexOf('[') > 0 ? k.substring(0, k.indexOf('[')) : k.indexOf('.') > 0 ? k.substring(0, k.indexOf('.')) : k;
			boolean known = Arrays.asList(KEYS).contains(base) && (!base.equals("ConditionFormulas") || k.equals(COUNT));
			if (cur == null && !k.equals("Direction") && !k.equals("SortField") && !v.containsKey("SortField") && !v.containsKey("Direction"))
				throw new EditError(e.label() + ": " + k + " belongs to a top or bottom N sort: set Direction to TopNOrder, BottomNOrder, TopNPercentage or BottomNPercentage");
			if (!known) {
				if (cur != null) throw new EditError(e.label() + ": TopNSort has no property " + k + " that can be set (it has " + String.join(", ", KEYS) + ")");
				throw new EditError(e.label() + ": set " + k + " is not possible on groupsort in RptKit (use the Crystal Reports designer)");
			}
		}
		// the summary or field it sorts on
		int summary = cur == null ? -1 : cur.summaryIndex;
		boolean onField = cur == null;
		if (v.containsKey("SortField")) {
			String f = String.valueOf(v.get("SortField")).trim();
			int s = -1;
			boolean other = false;
			for (int i = 0; i < scope.summaries.size(); i++) {
				Report.Summary x = scope.summaries.get(i);
				if (x.owner != 1 || !LogicInspect.summaryText(scope, x).equalsIgnoreCase(f)) continue;
				if (x.group == gi) { s = i; break; }
				other = true;
			}
			if (s >= 0) {
				summary = s;
				onField = false;
			} else if (f.equalsIgnoreCase("{" + g.field + "}")) {
				summary = -1;
				onField = true;
			} else if (other) {
				// the runtime makes the summary this group needs (oracle gsp 0016)
				throw new EditError(e.label() + ": set SortField " + f + " is not possible on groupsort in RptKit (use the Crystal Reports designer; a summary of group " + n + " that the report does not have)");
			} else if (Fx.SUMMARY.matcher(f).matches()) {
				// a summary no group has (oracle v023)
				throw new EditError(e.label() + ": SortField: no field " + f);
			} else throw new EditError(e.label() + ": " + NEEDS_SUMMARY);
		}
		int oldMode = cur == null ? -1 : LogicInspect.sortMode(gr);
		int dir;
		if (v.containsKey("Direction")) dir = Val.enumeration(new Path("Direction"), v.get("Direction"), SortHandlers.DIRECTIONS);
		else if (cur != null && !onField) dir = oldMode == 2 ? (cur.direction != 0 ? 5 : 6) : oldMode == 1 ? (cur.direction != 0 ? 3 : 4) : (cur.direction != 0 ? 2 : 1);
		else dir = gr.direction == 1 ? 2 : 1;
		// the runtime's own error for NoSort (oracle v020)
		if (dir == 0) throw new EditError(e.label() + ": java.lang.IllegalArgumentException");
		if (onField) {
			if (dir >= 3) throw new EditError(e.label() + ": " + NEEDS_SUMMARY);
			for (String k : keys)
				if (!k.equals("Direction") && !k.equals("SortField"))
					throw new EditError(e.label() + ": " + k + " belongs to a top or bottom N sort: set Direction to TopNOrder, BottomNOrder, TopNPercentage or BottomNPercentage");
		}
		int newMode = onField ? -1 : mode(dir);
		// N and the percentage belong to a top or bottom N sort (oracle gsfix gf06, gf07: DescendingOrder with either)
		if (newMode == 0)
			for (String k : keys)
				if (k.equals("NIndividualGroups") || k.equals("PercentageValue"))
					throw new EditError(e.label() + ": " + k + " belongs to a top or bottom N sort: set Direction to TopNOrder, BottomNOrder, TopNPercentage or BottomNPercentage");
		// a percentage of a string summary: the runtime's save fails (oracle gs2: Maximum of a string field)
		// a percentage, or ties, on a string summary: the save fails where it works the saved data out (oracle gs2: t3b,
		// idx0, mine_0, cities, c4 with saved data; rt.rpt and B3 without it save)
		if (summary >= 0 && !onField && scope.summaries.get(summary).valueType == 11 && FormulaHandlers.evaluates(e)
				&& (newMode == 2 || (newMode == 1 && (v.containsKey("WithTies") ? Boolean.TRUE.equals(v.get("WithTies")) : gr.ties != 0))))
			throw new EditError("save: the report cannot be saved: a value an edit set is not valid (a top or bottom percentage, or ties, needs a summary that is a number where the report keeps saved data)");
		// the values are checked whatever the sort's kind (oracle gsfix: -1 under TopNPercentage; 0 is taken)
		Integer givenN = null;
		Double givenP = null;
		if (v.containsKey("NIndividualGroups")) {
			givenN = Val.integer(new Path("NIndividualGroups"), v.get("NIndividualGroups"));
			if (givenN < 0) throw new EditError(e.label() + ": The nIndividualGroups property has to be greater than zero.");
			givenN = givenN & 0xffff; // the 229 holds a u16 (oracle: 70000 is saved and read back as 4464)
		}
		if (v.containsKey("PercentageValue")) {
			givenP = Val.number(new Path("PercentageValue"), v.get("PercentageValue"));
			if (givenP < 0 || givenP > 100) throw new EditError(e.label() + ": The top and bottom percentage value has to be between 0 and 100.");
		}
		Object count = v.get(COUNT);
		if (v.containsKey(COUNT) && count != null && newMode == 0)
			throw new EditError(e.label() + ": set " + COUNT + " on a sort of all groups is not possible in RptKit (use the Crystal Reports designer)");

		Records rs = FormulaHandlers.contents(e, scope);
		String before = sortState(rs, rec229);
		try {
			// the N formula first: adding or dropping a 119 renumbers the formulas the 229 names
			int m = gi;
			String nName = "Group #{" + m + "} TopN Value", pName = "Group #{" + m + "} TopN Percentage Value";
			boolean drop = (v.containsKey(COUNT) && count == null) || newMode == 0;
			if (!onField && drop && !gr.count.empty()) dropFormula(e, scope, gr.count);
			if (!onField && count != null && newMode > 0) {
				String text = Val.text(new Path(COUNT), count);
				int at = slotFormula(scope, gr.count);
				if (at >= 0) {
					Tslv.Record f = scope.formulas.get(at).rec.src;
					Fx.write(scope, f, text, false, false, 15, FormulaChecker.Context.FORMULA);
				} else addFormula(e, scope, newMode == 2 ? pName : nName, text);
				FormulaHandlers.reload(e);
				scope = e.scope();
			} else if (!onField && drop && !gr.count.empty()) {
				FormulaHandlers.reload(e);
				scope = e.scope();
			}
			// the 229 again, with the formula indexes as they are now
			rs = FormulaHandlers.contents(e, scope);
			gr = GroupRecord.parse(rec229.body());
			if (!onField && count != null && newMode > 0 && gr.count.empty()) {
				String want = newMode == 2 ? pName : nName;
				for (int i = 0; i < scope.formulas.size(); i++)
					if (scope.formulas.get(i).name.equals(want)) { gr.count.name = "@" + want; gr.count.kind = 1; gr.count.index = i; }
			}
			if (!onField && drop) gr.count.clear();
			if (onField) {
				int d = dir == 2 ? 1 : 0;
				gr.direction = d;
				gr.direction2 = d;
				gr.direction3 = d;
			} else {
				boolean fresh = oldMode != newMode;
				// the runtime's group keeps N and the percentage for the session and saves only the one its kind uses
				// (the other as 0): a percentage set on a top N sort is kept for later, not saved (oracle v025, gsfix gf00,
				// gf03: pct then N again gives the N it had)
				double[] mem = memory(e, scope, gi, gr);
				if (givenN != null) mem[0] = givenN;
				if (givenP != null) mem[1] = givenP;
				if (newMode == 0) {
					gr.n = 0;
					gr.n2 = 0;
					gr.discard = 0;
					gr.percentFlag = 0;
				} else if (newMode == 1) {
					if (fresh) {
						int nn = givenN != null ? givenN : mem[0] > 0 ? (int) mem[0] : 5;
						gr.n2 = nn;
						// the save works the N formula out only in a report that keeps saved data (oracle gs2: t3b, c2, idx0 against d2, nosort2)
						Integer folded = count == null || !FormulaHandlers.evaluates(e) ? null : fold(String.valueOf(count));
						gr.n = folded != null && givenN == null ? folded : nn;
						gr.percentFlag = 0;
						gr.percentage = 0;
						gr.percentage2 = 0;
						if (oldMode <= 0) gr.discard = 0;
						renameCount(e, scope, gr, nName);
					} else if (givenN != null) {
						gr.n = givenN;
						gr.n2 = givenN;
					}
					mem[0] = gr.n2;
				} else {
					if (fresh) {
						gr.n = 0;
						gr.n2 = 0;
						gr.percentFlag = 1;
						double p = givenP != null ? givenP : mem[1] != 0 ? mem[1] : 50;
						gr.percentage = p;
						gr.percentage2 = p;
						if (oldMode <= 0) gr.discard = 0;
						renameCount(e, scope, gr, pName);
					} else if (givenP != null) {
						gr.percentage = givenP;
						gr.percentage2 = givenP;
					}
					mem[1] = gr.percentage;
				}
				if (v.containsKey("DiscardOthers")) gr.discard = Val.bool(new Path("DiscardOthers"), v.get("DiscardOthers")) ? 1 : 0;
				// an empty name is not taken: the group keeps its own (oracle v017: "Others" stays)
				if (v.containsKey("NotInTopBottomName")) {
					String on = Val.text(new Path("NotInTopBottomName"), v.get("NotInTopBottomName"));
					if (!on.isEmpty()) gr.othersName = on;
				}
				if (v.containsKey("WithTies")) gr.ties = Val.bool(new Path("WithTies"), v.get("WithTies")) ? 1 : 0;
			}
			rec229.setBody(gr.encode());
			// the 41
			Report.GroupSort now = LogicInspect.groupSortOf(scope, gi);
			if (onField) {
				if (now != null) rs.removeGroup(now.rec.src);
			} else {
				Report.Summary s = scope.summaries.get(summary);
				byte[] b = Bytes.cat(Bytes.str(name41(s)), new byte[] {2, (byte) (summary >> 8), (byte) summary, (byte) (top(dir) ? 1 : 0)});
				if (now != null) now.rec.src.setBody(b);
				else {
					Tslv.Record r41 = ConditionHandlers.make(41, b);
					rs.insert(position41(scope, rs, gi), new ArrayList<>(List.of(r41)));
				}
			}
			count41(rs);
		} catch (IOException x) {
			throw new EditError(e.label() + ": " + x.getMessage());
		}
		// the runtime keeps the saved data and sorts (and keeps or discards) its groups again on save; the core cannot sort
		// saved data, so when the sort changed the saved data goes, with the warning (else pdf would print the groups in
		// their old order: oracle gsp pdf, t3b 44 pages where R has 3; verifier v091, a subreport's chart)
		if (!before.equals(sortState(FormulaHandlers.contents(e, e.scope()), rec229)) && e.doc.hasSavedData()) e.doc.dropSavedDataAs(RESORT);
		FormulaHandlers.reload(e);
		e.change(e.label() + ": set " + String.join(", ", keys));
	}

	static final String RESORT = "save: the report's saved data was not kept: a group's sort changed, and its saved groups are not sorted "
			+ "again by RptKit. The report shows data again once it is refreshed in the designer or on the server";

	/** The group's 229 and the group sorts (41s), to tell whether an edit changed the sort. */
	static String sortState(Records rs, Tslv.Record rec229) {
		StringBuilder b = new StringBuilder(java.util.Arrays.toString(rec229.body()));
		for (Tslv.Record r : rs.list()) if (r.tag() == 41 && r.length() > 0) b.append('|').append(java.util.Arrays.toString(r.body()));
		return b.toString();
	}

	/** The group's N and percentage as the runtime's session keeps them: read from the file at the first edit. */
	static double[] memory(Edit e, Report scope, int gi, GroupRecord gr) {
		String key = "groupsort.memory " + scope.storage + " " + gi;
		double[] m = (double[]) e.doc.state.get(key);
		if (m == null) {
			m = new double[] {gr.n2 > 0 ? gr.n2 : gr.n, gr.percentage};
			e.doc.state.put(key, m);
		}
		return m;
	}

	/** Where a new group sort goes: before the first of a later group, else after the last 41, else after the body's selection formulas. */
	static int position41(Report scope, Records rs, int gi) {
		for (Report.GroupSort x : scope.groupSorts) {
			int g = x.summaryIndex >= 0 && x.summaryIndex < scope.summaries.size() ? scope.summaries.get(x.summaryIndex).group : -1;
			if (g > gi) return rs.indexOf(x.rec.src);
		}
		Rec last = null;
		for (Rec k : scope.body.kids) if (k.tag == 41 || k.tag == 119 || k.tag == 108 || k.tag == 111) last = k;
		return last != null ? rs.end(last.src) + 1 : rs.indexOf(scope.body.src) + 1;
	}

	/** The name a 41 gives its summary: from its operation and field as they are now (B3: "Sum of @Ident" after a rename, its 113 still "Sum of @Num"). */
	static String name41(Report.Summary s) {
		Report.Summary x = new Report.Summary();
		x.operation = s.operation;
		x.nth = s.nth;
		x.field = s.field;
		x.field2 = s.field2;
		String t = SummaryHandlers.labelOf(x);
		return t.isEmpty() ? SummaryHandlers.labelOf(s) : t;
	}

	/** 102 own [40]: the number of group sorts. */
	static void count41(Records rs) {
		int c = 0;
		for (Tslv.Record r : rs.list()) if (r.tag() == 41 && r.length() > 0 && SummaryHandlers.summarySort(r)) c++;
		for (Tslv.Record r : rs.list()) {
			if (r.tag() != 102) continue;
			Layered l = new Layered(r);
			byte[] own = Bytes.copy(l.own(0));
			if (own.length > 40 && (own[40] & 0xff) != c) { own[40] = (byte) c; l.setOwn(0, own); l.commit(); }
			return;
		}
	}

	/** The index of the formula a slot names, or -1. */
	static int slotFormula(Report scope, GroupRecord.Slot s) {
		if (s.empty()) return -1;
		String nm = s.name.startsWith("@") ? s.name.substring(1) : s.name;
		if (s.index >= 0 && s.index < scope.formulas.size() && scope.formulas.get(s.index).name.equals(nm)) return s.index;
		for (int i = 0; i < scope.formulas.size(); i++) if (scope.formulas.get(i).name.equals(nm)) return i;
		return -1;
	}

	/** Removes the N formula, renumbering the formulas after it. */
	static void dropFormula(Edit e, Report scope, GroupRecord.Slot s) throws EditError, IOException {
		int idx = slotFormula(scope, s);
		if (idx < 0) return;
		Records rs = e.doc.contents(scope);
		Map<String, int[]> moves = new HashMap<>();
		for (int i = idx + 1; i < scope.formulas.size(); i++) moves.put("@" + scope.formulas.get(i).name + "\0" + i, new int[] {i, i - 1});
		rs.removeGroup(scope.formulas.get(idx).rec.src);
		if (!moves.isEmpty()) Refs.each(Refs.streams(e.doc, scope), (tag, o) -> Refs.renumber(o, moves, 1, tag));
		FormulaHandlers.count(scope.fieldBlock, -1);
	}

	/**
	 * Adds the N formula: a number formula (113: name, 6, 8, "", 8; 118 option [0] 15), before the formulas the runtime
	 * writes again on each save ("Group #n Order", "Detail Value Grid #n Order"), or at the end of the list.
	 */
	static void addFormula(Edit e, Report scope, String name, String text) throws EditError, IOException {
		Rec block = scope.fieldBlock;
		Records rs = e.doc.contents(scope);
		Tslv.Record template = null;
		Rec last = null, before = null;
		int at = -1, i = 0;
		for (Rec k : block.kids) {
			if (k.tag != 119) continue;
			template = k.src;
			last = k;
			String nm = i < scope.formulas.size() ? scope.formulas.get(i).name : "";
			if (before == null && nm.matches("(Group #\\d+|Detail Value Grid #\\d+) Order")) { before = k; at = i; }
			i++;
		}
		Tslv.Record rec = template != null ? Records.copy(template) : ConditionHandlers.fresh119();
		Layered l = new Layered(rec);
		l.setOwn(l.level(113), Bytes.cat(Bytes.str(name), new byte[] {6, 0, 8}, Bytes.str(""), new byte[] {0, 0, 0, 8}));
		byte[] opt = new byte[20];
		opt[0] = 15;
		l.setOwn(l.level(118), Fx.own118(new ArrayList<>(), text, opt));
		l.setOwn(0, new byte[4]);
		l.commit();
		int pos;
		if (before != null) {
			pos = rs.indexOf(before.src);
			Map<String, int[]> moves = new HashMap<>();
			for (int j = at; j < scope.formulas.size(); j++) moves.put("@" + scope.formulas.get(j).name + "\0" + j, new int[] {j, j + 1});
			Refs.each(Refs.streams(e.doc, scope), (tag, o) -> Refs.renumber(o, moves, 1, tag));
			rs = e.doc.contents(scope);
			pos = rs.indexOf(before.src);
		} else if (last != null) pos = rs.end(last.src) + 1;
		else {
			Rec after = null;
			for (Rec k : block.kids) if (k.tag == 115) after = k;
			pos = after != null ? rs.end(after.src) + 1 : rs.indexOf(block.src) + 1;
		}
		rs.insert(pos, new ArrayList<>(List.of(rec)));
		FormulaHandlers.count(block, +1);
		Fx.write(scope, rec, text, false, false, 15, FormulaChecker.Context.FORMULA);
	}

	/** Renames the N formula between "TopN Value" and "TopN Percentage Value" as the sort's kind changes. */
	static void renameCount(Edit e, Report scope, GroupRecord gr, String name) {
		if (gr.count.empty() || gr.count.name.equals("@" + name)) return;
		int idx = slotFormula(scope, gr.count);
		if (idx >= 0) {
			Layered l = new Layered(scope.formulas.get(idx).rec.src);
			int lv = l.level(113);
			l.setOwn(lv, Bytes.setStr(l.own(lv), 0, name));
			l.commit();
		}
		gr.count.name = "@" + name;
	}

	/** The value of a whole-number constant ("2 + 1"), or null. */
	static Integer fold(String t) {
		String s = t.replaceAll("\\s+", "");
		if (!s.matches("[0-9+\\-*/()]+")) return null;
		try {
			int[] q = {0};
			long v = expr(s, q);
			return q[0] == s.length() && v >= 0 && v <= 65535 ? (int) v : null;
		} catch (RuntimeException x) {
			return null;
		}
	}

	static long expr(String s, int[] q) {
		long v = term(s, q);
		while (q[0] < s.length() && (s.charAt(q[0]) == '+' || s.charAt(q[0]) == '-')) v = s.charAt(q[0]++) == '+' ? v + term(s, q) : v - term(s, q);
		return v;
	}

	static long term(String s, int[] q) {
		long v = atom(s, q);
		while (q[0] < s.length() && (s.charAt(q[0]) == '*' || s.charAt(q[0]) == '/')) v = s.charAt(q[0]++) == '*' ? v * atom(s, q) : v / atom(s, q);
		return v;
	}

	static long atom(String s, int[] q) {
		if (s.charAt(q[0]) == '(') {
			q[0]++;
			long v = expr(s, q);
			q[0]++;
			return v;
		}
		if (s.charAt(q[0]) == '-') { q[0]++; return -atom(s, q); }
		int a = q[0];
		while (q[0] < s.length() && Character.isDigit(s.charAt(q[0]))) q[0]++;
		return Long.parseLong(s.substring(a, q[0]));
	}

	static String lower(String s) { return s.toLowerCase(Locale.ROOT); }
}
