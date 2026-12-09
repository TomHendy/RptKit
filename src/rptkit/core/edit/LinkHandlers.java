package rptkit.core.edit;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import rptkit.core.Tslv;
import rptkit.core.formula.FormulaChecker;
import rptkit.core.formula.SelectionText;
import rptkit.core.model.Rec;
import rptkit.core.model.Report;

/**
 * Subreport links: "add", "set" and "remove" on subreportlink:<subreport>[/<n>], in the main report. Learned from the
 * oracle (w3/data/cases/links_probe.jsonl, links_err.jsonl, sel_probe.jsonl on 4 invoice and Payments).
 *
 * The records:
 * - the subreport object (163) holds a 260 (own u16: the number of links) with a 262 per link: u16 the subreport
 *   parameter's id, str the main report's field without braces ("@dateDue", "?invDate", "Header.DocEntry"), its kind
 *   (00 database field, 01 formula, 05 parameter), its u16 index (in the 115 list, the formula list, the parameter
 *   list) and 00, then 01 when the link does not select, or 00, the subreport field's kind and u16 index when it does;
 * - the parameter a link makes is a 122 (over 113) in the subreport's field block, named "Pm-" and the main field
 *   ("Pm-@dateDue"), its prompt its name, the second of its ten flag bytes 1 (made by a link: removing the link
 *   removes it), [2] of its flags 1 (AllowNullValue); its id is the number of parameters the subreport had. The
 *   field block's 110 counts the parameters (u16 at [12]). The PromptManager lists it in its three segments: a
 *   Parameter MetaObject (segment 0) and its prompt group (segments 1 and 2, the second without the pick list);
 *   record 122 ends in the parameter's crobj id, 4 zero bytes, 16 bytes of its own and the prompt's CUID;
 * - a subreport that keeps saved data has the parameter's value in its DataSourceManager: record 48 (u16 at [2]: the
 *   number of values) holds a 49 per parameter (u32 the parameter's id, then the value as the main report's
 *   DataSourceManager keeps a parameter's);
 * - with SubreportFieldName, the subreport's record selection gets "{field} = {?parameter}", the runtime writing the
 *   whole selection again in its own layout (SelectionText); a selection that does not compile is left as it is.
 */
public final class LinkHandlers {
	private LinkHandlers() {}

	public static void register(Registry r) {
		r.verb("add", "subreportlink", LinkHandlers::add);
		r.verb("set", "subreportlink", LinkHandlers::set);
		r.verb("remove", "subreportlink", LinkHandlers::remove);
	}

	static final String KEYS = "LinkedParameterName, MainReportFieldName, SubreportFieldName";

	static String linkWarning(String reason) {
		return "save: the report's saved data cannot be kept with these edits (" + reason + "), so it is saved without its data: "
				+ "it shows data again once it is refreshed against its database";
	}

	/** The subreport object a link target names, and its subreport. */
	static final class Target {
		Report.Obj obj;
		Report sub;
		int n; // from 1; 0 when not numbered
		String subName;
	}

	static Target target(Edit e, boolean numbered) throws EditError {
		if (!e.scopePrefix.isEmpty()) throw new EditError(e.label() + ": subreportlink belongs to the main report");
		String name = e.name;
		Target t = new Target();
		int sl = name.lastIndexOf('/');
		if (numbered) {
			if (sl < 0) throw new EditError(e.label() + ": a subreport link is subreportlink:<subreport>/<number>, from 1 (subreportlink:" + name + "/1)");
			try {
				t.n = Integer.parseInt(name.substring(sl + 1).trim());
			} catch (NumberFormatException x) {
				throw new EditError(e.label() + ": a subreport link is subreportlink:<subreport>/<number>, from 1 (subreportlink:" + name.substring(0, sl) + "/1)");
			}
			name = name.substring(0, sl);
		} else if (sl >= 0) throw new EditError(e.label() + ": a new link is subreportlink:<subreport>, without a number");
		Report main = e.doc.model;
		for (Report.Section s : main.sections()) for (Report.Obj o : s.objects) {
			if (t.obj == null && "Subreport".equals(o.kind) && o.subreportName != null && o.subreportName.equals(name)) t.obj = o;
		}
		if (t.obj == null) {
			List<String> names = new ArrayList<>();
			for (Report s : main.subreports) names.add(s.name);
			throw new EditError(e.label() + ": no subreport " + name + " (there are: " + String.join(", ", names) + ")");
		}
		t.sub = e.doc.scope(t.obj.subreportName);
		t.subName = t.sub.name;
		if (numbered && (t.n < 1 || t.n > t.obj.links.size()))
			throw new EditError(e.label() + ": there are " + t.obj.links.size() + " subreportlinks, numbered from 1");
		return t;
	}

	/** A field of a scope as a link names it. */
	static final class Field {
		int kind; // 0 database field, 1 formula, 5 parameter
		int index; // in the 115 list, the formula list, the parameter list
		String stored; // as the records write it: "Table.Field", "@name", "?name"
		int valueType;
		Report.Parameter param;
		Report.Formula formula;

		String braced() { return "{" + stored + "}"; }
	}

	static String strip(String s) {
		s = s.trim();
		if (s.startsWith("{") && s.endsWith("}")) s = s.substring(1, s.length() - 1).trim();
		return s;
	}

	/** A field of the scope, or null; unread: a database field the scope does not read yet (index -1). */
	static Field field(Report scope, String given) {
		String s = strip(given);
		Field f = new Field();
		if (s.startsWith("@")) {
			for (int i = 0; i < scope.formulas.size(); i++) {
				Report.Formula x = scope.formulas.get(i);
				if (x.kind == 0 && x.name.equalsIgnoreCase(s.substring(1))) {
					f.kind = 1; f.index = i; f.stored = "@" + x.name; f.valueType = x.valueType; f.formula = x;
					return f;
				}
			}
			return null;
		}
		if (s.startsWith("?")) {
			for (int i = 0; i < scope.parameters.size(); i++) {
				Report.Parameter p = scope.parameters.get(i);
				if (p.name.equalsIgnoreCase(s.substring(1))) {
					f.kind = 5; f.index = i; f.stored = "?" + p.name; f.valueType = p.valueType; f.param = p;
					return f;
				}
			}
			return null;
		}
		int dot = s.lastIndexOf('.');
		if (dot <= 0) return null;
		int i = ConditionHandlers.dbIndex(scope, s);
		String table = s.substring(0, dot), name = s.substring(dot + 1);
		for (Report.Table t : scope.tables) {
			if (!t.alias.equalsIgnoreCase(table)) continue;
			for (Report.DbField d : t.fields) {
				if (!d.name.equalsIgnoreCase(name)) continue;
				f.kind = 0; f.stored = t.alias + "." + d.name; f.valueType = d.valueType;
				f.index = i;
				if (i >= 0) f.valueType = scope.dbFields.get(i).valueType;
				return f;
			}
		}
		return null;
	}

	/** A parameter's value type for a field's: numbers of any size are numbers, memos strings. */
	static int paramType(int vt) {
		if (vt >= 0 && vt <= 6) return 6;
		if (vt == 7 || vt == 8 || vt == 9 || vt == 10 || vt == 15) return vt;
		if (vt == 11) return 11;
		return -1;
	}

	static final Map<Integer, String> TYPE_NAME = Map.of(6, "Number", 7, "Currency", 8, "Boolean", 9, "Date", 10, "Time", 11, "String", 15, "DateTime");

	static Map<String, Object> values(Edit e) throws EditError {
		Map<String, Object> v = e.values();
		for (String k : Edit.hashOrder(v.keySet())) {
			if (!(", " + KEYS + ",").contains(", " + k + ","))
				throw new EditError(e.label() + ": SubreportLink has no property " + k + " that can be set (it has " + KEYS + ")");
		}
		return v;
	}

	static String text(Edit e, Map<String, Object> v, String k) throws EditError {
		Object x = v.get(k);
		if (x == null) return null;
		if (!(x instanceof String)) throw new EditError(e.label() + ": " + k + " is a field name in braces, as text");
		return (String) x;
	}

	static EditError runtime(Edit e, String why) {
		return new EditError(e.label() + ": " + e.verb + " is not possible on subreportlink in RptKit (use the Crystal Reports designer; " + why + ")");
	}

	// ---- add -------------------------------------------------------------------------------------------------

	static void add(Edit e) throws EditError {
		Target t = target(e, false);
		Map<String, Object> v = values(e);
		String mainName = text(e, v, "MainReportFieldName");
		if (mainName == null || strip(mainName).isEmpty())
			throw new EditError(e.label() + ": a subreport link needs MainReportFieldName, the main report's field ({Table.Field}, {@Formula}, {?Parameter})");
		Report main = e.doc.model, sub = t.sub;
		Field m = field(main, mainName);
		if (m == null) throw new EditError(e.label() + ": the main report has no field {" + strip(mainName) + "}");
		String paramName = text(e, v, "LinkedParameterName");
		if (paramName != null) {
			paramName = strip(paramName);
			if (paramName.startsWith("?")) paramName = paramName.substring(1);
		}
		String subName = text(e, v, "SubreportFieldName");
		if (subName != null && strip(subName).isEmpty()) subName = null;
		// each parameter takes one link, each main field links once
		String pm = paramName != null ? paramName : "Pm-" + m.stored;
		Report.Parameter existing = null;
		for (Report.Parameter p : sub.parameters) if (p.name.equalsIgnoreCase(pm)) existing = p;
		if (existing != null) {
			for (String[] l : t.obj.links) if (l[0] != null && l[0].equalsIgnoreCase(existing.name)) throw new EditError(e.label() + ": the subreport already has a link to {?" + l[0] + "}");
		}
		for (String[] l : t.obj.links) {
			if (strip(l[1]).equalsIgnoreCase(m.stored)) throw new EditError(e.label() + ": the subreport already has a link from " + l[1]);
		}
		Field s = null;
		if (subName != null) {
			s = field(sub, subName);
			if (s == null) throw new EditError(e.label() + ": the subreport has no field {" + strip(subName) + "}");
		}
		int pt = paramType(m.valueType);
		if (s != null && paramType(s.valueType) != pt || existing != null && paramType(existing.valueType) != pt)
			throw new EditError(e.label() + ": the main report's field, the subreport's field and the parameter are not all of the same type");
		// a memo: rptkit lists the link as added, but its save fails over the field's type (InvalidFieldType) and the
		// file it writes has no link (oracle: Documents v2, Header.PymntGroupTranslated)
		if (m.valueType == 12 || m.valueType == 13) throw runtime(e, "a link on a memo field is not kept by Crystal Reports' save either (InvalidFieldType)");
		if (pt < 0) throw runtime(e, "a link on a field of value type " + m.valueType);
		if (existing != null && s != null) throw runtime(e, "a link to a parameter the subreport has selects on nothing");
		if (m.kind == 0 && m.index < 0) {
			// the main report would read the field: a new 115 there
			throw runtime(e, "the main report does not read {" + m.stored + "} yet");
		}
		// a field the subreport does not read yet: it reads it (a new 115, below), and saved data of the subreport goes
		boolean unread = s != null && s.kind == 0 && s.index < 0;
		// the selection, worked out before anything changes
		String newSelection = null;
		Rec holder = null;
		// a formula evaluated while printing is selected on in the group selection, with no change line and the saved
		// data kept (oracle: e1, Usage, {@invUsage})
		boolean group = s != null && s.kind == 1 && rptkit.core.model.Recurring.isPrintTime(sub, s.formula);
		int selKind = group ? 2 : 1;
		if (s != null) {
			holder = selectionHolder(sub, selKind);
			if (holder == null) throw runtime(e, "the subreport has no " + (group ? "group" : "record") + " selection record");
			String old = group ? sub.groupSelection : sub.recordSelection;
			if (old == null) old = "";
			if ((group ? sub.groupSelectionBasic : sub.recordSelectionBasic) && !old.trim().isEmpty()) throw runtime(e, "the subreport's selection is in Basic syntax");
			if (old.trim().isEmpty() || Fx.compile(sub, old, false, FormulaChecker.Context.SELECTION).ok) {
				try {
					newSelection = SelectionText.withClause(old, s.braced() + " = {?" + pm + "}");
				} catch (RuntimeException x) {
					newSelection = null;
				}
				if (newSelection == null) throw runtime(e, "Crystal Reports writes the subreport's record selection again, in a layout not known for this text");
			}
		}
		if (unread) {
			int dot = s.stored.lastIndexOf('.');
			Edit se = new Edit(e.doc, e.number, e.json, e.verb, e.target, sub, "subreport:" + sub.name + "/", "subreportlink", e.name);
			s.index = TableHandlers.read115(se, sub, s.stored.substring(0, dot), s.stored.substring(dot + 1));
			if (hasSubSavedData(e, e.doc.scope(t.subName))) e.doc.dropSavedDataAs(linkWarning("Database connectivity is unsupported."));
			sub = e.doc.scope(t.subName);
		}
		Records rs = contents(e, sub);
		Report.Parameter linked = existing;
		int id;
		if (existing == null) {
			if (RENUMBER && renumberIds(e, t)) {
				reload(e);
				sub = e.doc.scope(t.subName);
				Target t2 = target(e, false);
				t.obj = t2.obj;
				t.sub = sub;
				rs = contents(e, sub);
			}
			id = sub.parameters.size();
			SavedValue sv = savedValue(e, t, m);
			// a value the runtime works out from the main report's saved records is not known here and is left out:
			// that is read the same when the report's ReportParametersStream keeps no values for the subreport
			// (4 invoice, Usage), but a subreport in the designer's form then does not load, and one with values there
			// loses them all (oracle: CustomerEquipmentCard, ServiceCalls). With a new selection the saved data goes.
			if (sv != null && sv.needed && sv.value == null && newSelection == null && (designerValues(sv) || promptValues(e.doc, sub) > 0))
				throw runtime(e, "the subreport keeps saved data, and the value the link passes is worked out from the main report's saved records");
			addParameter(e, sub, rs, pm, pt, id);
			if (sv != null && sv.needed && sv.value != null) addSavedValue(sv, id);
			e.change("subreport " + t.subName + ": parameter " + pm + ": added");
		} else {
			id = existing.id;
			setAllowNull(e, sub, existing.name, true);
		}
		// the link
		addLink(e, t, m, s, id);
		reload(e);
		sub = e.doc.scope(t.subName);
		if (s != null && newSelection != null) {
			holder = selectionHolder(sub, selKind);
			String old = group ? sub.groupSelection : sub.recordSelection;
			if (old == null) old = "";
			if (SelectionText.hasComments(old)) e.warn("subreport " + t.subName + ": selection " + (group ? "group" : "record") + ": RptKit wrote the formula again, without its comments");
			boolean usedBefore = s.kind == 1 && FormulaHandlers.usedFormulas(e, sub).contains(s.formula.name.toLowerCase(Locale.ROOT));
			Fx.write(sub, holder.src, newSelection, false, nullsDefault(holder), selKind, FormulaChecker.Context.SELECTION);
			if (!group) {
				e.change("subreport " + t.subName + ": selection record: now " + newSelection.replace("\r\n", " "));
				// the subreport's own saved data no longer fits its selection (one without saved data keeps the report's)
				if (hasSubSavedData(e, sub)) e.doc.dropSavedDataAs(linkWarning("Database connectivity is unsupported."));
			}
			reload(e);
			sub = e.doc.scope(t.subName);
			if (s.kind == 1 && !usedBefore) {
				// a formula the selection now uses is compiled for its dependencies and flags
				Report.Formula f = sub.formula(s.formula.name);
				Fx.write(sub, f.rec.src, f.text, f.basic, f.defaultForNulls, 0, FormulaChecker.Context.FORMULA, true, FormulaHandlers.evaluates(e));
				reload(e);
			}
		}
		e.change(e.label() + ": added");
	}

	static void reload(Edit e) throws EditError {
		try {
			e.doc.reload();
		} catch (IOException x) {
			throw new EditError(e.label() + ": " + x.getMessage());
		}
	}

	static Records contents(Edit e, Report scope) throws EditError {
		try {
			return e.doc.contents(scope);
		} catch (IOException x) {
			throw new EditError(e.label() + ": " + x.getMessage());
		}
	}

	static Rec selectionHolder(Report scope) { return selectionHolder(scope, 1); }

	/** Whether a selection treats nulls as default values: the runtime's rewrite keeps it (oracle: Documents_HANA, SerialNumbers). */
	static boolean nullsDefault(Rec holder) {
		Rec b = holder.self(118);
		if (b == null) return false;
		byte[] opt = Fx.options(java.util.Arrays.copyOfRange(b.body, b.own, b.body.length));
		return opt.length > 17 && opt[17] != 0;
	}

	/** The 119 of the record (kind 1) or group (kind 2) selection. */
	static Rec selectionHolder(Report scope, int kind) {
		for (Rec k : scope.body.kids) {
			if (k.tag != 119) continue;
			Rec b = k.self(118);
			if (b == null) continue;
			byte[] opt = Fx.options(java.util.Arrays.copyOfRange(b.body, b.own, b.body.length));
			if ((opt[0] & 0xff) == kind) return k;
		}
		return null;
	}

	// ---- the parameter ---------------------------------------------------------------------------------------

	/**
	 * The runtime numbers a scope's parameters from 0 in their order when it saves (older files keep other ids: Payments
	 * 25, 26, 31), and it cannot open a file whose new parameter's id is its position among such others; the ids, the
	 * links to them and the saved values are numbered as the runtime does. True when something changed.
	 */
	static final boolean RENUMBER = false;

	static boolean renumberIds(Edit e, Target t) throws EditError {
		Report sub = t.sub;
		Map<Integer, Integer> map = new java.util.HashMap<>();
		for (int i = 0; i < sub.parameters.size(); i++) if (sub.parameters.get(i).id != i) map.put(sub.parameters.get(i).id, i);
		if (map.isEmpty()) return false;
		for (Report.Parameter x : sub.parameters) {
			Integer to = map.get(x.id);
			if (to == null) continue;
			Rec r = param122(sub, x.name);
			if (r == null) continue;
			Layered l = new Layered(r.src);
			byte[] own = Bytes.copy(l.own(0));
			Bytes.put16(own, 0, to);
			l.setOwn(0, own);
			l.commit();
		}
		Rec l260 = links260(t.obj);
		if (l260 != null) {
			for (Rec k : l260.kids(262)) {
				Integer to = map.get(Bytes.u16(k.src.body(), 0));
				if (to == null) continue;
				byte[] nb = Bytes.copy(k.src.body());
				Bytes.put16(nb, 0, to);
				k.src.setBody(nb);
			}
		}
		rptkit.core.Report.Segment g = dsm(e, sub);
		if (g != null) {
			for (Tslv.Record r : g.records.records) {
				if (r.tag() != 49 || r.length() < 4) continue;
				Integer to = map.get(Bytes.s32(r.body(), 0));
				if (to == null) continue;
				byte[] nb = Bytes.copy(r.body());
				Bytes.put32(nb, 0, to);
				r.setBody(nb);
				g.edited = true;
			}
		}
		return true;
	}

	static byte[] hex(String h) { return NewObjects.hex(h); }

	static byte[] u16(int v) { return new byte[] {(byte) (v >> 8), (byte) v}; }

	static byte[] uuidBytes(java.util.UUID u) {
		java.nio.ByteBuffer b = java.nio.ByteBuffer.allocate(16);
		b.putLong(u.getMostSignificantBits());
		b.putLong(u.getLeastSignificantBits());
		return b.array();
	}

	/** 113 own: name, value type, characters, "", bytes. */
	static byte[] own113(String name, int vt) {
		int chars, bytes;
		switch (vt) {
		case 11: chars = 255; bytes = 131070; break;
		case 9: chars = 4; bytes = 4; break;
		case 8: chars = 2; bytes = 2; break;
		default: chars = 8; bytes = 8;
		}
		return Bytes.cat(Bytes.str(name), new byte[] {(byte) vt, (byte) (chars >> 8), (byte) chars}, Bytes.str(""),
				new byte[] {(byte) (bytes >>> 24), (byte) (bytes >> 16), (byte) (bytes >> 8), (byte) bytes});
	}

	/** The bytes between 122's value type and its 32 0xFF bytes: no defaults, the limits, an empty edit mask. */
	static String pre(int vt) {
		switch (vt) {
		case 6: case 7: return "0000000047efffffe0000000c7efffffe00000000000000100";
		case 11: return "0000000040efffc00000000000000000000000000000000100";
		default: return "00000000000000000000000000000000000000000000000100";
		}
	}

	static void addParameter(Edit e, Report sub, Records rs, String name, int vt, int id) throws EditError {
		java.util.UUID meta = java.util.UUID.randomUUID(), group = java.util.UUID.randomUUID(), own = java.util.UUID.randomUUID(),
				cuid = java.util.UUID.randomUUID(), lov = java.util.UUID.randomUUID(), gcuid = java.util.UUID.randomUUID();
		byte[] o122 = Bytes.cat(u16(id), Bytes.str(name), hex("0001000000010000ffff"), new byte[] {(byte) vt}, hex(pre(vt)), hex(repeat("ff", 32)),
				hex("0000010000000000010000000000000001"), Bytes.str(name), hex("0000000000000000000000000100"), Bytes.str("crobj://" + meta),
				new byte[4], uuidBytes(own), uuidBytes(cuid));
		// a 122 of the report as the form (the subreport's, the main report's, any subreport's)
		Tslv.Record template = null;
		Rec last = null;
		for (Rec k : sub.fieldBlock.kids) if (k.tag == 122) { last = k; template = k.src; }
		if (template == null) {
			for (Report r : scopes(e)) for (Rec k : r.fieldBlock.kids) if (template == null && k.tag == 122) template = k.src;
		}
		Tslv.Record rec;
		if (template != null) {
			rec = Records.copy(template);
			Layered l = new Layered(rec);
			if (l.levels() != 2 || l.level(113) != 1) throw runtime(e, "the report's parameter records are not in the form known");
			l.setOwn(0, o122);
			l.setOwn(1, own113(name, vt));
			l.commit();
		} else {
			Tslv.Record b = ConditionHandlers.make(113, own113(name, vt));
			rec = ConditionHandlers.make(122, Bytes.cat(b.toBytes(), o122));
		}
		int pos;
		if (last != null) pos = rs.end(last.src) + 1;
		else {
			Rec after = null;
			for (Rec k : sub.fieldBlock.kids) if (k.tag < 122 && k.tag >= 115) after = k;
			pos = after != null ? rs.end(after.src) + 1 : rs.indexOf(sub.fieldBlock.src) + 1;
		}
		List<Tslv.Record> one = new ArrayList<>();
		one.add(rec);
		rs.insert(pos, one);
		count110(sub, 1);
		// the PromptManager
		List<rptkit.core.Report.Segment> pm = ParameterHandlers.promptSegments(e.doc, sub);
		if (pm.size() < 3) throw runtime(e, "the subreport has no PromptManager");
		String n = ParameterHandlers.esc(name), type = TYPE_NAME.get(vt);
		appendMeta(pm.get(0), a -> "<MetaObject xsi:type=\"CRMetaObject\" id=\"" + a + "\"><ID>crobj://" + meta + "</ID><Desc>" + n + "</Desc><Type>Parameter</Type>"
				+ "<Properties xsi:type=\"CrystalReports.PropertyBag\" id=\"" + (a + 1) + "\"><Property><Name>Boolean_GroupNumber</Name><Value VariantType=\"Integer\">0</Value></Property>"
				+ "<Property><Name>Int_ShowOnViewerPanel</Name><Value VariantType=\"Integer\">0</Value></Property><Property><Name>Boolean_PartOfGroup</Name><Value VariantType=\"Boolean\">false</Value></Property>"
				+ "<Property><Name>Boolean_MutuallyExclusiveGroup</Name><Value VariantType=\"Boolean\">true</Value></Property></Properties><Object xsi:type=\"Parameter\" id=\"" + (a + 2) + "\">"
				+ "<Name>" + n + "</Name><ValueType>" + type + "</ValueType><PromptGroupRef>crobj://" + group + "</PromptGroupRef><ConstraintRef/><DefaultValues/></Object></MetaObject>");
		for (int seg = 1; seg <= 2; seg++) {
			boolean full = seg == 1;
			appendMeta(pm.get(seg), a -> {
				String pick = full ? "<PickList xsi:type=\"PromptPickList\" id=\"" + (a + 5) + "\"><SortingIndex>0</SortingIndex><SortingType>NoSort</SortingType><Columns>"
						+ "<Column xsi:type=\"PromptPickListColumn\" id=\"" + (a + 6) + "\"><Name>Value</Name><FieldID xsi:nil=\"true\"/><ValueType>" + type + "</ValueType><Visible>true</Visible></Column>"
						+ "<Column xsi:type=\"PromptPickListColumn\" id=\"" + (a + 7) + "\"><Name>Description</Name><FieldID xsi:nil=\"true\"/><ValueType>" + type + "</ValueType><Visible>true</Visible></Column>"
						+ "</Columns><Rows></Rows></PickList>" : "<PickList/>";
				int ext = full ? a + 8 : a + 5;
				return "<MetaObject xsi:type=\"CRMetaObject\" id=\"" + a + "\"><ID>crobj://" + group + "</ID><Desc>" + n + "</Desc><Type>PromptGroup</Type>"
						+ "<Properties xsi:type=\"CrystalReports.PropertyBag\" id=\"" + (a + 1) + "\"></Properties><Object xsi:type=\"PromptGroup\" id=\"" + (a + 2) + "\">"
						+ "<Prompts xsi:type=\"Prompts\" id=\"" + (a + 3) + "\"><Prompt xsi:type=\"Prompt\" id=\"" + (a + 4) + "\"><Name>" + n + "</Name><FieldID></FieldID><Desc>" + n + "</Desc>"
						+ "<ValueType>" + type + "</ValueType><Nullable>true</Nullable><AllowAllValue>false</AllowAllValue><AllowMultiValues>false</AllowMultiValues>"
						+ "<AllowDiscreteValue>true</AllowDiscreteValue><AllowRangeValue>false</AllowRangeValue><AllowCustomValue>true</AllowCustomValue><HasRangeLimit>false</HasRangeLimit>"
						+ "<Min xsi:nil=\"true\"/><Max xsi:nil=\"true\"/><EditMask></EditMask>" + pick + "<IsPassword>false</IsPassword><Password xsi:nil=\"true\"/>"
						+ "<ValueRequired>true</ValueRequired><CUID>" + cuid + "</CUID><LOVCUID>" + lov + "</LOVCUID><ExtensionMetaData xsi:type=\"PromptingPropertyBag\" id=\"" + ext
						+ "\"></ExtensionMetaData><DefaultValues/></Prompt></Prompts><Name>" + n + "</Name><Description></Description><LOVDS xsi:nil=\"true\"/><CUID>" + gcuid
						+ "</CUID></Object></MetaObject>";
			});
		}
	}

	static String repeat(String s, int n) {
		StringBuilder b = new StringBuilder();
		for (int i = 0; i < n; i++) b.append(s);
		return b.toString();
	}

	static List<Report> scopes(Edit e) {
		List<Report> out = new ArrayList<>();
		out.add(e.doc.model);
		out.addAll(e.doc.model.subreports);
		return out;
	}

	/** The field block's parameter count (110 own u16 at [12]). */
	static void count110(Report scope, int by) {
		Layered fb = new Layered(scope.fieldBlock.src);
		int lv = fb.level(110);
		if (lv < 0) return;
		byte[] b = Bytes.copy(fb.own(lv));
		if (b.length < 14) return;
		Bytes.put16(b, 12, Bytes.u16(b, 12) + by);
		fb.setOwn(lv, b);
		fb.commit();
	}

	interface Block {
		String at(int firstId);
	}

	static final java.util.regex.Pattern ID = java.util.regex.Pattern.compile(" id=\"(\\d+)\"");

	/** Adds a MetaObject at the end of a segment's list, its ids after the segment's last. */
	static void appendMeta(rptkit.core.Report.Segment g, Block b) {
		String x = new String(g.plain, StandardCharsets.UTF_8);
		int max = 0;
		java.util.regex.Matcher m = ID.matcher(x);
		while (m.find()) max = Math.max(max, Integer.parseInt(m.group(1)));
		String block = b.at(max + 1);
		int end = x.lastIndexOf("</CRMetaObjects>");
		if (end >= 0) x = x.substring(0, end) + block + x.substring(end);
		else {
			int open = x.indexOf("<CRMetaObjects");
			int close = x.indexOf("/>", open);
			x = x.substring(0, close) + ">" + block + "</CRMetaObjects>" + x.substring(close + 2);
		}
		g.plain = x.getBytes(StandardCharsets.UTF_8);
	}

	/** Removes the MetaObject that holds a string (the parameter's Object, or a prompt group's ID). */
	static void removeMeta(rptkit.core.Report.Segment g, String marker) {
		String x = new String(g.plain, StandardCharsets.UTF_8);
		int k = x.indexOf(marker);
		if (k < 0) return;
		int st = x.lastIndexOf("<MetaObject ", k), en = x.indexOf("</MetaObject>", k);
		if (st < 0 || en < 0) return;
		x = x.substring(0, st) + x.substring(en + 13);
		g.plain = x.getBytes(StandardCharsets.UTF_8);
	}

	/** Sets a parameter's AllowNullValue: 122's flag [2] and the PromptManager's Nullable. */
	static void setAllowNull(Edit e, Report scope, String name, boolean on) throws EditError {
		Rec rec = param122(scope, name);
		if (rec == null) throw new EditError(e.label() + ": the parameter's record was not found");
		Layered l = new Layered(rec.src);
		byte[] own = Bytes.copy(l.own(0));
		int[] at = ParameterHandlers.layout(own);
		own[at[1] + 2] = (byte) (on ? 1 : 0);
		l.setOwn(0, own);
		l.commit();
		ParameterHandlers.xml(ParameterHandlers.promptSegments(e.doc, scope), name, "Nullable", on ? "true" : "false");
	}

	static Rec param122(Report scope, String name) {
		for (Rec k : scope.fieldBlock.kids) {
			if (k.tag != 122) continue;
			Rec d = k.self(113);
			if (d != null && new rptkit.core.model.Cur(d.body, d.own).s().equalsIgnoreCase(name)) return k;
		}
		return null;
	}

	/** True when the link made the parameter (the second of 122's ten flag bytes after the prompt). */
	static boolean linkMade(Rec rec122) {
		Layered l = new Layered(rec122.src);
		byte[] own = l.own(0);
		int q = 2 + Bytes.strSize(own, 2);
		return q + 1 < own.length && own[q + 1] == 1;
	}

	// ---- saved values ----------------------------------------------------------------------------------------

	static final class SavedValue {
		boolean needed; // the subreport keeps saved data (its DataSourceManager has a 48)
		Tslv.Record value; // the 49 to copy (the main report's, for a parameter), or null when not known
		Tslv.Stream stream;
		Tslv.Record list; // the subreport's 48
		rptkit.core.Report.Segment seg;
	}

	static rptkit.core.Report.Segment dsm(Edit e, Report scope) {
		for (rptkit.core.Report.Part p : e.doc.src.codec.parts) {
			String path = p.path();
			int slash = path.lastIndexOf('/');
			String st = slash < 0 ? "" : path.substring(0, slash);
			if (!st.equals(scope.storage == null ? "" : scope.storage) || !p.base().equals("DataSourceManager")) continue;
			if (p.segments.isEmpty() || p.segments.get(0).records == null) continue;
			return p.segments.get(0);
		}
		return null;
	}

	static Tslv.Record find(Tslv.Stream s, int tag) {
		for (Tslv.Record r : s.records) if (r.tag() == tag && r.length() > 0) return r;
		return null;
	}

	static SavedValue savedValue(Edit e, Target t, Field m) {
		if (e.doc.savedDataDropped || !e.doc.hasSavedData()) return null;
		rptkit.core.Report.Segment g = dsm(e, t.sub);
		if (g == null) return null;
		SavedValue sv = new SavedValue();
		sv.seg = g;
		sv.stream = g.records;
		sv.list = find(g.records, 48);
		if (sv.list == null) return null;
		sv.needed = true;
		if (m.kind == 5) {
			rptkit.core.Report.Segment mg = dsm(e, e.doc.model);
			if (mg != null) {
				List<Tslv.Record> vals = new ArrayList<>();
				for (Tslv.Record r : mg.records.records) if (r.tag() == 49 && r.length() >= 4) vals.add(r);
				for (Tslv.Record r : vals) if (Bytes.s32(r.body(), 0) == m.param.id) sv.value = r;
				if (sv.value == null && m.index < vals.size()) sv.value = vals.get(m.index);
			}
		}
		return sv;
	}

	/**
	 * The number of values the main report's ReportParametersStream keeps for a subreport: its record 48 for the
	 * subreport is u16 0, s32 the subreport's storage number, u16 the count (CustomerEquipmentCard: 0000 00000002 0002
	 * for Subdocument 2 with two 49s; 4 invoice: 0000 00000001 0000).
	 */
	static int promptValues(Doc doc, Report sub) {
		String st = sub.storage == null ? "" : sub.storage;
		if (!st.startsWith("Subdocument ")) return 0;
		int n;
		try {
			n = Integer.parseInt(st.substring(12).trim());
		} catch (NumberFormatException x) {
			return 0;
		}
		for (rptkit.core.Report.Part p : doc.src.codec.parts) {
			if (!p.base().equals("ReportParametersStream") || p.path().contains("/") || p.segments.isEmpty() || p.segments.get(0).records == null) continue;
			for (Tslv.Record r : p.segments.get(0).records.records) {
				if (r.tag() != 48 || r.length() < 8) continue;
				byte[] b = r.body();
				if (Bytes.u16(b, 0) == 0 && Bytes.s32(b, 2) == n) return Bytes.u16(b, 6);
			}
		}
		return 0;
	}

	/** True when the subreport's saved parameter values are in the designer's form (each with its prompt XML). */
	static boolean designerValues(SavedValue sv) {
		byte[] mark = "<CRMetaObjects".getBytes(StandardCharsets.US_ASCII);
		for (Tslv.Record r : sv.stream.records) {
			if (r.tag() != 49) continue;
			byte[] b = r.body();
			outer: for (int i = 0; i + mark.length <= b.length; i++) {
				for (int j = 0; j < mark.length; j++) if (b[i + j] != mark[j]) continue outer;
				return true;
			}
		}
		return false;
	}

	static void addSavedValue(SavedValue sv, int id) {
		Tslv.Record nu = Records.copy(sv.value);
		byte[] b = Bytes.copy(nu.body());
		Bytes.put32(b, 0, id);
		nu.setBody(b);
		List<Tslv.Record> recs = sv.stream.records;
		int at = recs.indexOf(sv.list) + 1;
		for (int i = at; i < recs.size(); i++) {
			if (recs.get(i).tag() == 49) at = i + 1;
			else break;
		}
		recs.add(at, nu);
		byte[] lb = Bytes.copy(sv.list.body());
		Bytes.put16(lb, 2, Bytes.u16(lb, 2) + 1);
		sv.list.setBody(lb);
		sv.seg.edited = true;
	}

	// ---- the link record -------------------------------------------------------------------------------------

	static byte[] linkOwn(int paramId, Field m, Field s) {
		byte[] kind = new byte[] {(byte) m.kind, (byte) (m.index >> 8), (byte) m.index, 0};
		byte[] tail = s == null ? new byte[] {1} : new byte[] {0, (byte) s.kind, (byte) (s.index >> 8), (byte) s.index};
		return Bytes.cat(u16(paramId), Bytes.str(m.stored), kind, tail);
	}

	static Rec links260(Report.Obj o) { return o.rec.kid(260); }

	/**
	 * The selection made of the clauses left: one clause alone is the whole formula, an And or Or then unparenthesised
	 * at the top (oracle: vs sel0, "{a} > 0 or ({b} < 5 and  {c} = {?p})").
	 */
	static String rejoin(List<String> cl) {
		if (cl.size() == 1) {
			String one = SelectionText.canonical(cl.get(0));
			if (one != null) return one;
		}
		return SelectionText.join(cl);
	}

	/**
	 * A formula that only formulas that no longer compile used is compiled for its type only, with no dependencies
	 * (oracle: c1, Usage2/2 removed: invMeter, used by invUsage alone, no longer reads MeterReading, which goes).
	 */
	static void unusedDeps(Edit e, String subName) throws EditError {
		Report sub = e.doc.scope(subName);
		// used: shown or named by a record, or a dependency of a condition, a selection or a used formula as their
		// compiled dependency lists say (a formula that no longer compiles lists none)
		java.util.Set<String> used = new java.util.HashSet<>();
		for (Report.Section sc : sub.sections()) for (Report.Obj o : sc.objects) FormulaHandlers.collect(o, used);
		java.util.Map<String, List<String>> deps = new java.util.HashMap<>();
		for (Rec k : sub.fieldBlock.kids) if (k.tag == 119) deps.put(name119(k), formulaDeps(k));
		if (sub.body != null) for (Rec k : sub.body.kids) if (k.tag == 119) used.addAll(formulaDeps(k));
		for (Report.Formula f : sub.formulas) if (f.kind != 0 && f.rec != null) used.addAll(formulaDeps(f.rec));
		java.util.Set<String> all = FormulaHandlers.usedFormulas(e, sub);
		// named by a record that is not a formula's: what usedFormulas finds beyond texts, kept as it is
		for (String n : all) if (!referencedByText(sub, n)) used.add(n);
		boolean grew = true;
		while (grew) {
			grew = false;
			for (String n : new ArrayList<>(used)) for (String d : deps.getOrDefault(n, java.util.Collections.emptyList())) if (used.add(d)) grew = true;
		}
		boolean any = false;
		for (Report.Formula f : sub.userFormulas()) {
			if (used.contains(f.name.toLowerCase(Locale.ROOT)) || f.text == null || f.rec == null) continue;
			Rec b = f.rec.self(118);
			if (b == null || Bytes.u16(b.body, b.own) == 0) continue;
			Fx.write(sub, f.rec.src, f.text, f.basic, f.defaultForNulls, 0, FormulaChecker.Context.FORMULA, false);
			any = true;
		}
		if (any) reload(e);
	}

	static String name119(Rec k) {
		Rec d = k.self(113);
		return d == null ? "" : new rptkit.core.model.Cur(d.body, d.own).s().toLowerCase(Locale.ROOT);
	}

	/** The formulas (lower case, without @) a 119's compiled dependency list names. */
	static List<String> formulaDeps(Rec k) {
		List<String> out = new ArrayList<>();
		Rec b = k.self(118);
		if (b == null) return out;
		byte[] own = java.util.Arrays.copyOfRange(b.body, b.own, b.body.length);
		int n = Bytes.u16(own, 0), q = 2;
		for (int i = 0; i < n; i++) {
			String nm = Bytes.str(own, q);
			int sz = Bytes.strSize(own, q);
			if (Bytes.u8(own, q + sz) == 1 && nm.startsWith("@")) out.add(nm.substring(1).toLowerCase(Locale.ROOT));
			q += sz + 3;
		}
		return out;
	}

	/** Whether a formula's name appears in the text of a formula, condition or selection (rather than a record). */
	static boolean referencedByText(Report sub, String n) {
		String ref = "{@" + n + "}";
		for (Report.Formula f : sub.formulas) if (f.text != null && f.text.toLowerCase(Locale.ROOT).contains(ref)) return true;
		if (sub.recordSelection != null && sub.recordSelection.toLowerCase(Locale.ROOT).contains(ref)) return true;
		return sub.groupSelection != null && sub.groupSelection.toLowerCase(Locale.ROOT).contains(ref);
	}

	/** The subreport fields ("table.field", lower case) the links of a subreport select on. */
	static List<String[]> linkFields(Edit e, String sub) {
		List<String[]> out = new ArrayList<>();
		for (Report.Section sec : e.doc.model.sections()) for (Report.Obj o : sec.objects) {
			if (!"Subreport".equals(o.kind) || !sub.equals(o.subreportName)) continue;
			for (String[] l : o.links) if (l[2] != null && !l[2].isEmpty()) out.add(new String[] {strip(l[2]).toLowerCase(Locale.ROOT)});
		}
		return out;
	}

	/** Whether a link of the subreport passes the parameter. */
	static boolean linked(Doc doc, String sub, String param) {
		for (Report.Section s : doc.model.sections()) for (Report.Obj o : s.objects) {
			if (!"Subreport".equals(o.kind) || !sub.equals(o.subreportName)) continue;
			for (String[] l : o.links) if (l[0] != null && l[0].equalsIgnoreCase(param)) return true;
		}
		return false;
	}

	static void addLink(Edit e, Target t, Field m, Field s, int paramId) throws EditError {
		Report main = e.doc.model;
		Rec l260 = links260(t.obj);
		if (l260 == null) throw runtime(e, "the subreport object has no list of links");
		Records rs = contents(e, main);
		Tslv.Record template = null;
		Rec last = null;
		for (Rec k : l260.kids) if (k.tag == 262) { last = k; template = k.src; }
		if (template == null) {
			for (Report.Section sec : main.sections()) for (Report.Obj o : sec.objects) {
				if (template != null || !"Subreport".equals(o.kind) || o.rec.kid(260) == null) continue;
				for (Rec k : o.rec.kid(260).kids) if (k.tag == 262) template = k.src;
			}
		}
		Tslv.Record rec;
		if (template != null) {
			rec = Records.copy(template);
			rec.setBody(linkOwn(paramId, m, s));
		} else rec = ConditionHandlers.make(262, linkOwn(paramId, m, s));
		int pos = last != null ? rs.end(last.src) + 1 : rs.indexOf(l260.src) + 1;
		List<Tslv.Record> one = new ArrayList<>();
		one.add(rec);
		rs.insert(pos, one);
		count260(l260, 1);
	}

	/** The subreport object's link count (260 over 259: u16 at [0] of 259's). */
	static void count260(Rec l260, int by) {
		Layered l = new Layered(l260.src);
		int lv = l.level(259);
		if (lv < 0) lv = 0;
		byte[] b = Bytes.copy(l.own(lv));
		Bytes.put16(b, 0, Bytes.u16(b, 0) + by);
		l.setOwn(lv, b);
		l.commit();
	}

	// ---- remove ----------------------------------------------------------------------------------------------

	static void remove(Edit e) throws EditError {
		Target t = target(e, true);
		Report main = e.doc.model, sub = t.sub;
		Rec l260 = links260(t.obj);
		List<Rec> recs = l260.kids(262);
		Rec link = recs.get(t.n - 1);
		rptkit.core.model.Cur c = link.cur();
		int pid = c.u16();
		Report.Parameter p = null;
		for (Report.Parameter x : sub.parameters) if (x.id == pid) p = x;
		Rec p122 = p == null ? null : param122(sub, p.name);
		boolean made = p122 != null && linkMade(p122);
		String clause = t.obj.links.get(t.n - 1)[2] == null || t.obj.links.get(t.n - 1)[2].isEmpty() ? null : selectedClause(sub, link, p);
		String sel = sub.recordSelection == null ? "" : sub.recordSelection;
		List<String> users = new ArrayList<>();
		String ref = p == null ? null : "{?" + p.name.toLowerCase(Locale.ROOT) + "}";
		String newSel = null;
		boolean selUses = false, cut = false;
		if (made) {
			// a selection that does not compile is left as it is (oracle: c1, remove Usage2/2 then Usage2/1); one that
			// does is written again in the runtime's layout, without the clause when it is one of the top And chain, and
			// as it was otherwise (oracle: vs, the clause under an Or or an If: written again, "still uses" warned)
			if (clause != null && Fx.compile(sub, sel, sub.recordSelectionBasic, FormulaChecker.Context.SELECTION).ok) {
				if (sub.recordSelectionBasic) throw runtime(e, "the subreport's selection is in Basic syntax");
				List<String> cl = SelectionText.clauses(sel);
				if (cl == null) throw runtime(e, "Crystal Reports writes the subreport's record selection again, in a layout not known for this text");
				int k = cl.indexOf(clause);
				if (k >= 0) { cl.remove(k); cut = true; }
				newSel = rejoin(cl);
				// taken away with a main report table, the selection is written with bare line feeds (oracle: c1,
				// remove Electric_Customers)
				if (e.doc.state.containsKey("unlink lf")) newSel = newSel.replace("\r\n", "\n");
			}
			String rest = newSel != null ? newSel : sel;
			selUses = rest.toLowerCase(Locale.ROOT).contains(ref);
			for (Report.Formula f : sub.userFormulas()) if (f.text != null && f.text.toLowerCase(Locale.ROOT).contains(ref)) users.add(f.name);
			// a record other than a formula's that names it (a field object, a text's field element, ...)
			for (Tslv.Record r : contents(e, sub).list()) {
				int tag = r.tag();
				if (tag == 119 || tag == 122 || r.length() == 0) continue;
				if (Refs.refers(r, "?" + p.name, 5, -1))
					throw new EditError(e.label() + ": {?" + p.name + "} goes with its link, and the subreport still uses it outside its formulas, as in an object "
							+ "that shows it: remove that first (The field, \"" + p.name + "\", cannot be deleted because it is in use.)");
			}
			// another link that selects on a formula using it (oracle: inv-s3, Usage/2 with link 3 on {@dateUsageStart})
			for (int i = 0; i < t.obj.links.size(); i++) {
				String s = t.obj.links.get(i)[2];
				if (i == t.n - 1 || s == null || !s.startsWith("{@")) continue;
				if (usesParam(sub, s.substring(2, s.length() - 1), ref, new java.util.HashSet<>()))
					throw new EditError(e.label() + ": {?" + p.name + "} goes with its link, and the subreport still uses it outside its formulas, as in an object "
							+ "that shows it: remove that first (The field, \"" + p.name + "\", cannot be deleted because it is in use.)");
			}
			// (a table removal that takes the link away drops the saved data itself)
			if (cut && clauseField(sub, link) == 0 && hasSubSavedData(e, sub) && !e.doc.state.containsKey("unlink lf")) throw runtime(e, "the subreport keeps saved data, and would no longer read the field the link selected on");
		}
		// the link record
		Records mrs = contents(e, main);
		mrs.removeGroup(link.src);
		count260(l260, -1);
		if (made) {
			removeParameter(e, t, p, p122);
			e.change("subreport " + t.subName + ": parameter " + p.name + ": removed");
			reload(e);
			dropDeps(e, e.doc.scope(t.subName), "?" + p.name);
			sub = e.doc.scope(t.subName);
			if (newSel != null) {
				Rec holder = selectionHolder(sub);
				if (SelectionText.hasComments(sel)) e.warn("subreport " + t.subName + ": selection record: RptKit wrote the formula again, without its comments");
				Fx.write(sub, holder.src, newSel, false, nullsDefault(holder), 1, FormulaChecker.Context.SELECTION);
				e.change("subreport " + t.subName + ": selection record: now " + newSel.replace("\r\n", " "));
				reload(e);
				pruneSub(e, t);
			}
			if (selUses || !users.isEmpty()) {
				stillUsed(e, t, p, selUses, users);
				// the formulas that no longer compile read nothing: fields only they read go (oracle: c1, Usage2/1
				// removed twice), unless saved data that holds them is kept
				if (!hasSubSavedData(e, e.doc.scope(t.subName))) {
					unusedDeps(e, t.subName);
					pruneSub(e, t);
				}
			}
		} else if (p != null) {
			setAllowNull(e, sub, p.name, false);
			// the saved data goes at the save when nothing links the parameter again by then (oracle: cec_ic_tree,
			// ServiceContracts/2 removed and linked again in one run keeps it)
			final String sn = t.subName, pn = p.name;
			e.doc.saveHooks.put("unlinked " + sn + "/" + pn, (doc, ch, w, errs) -> {
				if (!linked(doc, sn, pn) && doc.hasSavedData()) doc.dropSavedDataAs(linkWarning("Some parameters are missing values"));
			});
		}
		reload(e);
		e.change(e.label() + ": removed");
	}

	/**
	 * What still uses a parameter that went with its link no longer compiles: a warning for the selection and each
	 * formula that names it (oracle: 4 invoice, Usage/2), the selection and the formulas compiled again (as a removed
	 * table field's users are), and the saved data dropped with the first used one's error, the selection's first.
	 */
	static void stillUsed(Edit e, Target t, Report.Parameter p, boolean selUses, List<String> users) throws EditError {
		String lbl = "subreport " + t.subName;
		if (selUses) e.warn(lbl + ": selection record still uses {?" + p.name + "}, which removing the link removed");
		for (String u : users) e.warn(lbl + ": formula " + u + " still uses {?" + p.name + "}, which removing the link removed");
		Report sub = e.doc.scope(t.subName);
		String first = null;
		if (selUses) {
			Fx.Compiled c = Fx.compile(sub, sub.recordSelection, sub.recordSelectionBasic, FormulaChecker.Context.SELECTION);
			if (!c.ok) first = "Exception in formula '{@Record_Selection}' " + Fx.atMessage(c.error);
		}
		java.util.Set<String> used = FormulaHandlers.usedFormulas(e, sub);
		for (String u : users) {
			if (first != null) break;
			Report.Formula f = sub.formula(u);
			if (f == null || !used.contains(u.toLowerCase(Locale.ROOT))) continue;
			Fx.Compiled c = Fx.compile(sub, f.text, f.basic, FormulaChecker.Context.FORMULA);
			if (!c.ok) first = "Exception in formula '{@" + f.name + "}' " + Fx.atMessage(c.error);
		}
		// the saved data goes at the save, with the error of what still fails then; a link added again in the same run
		// that makes all compile leaves "Database connectivity is unsupported." (oracle: ox1, Usage/2 removed and added)
		if (first != null) {
			final String sn = t.subName;
			e.doc.saveHooks.put("still used " + sn, (doc, ch, w, errs) -> {
				Report s2 = doc.scope(sn);
				String why = null;
				if (s2 != null) {
					Fx.Compiled c = Fx.compile(s2, s2.recordSelection, s2.recordSelectionBasic, FormulaChecker.Context.SELECTION);
					if (s2.recordSelection != null && !s2.recordSelection.trim().isEmpty() && !c.ok) why = "Exception in formula '{@Record_Selection}' " + Fx.atMessage(c.error);
					Edit q = new Edit(doc, 0, new java.util.LinkedHashMap<>(), "remove", "subreportlink:" + sn, s2, "subreport:" + s2.name + "/", "subreportlink", sn);
					java.util.Set<String> u = FormulaHandlers.usedFormulas(q, s2);
					for (Report.Formula f : s2.userFormulas()) {
						if (why != null) break;
						if (f.text == null || !u.contains(f.name.toLowerCase(Locale.ROOT))) continue;
						Fx.Compiled fc = Fx.compile(s2, f.text, f.basic, FormulaChecker.Context.FORMULA);
						if (!fc.ok) why = "Exception in formula '{@" + f.name + "}' " + Fx.atMessage(fc.error);
					}
				}
				doc.dropSavedDataAs(linkWarning(why != null ? why : "Database connectivity is unsupported."));
			});
		}
		Edit se = new Edit(e.doc, e.number, e.json, e.verb, e.target, sub, "subreport:" + sub.name + "/", "subreportlink", e.name);
		java.util.Set<String> refs = new java.util.HashSet<>();
		refs.add("?" + p.name.toLowerCase(Locale.ROOT));
		if (first != null) e.doc.state.put("link drop at save", Boolean.TRUE);
		try {
			TableHandlers.recompile(se, lbl, refs, true, null, false);
		} finally {
			e.doc.state.remove("link drop at save");
		}
		reload(e);
		dropDeps(e, e.doc.scope(t.subName), "?" + p.name);
	}

	/**
	 * A condition formula (or any other formula record) that still lists the removed parameter among its dependencies
	 * no longer compiles and loses its dependencies (the runtime's): the index would point past the parameter list,
	 * and the runtime could not open the file.
	 */
	/** Whether a formula names the parameter reference ref ("{?p}", lower case), itself or through formulas it uses. */
	static boolean usesParam(Report sub, String formula, String ref, java.util.Set<String> seen) {
		if (!seen.add(formula.toLowerCase(Locale.ROOT))) return false;
		Report.Formula f = sub.formula(formula);
		if (f == null || f.text == null) return false;
		String tx = f.text.toLowerCase(Locale.ROOT);
		if (tx.contains(ref)) return true;
		for (Report.Formula g : sub.userFormulas())
			if (tx.contains("{@" + g.name.toLowerCase(Locale.ROOT) + "}") && usesParam(sub, g.name, ref, seen)) return true;
		return false;
	}

	static void dropDeps(Edit e, Report sub, String ref) throws EditError {
		for (Rec k : sub.fieldBlock.kids) {
			if (k.tag != 119) continue;
			Layered l = new Layered(k.src);
			int lv = l.level(118);
			if (lv < 0) continue;
			byte[] own = l.own(lv);
			int n = Bytes.u16(own, 0), q = 2;
			java.io.ByteArrayOutputStream kept = new java.io.ByteArrayOutputStream();
			int left = 0;
			boolean changed = false;
			for (int i = 0; i < n; i++) {
				int sz = Bytes.strSize(own, q);
				String nm = Bytes.str(own, q);
				int kind = Bytes.u8(own, q + sz);
				if (kind == 5 && nm.equalsIgnoreCase(ref)) changed = true;
				else { kept.write(own, q, sz + 3); left++; }
				q += sz + 3;
			}
			if (!changed) continue;
			byte[] rest = java.util.Arrays.copyOfRange(own, q, own.length);
			// it no longer compiles: the runtime keeps no dependency of it (oracle: 4 invoice, -suppressSection-8)
			l.setOwn(lv, Bytes.cat(u16(0), rest));
			l.commit();
		}
		reload(e);
	}

	static boolean hasSubSavedData(Edit e, Report sub) {
		if (e.doc.savedDataDropped || !e.doc.hasSavedData()) return false;
		rptkit.core.Report.Segment g = dsm(e, sub);
		return g != null && find(g.records, 48) != null;
	}

	/** The kind of the subreport field a link selects on (0 database field, 1 formula), -1 when none. */
	static int clauseField(Report sub, Rec link) {
		byte[] own = java.util.Arrays.copyOfRange(link.body, link.own, link.body.length);
		int q = 2 + Bytes.strSize(own, 2) + 4;
		if (q >= own.length || own[q] == 1) return -1;
		return own[q + 1];
	}

	/** The clause "{field} = {?parameter}" a link added, in the runtime's layout. */
	static String selectedClause(Report sub, Rec link, Report.Parameter p) {
		if (p == null) return null;
		byte[] own = java.util.Arrays.copyOfRange(link.body, link.own, link.body.length);
		int q = 2 + Bytes.strSize(own, 2) + 4;
		if (q + 4 > own.length || own[q] != 0) return null;
		int kind = own[q + 1], idx = Bytes.u16(own, q + 2);
		String f;
		if (kind == 1) {
			if (idx >= sub.formulas.size()) return null;
			f = "{@" + sub.formulas.get(idx).name + "}";
		} else if (kind == 5) {
			// a parameter of the subreport (oracle: c1, Usage2, {?Pm-@dateUsageEnd} = {?Pm-?invDate}: 262 tail 00 05 0001)
			if (idx >= sub.parameters.size()) return null;
			f = "{?" + sub.parameters.get(idx).name + "}";
		} else {
			if (idx >= sub.dbFields.size()) return null;
			Report.DbField d = sub.dbFields.get(idx);
			String table = TableHandlers.ownerOf(sub, d);
			if (table == null) return null;
			f = "{" + table + "." + d.name + "}";
		}
		return SelectionText.canonical(f + " = {?" + p.name + "}");
	}

	static void removeParameter(Edit e, Target t, Report.Parameter p, Rec p122) throws EditError {
		Report sub = t.sub;
		Records rs = contents(e, sub);
		// the PromptManager first (its group is found through the parameter list)
		List<rptkit.core.Report.Segment> pm = ParameterHandlers.promptSegments(e.doc, sub);
		String group = ParameterHandlers.groupRef(pm, p.name);
		rs.removeGroup(p122.src);
		count110(sub, -1);
		// later parameters move down one: their ids, the links to them, the references by index
		int pos = sub.parameters.indexOf(p);
		// only ids under the count move: ids the designer left above it stay (oracle: Payments, Checks' 20, 21, 30
		// beside a link's new 3 added and removed again)
		final int lim = sub.parameters.size();
		java.util.Map<String, int[]> moves = new java.util.HashMap<>();
		for (int i = pos + 1; i < sub.parameters.size(); i++) moves.put("?" + sub.parameters.get(i).name, new int[] {i, i - 1});
		for (Report.Parameter x : sub.parameters) {
			if (x.id <= p.id || x.id >= lim) continue;
			Rec r = param122(sub, x.name);
			Layered l = new Layered(r.src);
			byte[] own = Bytes.copy(l.own(0));
			Bytes.put16(own, 0, x.id - 1);
			l.setOwn(0, own);
			l.commit();
		}
		for (Rec k : links260(t.obj).kids(262)) {
			byte[] own = k.src.body();
			int id = Bytes.u16(own, 0);
			if (id > p.id && id < lim) {
				byte[] nb = Bytes.copy(own);
				Bytes.put16(nb, 0, id - 1);
				k.src.setBody(nb);
			}
		}
		if (!moves.isEmpty()) {
			try {
				Refs.each(Refs.streams(e.doc, sub), (tag, own) -> Refs.renumber(own, moves, 5, tag));
			} catch (IOException x) {
				throw new EditError(e.label() + ": " + x.getMessage());
			}
		}
		// the saved value
		rptkit.core.Report.Segment g = dsm(e, sub);
		if (g != null && find(g.records, 48) != null) {
			Tslv.Record list = find(g.records, 48);
			List<Tslv.Record> recs = g.records.records;
			for (int i = recs.size() - 1; i >= 0; i--) {
				Tslv.Record r = recs.get(i);
				if (r.tag() != 49 || r.length() < 4) continue;
				int id = Bytes.s32(r.body(), 0);
				if (id == p.id) {
					recs.remove(i);
					byte[] lb = Bytes.copy(list.body());
					Bytes.put16(lb, 2, Bytes.u16(lb, 2) - 1);
					list.setBody(lb);
				} else if (id > p.id && id < lim) {
					byte[] nb = Bytes.copy(r.body());
					Bytes.put32(nb, 0, id - 1);
					r.setBody(nb);
				}
			}
			g.edited = true;
		}
		// the PromptManager's parameter entry and prompt groups
		if (!pm.isEmpty()) {
			pm.get(0).plain = removeParamMeta(pm.get(0).plain, p.name);
			if (group != null) for (int i = 1; i < pm.size(); i++) removeMeta(pm.get(i), "<ID>" + group + "</ID>");
		}
	}

	static byte[] removeParamMeta(byte[] plain, String name) {
		String x = new String(plain, StandardCharsets.UTF_8);
		java.util.regex.Matcher m = java.util.regex.Pattern.compile("<Object xsi:type=\"Parameter\" id=\"\\d+\"><Name>" + java.util.regex.Pattern.quote(ParameterHandlers.esc(name)) + "</Name>").matcher(x);
		if (!m.find()) return plain;
		int st = x.lastIndexOf("<MetaObject ", m.start()), en = x.indexOf("</MetaObject>", m.end());
		if (st < 0 || en < 0) return plain;
		return (x.substring(0, st) + x.substring(en + 13)).getBytes(StandardCharsets.UTF_8);
	}

	/** The subreport's database fields that nothing reads any more go (their 115s), as the runtime's save does. */
	static void pruneSub(Edit e, Target t) throws EditError {
		// at the save, so that a link added again in the same run finds the field still read (oracle: c1, Usage2/1
		// removed and added again)
		final String sn = t.subName;
		e.doc.saveHooks.put("prune " + sn, (doc, ch, w, errs) -> {
			Report sub = doc.scope(sn);
			if (sub == null) return;
			Edit q = new Edit(doc, 0, new java.util.LinkedHashMap<>(), "remove", "subreportlink:" + sn, sub, "subreport:" + sub.name + "/", "subreportlink", sn);
			try {
				pruneNow(q, sn);
			} catch (EditError x) {
				errs.add("save: " + x.getMessage());
			}
			w.addAll(q.warnings);
			ch.addAll(q.changes);
		});
	}

	static void pruneNow(Edit e, String subName) throws EditError {
		Target t = new Target();
		t.subName = subName;
		Report sub = e.doc.scope(t.subName);
		java.util.Set<String> cand = new java.util.LinkedHashSet<>();
		for (Report.DbField d : sub.dbFields) {
			String table = TableHandlers.ownerOf(sub, d);
			if (table != null) cand.add(table + "." + d.name);
		}
		// a field another link selects on stays (the link's record names it by index, in the main report)
		for (Report.Section sec : e.doc.model.sections()) for (Report.Obj o : sec.objects) {
			if (!"Subreport".equals(o.kind) || !t.subName.equals(o.subreportName)) continue;
			for (String[] l : o.links) if (l[2] != null && !l[2].isEmpty()) cand.remove(strip(l[2]));
		}
		java.util.Set<String> lower = new java.util.HashSet<>();
		for (String[] l : linkFields(e, t.subName)) lower.add(l[0]);
		cand.removeIf(c -> lower.contains(c.toLowerCase(Locale.ROOT)));
		Edit se = new Edit(e.doc, e.number, e.json, e.verb, e.target, sub, "subreport:" + sub.name + "/", "subreportlink", e.name);
		List<String> before = selectedFields(e, subName);
		TableHandlers.pruneUnread(se, cand);
		e.warnings.addAll(se.warnings);
		e.changes.addAll(se.changes);
		relinkIndexes(e, subName, before);
	}

	/** The subreport database field each link of the subreport selects on ("Table.Field"), or null, in link order. */
	static List<String> selectedFields(Edit e, String subName) {
		List<String> out = new ArrayList<>();
		for (Report.Section sec : e.doc.model.sections()) for (Report.Obj o : sec.objects) {
			if (!"Subreport".equals(o.kind) || !subName.equals(o.subreportName)) continue;
			for (String[] l : o.links) {
				String sel = l[2];
				out.add(sel == null || sel.isEmpty() || sel.startsWith("{@") || sel.startsWith("{?") ? null : strip(sel));
			}
		}
		return out;
	}

	/**
	 * The 262s that select on a subreport database field name it by its index in the subreport's 115 list, from the
	 * main report: after fields go they name the field they selected on again (oracle cannot open the file otherwise:
	 * "Index 4 out of bounds for length 4", inv7).
	 */
	static void relinkIndexes(Edit e, String subName, List<String> before) throws EditError {
		Report main = e.doc.model, sub = e.doc.scope(subName);
		boolean any = false;
		int at = 0;
		for (Report.Section sec : main.sections()) for (Report.Obj o : sec.objects) {
			if (!"Subreport".equals(o.kind) || !subName.equals(o.subreportName)) continue;
			Rec l260 = links260(o);
			if (l260 == null) continue;
			List<Rec> recs = l260.kids(262);
			for (int i = 0; i < recs.size(); i++, at++) {
				String sel = at < before.size() ? before.get(at) : null;
				if (sel == null) continue;
				int idx = ConditionHandlers.dbIndex(sub, sel);
				if (idx < 0) continue;
				byte[] own = Bytes.copy(recs.get(i).src.body());
				int q = 2 + Bytes.strSize(own, 2) + 4;
				if (q + 4 > own.length || own[q] != 0 || own[q + 1] != 0 || Bytes.u16(own, q + 2) == idx) continue;
				Bytes.put16(own, q + 2, idx);
				recs.get(i).src.setBody(own);
				any = true;
			}
		}
		if (any) {
			contents(e, main).changed();
			reload(e);
		}
	}

	// ---- set -------------------------------------------------------------------------------------------------

	static void set(Edit e) throws EditError {
		Target t = target(e, true);
		Map<String, Object> v = values(e);
		List<String> keys = Edit.hashOrder(v.keySet());
		if (keys.isEmpty()) {
			e.change(e.label() + ": set ");
			return;
		}
		for (String k : keys) if (!k.equals("SubreportFieldName")) throw runtime(e, "changing a link's " + k + " removes it and adds it again");
		Report sub = t.sub;
		Rec link = links260(t.obj).kids(262).get(t.n - 1);
		int pid = link.cur().u16();
		Report.Parameter p = null;
		for (Report.Parameter x : sub.parameters) if (x.id == pid) p = x;
		if (p == null) throw runtime(e, "the link's parameter is not found");
		String subName = text(e, v, "SubreportFieldName");
		Field s = null;
		if (subName != null && !strip(subName).isEmpty()) {
			s = field(sub, subName);
			if (s == null) throw new EditError(e.label() + ": the subreport has no field {" + strip(subName) + "}");
			Field m = field(e.doc.model, t.obj.links.get(t.n - 1)[1]);
			int pt = paramType(p.valueType);
			if (paramType(s.valueType) != pt || m != null && paramType(m.valueType) != pt)
				throw new EditError(e.label() + ": the main report's field, the subreport's field and the parameter are not all of the same type");
			if (s.kind == 0 && s.index < 0) throw runtime(e, "the subreport does not read {" + s.stored + "} yet");
		}
		String old = selectedClause(sub, link, p);
		String sel = sub.recordSelection == null ? "" : sub.recordSelection;
		String nu = s == null ? null : SelectionText.canonical(s.braced() + " = {?" + p.name + "}");
		// the field it selects on already: nothing changes (oracle: c1, Usage2/1, its own field again)
		if (old == null && nu == null || old != null && old.equals(nu)) {
			e.change(e.label() + ": set " + String.join(", ", keys));
			return;
		}
		List<String> cl = SelectionText.clauses(sel);
		if (cl == null) throw runtime(e, "Crystal Reports writes the subreport's record selection again, in a layout not known for this text");
		String newSel = null;
		if (old != null) {
			int k = cl.indexOf(old);
			if (k < 0) throw runtime(e, "the link's clause is not found in the subreport's record selection");
			if (nu == null) cl.remove(k);
			else cl.set(k, nu);
			newSel = rejoin(cl);
		} else if (nu != null) {
			cl.add(nu);
			newSel = SelectionText.join(cl);
		}
		if (old != null && clauseField(sub, link) == 0 && hasSubSavedData(e, sub) && (s == null || s.kind != 0 || !s.stored.equalsIgnoreCase(old.substring(1, old.indexOf('}')))))
			throw runtime(e, "the subreport keeps saved data, and would no longer read the field the link selected on");
		// the link record's tail
		byte[] own = Bytes.copy(link.src.body());
		int q = 2 + Bytes.strSize(own, 2) + 4;
		byte[] tail = s == null ? new byte[] {1} : new byte[] {0, (byte) s.kind, (byte) (s.index >> 8), (byte) s.index};
		link.src.setBody(Bytes.cat(java.util.Arrays.copyOf(own, q), tail));
		reload(e);
		sub = e.doc.scope(t.subName);
		if (newSel != null) {
			Rec holder = selectionHolder(sub);
			if (holder == null) throw runtime(e, "the subreport has no record selection record");
			if (SelectionText.hasComments(sel)) e.warn("subreport " + t.subName + ": selection record: RptKit wrote the formula again, without its comments");
			Fx.write(sub, holder.src, newSel, false, nullsDefault(holder), 1, FormulaChecker.Context.SELECTION);
			e.change("subreport " + t.subName + ": selection record: now " + newSel.replace("\r\n", " "));
			reload(e);
			// a changed selection of a link keeps the saved data (oracle: CustomerEquipmentCard, 4 invoice)
			if (nu == null) pruneSub(e, t);
		}
		e.change(e.label() + ": set " + String.join(", ", keys));
	}
}
