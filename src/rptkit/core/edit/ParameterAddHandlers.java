package rptkit.core.edit;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import rptkit.core.Tslv;
import rptkit.core.model.Rec;
import rptkit.core.model.Report;

/**
 * "add parameter:<name>" and "remove parameter:<name>", in the main report or a subreport, as the runtime's
 * ParameterFieldController adds and removes a report parameter.
 *
 * A new parameter is a 122 (over its 113) after the scope's last, counted by the field block's 110 (u16 at [12]):
 * u16 id, str prompt, 10 bytes, u8 value type, no default values, no limits, str edit mask, 32 bytes 0xFF, 17 flag
 * bytes ([2] allow null, [4] values only from the list, [6] multiple values, [8] discrete, [10] range, [16] 1), str
 * name, 12 bytes 0, 01, 00, str the crobj id of its MetaObject, s32 1 for an optional prompt. Its id is one past every
 * parameter id of the report: the main report's, then each subreport's in storage order, every one of those taking an
 * id of its own (so the ids of parameters gone with removed subreports are not given again).
 *
 * The PromptManager beside it lists it in segment 0 (a Parameter MetaObject) and its prompt group, "<name> Prompt
 * Group" with the one prompt "<name> Prompt", in segments 1 and 2 (the second without the pick list), each with ids
 * after the segment's last. A scope without a PromptManager gets one, indexed by its Contents' record 365.
 *
 * Default values, limits and initial values are then set as "set parameter" sets them.
 *
 * Removing takes the 122 and the PromptManager's entries away. The runtime refuses a parameter of a stored procedure
 * or command, and one a formula, selection, object, sort, group, summary, running total or link uses.
 */
final class ParameterAddHandlers {
	private ParameterAddHandlers() {}

	public static void register(Registry r) {
		r.verb("add", "parameter", ParameterAddHandlers::add);
		r.verb("remove", "parameter", ParameterAddHandlers::remove);
	}

	static final String KEYS = "Type, Description, AllowCustomCurrentValues, AllowMultiValue, AllowNullValue, ValueRangeKind, EditMask, IsOptionalPrompt, "
			+ "DefaultValues, MinimumValue, MaximumValue, InitialValues";
	static final List<String> LATER = java.util.Arrays.asList("DefaultValues", "MinimumValue", "MaximumValue", "InitialValues");

	static void add(Edit e) throws EditError {
		Report scope = e.scope();
		String name = e.name;
		if (name.trim().isEmpty()) throw new EditError(e.label() + ": There is no field name defined for parameter field.");
		if (name.contains("{") || name.contains("}")) throw new EditError(e.label() + ": the name of a parameter cannot include { and }");
		for (Report.Parameter x : scope.parameters) if (x.name.equalsIgnoreCase(name)) throw new EditError(e.label() + ": The parameter field already exists.");
		Map<String, Object> v = e.values();
		for (String k : v.keySet())
			if (!(", " + KEYS + ",").contains(", " + k + ",")) throw new EditError(e.label() + ": ParameterField has no property " + k + " that can be given when it is added (it has " + KEYS + ")");
		int vt = 11;
		if (v.containsKey("Type")) {
			String t = Val.text(new Path("Type"), v.get("Type"));
			int i = 0;
			while (i < ParameterHandlers.TYPE_NAMES.length && !ParameterHandlers.TYPE_NAMES[i].equalsIgnoreCase(t == null ? "" : t.trim())) i++;
			if (i == ParameterHandlers.TYPE_NAMES.length)
				throw new EditError(e.label() + ": The parameter field type is not valid (it is one of " + String.join(", ", ParameterHandlers.TYPE_NAMES) + ")");
			vt = ParameterHandlers.TYPE_113[i][0];
		}
		boolean string = vt == 11;
		String prompt = v.containsKey("Description") ? Val.text(new Path("Description"), v.get("Description")) : null;
		if (prompt == null) prompt = "";
		boolean multi = v.containsKey("AllowMultiValue") && Val.bool(new Path("AllowMultiValue"), v.get("AllowMultiValue"));
		boolean nulls = string && v.containsKey("AllowNullValue") && Val.bool(new Path("AllowNullValue"), v.get("AllowNullValue"));
		boolean custom = !v.containsKey("AllowCustomCurrentValues") || Val.bool(new Path("AllowCustomCurrentValues"), v.get("AllowCustomCurrentValues"));
		boolean optional = v.containsKey("IsOptionalPrompt") && Val.bool(new Path("IsOptionalPrompt"), v.get("IsOptionalPrompt"));
		int range = v.containsKey("ValueRangeKind") ? Val.enumeration(new Path("ValueRangeKind"), v.get("ValueRangeKind"), ParameterHandlers.RANGE) : 0;
		if (range == 2 && !multi) throw new EditError(e.label() + ": Cannot have discreteAndRange when AllowMultiValue is set to false.");
		String mask = string && v.containsKey("EditMask") ? Val.text(new Path("EditMask"), v.get("EditMask")) : null;
		if (mask == null) mask = "";
		String meta = guid(), group = guid();
		byte[] flags = new byte[17];
		flags[2] = (byte) (nulls ? 1 : 0);
		flags[4] = (byte) (custom ? 0 : 1);
		flags[6] = (byte) (multi ? 1 : 0);
		flags[8] = (byte) (range != 1 ? 1 : 0);
		flags[10] = (byte) (range != 0 ? 1 : 0);
		flags[16] = 1;
		byte[] o122 = Bytes.cat(LinkHandlers.u16(nextId(e.doc)), Bytes.str(prompt), LinkHandlers.hex("0000000000010000ffff"), new byte[] {(byte) vt},
				LinkHandlers.hex("0000000000000000000000000000000000000000"), Bytes.str(mask), limits(vt), flags, Bytes.str(name),
				LinkHandlers.hex("0000000000000000000000000100"), Bytes.str("crobj://" + meta), new byte[] {0, 0, 0, (byte) (optional ? 1 : 0)});
		try {
			Records rs = e.doc.contents(scope);
			insert(e, scope, rs, name, vt, o122);
			rs.changed();
		} catch (IOException x) {
			throw new EditError(e.label() + ": " + x.getMessage());
		}
		List<rptkit.core.Report.Segment> pm = ParameterHandlers.promptSegments(e.doc, scope);
		if (pm.isEmpty()) {
			newPromptManager(e, scope);
			pm = ParameterHandlers.promptSegments(e.doc, scope);
		}
		if (pm.size() < 3) throw new EditError(e.label() + ": add is not possible on parameter in RptKit (use the Crystal Reports designer; the report's PromptManager is not in the form known)");
		String n = ParameterHandlers.esc(name), type = ParameterHandlers.TYPE_XML[ParameterHandlers.typeIndex(vt)];
		String p = prompt, m = mask;
		int t = vt;
		LinkHandlers.appendMeta(pm.get(0), a -> parameterMeta(a, meta, group, n, type));
		for (int seg = 1; seg <= 2; seg++) {
			boolean full = seg == 1;
			LinkHandlers.appendMeta(pm.get(seg), a -> groupMeta(a, group, n, t, type, p, nulls, multi, range, custom, m, optional, full));
		}
		FormulaHandlers.reload(e);
		Map<String, Object> later = new LinkedHashMap<>();
		for (String k : LATER) if (v.containsKey(k)) later.put(k, v.get(k));
		if (!later.isEmpty()) {
			Map<String, Object> j = new LinkedHashMap<>();
			j.put("set", e.scopePrefix + "parameter:" + name);
			j.put("values", later);
			Edit sub = new Edit(e.doc, e.number, j, "set", e.scopePrefix + "parameter:" + name, e.scope, e.scopePrefix, "parameter", name);
			ParameterHandlers.set(sub);
			for (String w : sub.warnings) e.warn(w);
		}
		e.change(e.label() + ": added");
	}

	/**
	 * A parameter of a stored procedure, as the runtime adds it with the procedure: a 122 of parameter type 2 with no
	 * prompt text, the type's range after its value type (a number's 3.4E38 and -3.4E38, a string's length up to
	 * 65534), no limits of any type (0xFF), nulls allowed unless said otherwise, and [16] 0; its MetaObject without the panel properties or default
	 * values, its prompt group hidden, and its prompt without limits (oracle: Procedure added on a live connection,
	 * string, number, currency, date, date-time and bit parameters).
	 */
	static void addStored(Edit e, Report scope, String name, int vt, boolean nulls) throws EditError {
		String meta = guid(), group = guid();
		byte[] flags = new byte[17];
		flags[0] = 2;
		flags[2] = (byte) (nulls ? 1 : 0);
		flags[8] = 1;
		byte[] o122 = Bytes.cat(LinkHandlers.u16(nextId(e.doc)), Bytes.str(""), LinkHandlers.hex("0000000000010000ffff"), new byte[] {(byte) vt},
				new byte[4], storedRange(vt), Bytes.str(""), LinkHandlers.hex(LinkHandlers.repeat("ff", 32)), flags, Bytes.str(name),
				LinkHandlers.hex("0000000000000000000000000100"), Bytes.str("crobj://" + meta), new byte[4]);
		try {
			Records rs = e.doc.contents(scope);
			insert(e, scope, rs, name, vt, o122);
			rs.changed();
		} catch (IOException x) {
			throw new EditError(e.label() + ": " + x.getMessage());
		}
		List<rptkit.core.Report.Segment> pm = ParameterHandlers.promptSegments(e.doc, scope);
		if (pm.isEmpty()) {
			newPromptManager(e, scope);
			pm = ParameterHandlers.promptSegments(e.doc, scope);
		}
		if (pm.size() < 3) throw new EditError(e.label() + ": the report's PromptManager is not in the form known (use the Crystal Reports designer)");
		String n = ParameterHandlers.esc(name), type = ParameterHandlers.TYPE_XML[ParameterHandlers.typeIndex(vt)];
		LinkHandlers.appendMeta(pm.get(0), a -> storedMeta(a, meta, group, n, type));
		for (int seg = 1; seg <= 2; seg++) {
			boolean full = seg == 1;
			LinkHandlers.appendMeta(pm.get(seg), a -> groupMeta(a, group, n, vt, type, "", nulls, false, 0, true, "", false, full)
					.replace("<Name>Hidden</Name><Value VariantType=\"Boolean\">0</Value>", "<Name>Hidden</Name><Value VariantType=\"Boolean\">-1</Value>")
					.replaceFirst("<Min>[^<]*</Min><Max>[^<]*</Max>", ""));
		}
		FormulaHandlers.reload(e);
	}

	/** The 16 bytes after a stored procedure parameter's value type: its largest value, then its smallest. */
	static byte[] storedRange(int vt) {
		if (vt == 6 || vt == 7) return LinkHandlers.hex("47efffffe0000000c7efffffe0000000");
		if (vt == 11) return LinkHandlers.hex("40efffc0000000000000000000000000");
		return new byte[16];
	}

	static String storedMeta(int a, String meta, String group, String n, String type) {
		return "<MetaObject xsi:type=\"CRMetaObject\" id=\"" + a + "\"><ID>crobj://" + meta + "</ID><Desc>" + n + "</Desc><Type>Parameter</Type><Properties>"
				+ "<Property><Name>Boolean_MutuallyExclusiveGroup</Name><Value VariantType=\"Boolean\">0</Value></Property>"
				+ "<Property><Name>Boolean_PartOfGroup</Name><Value VariantType=\"Boolean\">0</Value></Property></Properties>"
				+ "<Object xsi:type=\"Parameter\" id=\"" + (a + 1) + "\"><Name>" + n + "</Name><ValueType>" + type + "</ValueType><PromptGroupRef>crobj://" + group
				+ "</PromptGroupRef></Object></MetaObject>";
	}

	/** The 32 bytes after the edit mask: 0xFF but for a date's, time's or date-time's unset limits (1899-12-30, midnight). */
	static byte[] limits(int vt) {
		byte[] b = LinkHandlers.hex(LinkHandlers.repeat("ff", 32));
		int at = vt == 9 ? 0 : vt == 10 ? 8 : vt == 15 ? 16 : -1;
		if (at < 0) return b;
		byte[] slot = LinkHandlers.hex(vt == 9 ? "0024d9aa0024d9aa" : vt == 10 ? "0000000000000000" : "0024d9aa000000000024d9aa00000000");
		System.arraycopy(slot, 0, b, at, slot.length);
		return b;
	}

	/** The prompt's Min and Max while it has no limits. */
	static String unsetLimit(int vt) {
		switch (vt) {
		case 8: return "false";
		case 9: return "Date(1899,12,30)";
		case 10: return "Time(00,00,00)";
		case 15: return "DateTime(1899,12,30,00,00,00)";
		default: return "0";
		}
	}

	/** 113 own: name, value type, characters, "", bytes. */
	static byte[] own113(String name, int vt) {
		int[] t = ParameterHandlers.TYPE_113[ParameterHandlers.typeIndex(vt)];
		return Bytes.cat(Bytes.str(name), new byte[] {(byte) vt, (byte) (t[1] >> 8), (byte) t[1]}, Bytes.str(""),
				new byte[] {(byte) (t[2] >>> 24), (byte) (t[2] >> 16), (byte) (t[2] >> 8), (byte) t[2]});
	}

	static String guid() { return "{" + java.util.UUID.randomUUID().toString().toUpperCase(Locale.ROOT) + "}"; }

	static String parameterMeta(int a, String meta, String group, String n, String type) {
		return "<MetaObject xsi:type=\"CRMetaObject\" id=\"" + a + "\"><ID>crobj://" + meta + "</ID><Desc>" + n + "</Desc><Type>Parameter</Type><Properties>"
				+ "<Property><Name>Boolean_MutuallyExclusiveGroup</Name><Value VariantType=\"Boolean\">-1</Value></Property>"
				+ "<Property><Name>Boolean_PartOfGroup</Name><Value VariantType=\"Boolean\">0</Value></Property>"
				+ "<Property><Name>Int_ShowOnViewerPanel</Name><Value VariantType=\"Integer\">0</Value></Property>"
				+ "<Property><Name>Int_ShowValueOrDescription</Name><Value VariantType=\"Integer\">0</Value></Property></Properties>"
				+ "<Object xsi:type=\"Parameter\" id=\"" + (a + 1) + "\"><Name>" + n + "</Name><ValueType>" + type + "</ValueType><PromptGroupRef>crobj://" + group
				+ "</PromptGroupRef><DefaultValues xsi:type=\"Values\" id=\"" + (a + 2) + "\"></DefaultValues></Object></MetaObject>";
	}

	static String groupMeta(int a, String group, String n, int vt, String type, String prompt, boolean nulls, boolean multi, int range, boolean custom, String mask,
			boolean optional, boolean full) {
		String pick = full ? "<PickList xsi:type=\"PromptPickList\" id=\"" + (a + 4) + "\"><SortingIndex>0</SortingIndex><SortingType>NoSort</SortingType><Columns>"
				+ "<Column xsi:type=\"PromptPickListColumn\" id=\"" + (a + 5) + "\"><Name>Value</Name><ValueType>" + type + "</ValueType><Visible>true</Visible></Column>"
				+ "<Column xsi:type=\"PromptPickListColumn\" id=\"" + (a + 6) + "\"><Name>Description</Name><ValueType>String</ValueType><Visible>true</Visible></Column>"
				+ "</Columns><Rows></Rows></PickList>" : "";
		return "<MetaObject xsi:type=\"CRMetaObject\" id=\"" + a + "\"><ID>crobj://" + group + "</ID><Desc>" + n + " Prompt Group</Desc><Type>PromptGroup</Type>"
				+ "<Properties><Property><Name>Hidden</Name><Value VariantType=\"Boolean\">0</Value></Property></Properties>"
				+ "<Object xsi:type=\"PromptGroup\" id=\"" + (a + 1) + "\"><Name>" + n + " Prompt Group</Name><Prompts xsi:type=\"Prompts\" id=\"" + (a + 2) + "\">"
				+ "<Prompt xsi:type=\"Prompt\" id=\"" + (a + 3) + "\"><Name>" + n + " Prompt</Name><FieldID/>" + (prompt.isEmpty() ? "<Desc/>" : "<Desc>" + ParameterHandlers.esc(prompt) + "</Desc>")
				+ "<ValueType>" + type + "</ValueType><Nullable>" + nulls + "</Nullable><AllowMultiValues>" + multi + "</AllowMultiValues>"
				+ "<AllowDiscreteValue>" + (range != 1) + "</AllowDiscreteValue><AllowRangeValue>" + (range != 0) + "</AllowRangeValue><AllowCustomValue>" + custom + "</AllowCustomValue>"
				+ "<HasRangeLimit>false</HasRangeLimit><Min>" + unsetLimit(vt) + "</Min><Max>" + unsetLimit(vt) + "</Max>" + (mask.isEmpty() ? "<EditMask/>" : "<EditMask>" + ParameterHandlers.esc(mask) + "</EditMask>")
				+ pick + "<IsPassword>false</IsPassword><ValueRequired>" + !optional + "</ValueRequired></Prompt></Prompts></Object></MetaObject>";
	}

	static final String COUNTER = "parameter id";

	/**
	 * The next parameter id. The runtime counts from one past every id of the report as it opened it: the main report's
	 * 122s, then each subreport's in storage order, each taking an id of its own; each new parameter then takes the next.
	 */
	static int nextId(Doc doc) {
		Integer c = (Integer) doc.state.get(COUNTER);
		int id = c != null ? c : firstId(doc);
		doc.state.put(COUNTER, id + 1);
		return id;
	}

	static int firstId(Doc doc) {
		List<Report> scopes = new ArrayList<>(doc.model.subreports);
		scopes.sort((x, y) -> Integer.compare(storageNumber(x), storageNumber(y)));
		scopes.add(0, doc.model);
		int c = 0;
		for (Report r : scopes) {
			if (r.fieldBlock == null) continue;
			for (Rec k : r.fieldBlock.kids) {
				if (k.tag != 122) continue;
				byte[] own = new Layered(k.src).own(0);
				if (own.length >= 2) c = Math.max(c, Bytes.u16(own, 0)) + 1;
			}
		}
		return c;
	}

	static int storageNumber(Report r) {
		String s = r.storage == null ? "" : r.storage;
		try {
			return s.startsWith("Subdocument ") ? Integer.parseInt(s.substring(12).trim()) : 0;
		} catch (NumberFormatException x) {
			return 0;
		}
	}

	/** Puts a parameter's 122 (over its 113) after the scope's last, framed as the report's other 122s are, and counts it. */
	static void insert(Edit e, Report scope, Records rs, String name, int vt, byte[] o122) throws EditError {
		Tslv.Record template = null;
		Rec last = null;
		for (Rec k : scope.fieldBlock.kids) if (k.tag == 122) { last = k; template = k.src; }
		if (template == null) for (Report r : LinkHandlers.scopes(e)) for (Rec k : r.fieldBlock.kids) if (template == null && k.tag == 122) template = k.src;
		Tslv.Record rec;
		if (template != null) {
			rec = Records.copy(template);
			Layered l = new Layered(rec);
			if (l.levels() != 2 || l.level(113) != 1) throw new EditError(e.label() + ": the report's parameter records are not in the form known (use the Crystal Reports designer)");
			l.setOwn(0, o122);
			l.setOwn(1, own113(name, vt));
			l.commit();
		} else if ((scope.fieldBlock.src.flag & 0x28) == 0x28) {
			// the file's records in the designer's form (masked, with a schema word): the runtime writes a new 122 so too
			rec = designer(122, 0x0701, Bytes.cat(designer(113, 0x0700, own113(name, vt)).toBytes(), o122));
		} else {
			Tslv.Record b = ConditionHandlers.make(113, own113(name, vt));
			rec = ConditionHandlers.make(122, Bytes.cat(b.toBytes(), o122));
		}
		int pos;
		if (last != null) pos = rs.end(last.src) + 1;
		else {
			Rec after = null;
			for (Rec k : scope.fieldBlock.kids) if (k.tag < 122 && k.tag >= 115) after = k;
			pos = after != null ? rs.end(after.src) + 1 : rs.indexOf(scope.fieldBlock.src) + 1;
		}
		List<Tslv.Record> one = new ArrayList<>();
		one.add(rec);
		rs.insert(pos, one);
		LinkHandlers.count110(scope, 1);
	}

	static Tslv.Record designer(int tag, int schema, byte[] body) {
		Tslv.Record r = new Tslv.Record();
		r.flag = 0xf8 | ((tag >> 8) & 3);
		r.b1 = tag & 0xff;
		r.schema = schema;
		r.stored = new byte[0];
		r.setBody(body);
		return r;
	}

	static final String ROOT ="<CRMetaObjects xmlns=\"http://www.crystaldecisions.com/report\" xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" "
			+ "xmlns:xsd=\"http://www.w3.org/2001/XMLSchema\" xsi:type=\"CRMetaObjects\" version=\"2\">";

	/**
	 * A PromptManager for a scope that has none: three empty segments, each zlib encrypted from IV 0, and the Contents'
	 * 365 giving their places as the runtime writes them ((0, a), (a, b), (0, 0), (a + b, c)).
	 */
	static void newPromptManager(Edit e, Report scope) throws EditError {
		rptkit.core.Report codec = e.doc.src.codec;
		Records rs;
		try {
			rs = e.doc.contents(scope);
		} catch (IOException x) {
			throw new EditError(e.label() + ": " + x.getMessage());
		}
		Tslv.Record index = null;
		for (Tslv.Record r : rs.list()) if (r.tag() == 365 && r.length() == 32) index = r;
		if (index == null) throw new EditError(e.label() + ": add is not possible on parameter in RptKit (use the Crystal Reports designer; the report has no PromptManager index)");
		java.io.ByteArrayOutputStream raw = new java.io.ByteArrayOutputStream();
		rptkit.core.Crypto key = new rptkit.core.Crypto(rptkit.core.Crypto.MAIN);
		int[] len = new int[3];
		for (int i = 0; i < 3; i++) {
			byte[] z = rptkit.core.Zlib.deflate((ROOT + "</CRMetaObjects>").getBytes(StandardCharsets.UTF_8), 6);
			byte[] pay = key.encrypt(new byte[16], z);
			len[i] = pay.length;
			raw.write(pay, 0, pay.length);
		}
		String storage = scope.storage == null ? "" : scope.storage;
		codec.addPart(codec.cfb.addStream(storage, "PromptManager", raw.toByteArray()));
		byte[] b = new byte[32];
		Bytes.put32(b, 4, len[0]);
		Bytes.put32(b, 8, len[0]);
		Bytes.put32(b, 12, len[1]);
		Bytes.put32(b, 24, len[0] + len[1]);
		Bytes.put32(b, 28, len[2]);
		index.setBody(b);
		rs.changed();
	}

	// ------------------------------------------------------------------------------------------------ remove

	static void remove(Edit e) throws EditError {
		Report scope = e.scope();
		Report.Parameter p = null;
		for (Report.Parameter x : scope.parameters) if (x.name.equalsIgnoreCase(e.name)) p = x;
		if (p == null) throw new EditError(e.label() + ": no parameter " + e.name);
		if (p.storedProcedure || p.parameterType != 0 || procedure(scope, p))
			throw new EditError(e.label() + ": Cannot remove a parameter field that does not have crParameterFieldTypeReportParameter as the ParameterType property.");
		Rec rec = LinkHandlers.param122(scope, p.name);
		if (rec == null) throw new EditError(e.label() + ": the parameter's record was not found");
		String user = user(e, scope, p);
		if (user != null) throw new EditError(e.label() + ": Field is in use (" + user + ").");
		drop(e, scope, p, rec);
		e.change(e.label() + ": removed");
	}

	/** Takes a parameter's 122 and its PromptManager entries away, whatever uses it. */
	static void drop(Edit e, Report scope, Report.Parameter p, Rec rec) throws EditError {
		if (e.doc.hasSavedData() && (!p.currentValues.isEmpty() || p.savedValues >= 0))
			e.doc.dropSavedData("the saved value of a removed parameter is not rewritten by RptKit");
		try {
			Records rs = e.doc.contents(scope);
			rs.removeGroup(rec.src);
			rs.changed();
		} catch (IOException x) {
			throw new EditError(e.label() + ": " + x.getMessage());
		}
		LinkHandlers.count110(scope, -1);
		List<rptkit.core.Report.Segment> pm = ParameterHandlers.promptSegments(e.doc, scope);
		String ref = ParameterHandlers.groupRef(pm, p.name);
		if (!pm.isEmpty()) pm.get(0).plain = LinkHandlers.removeParamMeta(pm.get(0).plain, p.name);
		if (ref != null && !groupShared(pm, ref)) for (int i = 1; i < pm.size(); i++) LinkHandlers.removeMeta(pm.get(i), "<ID>" + ref + "</ID>");
		for (rptkit.core.Report.Segment g : pm) g.plain = renumber(g.plain);
		if (!pm.isEmpty() && !new String(pm.get(0).plain, StandardCharsets.UTF_8).contains("<MetaObject ")) dropPromptManager(e, scope);
		FormulaHandlers.reload(e);
	}

	/** The ids of a segment again from 1 in document order, as the runtime writes them. */
	static byte[] renumber(byte[] plain) {
		String x = new String(plain, StandardCharsets.UTF_8);
		java.util.regex.Matcher m = LinkHandlers.ID.matcher(x);
		StringBuilder b = new StringBuilder();
		int from = 0, n = 0;
		while (m.find()) {
			b.append(x, from, m.start()).append(" id=\"").append(++n).append('"');
			from = m.end();
		}
		b.append(x.substring(from));
		return b.toString().getBytes(StandardCharsets.UTF_8);
	}

	/** A scope left without parameters loses its PromptManager, and its Contents' 365 goes back to zeros. */
	static void dropPromptManager(Edit e, Report scope) throws EditError {
		rptkit.core.Report codec = e.doc.src.codec;
		String storage = scope.storage == null ? "" : scope.storage;
		for (java.util.Iterator<rptkit.core.Report.Part> it = codec.parts.iterator(); it.hasNext();) {
			rptkit.core.Report.Part p = it.next();
			if (!p.base().equals("PromptManager") || !p.storage().equals(storage)) continue;
			codec.cfb.remove(p.path());
			it.remove();
		}
		try {
			Records rs = e.doc.contents(scope);
			for (Tslv.Record r : rs.list()) if (r.tag() == 365 && r.length() == 32) r.setBody(new byte[32]);
			rs.changed();
		} catch (IOException x) {
			throw new EditError(e.label() + ": " + x.getMessage());
		}
	}

	/** Whether another parameter of segment 0 names the prompt group too. */
	static boolean groupShared(List<rptkit.core.Report.Segment> pm, String ref) {
		String x = new String(pm.get(0).plain, StandardCharsets.UTF_8);
		return x.contains("<PromptGroupRef>" + ref + "</PromptGroupRef>");
	}

	/** Whether the parameter is one of a stored procedure's (named as one of the scope's procedures' parameters). */
	static boolean procedure(Report scope, Report.Parameter p) {
		for (Report.Table t : scope.tables) {
			if (t.kind == 1 || t.kind == 7) continue;
			for (String n : t.commandParameters) if (n.equalsIgnoreCase(p.name)) return true;
		}
		return false;
	}

	/** What uses the parameter, as the runtime's save finds it in use, or null. */
	static String user(Edit e, Report scope, Report.Parameter p) {
		String ref = "{?" + p.name.toLowerCase(Locale.ROOT) + "}";
		for (Report.Formula f : scope.formulas)
			if (f.text != null && f.text.toLowerCase(Locale.ROOT).contains(ref)) return (f.kind == 0 ? "formula " + f.name : "a condition formula");
		if (low(scope.recordSelection).contains(ref)) return "the record selection";
		if (low(scope.groupSelection).contains(ref)) return "the group selection";
		for (Report.Section s : scope.sections())
			for (Report.Obj o : s.objects) {
				if (o.dataSource != null && o.dataSource.equalsIgnoreCase("{?" + p.name + "}")) return "object " + o.name;
				for (Report.Paragraph g : o.paragraphs)
					for (Report.Element x : g.elements) if (x.field != null && x.field.equalsIgnoreCase("{?" + p.name + "}")) return "object " + o.name;
			}
		try {
			for (Tslv.Stream s : Refs.streams(e.doc, scope))
				for (Tslv.Record r : s.records) {
					if (r.tag() == 122 || r.tag() == 119 || r.length() == 0) continue;
					if (Refs.refers(r, "?" + p.name, 5, scope.parameters.indexOf(p))) return "record " + r.tag();
				}
		} catch (IOException x) {
			return "record";
		}
		return linked(e, scope, p) ? "a subreport link" : null;
	}

	/** Whether a subreport link of the main report gives the subreport's parameter its value. */
	static boolean linked(Edit e, Report scope, Report.Parameter p) {
		if (scope == e.doc.model) return false;
		for (Report.Section s : e.doc.model.sections())
			for (Report.Obj o : s.objects) {
				if (o.tag != 163 || o.subreportName == null || !o.subreportName.equalsIgnoreCase(scope.name)) continue;
				Rec l = LinkHandlers.links260(o);
				if (l == null) continue;
				for (Rec k : l.kids) {
					if (k.tag != 262) continue;
					byte[] own = new Layered(k.src).own(0);
					if (own.length >= 2 && Bytes.u16(own, 0) == p.id) return true;
				}
			}
		return false;
	}

	static String low(String s) { return s == null ? "" : s.toLowerCase(Locale.ROOT); }
}
