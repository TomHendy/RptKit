package rptkit.core.edit;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import rptkit.core.LogicInspect;
import rptkit.core.Tslv;
import rptkit.core.formula.FormulaChecker;
import rptkit.core.model.Rec;
import rptkit.core.model.Report;

/**
 * add, set and remove summary:n without the runtime, as the runtime-based RptKit does them (oracle probes in
 * w3/logic/x, notes in w3/logic/NOTES.txt).
 *
 * A summary is a 127 in the field block (113 > 126 > 127): 113 str "" , u8 value type, u16 length, str its name ("Sum of
 * @x"), s32 bytes; 126 u8 operation, u8 0, u16 the operation's parameter, str field, u8 kind, s16 index, str second field
 * (or ""), u8 kind, s16 index (-1), s32 0; 127 u16 owner (1 report, 2 chart), u16 group from 1 (0 grand total). The field
 * block's 110 counts them at [8].
 *
 * add makes the summary and a field object that shows it (as the Insert Summary command): in the first section of the
 * group's footer (the report footer for a grand total), right of the rightmost field object there (144 twips apart) or,
 * when that does not fit, below them; 2000 x 250 twips; named after the operation, the fields and "1". set of what the
 * summary is (Operation, OperationParameter, the fields) makes a new 127, last, and the field objects show it; the old
 * one goes when nothing else names it. remove takes the field objects and the group sorts on it away.
 *
 * Saved data is kept: the runtime works summaries out again from the saved records (oracle: R with the original
 * TotallerStream renders the new summary).
 */
final class SummaryHandlers {
	private SummaryHandlers() {}

	public static void register(Registry r) {
		r.verb("add", "summary", SummaryHandlers::add);
		r.verb("set", "summary", SummaryHandlers::set);
		r.verb("remove", "summary", SummaryHandlers::remove);
	}

	static final String[] OPS = Val.type(new String[] {"Sum", "Average", "Variance", "StandardDeviation", "Maximum", "Minimum", "Count",
			"PopVariance", "PopStandardDeviation", "DistinctCount", "Correlation", "Covariance", "WeightedAverage", "Median", "PthPercentile",
			"NthLargest", "NthSmallest", "Mode", "NthMostFrequent", "NoOperation"}, "SummaryOperation");

	/** The 113 name's operation words, by code. */
	static final String[] LABEL = {"Sum", "Avg", "Var", "StdDev", "Max", "Min", "Count", "PopVar", "PopStdDev", "DistinctCount", "Cor", "Cov",
			"Weighted avg", "Median", "Pth percentile", "Nth largest", "Nth smallest", "Mode", "Nth most freq"};

	/** The new field object's name's operation words, by code. */
	static final String[] OBJECT = {"Sumof", "Averageof", "Varianceof", "StdDev", "Maximum", "Minimum", "Count", "PopulationVariance",
			"PopulationStdDev", "DistinctCount", "Correlation", "Covariance", "WeightedAvg", "Median", "Percentile", "NthLargest", "NthSmallest",
			"Mode", "NthMostFrequent"};

	static final String KEYS = "Attributes, Description, FormulaForm, Group, HeadingText, IsPrintTime, IsRecurring, Kind, Length, Name, "
			+ "Operation, OperationParameter, PercentageSummary, SecondGroupForPercentage, SecondarySummarizedField, SummarizedAcrossHierarchy, "
			+ "SummarizedField, Type";

	static String groupCount(Report r) { int n = r.groups.size(); return n == 1 ? "there is 1 group" : "there are " + n + " groups"; }

	static boolean numericOnly(int op) { return op <= 3 || op == 7 || op == 8 || op == 13 || op == 14; }

	static boolean numeric(int vt) { return vt >= 0 && vt <= 7; }

	/** What a summary is: the parts its 126 holds. */
	static final class Spec {
		int op, nth, group = -1;
		NewObjects.FieldRef f, f2;
	}

	// ------------------------------------------------------------------------------------------------ add

	static void add(Edit e) throws EditError {
		Report r = e.scope();
		if (e.json.get("copy") != null) throw new EditError(e.label() + ": add with a copy is not possible on summary in RptKit (use the Crystal Reports designer)");
		Map<String, Object> v = e.values();
		Spec s = new Spec();
		s.op = 0;
		for (String k : v.keySet()) {
			switch (k) {
			case "SummarizedField": case "Operation": case "OperationParameter": case "SecondarySummarizedField": case "Group": break;
			default:
				if (("," + KEYS.replace(" ", "") + ",").contains("," + k + ","))
					throw new EditError(e.label() + ": " + k + " is not possible on a new summary in RptKit (use the Crystal Reports designer)");
				throw new EditError(e.label() + ": SummaryField has no property " + k + " that can be set (it has " + KEYS + ")");
			}
		}
		if (v.containsKey("Operation")) s.op = Val.enumeration(new Path("Operation"), v.get("Operation"), OPS);
		if (v.containsKey("OperationParameter")) s.nth = Val.integer(new Path("OperationParameter"), v.get("OperationParameter"));
		if (v.containsKey("Group") && v.get("Group") != null) {
			int g = Val.integer(new Path("Group"), v.get("Group"));
			if (g < 1 || g > r.groups.size()) throw new EditError(e.label() + ": Group: " + groupCount(r) + ", numbered from 1");
			s.group = g - 1;
		}
		Object sf = v.get("SummarizedField");
		if (!(sf instanceof String) || ((String) sf).isEmpty()) throw new EditError(e.label() + ": The summarized field is not defined in the data definition.");
		s.f = resolve(e, r, (String) sf, "SummarizedField");
		if (v.get("SecondarySummarizedField") instanceof String && !((String) v.get("SecondarySummarizedField")).isEmpty())
			s.f2 = resolve(e, r, (String) v.get("SecondarySummarizedField"), "SecondarySummarizedField");
		check(e, s);
		String label = label(s);
		// the same name in the same group (oracle: rt.rpt takes a grand Sum of @Num beside its group's)
		for (Report.Summary x : r.summaries) {
			if (x.owner != 2 && x.group == s.group && label.equals(labelOf(x))) throw new EditError(e.label() + ": The result field already exists.");
		}
		Report.Section sec = footer(r, s.group);
		if (sec == null) throw new EditError(e.label() + ": the report has no " + (s.group < 0 ? "report footer" : "footer for group " + (s.group + 1)));
		try {
			append(e, r, s);
			markUsed(e, s);
			String obj = objectName(e.scope(), s, r);
			int[] at = place(sec);
			addObject(e, sec.name, obj, LogicInspect.summaryText(e.scope(), e.scope().summaries.get(indexOf(e.scope(), s))), at,
					numeric(s.f.valueType));
		} catch (IOException x) {
			throw new EditError(e.label() + ": " + x.getMessage());
		}
		e.change(e.label() + ": added");
	}

	static NewObjects.FieldRef resolve(Edit e, Report r, String f, String key) throws EditError {
		NewObjects.FieldRef x;
		try {
			x = NewObjects.fieldOrNew(e, r, f);
		} catch (EditError err) {
			throw new EditError(e.label() + ": " + err.getMessage());
		}
		if (x == null) throw new EditError(e.label() + ": " + key + ": no field " + f);
		String bad = e.label() + (key.startsWith("Secondary") ? ": The secondary summarized field is not valid." : ": The summarized field is not valid.");
		if (x.kind == 3 || x.kind == 2) throw new EditError(e.label() + ": The summarized field is not defined in the data definition.");
		if (x.kind != 0 && x.kind != 1) throw new EditError(bad);
		if (x.kind == 0 && x.valueType == 13) throw new EditError(bad);
		if (x.kind == 1 && !summarizable(r, r.formula(x.ref.substring(1)))) throw new EditError(bad);
		// a database field the report does not use yet joins the field block (oracle v075: nosort1)
		try {
			NewObjects.addDbField(e, r, x, true);
		} catch (EditError err) {
			throw new EditError(e.label() + ": " + err.getMessage());
		}
		return x;
	}

	/** A formula can be summarized when it reads the database and is not worked out while printing (API.md, check). */
	static boolean summarizable(Report r, Report.Formula f) {
		if (f == null) return false;
		FormulaChecker.Result c = Fx.check(r, f.text, f.basic, FormulaChecker.Context.FORMULA);
		if (!c.noErrors()) return true;
		boolean[] fl = Fx.flags(r, f.text, f.basic, c, new HashMap<>(), new java.util.HashSet<>());
		return fl[0] && !fl[1] && !fl[2];
	}

	static void check(Edit e, Spec s) throws EditError {
		if (s.op == 19) throw new EditError(e.label() + ": The summary operation is not valid.");
		if (numericOnly(s.op) && !numeric(s.f.valueType))
			throw new EditError(e.label() + ": The summary operation is not valid. It requires a numeric summarized field.");
		if ((s.op == 15 || s.op == 16 || s.op == 18) && (s.nth < 1 || s.nth > 100))
			throw new EditError(e.label() + ": The parameter for the Nth operations has to be between 1 and 100.");
		if (LogicInspect.twoFieldOp(s.op)) {
			if (s.f2 == null) throw new EditError(e.label() + ": The secondary summarized field is not valid.");
			if (!numeric(s.f.valueType) || !numeric(s.f2.valueType))
				throw new EditError(e.label() + ": The summary operation is not valid. It requires a numeric summarized field.");
		}
		if (s.op == 14 && (s.nth < 0 || s.nth > 100)) throw new EditError(e.label() + ": The parameter for the Nth operations has to be between 1 and 100.");
	}

	/** The summary's name, as its 113 holds it: "Sum of @x", "Cor of @x with @y", "Nth largest (N = 3) of @x". */
	static String label(Spec s) {
		String w = LABEL[s.op];
		if (s.op == 14) w += " (P = " + s.nth + ")";
		else if (s.op == 15 || s.op == 16 || s.op == 18) w += " (N = " + s.nth + ")";
		String t = w + " of " + s.f.ref;
		if (LogicInspect.twoFieldOp(s.op) && s.f2 != null) t += " with " + s.f2.ref;
		return t;
	}

	/** An existing summary's name: its 113's, or (designer form leaves it empty) the one its parts give. */
	static String labelOf(Report.Summary x) {
		if (x.name != null && !x.name.isEmpty()) return x.name;
		return partsLabel(x);
	}

	/**
	 * A summary's name as its parts give it now: the name the runtime writes where a formula depends on the summary. Its
	 * 113 keeps the name it was made with (oracle: c1, Alias Inv: the 113 stays "Max of Electric_Invoicing.MeterDate",
	 * the formula's dependency becomes "Max of Inv.MeterDate").
	 */
	static String partsLabel(Report.Summary x) {
		if (x.operation < 0 || x.operation >= LABEL.length || LABEL[x.operation] == null || x.field == null || x.field.isEmpty()) return "";
		Spec s = new Spec();
		s.op = x.operation;
		s.nth = x.nth;
		s.f = new NewObjects.FieldRef();
		s.f.ref = x.field;
		if (x.field2 != null && !x.field2.isEmpty()) {
			s.f2 = new NewObjects.FieldRef();
			s.f2.ref = x.field2;
		}
		return label(s);
	}

	/** Value type, length and bytes of the result. */
	static int[] type(Spec s) {
		int vt = s.f.valueType;
		switch (s.op) {
		case 6: case 9: return new int[] {4, 4, 4};
		case 4: case 5: case 15: case 16: case 17: case 18: {
			if (vt == 11) return new int[] {11, 255, 131070};
			// a whole number becomes a number (oracle gs2: Maximum of a long field is 6, 8, 8)
			if (vt >= 0 && vt <= 5) return new int[] {6, 8, 8};
			int[] l = lengthOf(vt);
			return new int[] {vt, l[0], l[1]};
		}
		case 0: case 1: case 13: case 15 + 100:
			if (vt == 7) return new int[] {7, 8, 8};
			return new int[] {6, 8, 8};
		default: return new int[] {6, 8, 8};
		}
	}

	static int[] lengthOf(int vt) {
		switch (vt) {
		case 0: case 1: return new int[] {1, 1};
		case 2: case 3: return new int[] {2, 2};
		case 4: case 5: return new int[] {4, 4};
		case 8: return new int[] {1, 1};
		case 9: case 10: return new int[] {4, 4};
		case 15: return new int[] {8, 8};
		default: return new int[] {8, 8};
		}
	}

	/** Appends the 127 after the last one (or where it belongs in the field block) and counts it. */
	static Tslv.Record append(Edit e, Report r, Spec s) throws IOException, EditError {
		Rec block = r.fieldBlock;
		if (block == null) throw new EditError(e.label() + ": the report has no field block");
		Records rs = e.doc.contents(r);
		// a string summary of a database field takes the field's length (oracle gs2 0054: 11 chars, 22 bytes)
		int[] t = RunningTotalHandlers.type(e.scope(), s); // the model as it is now (a database field just added)
		byte[] own113 = Bytes.cat(Bytes.str(""), new byte[] {(byte) t[0], (byte) (t[1] >> 8), (byte) t[1]}, Bytes.str(SdkDefaults.on(e) ? "" : label(s)), int32(t[2]));
		byte[] own126 = Bytes.cat(new byte[] {(byte) s.op, 0, (byte) (s.nth >> 8), (byte) s.nth}, Bytes.str(s.f.ref),
				new byte[] {(byte) s.f.kind, (byte) (s.f.index >> 8), (byte) s.f.index},
				s.f2 == null ? Bytes.cat(Bytes.str(""), new byte[] {0, (byte) 0xff, (byte) 0xff})
						: Bytes.cat(Bytes.str(s.f2.ref), new byte[] {(byte) s.f2.kind, (byte) (s.f2.index >> 8), (byte) s.f2.index}),
				new byte[4]);
		byte[] own127 = {0, 1, (byte) ((s.group + 1) >> 8), (byte) (s.group + 1)};
		Tslv.Record rec = NewObjects.rec(127, NewObjects.rec(126, NewObjects.rec(113, own113), own126), own127);
		// after the last report or chart summary (127 own [0..1] 1 or 2), before the cross-tabs' (0) (oracle: 3 balance
		// sheet, whose 127s are all a cross-tab's, takes the new one first); else after the kinds before it (115, 119, 120)
		Rec after = null, firstCt = null;
		int at = 0, n = 0;
		for (Report.Summary x : r.summaries) {
			if (x.owner != 0) { after = x.rec; at = n + 1; }
			else if (firstCt == null && after == null) firstCt = x.rec;
			n++;
		}
		if (after == null && firstCt == null) for (Rec k : block.kids) if (k.tag == 115 || k.tag == 119 || k.tag == 120) after = k;
		int pos = after != null ? rs.end(after.src) + 1 : firstCt != null ? rs.indexOf(firstCt.src) : rs.indexOf(block.src) + 1;
		// the summaries after it move up one
		Map<String, int[]> moves = new HashMap<>();
		for (int i = r.summaries.size() - 1; i >= at; i--) {
			String l = labelOf(r.summaries.get(i));
			if (!l.isEmpty()) moves.put(l + "\0" + i, new int[] {i, i + 1});
		}
		if (!moves.isEmpty()) Refs.each(Refs.streams(e.doc, r), (tag, own) -> Refs.renumber(own, moves, 2, tag));
		List<Tslv.Record> one = new ArrayList<>();
		one.add(rec);
		rs.insert(pos, one);
		count(block, 8, +1);
		FormulaHandlers.reload(e);
		return rec;
	}

	/** The index of the summary a spec describes (a report's, not a cross-tab's). */
	static int indexOf(Report r, Spec s) {
		String l = label(s);
		for (int i = r.summaries.size() - 1; i >= 0; i--) {
			Report.Summary x = r.summaries.get(i);
			if (x.owner == 1 && x.group == s.group && l.equals(labelOf(x))) return i;
		}
		return r.summaries.size() - 1;
	}

	static byte[] int32(int v) { byte[] b = new byte[4]; Bytes.put32(b, 0, v); return b; }

	/** The field block's count at off in its 110 own (8: summaries). */
	static void count(Rec block, int off, int by) {
		Layered fb = new Layered(block.src);
		int lv = fb.level(110);
		if (lv < 0) return;
		byte[] b = Bytes.copy(fb.own(lv));
		Bytes.put16(b, off, Bytes.u16(b, off) + by);
		fb.setOwn(lv, b);
		fb.commit();
	}

	/** A formula a summary is now on is used: the runtime writes its dependencies and flags. */
	static void markUsed(Edit e, Spec s) throws EditError {
		for (NewObjects.FieldRef f : new NewObjects.FieldRef[] {s.f, s.f2}) {
			if (f == null || f.kind != 1) continue;
			Report.Formula fo = e.scope().formula(f.ref.substring(1));
			if (fo == null || !fo.dependencies.isEmpty()) continue;
			Fx.write(e.scope(), fo.rec.src, fo.text, fo.basic, fo.defaultForNulls, 0, FormulaChecker.Context.FORMULA, true, FormulaHandlers.evaluates(e));
			FormulaHandlers.reload(e);
			ObjectAddHandlers.staleFormula(e, e.scope(), fo.name);
		}
	}

	/** The first section of the group's footer area, or of the report footer. */
	static Report.Section footer(Report r, int group) {
		for (Report.Area a : r.areas) {
			boolean ok = group < 0 ? a.kind.equals("ReportFooter") : a.kind.equals("GroupFooter") && a.groupNumber == group + 1;
			if (ok && !a.sections.isEmpty()) return a.sections.get(0);
		}
		return null;
	}

	/** Left and top of the new field object (Insert Summary's placing). */
	static int[] place(Report.Section sec) {
		// the rightmost field object of the lowest row (the greatest top) (oracle: ProductionOrder, whose wide field sits
		// 3 twips higher than the narrow one the summary follows)
		// When it does not fit beside it, a new row: that row's top, the tallest field object's height and 144 (oracle:
		// AccountBalance, 1970 + 1525 + 144)
		Report.Obj right = null;
		int tallest = 0;
		for (Report.Obj o : sec.objects) {
			if (o.rec == null || o.rec.tag != 159) continue;
			if (right == null || o.top > right.top || o.top == right.top && o.left + o.width > right.left + right.width) right = o;
			tallest = Math.max(tallest, o.height);
		}
		if (right == null) return new int[] {0, 0};
		int left = right.left + right.width + 144;
		if (left + 2000 > sec.width) return new int[] {0, right.top + tallest + 144};
		return new int[] {left, right.top};
	}

	/** The new field object's name: the operation's words, the short names of the fields and the group's field, then a number. */
	static String objectName(Report now, Spec s, Report before) {
		StringBuilder b = new StringBuilder(OBJECT[s.op]);
		if (s.op == 14 || s.op == 15 || s.op == 16 || s.op == 18) b.append(s.nth);
		b.append(clean(LogicInspect.shortName(s.f.ref)));
		if (LogicInspect.twoFieldOp(s.op) && s.f2 != null) b.append(clean(LogicInspect.shortName(s.f2.ref)));
		if (s.group >= 0) b.append(clean(LogicInspect.shortName(now.groups.get(s.group).field)));
		String base = b.toString();
		for (int n = 1;; n++) if (Parts.object(now, base + n) == null) return base + n;
	}

	static String clean(String s) {
		StringBuilder b = new StringBuilder();
		for (char c : s.toCharArray()) if (Character.isLetterOrDigit(c) || c == '_') b.append(c);
		return b.toString();
	}

	/** Adds the field object through add object, as Insert Summary does. */
	static void addObject(Edit e, String section, String name, String field, int[] at, boolean plainInt) throws EditError {
		Map<String, Object> j = new LinkedHashMap<>();
		j.put("add", "object:" + name);
		j.put("kind", "field");
		j.put("section", section);
		Map<String, Object> vals = new LinkedHashMap<>();
		vals.put("Field", field);
		vals.put("Left", at[0]);
		vals.put("Top", at[1]);
		vals.put("Width", 2000);
		vals.put("Height", 250);
		j.put("values", vals);
		Edit sub = new Edit(e.doc, e.number, j, "add", "object:" + name, e.scope, e.scopePrefix, "object", name);
		try {
			ObjectAddHandlers.add(sub);
		} catch (EditError x) {
			throw new EditError(e.label() + ": " + x.getMessage());
		}
		e.warnings.addAll(sub.warnings);
		FormulaHandlers.reload(e);
		// Insert Summary's whole-number format: its second 249 shows thousands separators, unless the summarized field
		// is a number itself (oracle: Count of a string field or formula in rt.rpt, JournalEntry, BOM: separators;
		// Count of Activity's long {Data.ActivityNo}, SalesOpportunity's and 3 balance sheet's numbers: the add-object
		// template's)
		if (!plainInt) try {
			Report.Obj o = Parts.object(e.scope(), name);
			Records rs = e.doc.contents(e.scope());
			boolean ch = false;
			for (Tslv.Record rec : rs.group(o.rec.src)) {
				if (rec.tag() != 249 || rec.length() == 0) continue;
				Layered l = new Layered(rec);
				int lv = l.level(248);
				if (lv < 0 || !java.util.Arrays.equals(l.own(lv), INT_PLAIN)) continue;
				l.setOwn(lv, INT_SUMMARY.clone());
				l.commit();
				ch = true;
			}
			if (ch) FormulaHandlers.reload(e);
		} catch (IOException x) {
			throw new EditError(e.label() + ": " + x.getMessage());
		}
		// Insert Summary leaves room below the new object: the section is at least its bottom and 144 twips
		Report.Section sec = Parts.section(e.scope(), section);
		int[] hc = NewObjects.heightCount(sec.rec.src);
		if (hc[0] < at[1] + 250 + 144) {
			NewObjects.setHeightCount(sec.rec.src, at[1] + 250 + 144, null);
			FormulaHandlers.reload(e);
		}
	}

	static final byte[] INT_PLAIN = NewObjects.hex("0000010001000000000b00000000000000022c00000000022e00000000022400000000010000000000113c44656661756c7420466f726d61743e00000000000001000000000100");
	static final byte[] INT_SUMMARY = NewObjects.hex("0000010001000100000b00000000000000022c00000000022e00000000022400000100000000000000113c44656661756c7420466f726d61743e00000000000001000000000100");

	// ------------------------------------------------------------------------------------------------ set and remove

	/** The summary summary:n names (n counts the summaries field objects show, in their order). */
	static int find(Edit e) throws EditError {
		Report r = e.scope();
		int n = Inspect0.number(e.name);
		List<Integer> l = LogicInspect.shown(r);
		if (n < 1 || n > l.size()) throw new EditError(e.label() + ": no summary " + e.name);
		return l.get(n - 1);
	}

	static void set(Edit e) throws EditError {
		Report r = e.scope();
		int idx = find(e);
		Report.Summary old = r.summaries.get(idx);
		Map<String, Object> v = e.values();
		Spec s = new Spec();
		s.op = old.operation;
		s.nth = old.nth;
		s.group = old.group;
		s.f = refOf(e, r, old.field, old.fieldKind, old.fieldIndex);
		s.f2 = old.field2 == null || old.field2.isEmpty() ? null : refOf(e, r, old.field2, old.field2Kind, old.field2Index);
		List<String> keys = new ArrayList<>(v.keySet());
		for (String k : keys) {
			switch (k) {
			case "Operation": s.op = Val.enumeration(new Path("Operation"), v.get(k), OPS); break;
			case "OperationParameter": s.nth = Val.integer(new Path("OperationParameter"), v.get(k)); break;
			case "SummarizedField":
				if (!(v.get(k) instanceof String)) throw new EditError(e.label() + ": The summarized field is not defined in the data definition.");
				s.f = resolve(e, r, (String) v.get(k), "SummarizedField");
				break;
			case "SecondarySummarizedField":
				s.f2 = v.get(k) instanceof String && !((String) v.get(k)).isEmpty() ? resolve(e, r, (String) v.get(k), "SecondarySummarizedField") : null;
				break;
			case "Group": {
				// the group number is checked first (oracle: "Group: there are 0 groups, numbered from 1")
				if (v.get(k) != null) {
					int g = Val.integer(new Path("Group"), v.get(k));
					if (g < 1 || g > r.groups.size()) throw new EditError(e.label() + ": Group: " + groupCount(r) + ", numbered from 1");
				}
				throw new EditError(e.label() + ": The summary field group cannot be changed.");
			}
			default:
				if (("," + KEYS.replace(" ", "") + ",").contains("," + k + ","))
					throw new EditError(e.label() + ": " + k + " is not possible on summary in RptKit (use the Crystal Reports designer)");
				throw new EditError(e.label() + ": SummaryField has no property " + k + " that can be set (it has " + KEYS + ")");
			}
		}
		check(e, s);
		String oldLabel = labelOf(old);
		String nu = label(s);
		// set looks the new name up among the summaries the report shows, its own included (oracle: g.rpt, a summary set
		// to what it is; JournalEntry, set to another shown one; Documents takes a twin of one no object shows)
		if (v.containsKey("SummarizedField") || v.containsKey("SecondarySummarizedField") || v.containsKey("Operation") || v.containsKey("OperationParameter")) {
			for (int i : LogicInspect.shown(r)) {
				Report.Summary x = r.summaries.get(i);
				if (x.owner == 1 && x.group == s.group && nu.equals(labelOf(x))) throw new EditError(e.label() + ": The summary field already exists.");
			}
		}
		if (!nu.equals(oldLabel) || s.op != old.operation || s.nth != old.nth) {
			try {
				repoint(e, idx, s);
			} catch (IOException x) {
				throw new EditError(e.label() + ": " + x.getMessage());
			}
		}
		e.change(e.label() + ": set " + String.join(", ", Edit.hashOrder(keys)));
	}

	static NewObjects.FieldRef refOf(Edit e, Report r, String ref, int kind, int index) {
		NewObjects.FieldRef x = new NewObjects.FieldRef();
		x.ref = ref;
		x.kind = kind;
		x.index = index;
		x.valueType = 6;
		if (kind == 1) {
			Report.Formula f = r.formula(ref.substring(1));
			if (f != null) { x.valueType = f.valueType; x.index = f.index; }
		} else if (kind == 0 && index >= 0 && index < r.dbFields.size()) x.valueType = r.dbFields.get(index).valueType;
		return x;
	}

	/** A new 127 for the changed summary; the field objects and condition formulas move to it; the old one goes when unused. */
	static void repoint(Edit e, int idx, Spec s) throws IOException, EditError {
		Report r = e.scope();
		Report.Summary old = r.summaries.get(idx);
		String oldLabel = labelOf(old);
		append(e, r, s);
		markUsed(e, s);
		Report now = e.scope();
		int ni = indexOf(now, s);
		String nu = label(s);
		Records rs = e.doc.contents(now);
		for (Tslv.Record rec : rs.list()) {
			if (rec.length() == 0) continue;
			int t = rec.tag();
			boolean objectRef = t == 159 || t == 196;
			// every formula's dependency on it follows (oracle: JournalEntry's user formula Display_String and its
			// condition formulas)
			// (the field block's 119s only: a group's Top N formula keeps the old one, as its group sort does; oracle rt.rpt)
			boolean cond = false;
			if (t == 119) for (Report.Formula f : now.formulas) if (f.rec != null && f.rec.src == rec) cond = true;
			if (!objectRef && !cond) continue;
			Layered l = new Layered(rec);
			boolean ch = false;
			for (int i = 0; i < l.levels(); i++) {
				byte[] own = l.own(i);
				byte[] n2 = swap(own, oldLabel, idx, nu, ni, objectRef && i == 0);
				if (n2 != null) { l.setOwn(i, n2); ch = true; }
			}
			if (ch) l.commit();
		}
		FormulaHandlers.reload(e);
		dropIfUnused(e, idx, true);
	}

	/** Replaces the references (kind 2) to a summary by name and index. */
	static byte[] swap(byte[] own, String old, int oi, String nu, int ni, boolean tail) {
		List<int[]> at = Refs.names(own);
		byte[] b = own;
		boolean any = false;
		for (int i = at.size() - 1; i >= 0; i--) {
			int q = at.get(i)[0], n = at.get(i)[1];
			if (q + 4 + n > b.length) continue;
			// a condition formula's dependency names it with index -1 (oracle: JournalEntry's Display_String)
			boolean loose = Refs.isRef(b, q, n, 2, 0xffff);
			if (!Refs.text(b, q, n).equals(old) || !(Refs.isRef(b, q, n, 2, oi) || loose)) continue;
			int e = q + 4 + n;
			boolean u8 = (b[e] & 0xff) == 2;
			b = Bytes.splice(b, q, 4 + n, Bytes.str(nu));
			int e2 = q + Bytes.strSize(b, q);
			if (!loose) {
				if (u8) Bytes.put16(b, e2 + 1, ni);
				else Bytes.put16(b, e2 + 2, ni);
			}
			if (tail && b.length >= 3 && Bytes.u16(b, b.length - 3) == oi && (b[b.length - 1] & 0xff) == 2) Bytes.put16(b, b.length - 3, ni);
			any = true;
		}
		return any ? b : null;
	}

	/** True when a record other than the 127 itself names the summary. */
	static boolean named(Edit e, Report r, int idx) throws IOException {
		Report.Summary s = r.summaries.get(idx);
		// in the report's records (the saved data's lists in DataSourceManager follow the runtime's recomputation)
		for (Tslv.Record rec : e.doc.contents(r).list()) {
			if (rec.length() == 0 || rec == s.rec.src) continue;
			if (Refs.refers(rec, labelOf(s), 2, idx)) return true;
		}
		return false;
	}

	/** Removes the 127 when nothing names it; the later summaries' indexes move down. */
	static void dropIfUnused(Edit e, int idx) throws IOException, EditError { dropIfUnused(e, idx, false); }

	/** replaced: a new 127 took its place (set), so the count of summaries the saved totals list stays. */
	static void dropIfUnused(Edit e, int idx, boolean replaced) throws IOException, EditError {
		Report r = e.scope();
		if (named(e, r, idx)) return;
		// with saved data the runtime rewrites the saved totals' lists by summary index (DataSourceManager,
		// TotallerStream); the core leaves the unused record where it is, which the runtime reads as before (an unused
		// summary is not listed)
		if (!replaced && e.doc.hasSavedData() && !e.doc.savedDataDropped && inSavedTotals(e, r, idx)) return;
		Records rs = e.doc.contents(r);
		Tslv.Record gone = r.summaries.get(idx).rec.src;
		Map<String, int[]> moves = new HashMap<>();
		for (int i = idx + 1; i < r.summaries.size(); i++) moves.put(labelOf(r.summaries.get(i)) + "\0" + i, new int[] {i, i - 1});
		rs.removeGroup(gone);
		count(r.fieldBlock, 8, -1);
		if (!moves.isEmpty()) {
			Refs.each(Refs.streams(e.doc, r), (tag, own) -> Refs.renumber(own, moves, 2, tag));
		}
		FormulaHandlers.reload(e);
	}

	static void remove(Edit e) throws EditError {
		Report r = e.scope();
		int idx = find(e);
		Report.Summary s = r.summaries.get(idx);
		List<Report.Obj> objs = new ArrayList<>();
		for (Report.Section sec : r.sections()) for (Report.Obj o : sec.objects) if (o.tag == 159 && o.refKind == 2 && o.refIndex == idx) objs.add(o);
		try {
			if (!objs.isEmpty()) {
				StringBuilder w = new StringBuilder();
				for (Report.Obj o : objs) w.append(w.length() == 0 ? "" : ", ").append("object ").append(o.name);
				e.warn(e.label() + ": removing it also removed " + w);
				NewObjects.removeObjects(e, objs);
				FormulaHandlers.reload(e);
			}
			// the group sorts on it (41 in the group's 102)
			Report now = e.scope();
			Records rs = e.doc.contents(now);
			List<Tslv.Record> sorts = new ArrayList<>();
			for (Tslv.Record rec : rs.list()) if (rec.tag() == 41 && rec.length() > 0 && Refs.refers(rec, labelOf(s), 2, idx)) sorts.add(rec);
			for (Tslv.Record rec : sorts) rs.removeGroup(rec);
			if (!sorts.isEmpty()) {
				// the group goes back to its field in ascending order; N and the rest of its 229 stay (oracle v028)
				int gi = s.group;
				List<Rec> g229 = new ArrayList<>();
				for (Rec k : now.body.kids) if (k.tag == 136) for (Rec g : k.kids) if (g.tag == 229) g229.add(g);
				if (gi >= 0 && gi < g229.size()) {
					Tslv.Record rec = g229.get(gi).src;
					rptkit.core.model.GroupRecord gr = rptkit.core.model.GroupRecord.parse(rec.body());
					gr.direction = 0;
					gr.direction2 = 0;
					gr.direction3 = 0;
					rec.setBody(gr.encode());
				}
				// 102 own [40]: the count of group sorts (41s on a summary) (oracle: rt.rpt, gsp probes)
				int left = 0;
				for (Tslv.Record rec : rs.list()) if (rec.tag() == 41 && rec.length() > 0 && summarySort(rec)) left++;
				for (Tslv.Record rec : rs.list()) {
					if (rec.tag() != 102) continue;
					Layered l = new Layered(rec);
					byte[] own = Bytes.copy(l.own(0));
					if (own.length > 40 && (own[40] & 0xff) != left) { own[40] = (byte) left; l.setOwn(0, own); l.commit(); }
					break;
				}
				FormulaHandlers.reload(e);
			}
			// the runtime works the saved totals out again without it (DataSourceManager's lists and the saved records
			// change: oracle base_1, JournalEntry); the core cannot, so where the saved totals hold it the saved data goes
			// (verifier: the totals printed otherwise are another summary's)
			if (e.doc.hasSavedData() && !e.doc.savedDataDropped && inSavedTotals(e, e.scope(), idx))
				e.doc.dropSavedDataAs(SAVED_TOTALS);
			dropIfUnused(e, idx);
		} catch (IOException x) {
			throw new EditError(e.label() + ": " + x.getMessage());
		}
		e.change(e.label() + ": removed");
	}

	/**
	 * The summaries and running totals of a formula whose operation needs a number become a Count, in place, when the
	 * formula no longer gives a number (oracle fx03: 127's 126 own [0] 6; its 113 type long, 4, 4 and name "Count of
	 * @Num"; the 41, field objects and formula dependencies that name "Sum of @Num" follow; a running total's 126 and
	 * 113 likewise, its name kept).
	 */
	static void toCount(Edit e, String formula) throws EditError {
		Report r = e.scope();
		try {
			List<Tslv.Stream> ss = Refs.streams(e.doc, r);
			for (int i = 0; i < r.summaries.size(); i++) {
				Report.Summary sm = r.summaries.get(i);
				if (!FormulaHandlers.sameField(sm.field, formula) || !FormulaHandlers.NUMBER_ONLY.contains(sm.operation)) continue;
				String old = labelOf(sm);
				Layered l = new Layered(sm.rec.src);
				count126(l);
				int l113 = l.level(113);
				byte[] o113 = l.own(l113);
				String nm = Bytes.str(o113, 0);
				Report.Summary x = new Report.Summary();
				x.operation = 6;
				x.field = sm.field;
				x.field2 = sm.field2;
				String nu = labelOf(x);
				l.setOwn(l113, Fx.type113(Bytes.setStr(o113, 0, nm.isEmpty() ? "" : nu), 4, 4, 4));
				l.commit();
				final int idx = i;
				// (a formula that names the summary no longer compiles: its dependencies go as the formula's users' do)
				if (!old.equals(nu)) Refs.each(ss, (tag, own) -> tag == 113 || tag == 118 ? null : swap(own, old, idx, nu, idx, false));
			}
			for (Report.RunningTotal t : r.runningTotals) {
				if (!FormulaHandlers.sameField(t.field, formula) || !FormulaHandlers.NUMBER_ONLY.contains(t.operation)) continue;
				Layered l = new Layered(t.rec.src);
				count126(l);
				int l113 = l.level(113);
				l.setOwn(l113, Fx.type113(l.own(l113), 4, 4, 4));
				l.commit();
			}
		} catch (IOException x) {
			throw new EditError(e.label() + ": " + x.getMessage());
		}
	}

	/** Sets a 126's operation to Count (6). */
	static void count126(Layered l) {
		int l126 = l.level(126);
		byte[] o = Bytes.copy(l.own(l126));
		o[0] = 6;
		l.setOwn(l126, o);
	}

	static final String SAVED_TOTALS = "save: the report's saved data was not kept: its saved totals hold a summary that was removed, and the totals "
			+ "are not worked out again by RptKit. The report shows data again once it is refreshed in the designer or on the server";

	/** True when the saved data's totals list the summary (DataSourceManager: a 20 under 19 names it, kind 2, its index). */
	static boolean inSavedTotals(Edit e, Report r, int idx) throws IOException {
		Report.Summary s = r.summaries.get(idx);
		List<Tslv.Stream> st = Refs.streams(e.doc, r);
		for (int i = 1; i < st.size(); i++)
			for (Tslv.Record rec : st.get(i).records) if (rec.tag() == 20 && rec.length() > 0 && Refs.refers(rec, labelOf(s), 2, idx)) return true;
		return false;
	}

	/** A 41 that sorts groups by a summary: str field, u8 kind 2, u16 index, u8 direction. */
	static boolean summarySort(Tslv.Record rec) {
		byte[] b = new Layered(rec).own(0);
		int q = Bytes.strSize(b, 0);
		return q < b.length && b[q] == 2;
	}

	/** Small helpers shared with inspect. */
	static final class Inspect0 {
		static int number(String s) {
			try {
				return Integer.parseInt(s.trim());
			} catch (NumberFormatException e) {
				return -1;
			}
		}
	}

	static String lower(String s) { return s.toLowerCase(Locale.ROOT); }
}
