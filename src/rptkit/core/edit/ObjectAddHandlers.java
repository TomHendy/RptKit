package rptkit.core.edit;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import rptkit.core.Tslv;
import rptkit.core.model.Report;

/**
 * add and remove on report objects: new text, field, field heading, box and line objects, copies of objects, and
 * removing objects (a field object takes the headings that head it along, as the runtime does).
 *
 * The new object's records come from {@link Templates} (the runtime's defaults); its name, field and section are set
 * here; then the edit's other values are set as "set" would set them (their change lines are not listed: the
 * runtime's add lists only "added"); then the section grows to hold the object. Messages are the oracle's (probes e1,
 * e2 in the work directory).
 */
public final class ObjectAddHandlers {
	private ObjectAddHandlers() {}

	public static void register(Registry r) {
		r.verb("add", "object", ObjectAddHandlers::add);
		r.verb("remove", "object", ObjectAddHandlers::remove);
		r.objectProp(new EndSection());
	}

	/**
	 * EndSectionName of a line or box: the section it ends in (169 own [0..1], the section's print-order index). The
	 * oracle refuses a section before the object's ("The specified BottomRightSection preceeds the TopLeftSection") and
	 * an unknown one ("Report section not found."). It gets the size of its sides, as the .NET runtime writes it (SDK
	 * probes r3, r5..r7; the Java runtime wrote 0, 0 for one ending in another section, probes s3, s4, s9, pe1, pe2, and
	 * the .NET engine draws such a box as its left side only).
	 */
	static final class EndSection implements Registry.ObjectProp {
		@Override public boolean claims(Report.Obj o, Path p) {
			return (o.tag == 170 || o.tag == 172) && p.size() == 1 && p.key(0) == null && p.name(0).equals("EndSectionName");
		}

		@Override public void set(Edit e, Report.Obj o, Path p, Object v) throws EditError {
			String n = Val.text(p, v);
			Report.Section t = n == null ? null : Parts.section(e.scope(), n);
			if (t == null) throw new EditError(e.label() + ": Report section not found.");
			// a set that also moves the object checks against the section it moves to (the move takes this end)
			Object sv = e.values().get("Section");
			Report.Section start = sv instanceof String && Parts.section(e.scope(), (String) sv) != null ? Parts.section(e.scope(), (String) sv) : o.section;
			if (t.globalIndex < start.globalIndex) throw new EditError(e.label() + ": The specified BottomRightSection preceeds the TopLeftSection");
			Layered l = new Layered(o.rec.src);
			l.setOwnOf(169, Placement.lineEnd(l.ownOf(169), t.globalIndex, null, null, null));
			l.commit();
			NewObjects.base158(o.rec.src, Math.abs(o.right - o.left), Math.abs(o.bottom - o.top), null);
			if (t != start) {
				// the section it ends in grows to hold its bottom (probe s9: ReportFooterSection1 150 -> 200)
				int[] th = NewObjects.heightCount(t.rec.src);
				if (o.bottom > th[0]) NewObjects.setHeightCount(t.rec.src, o.bottom, null);
			}
		}
	}

	static final List<String> KINDS = Arrays.asList("field", "text", "fieldheading", "box", "line", "chart", "picture", "subreport", "crosstab", "flash");

	static final String HOW = "an object is added as a copy of one (\"copy\": \"object:<name>\") or by \"kind\": field, text, fieldheading, box, line, chart, picture, subreport, crosstab or flash";

	/** Value keys that only the add takes (set does not). */
	static final List<String> ADD_ONLY = Arrays.asList("Field", "FieldObjectName", "Name");

	static void add(Edit e) throws EditError {
		crossTabAxis(e, "add");
		Object kindO = e.json.get("kind"), copyO = e.json.get("copy");
		// the kind is taken as written (oracle: "Text" is refused)
		String kind = kindO instanceof String ? (String) kindO : null;
		if (copyO == null && (kind == null || !KINDS.contains(kind))) throw new EditError(e.label() + ": " + HOW);
		if (e.name.isEmpty()) throw new EditError(e.label() + ": IllegalArgumentException");
		// a "/" in the name ends the object's name in the oracle's target (probes n5, "object:E 14/x")
		int slash = e.name.indexOf('/');
		if (slash >= 0) throw new EditError(e.label() + ": no object " + e.name.substring(0, slash));
		Report r = e.scope();
		if (Parts.object(r, e.name) != null) throw new EditError(e.label() + ": there is already an object " + e.name);
		if (Parts.section(r, e.name) != null || Parts.area(r, e.name) != null)
			throw new EditError(e.label() + ": A report object, section or area with this name already exists in the report.");
		Map<String, Object> values = new LinkedHashMap<>(e.values());
		if (copyO != null) { copy(e, copyO, values); return; }
		Object secO = e.json.get("section");
		if (secO == null) throw new EditError(e.label() + ": give the section to add the object to (\"section\": <name>)");
		String secName = String.valueOf(secO);
		if ("chart".equals(kind)) {
			for (String k : ADD_ONLY) values.remove(k);
			ChartNew.add(e, secName, values);
			e.change(e.label() + ": added");
			return;
		}
		Report.Section s = Parts.section(r, secName);
		if (s == null) throw new EditError(e.label() + ": no section " + secName);
		if (Parts.object(r, e.name) != null) throw new EditError(e.label() + ": there is already an object " + e.name);
		List<Tslv.Record> g;
		NewObjects.FieldRef fr = null;
		String headed = null;
		switch (kind) {
		case "text":
			g = NewObjects.group(Templates.TEXT);
			setRunText(g, "");
			break;
		case "field": {
			Object f = values.get("Field");
			if (!(f instanceof String) || ((String) f).isEmpty())
				throw new EditError(e.label() + ": a field object needs Field, the field's formula form ({Table.Field}, {@Formula}, ...)");
			try {
				fr = NewObjects.fieldOrNew(e, r, (String) f);
			} catch (EditError x) {
				throw new EditError(e.label() + ": " + x.getMessage());
			}
			if (fr == null) throw new EditError(e.label() + ": no field " + f);
			if (fr.kind == 2) summaryPlace(e, r, fr.index, s);
			if (fr.kind == 4) NewObjects.groupNamePlace(e, r, s, fr.group);
			if (fr.valueType == 14) {
				g = BlobParts.group(e, fr);
				break;
			}
			g = NewObjects.group(NewObjects.fieldTemplate(fr.valueType));
			Tslv.Record top = g.get(0);
			Layered l = new Layered(top);
			l.setOwn(0, fr.own());
			l.commit();
			// a date group's name field: its date format's 244 [0] is 0, not the template's 2 (oracle: gdR, gqR date
			// groups, daily to by hour; the runtime's re-save of the template form gives 2)
			if (fr.kind == 4 && (fr.valueType == 9 || fr.valueType == 15))
				for (Tslv.Record x : g) {
					if (x.tag() != 245) continue;
					Layered dl = new Layered(x);
					int lv = dl.level(244);
					if (lv < 0) continue;
					byte[] b = Bytes.copy(dl.own(lv));
					if (b.length > 0) { b[0] = 0; dl.setOwn(lv, b); dl.commit(); }
				}
			break;
		}
		case "fieldheading": {
			Object f = values.get("FieldObjectName");
			if (!(f instanceof String) || ((String) f).isEmpty())
				throw new EditError(e.label() + ": a field heading needs FieldObjectName, the name of the field object it heads");
			Report.Obj fo = Parts.object(r, (String) f);
			if (fo == null) throw new EditError(e.label() + ": FieldObjectName: no object " + f);
			if (fo.tag != 159 && fo.tag != 177) throw new EditError(e.label() + ": FieldObjectName: " + fo.name + " is not a field object");
			headed = fo.name;
			g = NewObjects.group(Templates.TEXT);
			setRunText(g, headingText(r, fo));
			Layered l = new Layered(g.get(0));
			byte[] own = l.own(0);
			own[own.length - 1] = 1;
			l.setOwn(0, own);
			l.commit();
			g.add(g.size() - 1, NewObjects.rec(358, Bytes.str(headed)));
			break;
		}
		case "box":
		case "line": {
			g = NewObjects.group(kind.equals("box") ? Templates.BOX : Templates.LINE);
			Layered l = new Layered(g.get(0));
			byte[] own = l.ownOf(169);
			Bytes.put16(own, 0, s.globalIndex);
			l.setOwnOf(169, own);
			l.commit();
			break;
		}
		case "picture": {
			PictureParts.Image img = PictureParts.read(e, e.json.get("file"));
			g = PictureParts.group(e, img);
			break;
		}
		case "flash":
			g = FlashParts.group(e);
			break;
		case "subreport":
			NewObjects.checkName(e);
			SubreportImport.add(e, s, values);
			e.change(e.label() + ": added");
			return;
		case "crosstab":
			if (s.kind.equals("Detail") || s.kind.equals("PageHeader") || s.kind.equals("PageFooter"))
				throw new EditError(e.label() + ": The CrossTab object may only be inserted in Group Sections or Report Headers and Footers");
			throw new EditError(e.label() + ": add is not possible on crosstab in RptKit (use the Crystal Reports designer)");
		default:
			throw new EditError(e.label() + ": add is not possible on " + kind + " in RptKit (use the Crystal Reports designer)");
		}
		NewObjects.checkName(e);
		NewObjects.fresh(g, kind.equals("field") && e.doc.model.fonts.isEmpty() ? 0 : 0x10);
		NewObjects.base158(g.get(0), null, null, e.name);
		if (SdkDefaults.on(e)) {
			if (kind.equals("text")) SdkDefaults.text(g);
			if (kind.equals("field") && fr.valueType != 14) SdkDefaults.field(g, fr.valueType, fr.kind == 2);
			if (kind.equals("box")) SdkDefaults.box(g);
		}
		try {
			if (fr != null && fr.needsRecord) NewObjects.addSpecialRecord(e, fr.specialCode);
			// a database field the field block does not list yet: its 115 goes after the last one; the saved records,
			// which lack it, go at the save if it is still shown then (NewDbFields)
			if (fr != null && fr.newDbField != null && fr.valueType != 14) {
				String ref = fr.ref;
				NewObjects.addDbField(e, e.scope(), fr, false);
				NewDbFields.added(e, ref);
			}
			NewObjects.reload(e);
			NewObjects.insertObject(e, Parts.section(e.scope(), s.name), g);
		} catch (IOException x) {
			throw new EditError(e.label() + ": " + x.getMessage());
		}
		NewObjects.reload(e);
		// a picture or BLOB field object goes in at its own size first: its section grows to hold that, and keeps it when
		// the values make the object smaller (setP: a.png, 345 high, given Height 300 in a 300-high page footer: 345)
		if (g.get(0).tag() == 175 || g.get(0).tag() == 177) NewObjects.fit(e, e.name);
		for (String k : ADD_ONLY) values.remove(k);
		Object end = (kind.equals("box") || kind.equals("line")) ? values.remove("EndSectionName") : null;
		applyValues(e, e.name, values);
		if (end != null) {
			Map<String, Object> v = new LinkedHashMap<>();
			v.put("EndSectionName", end);
			applyValues(e, e.name, v);
			NewObjects.reload(e);
		}
		ObjectHandlers.zeroSize(e, Parts.object(e.scope(), e.name));
		borderPlace(e, e.name);
		NewObjects.fit(e, e.name);
		lineDirection(e, e.name);
		if (SdkDefaults.on(e) && kind.equals("line")) {
			SdkDefaults.lineSide(Parts.object(e.scope(), e.name));
			NewObjects.reload(e);
		}
		// the SDK adds a text with its alignment Default; the values set after the add do not change it
		if (SdkDefaults.on(e) && kind.equals("text") && values.keySet().stream().noneMatch(k -> k.toLowerCase(java.util.Locale.ROOT).contains("alignment"))) {
			Report.Obj t = Parts.object(e.scope(), e.name);
			if (t != null) SdkDefaults.text(java.util.Collections.singletonList(Parts.kid(t.rec, 253)));
			NewObjects.reload(e);
		}
		if (kind.equals("flash")) FlashParts.original(e, e.name);
		if (fr != null && fr.kind == 1) staleFormula(e, e.scope(), fr.ref.substring(1));
		e.change(e.label() + ": added");
	}

	/**
	 * A formula shown for the first time may read what the saved data lacks. The runtime's save works the formula out
	 * over the saved records: when it (or a formula it uses) does not compile, or reads a database field the field block
	 * does not list (so the saved records do not hold it), the saved data goes (oracle: SalesOpportunity {@Date} reads
	 * {Header.DocDate}, which the command does not have: "Exception in formula '{@Date}' at '{Header.DocDate}':\nThis
	 * field name is not known."; Payments {@CompanyInfo_BankBranch} reads a field the saved records lack: "Database
	 * connectivity is unsupported.").
	 */
	static void staleFormula(Edit e, Report scope, String name) {
		if (!e.doc.hasSavedData()) return;
		rptkit.core.formula.Symbols sy = rptkit.core.FormulaReport.symbols(scope);
		java.util.Deque<String> todo = new java.util.ArrayDeque<>();
		java.util.Set<String> seen = new java.util.HashSet<>();
		todo.add(name);
		String lacks = null;
		while (!todo.isEmpty()) {
			String n = todo.poll();
			if (!seen.add(n.toLowerCase(Locale.ROOT))) continue;
			Report.Formula f = null;
			for (Report.Formula x : scope.formulas) if (x.kind == 0 && x.name.equalsIgnoreCase(n)) f = x;
			if (f == null) continue;
			rptkit.core.formula.FormulaChecker.Result c = rptkit.core.formula.FormulaChecker.check(f.text,
					f.basic ? rptkit.core.formula.FormulaChecker.Syntax.BASIC : rptkit.core.formula.FormulaChecker.Syntax.CRYSTAL,
					rptkit.core.formula.FormulaChecker.Context.FORMULA, sy);
			if (!c.errors().isEmpty()) {
				rptkit.core.formula.Diagnostic d = c.errors().get(0);
				e.doc.dropSavedData("Exception in formula '{@" + f.name + "}' at '" + d.at + "':\n" + d.message);
				return;
			}
			for (String db : c.references().get("fields")) {
				if (!known(scope, db)) {
					// a field its table does not have: the runtime's compile stops there, quoting the text from it
					String low = f.text.toLowerCase(Locale.ROOT);
					int at = low.indexOf("{" + db.toLowerCase(Locale.ROOT));
					String from = at < 0 ? "{" + db + "}" : f.text.substring(at);
					int nl = from.indexOf('\n');
					if (nl >= 0) from = from.substring(0, nl).replace("\r", "");
					e.doc.dropSavedData("Exception in formula '{@" + f.name + "}' at '" + from + "':\nThis field name is not known.");
					return;
				}
				if (lacks == null && !listed(scope, db)) lacks = db;
			}
			todo.addAll(c.references().get("formulas"));
		}
		if (lacks != null) e.doc.dropSavedData("Database connectivity is unsupported.");
	}

	/** False when the report has the table of a database field ("Table.Field") and the table lacks the field. */
	static boolean known(Report scope, String tf) {
		int dot = tf.lastIndexOf('.');
		if (dot < 0) return true;
		String table = tf.substring(0, dot), field = tf.substring(dot + 1);
		for (Report.Table t : scope.tables) {
			if (!t.alias.equalsIgnoreCase(table)) continue;
			if (t.fields.isEmpty()) return true;
			for (Report.DbField f : t.fields) if (f.name.equalsIgnoreCase(field)) return true;
			return false;
		}
		return true;
	}

	/** True when the field block lists a database field ("Table.Field"): its 115 name and its table's field id. */
	static boolean listed(Report scope, String tf) {
		int dot = tf.lastIndexOf('.');
		if (dot < 0) return true;
		String table = tf.substring(0, dot), field = tf.substring(dot + 1);
		for (Report.Table t : scope.tables) {
			if (!t.alias.equalsIgnoreCase(table)) continue;
			for (Report.DbField f : t.fields) {
				if (!f.name.equalsIgnoreCase(field)) continue;
				for (Report.DbField d : scope.dbFields) if (d.id == f.id && d.name.equalsIgnoreCase(field)) return true;
			}
			return false;
		}
		return true;
	}

	/**
	 * A new text or field object with borders is placed so its border fits: when the room the bottom border (or drop
	 * shadow) takes would reach below its section, it moves up by that much, by at most that room and not above the
	 * section's top (4 invoice: Top 20 with a double line moves to 0; Dunning, a taller section: it stays), but no
	 * higher than the room the top border takes; its left moves right to the room
	 * the left border takes (oracle probes ha..ld: Top 500 with a single bottom border reads 460, Top 0 with a single top
	 * border 40, Left 0 with a left border 40). Only on add: a border set later leaves the object where it is.
	 */
	static void borderPlace(Edit e, String name) throws EditError {
		Report.Obj o = Parts.object(e.scope(), name);
		if (o == null || (o.tag != 159 && o.tag != 165)) return;
		int below = NewObjects.borderMargin(o, o.bottomLine, o.dropShadow);
		// it moves up only as far as it would otherwise reach below its section, by at most the room below, and not
		// above the section's top
		int over = o.top + Math.max(0, o.height) + below - NewObjects.heightCount(o.section.rec.src)[0];
		int up = Math.max(0, Math.min(over, Math.min(below, o.top)));
		int top = Math.max(NewObjects.borderMargin(o, o.topLine, false), o.top - up);
		int left = Math.max(NewObjects.borderMargin(o, o.leftLine, false), o.left);
		if (top == o.top && left == o.left) return;
		Map<String, Object> v = new java.util.LinkedHashMap<>();
		if (top != o.top) v.put("Top", top);
		if (left != o.left) v.put("Left", left);
		applyValues(e, name, v);
		NewObjects.reload(e);
	}

	/**
	 * A line's 170 own u16 is 1 for a horizontal line and 0 for a vertical one (oracle probe: a vertical line added with
	 * Left = Right reads Bottom 0 when it is left 1).
	 */
	static void lineDirection(Edit e, String name) throws EditError {
		Report.Obj o = Parts.object(e.scope(), name);
		if (o == null || o.tag != 170) return;
		boolean vertical = o.left == o.right && o.top != o.bottom;
		Layered l = new Layered(o.rec.src);
		byte[] own = l.own(0);
		if (own.length < 2) return;
		Bytes.put16(own, 0, vertical ? 0 : 1);
		l.setOwn(0, own);
		l.commit();
		NewObjects.reload(e);
	}

	/**
	 * A summary field goes where its summary is evaluated: a grand total in the report header or footer, a group's
	 * summary in that group's header or footer (oracle: "Cannot find the section in the group area pair of the summary
	 * field." elsewhere).
	 */
	static void summaryPlace(Edit e, Report r, int index, Report.Section s) throws EditError {
		Report.Summary sm = r.summaries.get(index);
		boolean ok;
		if (sm.group < 0 || sm.group >= r.groups.size()) ok = s.kind.equals("ReportHeader") || s.kind.equals("ReportFooter");
		else ok = (s.kind.equals("GroupHeader") || s.kind.equals("GroupFooter")) && s.area.groupNumber == sm.group + 1;
		if (!ok) throw new EditError(e.label() + ": Cannot find the section in the group area pair of the summary field.");
	}

	/** The words of a field heading: the field's name, without its table or prefix (oracle probes fhd, hdf). */
	static String headingText(Report r, Report.Obj fo) {
		String ds = fo.dataSource == null ? fo.name : fo.dataSource;
		// a BLOB field object's field is the str its 177 own starts with ("Emp.Photo"): the heading is the field's name
		// (probe bl7: "Photo")
		if (fo.tag == 177 && fo.dataSource == null) {
			String f = Bytes.str(new Layered(fo.rec.src).own(0), 0);
			if (f != null && !f.isEmpty()) return f.substring(f.lastIndexOf('.') + 1);
		}
		if (fo.refKind == 2 && fo.refIndex >= 0 && fo.refIndex < r.summaries.size()) return rptkit.core.Inspect.summaryText(r, r.summaries.get(fo.refIndex));
		// a special field's heading is its name as edits give it ("PageNofM"; oracle probes hdPageNumber..hdReportTitle)
		if (fo.refKind == 3) return fo.specialCode >= 0 && fo.specialCode < NewObjects.SPECIAL_NAMES.length && NewObjects.SPECIAL_NAMES[fo.specialCode] != null
				? NewObjects.SPECIAL_NAMES[fo.specialCode] : ds;
		if (ds.startsWith("{") && ds.endsWith("}")) {
			String in = ds.substring(1, ds.length() - 1);
			if (in.startsWith("@") || in.startsWith("?") || in.startsWith("#") || in.startsWith("%")) return in.substring(1);
			int dot = in.lastIndexOf('.');
			return dot >= 0 ? in.substring(dot + 1) : in;
		}
		return ds;
	}

	/** The first text run's words (194 own: str text, s32 character spacing). */
	static void setRunText(List<Tslv.Record> g, String text) {
		Tslv.Record run = NewObjects.first(g, 194);
		run.setBody(Bytes.setStr(run.body(), 0, text));
	}

	/** Sets the edit's other values on the new object as "set" does, keeping its warnings and not its change lines. */
	static void applyValues(Edit e, String name, Map<String, Object> values) throws EditError {
		if (values.isEmpty()) return;
		Map<String, Object> json = new LinkedHashMap<>();
		json.put("set", e.scopePrefix + "object:" + name);
		json.put("values", values);
		Edit se = new Edit(e.doc, e.number, json, "set", e.scopePrefix + "object:" + name, e.scope(), e.scopePrefix, "object", name);
		ObjectHandlers.set(se);
		e.warnings.addAll(se.warnings);
	}

	static final List<Integer> COPYABLE = Arrays.asList(159, 165, 170, 172);

	static void copy(Edit e, Object copyO, Map<String, Object> values) throws EditError {
		if (!(copyO instanceof String)) throw new EditError(e.label() + ": copy names the object to copy, as \"object:<name>\"");
		String c = (String) copyO;
		if (c.regionMatches(true, 0, "subreport:", 0, 10)) {
			int slash = c.indexOf('/');
			String sub = slash < 0 ? c.substring(10) : c.substring(10, slash);
			if (e.scopePrefix.isEmpty() || !sub.equalsIgnoreCase(e.scope.name)) {
				// one of another scope with no "section": the runtime has no section to put it in (oracle cx5, verification
				// 0057: "IllegalArgumentException"); with one, it needs the runtime
				Report from = null;
				for (Report x : e.doc.model.subreports) if (x.name.equalsIgnoreCase(sub)) from = x;
				String on = slash < 0 ? "" : c.substring(slash + 1);
				if (e.json.get("section") == null && from != null && on.regionMatches(true, 0, "object:", 0, 7) && Parts.object(from, on.substring(7)) != null)
					throw new EditError(e.label() + ": IllegalArgumentException");
				throw new EditError(e.label() + ": a copy from another report or subreport is not possible in RptKit (use the Crystal Reports designer)");
			}
			c = slash < 0 ? "" : c.substring(slash + 1);
		}
		if (!c.regionMatches(true, 0, "object:", 0, 7)) throw new EditError(e.label() + ": copy names the object to copy, as \"object:<name>\"");
		String srcName = c.substring(7);
		Report r = e.scope();
		Report.Obj o = Parts.object(r, srcName);
		if (o == null) throw new EditError(e.label() + ": no object " + srcName);
		Object secO = e.json.get("section");
		Report.Section s = o.section;
		if (secO != null) {
			s = Parts.section(r, String.valueOf(secO));
			if (s == null) throw new EditError(e.label() + ": no section " + secO);
		}
		if (Parts.object(r, e.name) != null) throw new EditError(e.label() + ": there is already an object " + e.name);
		if (o.tag == 159 && o.refKind == 4 && o.refIndex >= 0 && o.refIndex < r.groupNames.size())
			NewObjects.groupNamePlace(e, r, s, r.groupNames.get(o.refIndex).group);
		NewObjects.checkName(e);
		if (o.tag == 163 && o.subdocument > 0 && r == e.doc.model) {
			SubreportParts.copy(e, o, s, values);
			NewObjects.reload(e);
			SubreportParts.fitPlace(e, s, o);
			for (String k : ADD_ONLY) values.remove(k);
			applyValues(e, e.name, values);
			NewObjects.fit(e, e.name);
			SubreportParts.fitCopy(e, e.name);
			e.change(e.label() + ": added");
			return;
		}
		boolean picture = o.tag == 175 && o.rec.kid(189) != null && o.rec.kid(9) != null;
		boolean blob = o.tag == 177 && o.rec.kid(9) != null;
		boolean flash = o.tag == 386;
		if (!picture && !blob && !flash && (!COPYABLE.contains(o.tag) || (o.tag == 159 && o.rec.kid(234) == null)))
			throw new EditError(e.label() + ": a copy of a " + o.kind + " object is not possible in RptKit (use the Crystal Reports designer)");
		if (o.tag == 159 && o.refKind == 2 && o.refIndex >= 0 && o.refIndex < r.summaries.size()) summaryPlace(e, r, o.refIndex, s);
		try {
			Records rs = e.doc.contents(r);
			List<Tslv.Record> g = Records.copy(rs.group(o.rec.src));
			NewObjects.base158(g.get(0), null, null, e.name);
			if (o.tag == 170 || o.tag == 172) {
				// the runtime's copy of a line or box lies in the one section it is put in, also when its source runs into
				// another section: it ends there, keeps its four sides, and its size is theirs (oracle probes pb1, pb2 on a
				// box from PageHeaderSection1 to ReportFooterSection1: the copy reads EndSectionName its own section,
				// Width 2800, Height 100)
				Layered l = new Layered(g.get(0));
				byte[] own = l.ownOf(169);
				Bytes.put16(own, 0, s.globalIndex);
				l.setOwnOf(169, own);
				l.commit();
				NewObjects.base158(g.get(0), Math.abs(o.right - o.left), Math.abs(o.bottom - o.top), null);
			}
			if (picture) {
				int from = Bytes.s32(o.rec.kid(189).src.body(), 0);
				// a picture this edit list made keeps its scale in the copy (set D: a new picture given Width 1000 at 1880,
				// copied, 1880); one the report had gets the scale worked out again (setP: tree_4_invoice_original)
				boolean fresh = PictureParts.made(e.doc).contains((r.storage.isEmpty() ? "" : r.storage + "/") + "Embedding " + from);
				int n = PictureParts.copyEmbedding(e, from);
				if (n < 0) throw new EditError(e.label() + ": a copy of a picture whose image is not embedded in the report is not possible in RptKit (use the Crystal Reports designer)");
				PictureParts.setEmbedding(g, n);
				// the runtime's OLE reference has 10 bytes; a designer file's may have 2 more (probe pc8)
				Tslv.Record ref = NewObjects.first(g, 189);
				if (ref.body().length > 10) ref.setBody(java.util.Arrays.copyOf(ref.body(), 10));
				Tslv.Record pf = NewObjects.first(g, 9);
				byte[] fb = pf.body();
				if (PictureParts.cropped(fb)) {
					// the runtime's copy of a cropped picture is not cropped, its scale as the source's (probe 0022 of the
					// layout verification: OriginalWidth the size at that scale)
					pf.setBody(PictureParts.uncropped(fb));
				} else if (!fresh) {
					rptkit.core.Cfb.Entry ce = e.doc.src.codec.cfb.find((r.storage.isEmpty() ? "" : r.storage + "/") + "Embedding " + n + "/CONTENTS");
					int[] sc = PictureParts.copyScale(ce == null ? null : ce.data, fb, o.width, o.height);
					if (sc != null) {
						Bytes.put32(fb, 8, sc[0]);
						Bytes.put32(fb, 12, sc[1]);
						pf.setBody(fb);
					}
				}
				// a copy of a picture with a Graphic Location formula can grow (probe 0033: Format.EnableCanGrow true on the
				// copy, the source's false)
				if (o.graphicLocation != null) {
					Tslv.Record f = NewObjects.first(g, 253);
					if (f != null) {
						Layered fl = new Layered(f);
						byte[] fo = Bytes.copy(fl.ownOf(252));
						if (fo.length > 9) {
							fo[9] = 1;
							fl.setOwnOf(252, fo);
							fl.commit();
						}
					}
				}
			}
			if (blob) BlobParts.copy(e, o, g);
				if (flash) FlashParts.copy(e, o, g);
			if (!SdkDefaults.on(e)) {
				if (o.tag == 170) lineStyleSides(g.get(0) == null ? null : NewObjects.first(g, 237), o);
				runtimeForm(g);
			}
			NewObjects.ownFormulas(e, r, g);
			NewObjects.insertObject(e, s, g);
		} catch (IOException x) {
			throw new EditError(e.label() + ": " + x.getMessage());
		}
		NewObjects.reload(e);
		for (String k : ADD_ONLY) values.remove(k);
		applyValues(e, e.name, values);
		NewObjects.fit(e, e.name);
		// a Flash copy's original size is its size after the values (oracle fc1: the source's size; fc2: Width 500 too)
		if (flash) FlashParts.original(e, e.name);
		e.change(e.label() + ": added");
	}

	/**
	 * A copy is written as the runtime writes a new object, also when its source is in the designer's form. Two of the
	 * designer's layouts differ from the runtime's (learned by pairing the records of designer-written samples with the
	 * runtime's no-op saves of them): the placement (158) has 39 51 07 00 f9 65 07 00 after the name's ffffffff where
	 * the runtime has 11 51 d1 65, and the object format (252) has two more zero bytes at its end (45 bytes, the
	 * runtime's 43). Field formats (248 and its kind records) differ in more ways and are copied as they are.
	 */
	static void runtimeForm(List<Tslv.Record> g) { runtimeForm(g, true); }

	/** As above; a moved object keeps its text alignment 0 (oracle r4fix moves: Text35, Text19 keep Default). */
	static void runtimeForm(List<Tslv.Record> g, boolean copy) {
		for (Tslv.Record r : g) {
			if (r.length() == 0) continue;
			Layered l = new Layered(r);
			boolean changed = false;
			int lv = l.level(158);
			if (lv >= 0) {
				byte[] b = l.own(lv);
				int at = 16 + Bytes.strSize(b, 16) + 4;
				byte[] des = NewObjects.hex("39510700f9650700");
				if (at + des.length <= b.length && java.util.Arrays.equals(java.util.Arrays.copyOfRange(b, at, at + des.length), des)) {
					l.setOwn(lv, Bytes.splice(b, at, des.length, NewObjects.hex("1151d165")));
					changed = true;
				}
			}
			lv = l.level(252);
			if (lv >= 0) {
				byte[] b = l.own(lv);
				if (b.length == 45 && b[43] == 0 && b[44] == 0) {
					b = java.util.Arrays.copyOf(b, 43);
					l.setOwn(lv, b);
					changed = true;
				}
				// a text object's alignment 0 (252 own [2]) is written as 2 in the runtime's copy (CustomerEquipmentCard
				// Text9 and its runtime-written copy's Text5: both copies have 2); the oracle reads both the same
				if (copy && r == NewObjects.first(g, 253) && g.get(0).tag() == 165 && b.length > 2 && b[2] == 0) {
					b = Bytes.copy(b);
					b[2] = 2;
					l.setOwn(lv, b);
					changed = true;
				}
			}
			if (changed) l.commit();
		}
	}

	/**
	 * A line's style lives in its left and top sides (236 [0] and [2]); the runtime's save copies the top side to the
	 * left on a horizontal line and the left to the top on a vertical one (engine notes), so a copy has both.
	 */
	static void lineStyleSides(Tslv.Record border, Report.Obj o) {
		if (border == null) return;
		Layered l = new Layered(border);
		int lv = l.level(236);
		if (lv < 0) return;
		byte[] f = l.flat(236);
		if (f.length < 4) return;
		boolean vertical = o.left == o.right && o.top != o.bottom;
		if (vertical) f[2] = f[0]; else f[0] = f[2];
		l.setFlat(236, f);
		l.commit();
	}

	static final List<Integer> REMOVABLE = Arrays.asList(159, 165, 170, 172);

	static void remove(Edit e) throws EditError {
		crossTabAxis(e, "remove");
		Report r = e.scope();
		Report.Obj o = Parts.object(r, e.name);
		if (o == null) throw new EditError(e.label() + ": no object " + e.name);
		// a cross-tab's cell or label: the oracle takes only its rows, columns and summaries, by number
		if (o.owner != null) throw new EditError(e.label() + ": name the row, column or summary by number (object:" + o.owner.name + "/row:1)");
		if (ChartParts.handles(o)) { ChartParts.remove(e, o); return; }
		if (!removable(e, o)) throw new EditError(e.label() + ": remove is not possible on a " + o.kind + " object in RptKit (use the Crystal Reports designer)");
		SubreportParts.checkRemovable(e, o);
		List<Report.Obj> gone = new ArrayList<>();
		gone.add(o);
		// a field object's headings go with it (oracle probe rmf: no warning)
		if (o.tag == 159 || o.tag == 177) for (Report.Section s : r.sections()) for (Report.Obj x : s.objects) if (x != o && o.name.equals(x.fieldObjectName)) gone.add(x);
		try {
			NewObjects.removeObjects(e, gone);
		} catch (IOException x) {
			throw new EditError(e.label() + ": " + x.getMessage());
		}
		NewDbFields.removed(e);
		e.change(e.label() + ": removed");
	}

	/**
	 * A cross-tab's rows, columns and summaries ("object:<cross-tab>/row", "/column", "/summary", with ":<n>"): the
	 * runtime makes the cross-tab's grouping and layout again for these, so they are left to it.
	 */
	static void crossTabAxis(Edit e, String verb) throws EditError {
		int slash = e.name.indexOf('/');
		if (slash < 0) return;
		Report.Obj ct = Parts.object(e.scope(), e.name.substring(0, slash));
		if (ct == null || ct.tag != 185) return;
		String part = e.name.substring(slash + 1).toLowerCase(java.util.Locale.ROOT);
		int colon = part.indexOf(':');
		if (colon >= 0) part = part.substring(0, colon);
		if (part.equals("row") || part.equals("column") || part.equals("summary"))
			throw new EditError(e.label() + ": " + verb + " is not possible on a cross-tab's " + part + " in RptKit (use the Crystal Reports designer)");
	}

	/** Objects the engine removes: text, field, line, box, and pictures with an embedded image. */
	static boolean removable(Edit e, Report.Obj o) {
		return REMOVABLE.contains(o.tag) || o.tag == 386 || NewObjects.removablePicture(e, o) || (o.tag == 177 && o.rec.kid(9) != null) || (o.tag == 163 && o.subdocument > 0 && e.scope() == e.doc.model);
	}
}
