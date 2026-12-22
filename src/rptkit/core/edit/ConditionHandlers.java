package rptkit.core.edit;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import rptkit.core.FormulaReport;
import rptkit.core.Tslv;
import rptkit.core.formula.Diagnostic;
import rptkit.core.formula.FormulaChecker;
import rptkit.core.model.Rec;
import rptkit.core.model.Report;

/**
 * Condition formulas (the x+2 buttons): "<path>.ConditionFormulas[<Name>]" on objects, sections and areas.
 *
 * A record that has condition formulas ends its own fields with slots (str "@name", u8 1 when set, s16 index into the
 * field block's list of 119 formula records; "", 0, -1 when none). The formula itself is a 119 over 118 over 113 in
 * the field block (111 over 110, whose own u16 at [4] counts the 119s): 113 str name ("-suppressObject-27", the
 * runtime's session-numbered hook name, without the "@"), u8 value type, u16 length in characters, str heading "",
 * s32 length in bytes (boolean 8/2/2, number 6/8/8, string 11/255/131070); 118 u16 dependency count, the dependencies
 * (str name, u8 kind, u16 index: 0 database field "Table.Field" in the 115 list, 1 formula "@x" in the 119 list,
 * 5 parameter "?x" in the 122 list), str text, 20 option bytes ([0] 6 = format hook, [1] 0x16 boolean, 0x17 string,
 * 0x18 number, [3] and [11] 1 when it has dependencies, [7] 1 when it compiles to the type the slot needs,
 * [16] Basic syntax); 119 own 4 zero bytes. A new one goes after the last 119, so no index moves.
 * (Learned from the oracle: L2 probes on 2 cities original, one condition formula per edit.)
 *
 * Removing one (null or "") clears the slot and leaves the 119 in the field block, where nothing uses it.
 */
public final class ConditionHandlers {
	private ConditionHandlers() {}

	/** One condition formula slot: where it is and what it holds. */
	static final class Slot {
		final int record; // the tag of the record holding the slot (253, 237, 257, 241, 255)
		final int index; // the slot's place in that record
		final String hook; // the name the runtime gives the formula ("suppressObject")
		final int type; // 0 boolean, 1 number, 2 string; -1: the runtime keeps no such formula (set does nothing)

		Slot(int record, int index, String hook, int type) {
			this.record = record;
			this.index = index;
			this.hook = hook;
			this.type = type;
		}
	}

	static final int B = 0, N = 1, S = 2;
	static final Map<String, Slot> OBJECT = new LinkedHashMap<>(), BORDER = new LinkedHashMap<>(), FONT = new LinkedHashMap<>(),
			COMMON = new LinkedHashMap<>(), SECTION = new LinkedHashMap<>(), AREA = new LinkedHashMap<>();

	static {
		OBJECT.put("EnableSuppress", new Slot(253, 0, "suppressObject", B));
		OBJECT.put("EnableKeepTogether", new Slot(253, 3, "keepObjectTogether", B));
		OBJECT.put("EnableCloseAtPageBreak", new Slot(253, 4, "closeBorder", B));
		OBJECT.put("HorizontalAlignment", new Slot(253, 1, "horAlignment", N));
		OBJECT.put("EnableCanGrow", new Slot(253, 5, "expand", B));
		OBJECT.put("ToolTipText", new Slot(253, 6, "toolTipText", S));
		OBJECT.put("Rotation", new Slot(253, -1, null, -1));
		OBJECT.put("Hyperlink", new Slot(253, 7, "hyperlinkText", S));
		OBJECT.put("CssClass", new Slot(253, 9, "styleSheetText", S));
		OBJECT.put("DeltaX", new Slot(253, 11, "deltaX", N));
		OBJECT.put("DeltaWidth", new Slot(253, 12, "deltaWidth", N));
		BORDER.put("BackgroundColor", new Slot(237, 8, "backColour", N));
		BORDER.put("BorderColor", new Slot(237, 7, "foreColour", N));
		BORDER.put("LeftLineStyle", new Slot(237, 0, "leftLineStyle", N));
		BORDER.put("RightLineStyle", new Slot(237, 1, "rightLineStyle", N));
		BORDER.put("TopLineStyle", new Slot(237, 2, "topLineStyle", N));
		BORDER.put("BottomLineStyle", new Slot(237, 3, "bottomLineStyle", N));
		BORDER.put("HasDropShadow", new Slot(237, 6, "dropShadow", B));
		BORDER.put("TightHorizontal", new Slot(237, 4, "tightHorizontal", B));
		FONT.put("Color", new Slot(257, 0, "fontColour", N));
		FONT.put("Name", new Slot(257, 5, "fontName", S));
		FONT.put("Size", new Slot(257, 1, "fontSize", N));
		FONT.put("Style", new Slot(257, 4, "fontStyle", N));
		FONT.put("Strikeout", new Slot(257, 2, "fontStrikeOut", B));
		FONT.put("Underline", new Slot(257, 3, "fontUnderline", B));
		COMMON.put("DisplayString", new Slot(253, 10, "displayString", S));
		COMMON.put("SuppressIfDuplicated", new Slot(241, 0, "suppressIfDuplicate", B));
		COMMON.put("UseSystemDefault", new Slot(241, -1, null, -1));
		String[][] sec = {{"EnableSuppress", "0", "suppressSection", "0", "0"}, {"EnableNewPageBefore", "2", "newPageBefore", "0", "0"},
				{"EnableNewPageAfter", "3", "newPageAfter", "0", "0"}, {"EnableKeepTogether", "4", "keepTogether", "0", "0"},
				{"EnablePrintAtBottomOfPage", "7", "printAtBottomOfPage", "0", "0"}, {"EnableResetPageNumberAfter", "6", "resetPageNAfter", "0", "0"},
				{"EnableUnderlaySection", "8", "underlaySection", "0", "x"}, {"EnableSuppressIfBlank", "5", "suppressBlankSection", "0", "x"},
				{"EnableHideForDrillDown", "1", "hideArea", "x", "0"}, {"BackgroundColor", "9", "sectionBackColour", "1", "x"},
				{"CssClass", "-1", null, "x", "x"}};
		for (String[] s : sec) {
			int t = Integer.parseInt(s[3].equals("x") ? "0" : s[3]);
			SECTION.put(s[0], s[3].equals("x") || s[1].equals("-1") ? new Slot(255, -1, null, -1) : new Slot(255, Integer.parseInt(s[1]), s[2], t));
			AREA.put(s[0], s[4].equals("x") || s[1].equals("-1") ? new Slot(255, -1, null, -1) : new Slot(255, Integer.parseInt(s[1]), s[2], s[3].equals("1") ? 1 : 0));
		}
	}

	/** The SDK's name and type code ([1] of the options) of a condition formula, by record and slot. */
	static final Map<String, Object[]> SDK_NAMES = new java.util.HashMap<>();

	static {
		String[] t = {"253:0:Object_Visibility:16", "253:1:Hor_Alignment:3", "253:3:Keep_Object_Together:16", "253:4:Split_Adornment:16",
				"253:5:Expand:16", "253:6:Tool_Tip_Text:17", "253:7:Hyperlink_Text:17", "253:10:Display_String:17", "253:11:DeltaX_Value_Formula:18", "253:12:DeltaWidth_Value_Formula:18", "237:0:Left_Line_Style:5",
				"237:1:Right_Line_Style:5", "237:2:Top_Line_Style:5", "237:3:Bottom_Line_Style:5", "237:4:Tight_Horizontal:16",
				"237:6:Drop_Shadow:16", "237:7:Fore_Color:1", "237:8:Back_Color:2", "257:0:Font_Color:1", "257:1:Font_Color:1f",
				"257:2:Font_Color:20", "257:3:Font_Color:21", "257:4:Font_Color:22", "257:5:Font_Color:23", "241:0:Suppress_If_Duplicate:16",
				"255:0:Section_Visibility:16", "255:1:Show_Area:16", "255:2:New_Page_Before:16", "255:3:New_Page_After:16",
				"255:4:Keep_Area_Or_Section_Together:16", "255:5:Suppress_Blank_Section:16", "255:6:Reset_Page_N_After:16",
				"255:7:Print_At_Bottom_Of_Page:16", "255:8:Underlay_Section:16", "255:9:Section_Back_Color:2"};
		for (String x : t) {
			String[] p = x.split(":");
			SDK_NAMES.put(p[0] + ":" + p[1], new Object[] {p[2], Integer.parseInt(p[3], 16)});
		}
	}

	public static void register(Registry r) {
		r.objectProp(new Registry.ObjectProp() {
			@Override public boolean claims(Report.Obj o, Path p) { return p.isCondition() && table(o, p) != null; }

			@Override public void set(Edit e, Report.Obj o, Path p, Object v) throws EditError {
				Map<String, Slot> t = table(o, p);
				Slot s = find(e, t, p);
				if (s.type < 0) return;
				Rec holder = s.record == 241 ? kid(o.rec.kid(234), 241) : o.rec.kid(s.record);
				if (holder == null) throw new EditError(e.label() + ": " + p + ": the object has no record for it");
				setSlot(e, holder, s, p, v);
			}
		});
		r.partProp(new Registry.PartProp() {
			@Override public boolean claims(String kind, Path p) { return p.isCondition() && p.prefix().equals("Format"); }

			@Override public void set(Edit e, Object part, Path p, Object v) throws EditError {
				Slot s = find(e, part instanceof Report.Area ? AREA : SECTION, p);
				if (s.type < 0) return;
				Rec holder = SectionHandlers.expertOf(part);
				if (holder == null) throw new EditError(e.label() + ": " + p + ": no Section Expert record");
				setSlot(e, holder, s, p, v);
			}
		});
	}

	static Rec kid(Rec r, int tag) { return r == null ? null : r.kid(tag); }

	static Map<String, Slot> table(Report.Obj o, Path p) {
		switch (p.prefix()) {
		case "Format": return o.rec.kid(253) != null ? OBJECT : null;
		case "Border": return o.rec.kid(237) != null ? BORDER : null;
		case "FontColor": return o.rec.kid(257) != null ? FONT : null;
		case "FieldFormat.CommonFormat": return o.rec.kid(234) != null ? COMMON : null;
		default: return null;
		}
	}

	static Slot find(Edit e, Map<String, Slot> t, Path p) throws EditError {
		String n = p.conditionName();
		for (Map.Entry<String, Slot> x : t.entrySet()) if (x.getKey().equalsIgnoreCase(n)) return x.getValue();
		throw new EditError(e.label() + ": no condition formula " + n + " here (there are: " + String.join(", ", t.keySet()) + ")");
	}

	/** The slots of a record's own fields: offsets of each slot's start. */
	static List<Integer> slotOffsets(byte[] own) { return slotOffsets(own, 0, Integer.MAX_VALUE); }

	/** The slots from an offset, at most n of them (a record whose own fields hold other fields around its slots). */
	static List<Integer> slotOffsets(byte[] own, int start, int n) {
		List<Integer> out = new ArrayList<>();
		int q = start;
		while (q + 7 <= own.length && out.size() < n) {
			out.add(q);
			q += Bytes.strSize(own, q) + 3;
		}
		return out;
	}

	static void setSlot(Edit e, Rec holder, Slot s, Path p, Object v) throws EditError { setSlot(e, holder, s, p, v, 0, Integer.MAX_VALUE); }

	/** As above, for a record whose n slots start at an offset of its own fields (a subreport object's 163: 8, 2). */
	static void setSlot(Edit e, Rec holder, Slot s, Path p, Object v, int start, int n) throws EditError {
		String text;
		boolean basic = false;
		if (v instanceof Map) {
			Map<?, ?> m = (Map<?, ?>) v;
			Object t = m.get("Text");
			text = t == null ? null : Val.text(p, t);
			Object syn = m.get("Syntax");
			if (syn != null) basic = Val.enumeration(p, syn, new String[] {"Crystal", "Basic"}) == 1;
		} else text = Val.text(p, v);
		Layered l = new Layered(holder.src);
		byte[] own = Bytes.copy(l.own(0));
		List<Integer> offs = slotOffsets(own, start, n);
		if (s.index >= offs.size()) throw new EditError(e.label() + ": " + p + ": the record has " + offs.size() + " condition slots");
		int at = offs.get(s.index);
		int idx = Bytes.u16(own, at + Bytes.strSize(own, at) + 1);
		if (idx == 0xffff) idx = -1;
		Report scope = e.scope();
		if (text == null || text.isEmpty()) {
			if (idx < 0) return;
			own = Bytes.splice(own, at, Bytes.strSize(own, at) + 3, Bytes.cat(Bytes.str(""), new byte[] {0, (byte) 0xff, (byte) 0xff}));
			l.setOwn(0, own);
			l.commit();
			dropLast(e, scope, idx);
			return;
		}
		Checked c = check(scope, text, basic, s.type);
		if (c.syntax != null) e.warn(e.label() + ": " + p + ": the formula has an error: " + c.syntax);
		Object[] sdk = SdkDefaults.on(e) ? SDK_NAMES.getOrDefault(s.record + ":" + s.index, new Object[] {null, -1}) : null;
		if (idx >= 0 && idx < scope.formulas.size()) {
			Report.Formula f = scope.formulas.get(idx);
			writeFormula(f.rec.src, null, text, basic, s.type, c, scope, sdk);
			if (c.problem != null) e.doc.dropSavedData("Exception in formula '{@" + f.name + "}' at " + c.problem);
			return;
		}
		// a new formula record, after the last 119 of the field block
		Rec block = scope.fieldBlock;
		if (block == null) throw new EditError(e.label() + ": " + p + ": the report has no field block");
		Records rs;
		try {
			rs = e.doc.contents(scope);
		} catch (java.io.IOException x) {
			throw new EditError(e.label() + ": " + x.getMessage());
		}
		Tslv.Record template = null;
		Rec last = null;
		for (Rec k : block.kids) {
			if (k.tag == 119) { last = k; template = k.src; }
		}
		String name = sdk != null && sdk[0] != null ? (String) sdk[0] : freeName(scope, s.hook);
		Tslv.Record rec = template != null ? Records.copy(template) : fresh119();
		writeFormula(rec, name, text, basic, s.type, c, scope, sdk);
		if (sdk != null) e.doc.newConditions.add(rec);
		if (c.problem != null) e.doc.dropSavedData("Exception in formula '{@" + name + "}' at " + c.problem);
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
		int newIndex = 0;
		for (Rec k : block.kids) if (k.tag == 119) newIndex++;
		// the field block counts its formulas (110 own u16 at [4])
		Layered fb = new Layered(block.src);
		int lv = fb.level(110);
		if (lv >= 0) {
			byte[] b = Bytes.copy(fb.own(lv));
			Bytes.put16(b, 4, Bytes.u16(b, 4) + 1);
			fb.setOwn(lv, b);
			fb.commit();
		}
		byte[] slot = Bytes.cat(Bytes.str("@" + name), new byte[] {1, (byte) (newIndex >> 8), (byte) newIndex});
		own = Bytes.splice(own, at, Bytes.strSize(own, at) + 3, slot);
		l.setOwn(0, own);
		l.commit();
	}

	/**
	 * The runtime keeps no condition formula that nothing uses (oracle: set then removed in one run leaves no 119).
	 * One that is the last of the field block's list goes, and the count with it; one inside the list stays (taking
	 * it out would move the index of every formula after it).
	 */
	static void dropLast(Edit e, Report scope, int idx) throws EditError {
		Rec block = scope.fieldBlock;
		if (block == null) return;
		List<Rec> fs = new ArrayList<>();
		for (Rec k : block.kids) if (k.tag == 119) fs.add(k);
		if (idx != fs.size() - 1 || idx >= scope.formulas.size() || !scope.formulas.get(idx).name.startsWith("-")) return;
		Records rs;
		try {
			rs = e.doc.contents(scope);
		} catch (java.io.IOException x) {
			throw new EditError(e.label() + ": " + x.getMessage());
		}
		rs.removeGroup(fs.get(idx).src);
		Layered fb = new Layered(block.src);
		int lv = fb.level(110);
		if (lv >= 0) {
			byte[] b = Bytes.copy(fb.own(lv));
			Bytes.put16(b, 4, Bytes.u16(b, 4) - 1);
			fb.setOwn(lv, b);
			fb.commit();
		}
	}

	/** An object's records that hold condition slots, in the order the SDK collects their formulas. */
	static List<Rec> holders(Report.Obj o) {
		List<Rec> out = new ArrayList<>();
		if (o == null) return out;
		out.add(o.rec.kid(253));
		out.add(o.rec.kid(257));
		out.add(kid(o.rec.kid(234), 241));
		out.add(o.rec.kid(237));
		return out;
	}

	/**
	 * The SDK changes an object (or a section's format) by replacing it: the condition formulas this session added to
	 * it go to the end of the formula list, in the order of its slots (the ones the report had stay where they are).
	 */
	static void sdkOrder(Edit e, List<Rec> holders) throws EditError {
		if (e.doc.newConditions.isEmpty() || e.doc.hasSavedRecords()) return;
		Report scope = e.scope();
		Rec block = scope.fieldBlock;
		if (block == null) return;
		List<Rec> fs = new ArrayList<>();
		for (Rec k : block.kids) if (k.tag == 119) fs.add(k);
		List<Integer> mine = new ArrayList<>();
		for (Rec h : holders) {
			if (h == null) continue;
			byte[] own = new Layered(h.src).own(0);
			for (int at : slotOffsets(own)) {
				int idx = Bytes.u16(own, at + Bytes.strSize(own, at) + 1);
				if (idx < fs.size() && e.doc.newConditions.contains(fs.get(idx).src) && !mine.contains(idx)) mine.add(idx);
			}
		}
		if (mine.isEmpty() || fs.size() != scope.formulas.size()) return;
		List<Integer> order = new ArrayList<>();
		for (int i = 0; i < fs.size(); i++) if (!mine.contains(i)) order.add(i);
		order.addAll(mine);
		Map<String, int[]> moves = new java.util.HashMap<>();
		for (int i = 0; i < order.size(); i++) if (order.get(i) != i) moves.put("@" + scope.formulas.get(order.get(i)).name + "\0" + order.get(i), new int[] {order.get(i), i});
		if (moves.isEmpty()) return;
		try {
			Records rs = e.doc.contents(scope);
			int end = rs.end(fs.get(fs.size() - 1).src) + 1;
			Tslv.Record after = end < rs.list().size() ? rs.list().get(end) : null;
			List<Tslv.Record> moved = new ArrayList<>();
			for (int idx : mine) {
				Tslv.Record src = fs.get(idx).src;
				moved.addAll(new ArrayList<>(rs.list().subList(rs.indexOf(src), rs.end(src) + 1)));
				rs.removeGroup(src);
			}
			rs.insert(after == null ? rs.list().size() : rs.indexOf(after), moved);
			Refs.each(Refs.streams(e.doc, scope), (tag, own) -> Refs.renumber(own, moves, 1, tag));
			e.doc.reload();
		} catch (java.io.IOException x) {
			throw new EditError(e.label() + ": " + x.getMessage());
		}
	}

	static String freeName(Report scope, String hook) {
		java.util.Set<String> names = new java.util.HashSet<>();
		for (Report.Formula f : scope.formulas) names.add(f.name);
		int n = scope.formulas.size();
		while (names.contains("-" + hook + "-" + n)) n++;
		return "-" + hook + "-" + n;
	}

	/** A 119 over 118 over 113 in the runtime's form, for a report with no formula record to copy. */
	static Tslv.Record fresh119() {
		Tslv.Record r113 = make(113, new byte[0]);
		Tslv.Record r118 = make(118, r113.toBytes());
		return make(119, Bytes.cat(r118.toBytes(), new byte[4]));
	}

	static Tslv.Record make(int tag, byte[] body) {
		Tslv.Record r = new Tslv.Record();
		r.flag = 0xd0 | ((tag >> 8) & 3);
		r.b1 = tag & 0xff;
		r.stored = new byte[0];
		r.setBody(body);
		r.flag = (r.flag & 0x3f) | 0xc0;
		return r;
	}

	static final class Checked {
		final List<String> errors = new ArrayList<>();
		String syntax; // the edit's warning for a formula that does not parse
		String problem; // why it does not compile: "'<at>':\n<message>", or null when it does
		boolean typeOk;
		final List<Object[]> deps = new ArrayList<>(); // name, kind, index
	}

	static final String[] TYPES = {"boolean", "number", "string"};

	/** The formula checker's verdict on a condition formula, in RptKit's warning words, and its dependencies. */
	static Checked check(Report scope, String text, boolean basic, int type) {
		Checked c = new Checked();
		FormulaChecker.Result r = FormulaChecker.check(text, basic ? FormulaChecker.Syntax.BASIC : FormulaChecker.Syntax.CRYSTAL,
				FormulaChecker.Context.CONDITION, FormulaReport.symbols(scope));
		for (Diagnostic d : r.errors()) c.errors.add(words(d));
		for (Diagnostic d : r.warnings()) c.errors.add(words(d));
		String t = r.type();
		c.typeOk = r.ok() && (t.equals(TYPES[type]) || (type == 1 && t.equals("currency")));
		if (!r.errors().isEmpty()) {
			Diagnostic d = r.errors().get(0);
			if (d.code.equals("syntax")) c.syntax = words(d);
			c.problem = "'" + d.at + "':\n" + d.message;
		} else if (!c.typeOk && t != null && !t.isEmpty()) {
			c.problem = "'" + firstLine(text) + "':\nThe formula returns a" + (t.matches("[aeiou].*") ? "n " : " ") + t + " but requires a" + (TYPES[type].matches("[aeiou].*") ? "n " : " ") + TYPES[type] + ".";
		}
		// dependencies: database fields, formulas, parameters, in the order the text names them
		for (String f : r.references().get("fields")) {
			int i = dbIndex(scope, f);
			if (i >= 0) c.deps.add(new Object[] {f, 0, i});
		}
		for (String f : r.references().get("formulas")) {
			for (int i = 0; i < scope.formulas.size(); i++) if (scope.formulas.get(i).kind == 0 && scope.formulas.get(i).name.equalsIgnoreCase(f)) { c.deps.add(new Object[] {"@" + scope.formulas.get(i).name, 1, i}); break; }
		}
		for (String f : r.references().get("parameters")) {
			for (int i = 0; i < scope.parameters.size(); i++) if (scope.parameters.get(i).name.equalsIgnoreCase(f)) { c.deps.add(new Object[] {"?" + scope.parameters.get(i).name, 5, i}); break; }
		}
		return c;
	}

	static String firstLine(String t) { int n = t.indexOf('\n'); return n < 0 ? t : t.substring(0, n).replace("\r", ""); }

	/** RptKit's words for a formula error: a syntax error says the formula could not be parsed, then where. */
	static String words(Diagnostic d) {
		if (d.code.equals("syntax")) return "The formula could not be parsed properly. at '" + d.at + "':\n" + d.message;
		return d.message;
	}

	/** The index of a database field ("Table.Field") in the 115 list, through the tables' field ids. */
	static int dbIndex(Report scope, String tf) {
		int dot = tf.lastIndexOf('.');
		if (dot < 0) return -1;
		String table = tf.substring(0, dot), field = tf.substring(dot + 1);
		for (Report.Table t : scope.tables) {
			if (!t.alias.equalsIgnoreCase(table)) continue;
			for (Report.DbField f : t.fields) {
				if (!f.name.equalsIgnoreCase(field)) continue;
				for (int i = 0; i < scope.dbFields.size(); i++) if (scope.dbFields.get(i).id == f.id && scope.dbFields.get(i).name.equalsIgnoreCase(field)) return i;
			}
		}
		// a 115 whose id no table names (older files): by name, but never another table's field of the same name
		for (int i = 0; i < scope.dbFields.size(); i++) {
			Report.DbField d = scope.dbFields.get(i);
			if (d.name.equalsIgnoreCase(field) && !ownedByOther(scope, d, table)) return i;
		}
		return -1;
	}

	/** Whether a 115's id belongs to a field of a table other than the one named. */
	static boolean ownedByOther(Report scope, Report.DbField d, String table) {
		for (Report.Table t : scope.tables) {
			if (t.alias.equalsIgnoreCase(table)) continue;
			for (Report.DbField f : t.fields) if (f.id == d.id && f.name.equalsIgnoreCase(d.name)) return true;
		}
		return false;
	}

	static final int[][] TYPE_113 = {{8, 2, 2}, {6, 8, 8}, {11, 255, 131070}};

	/**
	 * Writes a condition formula record: name (when given), type, dependencies, text and options. sdk (designer files):
	 * the SDK's type code, and the options say when it is evaluated, as a formula's do; a constant string has its length.
	 */
	static void writeFormula(Tslv.Record rec, String name, String text, boolean basic, int type, Checked c, Report scope, Object[] sdk) {
		Layered l = new Layered(rec);
		int l113 = l.level(113), l118 = l.level(118);
		Fx.Compiled fc = sdk == null ? null : Fx.compile(scope, text, basic, FormulaChecker.Context.CONDITION);
		if (fc != null && !fc.ok) fc = null;
		List<Object[]> deps = c.deps;
		if (fc != null) {
			deps = fc.deps;
			Fx.sdkDeps(scope, text, deps);
		}
		int[] t = TYPE_113[type].clone();
		if (fc != null && type == S && fc.valueType == 11) { t[1] = fc.length; t[2] = fc.bytes; }
		if (name == null && fc != null) l.setOwn(l113, Fx.type113(l.own(l113), t[0], t[1], t[2]));
		if (name != null) {
			byte[] d = Bytes.cat(Bytes.str(name), new byte[] {(byte) t[0], (byte) (t[1] >> 8), (byte) t[1]}, Bytes.str(""),
					new byte[] {(byte) (t[2] >>> 24), (byte) (t[2] >> 16), (byte) (t[2] >> 8), (byte) t[2]});
			l.setOwn(l113, d);
			l.setOwn(0, new byte[4]);
		}
		java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
		o.write(deps.size() >> 8);
		o.write(deps.size());
		for (Object[] d : deps) {
			byte[] s = Bytes.str((String) d[0]);
			o.write(s, 0, s.length);
			o.write((Integer) d[1]);
			o.write((Integer) d[2] >> 8);
			o.write((Integer) d[2]);
		}
		byte[] tx = Bytes.str(text);
		o.write(tx, 0, tx.length);
		byte[] opt = new byte[20];
		opt[0] = 6;
		opt[1] = (byte) (type == 0 ? 0x16 : type == 2 ? 0x17 : 0x18);
		if (sdk != null) {
			if ((Integer) sdk[1] >= 0) opt[1] = (byte) (int) (Integer) sdk[1];
			if (fc != null) for (int i : new int[] {3, 5, 7, 9, 11}) opt[i] = fc.flags[i];
		} else {
			if (!c.deps.isEmpty()) { opt[3] = 1; opt[11] = 1; }
			if (c.typeOk) opt[7] = 1;
		}
		if (basic) opt[16] = 1;
		o.write(opt, 0, 20);
		l.setOwn(l118, o.toByteArray());
		l.commit();
	}
}
