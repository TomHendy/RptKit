package rptkit.core.edit;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import rptkit.core.Tslv;
import rptkit.core.formula.FormulaChecker;
import rptkit.core.model.Rec;
import rptkit.core.model.Report;

/**
 * add, set and remove runningtotal:name without the runtime, as the runtime-based RptKit does them (oracle probes in
 * w3/logic x/oc/rt, x/oc/rtm; notes in w3/logic/NOTES.txt).
 *
 * A running total is a 128 in the field block, after the parameters (122): 128 > 126 > 113.
 *   113 own: str name, u8 value type, u16 length, str "" (heading), s32 bytes (as a summary of that operation).
 *   126 own: u8 operation, u8 0, u16 the operation's parameter, str field, u8 kind, s16 index, str second field (or
 *            ""), u8 kind, s16 index, s32 0. The index is the formula's, or the database field's 115 index.
 *   128 own: the reset condition, then the evaluate condition, then u16 0. A condition is u8 type (0 none, 1 a field
 *            changes: str field, u16 kind, s16 index; 2 a group changes: u16 group from 1; 3 a formula: str
 *            "@Running_Total_Condition_Formula", u16 1, s16 index), the formula a hidden 119 of that name.
 * The field block's 110 counts running totals at [14] and formulas at [4].
 */
final class RunningTotalHandlers {
	private RunningTotalHandlers() {}

	public static void register(Registry r) {
		r.verb("add", "runningtotal", RunningTotalHandlers::add);
		r.verb("set", "runningtotal", RunningTotalHandlers::set);
		r.verb("remove", "runningtotal", RunningTotalHandlers::remove);
	}

	static final String KEYS = "Attributes, Description, EvaluateCondition, EvaluateConditionType, FormulaForm, HeadingText, IsPrintTime, IsRecurring, Kind, "
			+ "Length, Name, Operation, OperationParameter, ResetCondition, ResetConditionType, SecondarySummarizedField, SummarizedField, Type";

	static final String HIDDEN = "Running_Total_Condition_Formula";

	/** One condition: what 128 holds for it. */
	static final class Cond {
		int type; // 0 none, 1 field, 2 group, 3 formula
		int group = -1;
		String ref;
		int kind, index = -1;
		String text;
		boolean basic;
	}

	/** What a running total is. */
	static final class Spec {
		final SummaryHandlers.Spec sum = new SummaryHandlers.Spec();
		Cond reset = new Cond(), eval = new Cond();
	}

	static Report.RunningTotal find(Edit e) throws EditError {
		for (Report.RunningTotal t : e.scope().runningTotals) if (t.name.equalsIgnoreCase(e.name)) return t;
		throw new EditError(e.label() + ": no runningtotal " + e.name);
	}

	static void checkKeys(Edit e, Map<String, Object> v) throws EditError {
		for (String k : v.keySet()) {
			switch (k) {
			case "SummarizedField": case "SecondarySummarizedField": case "Operation": case "OperationParameter": case "EvaluateCondition":
			case "ResetCondition": case "Name": case "Type":
				break;
			default:
				if (("," + KEYS.replace(" ", "") + ",").contains("," + k + ","))
					throw new EditError(e.label() + ": " + k + " is not possible on runningtotal in RptKit (use the Crystal Reports designer)");
				throw new EditError(e.label() + ": RunningTotalField has no property " + k + " that can be set (it has " + KEYS + ")");
			}
		}
	}

	// ------------------------------------------------------------------------------------------------ fields and conditions

	/** The summarized field: a database field or a formula that reads the database. */
	static NewObjects.FieldRef summarized(Edit e, Report r, Object v, String key) throws EditError {
		if (!(v instanceof String) || ((String) v).isEmpty()) throw new EditError(e.label() + ": " + key + ": no field " + v);
		String f = (String) v;
		NewObjects.FieldRef x;
		try {
			x = NewObjects.fieldOrNew(e, r, f);
		} catch (EditError err) {
			x = null;
		}
		if (x == null) throw new EditError(e.label() + ": " + key + ": no field " + f);
		String bad = e.label() + (key.startsWith("Secondary") ? ": The secondary summarized field is not valid." : ": The summarized field is not valid.");
		if (x.kind != 0 && x.kind != 1) throw new EditError(bad);
		if (x.kind == 0 && (x.valueType == 13 || x.valueType == 14)) throw new EditError(bad);
		if (x.kind == 1) {
			// a formula that reads the database and is not worked out while printing (its IsRecurring)
			Report.Formula fo = r.formula(x.ref.substring(1));
			boolean ok = fo != null && (fo.recurring != null ? fo.recurring : SummaryHandlers.summarizable(r, fo));
			if (!ok) throw new EditError(bad);
		}
		// a formula is named with its index, as the runtime writes it (rt.rpt R: "@Num" 1 2); with -1 the runtime does
		// not read the new running total in some reports (AccountBalance, tn2, JournalEntry, Activity)
		// a database field the report does not use yet joins the field block (oracle v077: nosort1, gn3)
		try {
			NewObjects.addDbField(e, r, x, false);
		} catch (EditError err) {
			throw new EditError(e.label() + ": " + err.getMessage());
		}
		return x;
	}

	/** A field as the running total's records name it ("@x" -1, "T.F" its 115 index), from what 126 holds. */
	static NewObjects.FieldRef stored(Report r, String ref, int kind, int index) {
		NewObjects.FieldRef x = new NewObjects.FieldRef();
		x.ref = ref;
		x.kind = kind;
		x.index = index;
		x.valueType = 6;
		if (kind == 1 && ref.startsWith("@")) {
			Report.Formula f = r.formula(ref.substring(1));
			if (f != null) x.valueType = f.valueType;
		} else if (kind == 0) {
			if (index >= 0 && index < r.dbFields.size()) x.valueType = r.dbFields.get(index).valueType;
		}
		return x;
	}

	/** A condition as given: null, a group number, a field "{...}", or the text of a formula. */
	static Cond cond(Edit e, Report r, Object v) throws EditError {
		Cond c = new Cond();
		if (v == null) return c;
		if (v instanceof Number) {
			int g = ((Number) v).intValue();
			if (g < 1 || g > r.groups.size()) throw new EditError(e.label() + ": " + SummaryHandlers.groupCount(r) + ", numbered from 1");
			c.type = 2;
			c.group = g - 1;
			return c;
		}
		if (v instanceof Map || v instanceof List) {
			// the runtime-based RptKit takes the JSON text of an object as the formula's text (oracle rtm 0019)
			c.type = 3;
			c.text = compact(v);
			return c;
		}
		String s = String.valueOf(v);
		String t = s.trim();
		if (t.startsWith("{") && t.endsWith("}")) {
			NewObjects.FieldRef x = null;
			try {
				x = NewObjects.fieldOrNew(e, r, t);
			} catch (EditError err) {
				x = null;
			}
			// a database field the report does not use yet: the runtime adds it and makes a field condition (oracle rth
			// ServiceContract_HANA {Header.CardCode})
			if (x != null && x.newDbField != null) NewObjects.addDbField(e, r, x, false);
			if (x != null && (x.kind == 0 || x.kind == 1 || x.kind == 5)) {
				c.type = 1;
				c.ref = x.ref;
				c.kind = x.kind;
				c.index = x.index; // with its index, as the summarized field (oracle: tn2)
				return c;
			}
		}
		c.type = 3;
		c.text = s;
		return c;
	}

	static byte[] condBytes(Cond c, int formulaIndex) {
		switch (c.type) {
		case 1: return Bytes.cat(new byte[] {1}, Bytes.str(c.ref), new byte[] {(byte) c.kind, (byte) (c.index >> 8), (byte) c.index});
		case 2: return new byte[] {2, (byte) ((c.group + 1) >> 8), (byte) (c.group + 1)};
		case 3: return Bytes.cat(new byte[] {3}, Bytes.str("@" + HIDDEN), new byte[] {1, (byte) (formulaIndex >> 8), (byte) formulaIndex});
		default: return new byte[] {0};
		}
	}

	static byte[] own126(SummaryHandlers.Spec s) {
		NewObjects.FieldRef f = s.f, f2 = s.f2;
		return Bytes.cat(new byte[] {(byte) s.op, 0, (byte) (s.nth >> 8), (byte) s.nth}, Bytes.str(f.ref),
				new byte[] {(byte) f.kind, (byte) (f.index >> 8), (byte) f.index},
				f2 == null ? Bytes.cat(Bytes.str(""), new byte[] {0, (byte) 0xff, (byte) 0xff})
						: Bytes.cat(Bytes.str(f2.ref), new byte[] {(byte) f2.kind, (byte) (f2.index >> 8), (byte) f2.index}),
				new byte[4]);
	}

	/**
	 * The result's value type, length and bytes: a summary's, but an operation that keeps the field's type keeps a
	 * database string field's length (oracle rt 0051: Maximum of a 22-byte field is 11 characters, 22 bytes).
	 */
	static int[] type(Report r, SummaryHandlers.Spec s) {
		int[] t = SummaryHandlers.type(s);
		if (t[0] == 11 && s.f != null && s.f.kind == 0 && s.f.index >= 0 && s.f.index < r.dbFields.size()) {
			int b = r.dbFields.get(s.f.index).length;
			if (b > 0 && b < 131070) return new int[] {11, b / 2, b};
		}
		return t;
	}

	static byte[] own113(Report r, String name, SummaryHandlers.Spec s) {
		int[] t = type(r, s);
		return Bytes.cat(Bytes.str(name), new byte[] {(byte) t[0], (byte) (t[1] >> 8), (byte) t[1]}, Bytes.str(""), SummaryHandlers.int32(t[2]));
	}

	// ------------------------------------------------------------------------------------------------ hidden formulas

	/** Adds a hidden condition formula after the last 119 and counts it; its index. */
	static int addHidden(Edit e, Report r, String text, boolean compiled) throws EditError {
		Rec block = r.fieldBlock;
		Records rs = FormulaHandlers.contents(e, r);
		Tslv.Record template = null;
		Rec last = null;
		for (Rec k : block.kids) if (k.tag == 119) { last = k; template = k.src; }
		Tslv.Record rec = template != null ? Records.copy(template) : ConditionHandlers.fresh119();
		Layered l = new Layered(rec);
		l.setOwn(l.level(113), Bytes.cat(Bytes.str(HIDDEN), new byte[] {11, 0, (byte) 255}, Bytes.str(""), new byte[] {0, 1, (byte) 0xff, (byte) 0xfe}));
		byte[] opt = new byte[20];
		opt[0] = 8;
		l.setOwn(l.level(118), Fx.own118(new ArrayList<>(), text, opt));
		l.setOwn(0, new byte[4]);
		l.commit();
		int pos;
		if (last != null) pos = rs.end(last.src) + 1;
		else {
			Rec after = null;
			for (Rec k : block.kids) if (k.tag == 115) after = k;
			pos = after != null ? rs.end(after.src) + 1 : rs.indexOf(block.src) + 1;
		}
		List<Tslv.Record> one = new ArrayList<>();
		one.add(rec);
		rs.insert(pos, one);
		FormulaHandlers.count(block, +1);
		int index = r.formulas.size();
		if (compiled) compile(r, rec, text, false);
		return index;
	}

	/**
	 * A condition formula of a running total a field object shows: the runtime compiles it when it is set (Boolean
	 * type, its flags); one nothing shows keeps the uncompiled form (oracle rt 0021, 0029 against rtm 0031).
	 */
	static void compile(Report r, Tslv.Record rec, String text, boolean basic) {
		ConditionHandlers.Checked c = ConditionHandlers.check(r, text, basic, 0);
		Layered l = new Layered(rec);
		int l113 = l.level(113), l118 = l.level(118);
		l.setOwn(l113, Fx.type113(l.own(l113), 8, 2, 2));
		byte[] opt = new byte[20];
		opt[0] = 8;
		opt[7] = (byte) (c.typeOk ? 1 : 0);
		opt[16] = (byte) (basic ? 1 : 0);
		l.setOwn(l118, Fx.own118(new ArrayList<>(), text, opt));
		l.commit();
	}

	/** Sets the text of a hidden condition formula. */
	static void setHidden(Report r, Tslv.Record rec, String text, boolean basic, boolean compiled) {
		Layered l = new Layered(rec);
		int l118 = l.level(118);
		byte[] opt = Fx.options(l.own(l118));
		opt[16] = (byte) (basic ? 1 : 0);
		if (!compiled) {
			l.setOwn(l118, Fx.own118(new ArrayList<>(), text, opt));
			l.commit();
			return;
		}
		l.setOwn(l118, Fx.own118(new ArrayList<>(), text, opt));
		l.commit();
		compile(r, rec, text, basic);
	}

	/** True when a field object or a text's field element shows the running total. */
	static boolean shown(Report r, String name) {
		for (Report.Section s : r.sections()) for (Report.Obj o : s.objects) {
			if (o.tag == 159 && o.refKind == 9 && o.dataSource != null && o.dataSource.equalsIgnoreCase("{#" + name + "}")) return true;
		}
		return false;
	}

	// ------------------------------------------------------------------------------------------------ add

	static void add(Edit e) throws EditError {
		Report r = e.scope();
		String name = e.name;
		if (name.contains("{") || name.contains("}")) throw new EditError(e.label() + ": The name of a formula, parameter or running total field cannot include { and }");
		if (name.trim().isEmpty()) throw new EditError(e.label() + ": a new running total needs a name: runningtotal:<name>");
		for (Report.RunningTotal t : r.runningTotals) if (t.name.equalsIgnoreCase(name)) throw new EditError(e.label() + ": The running total field already exists.");
		Map<String, Object> v = e.values();
		checkKeys(e, v);
		Spec s = new Spec();
		Object copy = e.json.get("copy");
		if (copy != null) {
			String c = String.valueOf(copy);
			if (!e.scopePrefix.isEmpty() && c.regionMatches(true, 0, e.scopePrefix, 0, e.scopePrefix.length())) c = c.substring(e.scopePrefix.length());
			if (c.regionMatches(true, 0, "subreport:", 0, 10) || !c.regionMatches(true, 0, "runningtotal:", 0, 13))
				throw new EditError(e.label() + ": add with a copy from " + c + " is not possible in RptKit (use the Crystal Reports designer)");
			Report.RunningTotal src = null;
			for (Report.RunningTotal t : r.runningTotals) if (t.name.equalsIgnoreCase(c.substring(13))) src = t;
			if (src == null) throw new EditError(e.label() + ": no runningtotal " + c.substring(13));
			from(r, src, s);
		} else if (!v.containsKey("SummarizedField") || !v.containsKey("Operation")) {
			throw new EditError(e.label() + ": a new running total needs SummarizedField and Operation");
		}
		apply(e, r, v, s);
		try {
			write(e, r, name, s, null);
		} catch (IOException x) {
			throw new EditError(e.label() + ": " + x.getMessage());
		}
		e.change(e.label() + ": added");
	}

	/** A spec from an existing running total. */
	static void from(Report r, Report.RunningTotal t, Spec s) {
		s.sum.op = t.operation;
		s.sum.nth = t.nth;
		s.sum.f = stored(r, t.field, t.fieldKind, t.fieldIndex);
		s.sum.f2 = t.field2 == null || t.field2.isEmpty() ? null : stored(r, t.field2, t.field2Kind, t.field2Index);
		s.reset = condOf(r, t.resetType, t.resetGroup, t.resetText, t.resetFormula, t.resetKind, t.resetIndex);
		s.eval = condOf(r, t.evalType, t.evalGroup, t.evalText, t.evalFormula, t.evalKind, t.evalIndex);
	}

	static Cond condOf(Report r, int type, int group, String text, int formula, int kind, int index) {
		Cond c = new Cond();
		c.type = type;
		if (type == 2) c.group = group;
		else if (type == 1) {
			c.ref = text;
			c.kind = kind;
			c.index = index;
		} else if (type == 3) {
			Report.Formula f = formula >= 0 && formula < r.formulas.size() ? r.formulas.get(formula) : null;
			c.text = f == null ? "" : f.text;
			c.basic = f != null && f.basic;
		}
		return c;
	}

	/** Sets the values on a spec, in the order the runtime-based RptKit checks them. */
	static void apply(Edit e, Report r, Map<String, Object> v, Spec s) throws EditError {
		if (v.containsKey("Operation")) s.sum.op = Val.enumeration(new Path("Operation"), v.get("Operation"), SummaryHandlers.OPS);
		if (v.containsKey("OperationParameter")) s.sum.nth = Val.integer(new Path("OperationParameter"), v.get("OperationParameter"));
		if (v.containsKey("SummarizedField")) s.sum.f = summarized(e, r, v.get("SummarizedField"), "SummarizedField");
		if (v.containsKey("SecondarySummarizedField"))
			s.sum.f2 = v.get("SecondarySummarizedField") instanceof String && !((String) v.get("SecondarySummarizedField")).isEmpty()
					? summarized(e, r, v.get("SecondarySummarizedField"), "SecondarySummarizedField") : null;
		if (v.containsKey("ResetCondition")) s.reset = cond(e, r, v.get("ResetCondition"));
		if (v.containsKey("EvaluateCondition")) s.eval = cond(e, r, v.get("EvaluateCondition"));
		SummaryHandlers.check(e, s.sum);
	}

	/** Writes a new 128 (old null) or rewrites one. */
	static void write(Edit e, Report r, String name, Spec s, Report.RunningTotal old) throws IOException, EditError {
		Records rs = e.doc.contents(r);
		Rec block = r.fieldBlock;
		if (block == null) throw new EditError(e.label() + ": the report has no field block");
		// the condition formulas, reset first (the order the runtime reads them in when their index is -1)
		// set compiles a new condition formula (Boolean, its flags), add and copy do not; a formula set again keeps the
		// form it had (oracle rt 0021, 0029, 0074 against rtm 0031)
		boolean compiled = old != null;
		int ri = hidden(e, r, s.reset, old == null ? 0 : old.resetType, old == null ? -1 : old.resetFormula, compiled);
		Report now = e.scope();
		int ei = hidden(e, now, s.eval, old == null ? 0 : old.evalType, old == null ? -1 : old.evalFormula, compiled);
		now = e.scope();
		byte[] own128 = Bytes.cat(condBytes(s.reset, ri), condBytes(s.eval, ei), new byte[2]);
		if (old == null) {
			Tslv.Record rec = NewObjects.rec(128, NewObjects.rec(126, NewObjects.rec(113, own113(now, name, s.sum)), own126(s.sum)), own128);
			Rec after = null;
			for (Rec k : now.fieldBlock.kids) if (k.tag == 115 || k.tag == 119 || k.tag == 120 || k.tag == 121 || k.tag == 122 || k.tag == 127 || k.tag == 128) after = k;
			Records rs2 = e.doc.contents(now);
			int pos = after != null ? rs2.end(after.src) + 1 : rs2.indexOf(now.fieldBlock.src) + 1;
			List<Tslv.Record> one = new ArrayList<>();
			one.add(rec);
			rs2.insert(pos, one);
			SummaryHandlers.count(now.fieldBlock, 14, +1);
		} else {
			Report.RunningTotal t = null;
			for (Report.RunningTotal x : now.runningTotals) if (x.name.equals(old.name)) t = x;
			Layered l = new Layered(t.rec.src);
			l.setOwn(0, own128);
			l.setOwn(l.level(126), own126(s.sum));
			byte[] o113 = l.own(l.level(113));
			int[] ty = type(now, s.sum);
			l.setOwn(l.level(113), Fx.type113(o113, ty[0], ty[1], ty[2]));
			l.commit();
		}
		FormulaHandlers.reload(e);
	}

	/** The index of a condition's formula: a new hidden 119, or the old one with its new text; -1 for other kinds. */
	static int hidden(Edit e, Report r, Cond c, int oldType, int oldFormula, boolean compiled) throws EditError {
		if (c.type != 3) {
			if (oldType == 3 && oldFormula >= 0) ConditionHandlers.dropLast(e, r, oldFormula);
			if (oldType == 3) FormulaHandlers.reload(e);
			return -1;
		}
		if (oldType == 3 && oldFormula >= 0 && oldFormula < r.formulas.size()) {
			Report.Formula f = r.formulas.get(oldFormula);
			if (f.text != null && f.text.equals(c.text) && f.basic == c.basic) return oldFormula;
			setHidden(r, f.rec.src, c.text, c.basic, f.valueType != 11);
			FormulaHandlers.reload(e);
			return oldFormula;
		}
		int i = addHidden(e, r, c.text, compiled);
		FormulaHandlers.reload(e);
		return i;
	}

	// ------------------------------------------------------------------------------------------------ set

	static void set(Edit e) throws EditError {
		Report.RunningTotal t = find(e);
		Map<String, Object> v = e.values();
		checkKeys(e, v);
		List<String> keys = new ArrayList<>(v.keySet());
		String name = t.name;
		if (v.containsKey("Name")) {
			Object n = v.get("Name");
			// the name is trimmed (oracle v063: " padded " becomes "padded")
			String nu = n == null ? "" : String.valueOf(n).trim();
			rename(e, t, nu);
			name = nu.isEmpty() ? t.name : nu;
		}
		boolean other = false;
		for (String k : keys) if (!k.equals("Name") && !k.equals("Type")) other = true;
		if (other) {
			Report r = e.scope();
			Report.RunningTotal cur = null;
			for (Report.RunningTotal x : r.runningTotals) if (x.name.equalsIgnoreCase(name)) cur = x;
			Spec s = new Spec();
			from(r, cur, s);
			apply(e, r, v, s);
			try {
				write(e, r, cur.name, s, cur);
			} catch (IOException x) {
				throw new EditError(e.label() + ": " + x.getMessage());
			}
		}
		e.change(e.label() + ": set " + String.join(", ", Edit.hashOrder(keys)));
	}

	/** Renames a running total: its 113, every "#old" reference (kind 9) and every {#old} in formula texts. */
	static void rename(Edit e, Report.RunningTotal t, String nu) throws EditError {
		if (nu.trim().isEmpty()) throw new EditError(e.label() + ": Name cannot be empty");
		if (nu.contains("{") || nu.contains("}")) throw new EditError(e.label() + ": The name of a formula, parameter or running total field cannot include { and }");
		Report r = e.scope();
		for (Report.RunningTotal x : r.runningTotals) if (x != t && x.name.equalsIgnoreCase(nu)) throw new EditError(e.label() + ": A field with the same name already exists.");
		if (nu.equals(t.name)) return;
		String old = t.name;
		Pattern p = Pattern.compile("\\{#" + Pattern.quote(old) + "\\}");
		String rep = Matcher.quoteReplacement("{#" + nu + "}");
		// a formula that names it in another case keeps that text: the runtime warns, and its save cannot convert the
		// saved data (oracle v126; as a formula's rename)
		Pattern loose = Pattern.compile("\\{#" + Pattern.quote(old) + "\\}", Pattern.CASE_INSENSITIVE);
		List<String> byHand = new ArrayList<>();
		for (Report.Formula f : r.formulas) {
			if (f.kind != 0 || f.text == null) continue;
			Matcher m = loose.matcher(f.text);
			while (m.find()) if (!m.group().equals("{#" + old + "}")) { byHand.add(f.name); break; }
		}
		try {
			for (Tslv.Record rec : e.doc.contents(r).list()) {
				if (rec.length() == 0) continue;
				if (rec.tag() == 119) {
					Layered l = new Layered(rec);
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
						if (kind == 9 && dn.equals("#" + old)) { dn = "#" + nu; ch = true; }
						deps.add(new Object[] {dn, kind, idx});
						q += sz + 3;
					}
					String text = Bytes.str(own, q);
					q += Bytes.strSize(own, q);
					byte[] opt = java.util.Arrays.copyOfRange(own, q, own.length);
					String t2 = p.matcher(text).replaceAll(rep);
					if (!ch && t2.equals(text)) continue;
					l.setOwn(l118, FormulaHandlers.ownWith(deps, t2, opt));
					l.commit();
				}
			}
			Refs.each(Refs.streams(e.doc, r), (tag, own) -> {
				if (tag == 118) return null;
				if (tag == 113) {
					// the running total's own name
					return null;
				}
				return renameRef(own, "#" + old, "#" + nu);
			});
			Layered l = new Layered(t.rec.src);
			int l113 = l.level(113);
			l.setOwn(l113, Bytes.setStr(l.own(l113), 0, nu));
			l.commit();
		} catch (IOException x) {
			throw new EditError(e.label() + ": " + x.getMessage());
		}
		FormulaHandlers.reload(e);
		if (!byHand.isEmpty()) {
			e.doc.dropSavedDataAs("save: the report's saved data is not kept: Crystal Reports could not convert it. "
					+ "Refresh the report in the designer to save data with it again");
			List<String> names = new ArrayList<>();
			for (String g : byHand) names.add("{@" + g + "}");
			e.warn("runningtotal " + nu + ": renamed from " + old + ", but " + String.join(", ", names) + (byHand.size() == 1 ? " still names {#" : " still name {#") + old
					+ "}: change it by hand");
		}
	}

	/** Replaces the references "#old" (kind 9) by "#new". */
	static byte[] renameRef(byte[] own, String old, String nu) {
		List<int[]> at = Refs.names(own);
		byte[] b = own;
		for (int i = at.size() - 1; i >= 0; i--) {
			int q = at.get(i)[0], n = at.get(i)[1];
			if (q + 4 + n > b.length) continue;
			if (!Refs.text(b, q, n).equals(old) || !Refs.isRef(b, q, n, 9, -1)) continue;
			b = Bytes.splice(b, q, 4 + n, Bytes.str(nu));
		}
		return b == own ? null : b;
	}

	// ------------------------------------------------------------------------------------------------ remove

	/** Removes hidden condition formula idx (a 119 "Running_Total_Condition_Formula"), renumbering the formulas after it. */
	static void dropHidden(Edit e, Report scope, int idx) throws EditError {
		if (idx < 0 || idx >= scope.formulas.size() || !"Running_Total_Condition_Formula".equals(scope.formulas.get(idx).name)) return;
		try {
			Records rs = e.doc.contents(scope);
			Map<String, int[]> moves = new HashMap<>();
			for (int i = idx + 1; i < scope.formulas.size(); i++) moves.put("@" + scope.formulas.get(i).name + "\0" + i, new int[] {i, i - 1});
			rs.removeGroup(scope.formulas.get(idx).rec.src);
			if (!moves.isEmpty()) Refs.each(Refs.streams(e.doc, scope), (tag, o) -> Refs.renumber(o, moves, 1, tag));
			FormulaHandlers.count(scope.fieldBlock, -1);
		} catch (java.io.IOException x) {
			throw new EditError(e.label() + ": " + x.getMessage());
		}
	}


	static void remove(Edit e) throws EditError {
		Report.RunningTotal t = find(e);
		Report r = e.scope();
		String at = "#" + t.name;
		Pattern use = Pattern.compile("\\{#" + Pattern.quote(t.name) + "\\}", Pattern.CASE_INSENSITIVE);
		int idx = r.runningTotals.indexOf(t);
		// another running total's condition formula: the runtime refuses
		for (Report.RunningTotal x : r.runningTotals) {
			if (x == t) continue;
			for (int fi : new int[] {x.resetType == 3 ? x.resetFormula : -1, x.evalType == 3 ? x.evalFormula : -1}) {
				if (fi < 0 || fi >= r.formulas.size()) continue;
				if (use.matcher(r.formulas.get(fi).text == null ? "" : r.formulas.get(fi).text).find())
					throw new EditError(e.label() + ": The field, \"" + t.name + "\", cannot be deleted because it is in use.");
			}
		}
		java.util.Set<Integer> own = new java.util.HashSet<>();
		if (t.resetType == 3) own.add(t.resetFormula);
		if (t.evalType == 3) own.add(t.evalFormula);
		List<String> dependents = new ArrayList<>();
		for (Report.Formula f : r.formulas) {
			if (own.contains(f.index)) continue;
			if (!use.matcher(f.text == null ? "" : f.text).find()) continue;
			if (f.kind == 0) dependents.add(f.name);
			else throw new EditError(e.label() + ": remove is not possible on runningtotal in RptKit (use the Crystal Reports designer) when a condition formula uses it");
		}
		List<Report.Obj> shown = new ArrayList<>();
		for (Report.Section s : r.sections()) for (Report.Obj o : s.objects) {
			if (o.tag == 159 && o.refKind == 9 && o.refIndex == idx) shown.add(o);
		}
		Records rs = FormulaHandlers.contents(e, r);
		java.util.Set<Tslv.Record> inShown = new java.util.HashSet<>();
		for (Report.Obj o : shown) inShown.addAll(rs.group(o.rec.src));
		for (Tslv.Record rec : rs.list()) {
			if (rec == t.rec.src || rec.tag() == 119 || rec.length() == 0 || inShown.contains(rec)) continue;
			if (Refs.refers(rec, at, 9, idx))
				throw new EditError(e.label() + ": remove is not possible on runningtotal in RptKit (use the Crystal Reports designer) when " + (rec.tag() == 196 ? "a text object shows it" : "record " + rec.tag() + " uses it"));
		}
		try {
			List<String> gone = new ArrayList<>();
			for (Report.Obj o : shown) gone.add("object " + o.name);
			gone.add("running total " + t.name);
			if (!shown.isEmpty()) {
				NewObjects.removeObjects(e, shown);
				FormulaHandlers.reload(e);
			}
			Report now = e.scope();
			Report.RunningTotal cur = now.runningTotals.get(idx);
			Records rs2 = e.doc.contents(now);
			Map<String, int[]> moves = new HashMap<>();
			for (int i = idx + 1; i < now.runningTotals.size(); i++) moves.put("#" + now.runningTotals.get(i).name + "\0" + i, new int[] {i, i - 1});
			rs2.removeGroup(cur.rec.src);
			SummaryHandlers.count(now.fieldBlock, 14, -1);
			if (!moves.isEmpty()) Refs.each(Refs.streams(e.doc, now), (tag, o) -> Refs.renumber(o, moves, 9, tag));
			FormulaHandlers.reload(e);
			// its condition formulas go with it, wherever they are in the list (oracle: rtm 0029, 0034)
			List<Integer> fs = new ArrayList<>(own);
			fs.sort((a, b) -> b - a);
			for (int fi : fs) {
				dropHidden(e, e.scope(), fi);
				FormulaHandlers.reload(e);
			}
			e.warn(e.label() + ": removing it also removed " + String.join(", ", gone));
			if (!dependents.isEmpty()) {
				Report sc = e.scope();
				java.util.Set<String> used = FormulaHandlers.usedFormulas(e, sc);
				for (String dn : dependents) {
					Report.Formula d = sc.formula(dn);
					if (d == null) continue;
					Fx.Compiled c = Fx.write(sc, d.rec.src, d.text, d.basic, d.defaultForNulls, 0, FormulaChecker.Context.FORMULA,
							used.contains(dn.toLowerCase(Locale.ROOT)), FormulaHandlers.evaluates(e));
					if (c.ok) continue;
					e.warn(e.label() + ": formula " + d.name + " no longer compiles: The formula could not be parsed properly. " + Fx.atMessage(c.error).replace("':\n", "': "));
					if (used.contains(dn.toLowerCase(Locale.ROOT))) e.doc.dropSavedData("Exception in formula '{@" + d.name + "}' " + Fx.atMessage(c.error));
				}
				FormulaHandlers.reload(e);
				for (String dn : dependents) FormulaHandlers.afterChange(e, dn);
			}
		} catch (IOException x) {
			throw new EditError(e.label() + ": " + x.getMessage());
		}
		e.change(e.label() + ": removed");
	}

	/** Compact JSON (no spaces), as the runtime-based RptKit's JSON library writes a value back. */
	static String compact(Object v) {
		if (v instanceof Map) {
			StringBuilder b = new StringBuilder("{");
			for (Map.Entry<?, ?> x : ((Map<?, ?>) v).entrySet()) {
				if (b.length() > 1) b.append(',');
				b.append(compact(String.valueOf(x.getKey()))).append(':').append(compact(x.getValue()));
			}
			return b.append('}').toString();
		}
		if (v instanceof List) {
			StringBuilder b = new StringBuilder("[");
			for (Object o : (List<?>) v) {
				if (b.length() > 1) b.append(',');
				b.append(compact(o));
			}
			return b.append(']').toString();
		}
		return JsonIn.write(v);
	}
}
