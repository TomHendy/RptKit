package rptkit.core.edit;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import rptkit.core.Tslv;
import rptkit.core.formula.FormulaChecker;
import rptkit.core.model.Rec;
import rptkit.core.model.Report;

/**
 * add, set and remove alert:name without the runtime (the designer's Create Alerts), as the runtime-based RptKit does
 * it (oracle probes in w3/logic x/alert_probe.txt, cases/alert*.jsonl).
 *
 * An alert is a 336 in the report body, after the 264 and before the 352 (Report.Alert gives its layout), and two
 * hidden formulas at the end of the field block's 119 list: "<name>_mf", the message formula (a string; 118 option [0]
 * 13), then "<name>_cf", the condition (a Boolean; option [0] 12). Both have option [7] set; option [3] is what the
 * formula reads, and 0 while the alert is disabled. The 336 names them by index; 102 own [62] counts the alerts.
 */
final class AlertHandlers {
	private AlertHandlers() {}

	public static void register(Registry r) {
		r.verb("add", "alert", AlertHandlers::add);
		r.verb("set", "alert", AlertHandlers::set);
		r.verb("remove", "alert", AlertHandlers::remove);
	}

	static final String KEYS = "Condition, Enabled, Message, MessageFormula, Name";
	static final int COUNT_AT = 62; // 102 own: the number of alerts

	static Report.Alert find(Edit e) throws EditError {
		for (Report.Alert a : e.scope().alerts) if (a.name.equalsIgnoreCase(e.name)) return a;
		throw new EditError(e.label() + ": no alert " + e.name);
	}

	static void checkKeys(Edit e, Map<String, Object> v) throws EditError {
		for (String k : v.keySet())
			if (!("," + KEYS.replace(" ", "") + ",").contains("," + k + ","))
				throw new EditError(e.label() + ": " + k + ": an alert has Name, Enabled, Message, Condition and MessageFormula");
	}

	/** The warning for an alert formula that does not compile (oracle al052), or null. */
	static String problem(Report r, String text) {
		if (text == null || text.trim().isEmpty()) return null;
		ConditionHandlers.Checked c = ConditionHandlers.check(r, text, false, 0);
		if (c.syntax != null) return c.syntax;
		// any other error is worded as one the parser found (probe vpdf 0047: "Now > DateTime(...)", A string is
		// required here.)
		rptkit.core.formula.Diagnostic d = firstError(r, text);
		return d == null ? null : "The formula could not be parsed properly. at '" + d.at + "':\n" + d.message;
	}

	static rptkit.core.formula.Diagnostic firstError(Report r, String text) {
		if (text == null || text.trim().isEmpty()) return null;
		FormulaChecker.Result res = FormulaChecker.check(text, FormulaChecker.Syntax.CRYSTAL, FormulaChecker.Context.FORMULA, rptkit.core.FormulaReport.symbols(r));
		return res.errors().isEmpty() ? null : res.errors().get(0);
	}

	/**
	 * An alert added or set: the save looks at it as it is then. The save works an enabled alert's formulas out on the
	 * saved data: a database field the condition or the message formula reads that the field block lacks joins it, and
	 * a report with saved data loses that (oracle al000, al001: the fields of the formulas the alert has at the save);
	 * a disabled alert's fields are not read (al002, al008, al012).
	 */
	@SuppressWarnings("unchecked")
	static void touched(Edit e, Tslv.Record rec) {
		Map<Tslv.Record, Edit> m = (Map<Tslv.Record, Edit>) e.doc.state.get("alerts");
		if (m == null) {
			m = new java.util.LinkedHashMap<>();
			e.doc.state.put("alerts", m);
			e.doc.saveHooks.put("alerts", AlertHandlers::save);
		}
		m.put(rec, e);
	}

	@SuppressWarnings("unchecked")
	static void save(Doc doc, List<String> changes, List<String> warnings, List<String> errors) {
		Map<Tslv.Record, Edit> m = (Map<Tslv.Record, Edit>) doc.state.get("alerts");
		if (m == null) return;
		for (Map.Entry<Tslv.Record, Edit> x : m.entrySet()) {
			Edit e = x.getValue();
			try {
				Report.Alert a = null;
				for (Report.Alert y : e.scope().alerts) if (y.rec.src == x.getKey()) a = y;
				if (a == null || !a.enabled) continue;
				Report r = e.scope();
				String ct = a.condition >= 0 && a.condition < r.formulas.size() ? r.formulas.get(a.condition).text : null;
				String mt = a.messageFormula >= 0 && a.messageFormula < r.formulas.size() ? r.formulas.get(a.messageFormula).text : null;
				// the save works the enabled alert's formulas out: one that does not compile loses the saved data
				// (probe vpdf 0047, the runtime's "Exception in formula '{@A1_cf}' at ...")
				// only where its part has saved records to work them out on
				boolean records = false;
				for (rptkit.core.Report.Part pt : doc.src.codec.parts)
					if (pt.base().equals("SavedRecordsStream") && pt.storage().equals(r.storage)) records = true;
				// and only where the report's save blob lists fewer than 2 entries (probe f/am.json; the inv reports list 2)
				if (rptkit.core.ReportSettings.savedBlobCount(doc.model) >= 2) records = false;
				for (int fi : records ? new int[] {a.condition, a.messageFormula} : new int[0]) {
					if (fi < 0 || fi >= r.formulas.size()) continue;
					rptkit.core.formula.Diagnostic d = firstError(r, r.formulas.get(fi).text);
					if (d != null && d.code != null && !d.code.equals("syntax")) {
						doc.dropSavedData("Exception in formula '{@" + r.formulas.get(fi).name + "}' at '" + d.at + "':\n" + d.message);
						break;
					}
				}
				boolean added = addFields(e, ct) | addFields(e, mt);
				if (!added) continue;
				r = e.scope();
				for (Report.Alert y : r.alerts) if (y.rec.src == x.getKey()) a = y;
				if (a.condition >= 0 && a.condition < r.formulas.size()) writeFormula(r, r.formulas.get(a.condition).rec.src, 12, ct, true);
				if (a.messageFormula >= 0 && a.messageFormula < r.formulas.size()) writeFormula(r, r.formulas.get(a.messageFormula).rec.src, 13, mt, true);
				FormulaHandlers.reload(e);
			} catch (EditError ex) {
				errors.add(ex.getMessage());
			}
		}
	}

	/** The database fields an alert formula names that the field block lacks join it, as the runtime adds them (oracle al000); true when one did. */
	static boolean addFields(Edit e, String text) throws EditError {
		if (text == null || text.trim().isEmpty()) return false;
		boolean added = false;
		Report r = e.scope();
		FormulaChecker.Result res = FormulaChecker.check(text, FormulaChecker.Syntax.CRYSTAL, FormulaChecker.Context.FORMULA,
				rptkit.core.FormulaReport.symbols(r));
		for (String f : res.references().get("fields")) {
			Report now = e.scope();
			if (ObjectAddHandlers.listed(now, f)) continue;
			NewObjects.FieldRef x = NewObjects.fieldOrNew(e, now, "{" + f + "}");
			if (x != null && x.newDbField != null) {
				NewObjects.addDbField(e, now, x, true);
				added = true;
			}
		}
		return added;
	}

	static void add(Edit e) throws EditError {
		Report r = e.scope();
		boolean copied = e.json.get("copy") != null;
		java.util.Set<String> given = new java.util.HashSet<>(e.values().keySet());
		if (copied) copyValues(e, r);
		if (e.name.trim().isEmpty()) throw new EditError(e.label() + ": an alert needs a name (alert:<name>)");
		for (Report.Alert a : r.alerts) if (a.name.equalsIgnoreCase(e.name)) throw new EditError(e.label() + ": The alert already exists.");
		Map<String, Object> v = e.values();
		checkKeys(e, v);
		if (v.get("Condition") == null || String.valueOf(v.get("Condition")).trim().isEmpty())
			throw new EditError(e.label() + ": an alert needs Condition, the formula that triggers it");
		String name = e.name;
		boolean enabled = !v.containsKey("Enabled") || Val.bool(new Path("Enabled"), v.get("Enabled"));
		String message = v.containsKey("Message") && v.get("Message") != null ? Val.text(new Path("Message"), v.get("Message")) : "";
		String cond = v.containsKey("Condition") && v.get("Condition") != null ? Val.text(new Path("Condition"), v.get("Condition")) : "";
		String mf = v.containsKey("MessageFormula") && v.get("MessageFormula") != null ? Val.text(new Path("MessageFormula"), v.get("MessageFormula")) : "";
		String pc = problem(r, cond), pm = problem(r, mf);
		// a copy's own formulas are not warned about again (probe vpdf 0047)
		if (pc != null && (!copied || given.contains("Condition"))) e.warn(e.label() + ": Condition: the formula has an error: " + pc);
		if (pm != null && (!copied || given.contains("MessageFormula"))) e.warn(e.label() + ": MessageFormula: the formula has an error: " + pm);
		try {
			int mi = appendFormula(e, r, name + "_mf", 13, mf, enabled);
			int ci = appendFormula(e, e.scope(), name + "_cf", 12, cond, enabled);
			Report now = e.scope();
			Records rs = e.doc.contents(now);
			// a message not given is null; the last u16 is the number of groups + 1 (oracle al000..al046)
			int g = now.groups.size() + 1;
			byte[] own = Bytes.cat(Bytes.str(name), Bytes.str(message), Bytes.str(""),
					new byte[] {0, (byte) (enabled ? 1 : 0), 0, 0, 0, 1, 0, 1, (byte) (ci >> 8), (byte) ci, (byte) (mi >> 8), (byte) mi, (byte) (g >> 8), (byte) g},
					new byte[8]);
			Tslv.Record rec = NewObjects.rec(336, own);
			rs.insert(position(now, rs), new ArrayList<>(List.of(rec)));
			countAlerts(rs, +1);
			touched(e, rec);
		} catch (IOException x) {
			throw new EditError(e.label() + ": " + x.getMessage());
		}
		FormulaHandlers.reload(e);
		e.change(e.label() + ": added");
	}

	/**
	 * A copy of an alert of the same report: the new alert takes the other's settings (message, condition, message
	 * formula, enabled), then the values given (oracle x/c9.json).
	 */
	@SuppressWarnings("unchecked")
	static void copyValues(Edit e, Report r) throws EditError {
		String c = String.valueOf(e.json.get("copy"));
		// an alert of another report part: subreport:<name>/alert:<name> (the main report's from a subreport cannot be
		// named: "alert:<name>" is the edit's own report's; probe w4/logic f/cf1 24-29)
		if (c.regionMatches(true, 0, "subreport:", 0, 10) && c.indexOf('/') > 0) {
			String sub = c.substring(10, c.indexOf('/'));
			Report from = e.doc.scope(sub);
			if (from != null && !from.name.equals(sub)) from = null;
			if (from == null) {
				List<String> names = new ArrayList<>();
				for (Report x : e.doc.model.subreports) names.add(x.name);
				throw new EditError(e.label() + ": no subreport " + sub + " (there are: " + String.join(", ", names) + ")");
			}
			r = from;
			c = c.substring(c.indexOf('/') + 1);
		}
		if (!c.regionMatches(true, 0, "alert:", 0, 6)) throw new EditError(e.label() + ": copy names a " + (c.indexOf(':') > 0 ? c.substring(0, c.indexOf(':')) : c) + ", not a alert");
		Report.Alert src = null;
		for (Report.Alert a : r.alerts) if (a.name.equalsIgnoreCase(c.substring(6))) src = a;
		if (src == null) throw new EditError(e.label() + ": no alert " + c.substring(6));
		Map<String, Object> v = new java.util.LinkedHashMap<>();
		v.put("Enabled", src.enabled);
		v.put("Message", src.message == null ? "" : src.message);
		String ct = src.condition >= 0 && src.condition < r.formulas.size() ? r.formulas.get(src.condition).text : "";
		String mt = src.messageFormula >= 0 && src.messageFormula < r.formulas.size() ? r.formulas.get(src.messageFormula).text : "";
		v.put("Condition", ct == null ? "" : ct);
		v.put("MessageFormula", mt == null ? "" : mt);
		v.putAll(e.values());
		e.json.put("values", v);
	}

	/** After the last alert, else after the 264, else before the 352, else at the end of the body. */
	static int position(Report r, Records rs) {
		Rec after = null, before = null;
		for (Rec k : r.body.kids) {
			if (k.tag == 336 || k.tag == 264) after = k;
			if (k.tag == 352 && before == null) before = k;
		}
		if (after != null) return rs.end(after.src) + 1;
		if (before != null) return rs.indexOf(before.src);
		return rs.end(r.body.src);
	}

	static void countAlerts(Records rs, int by) {
		for (Tslv.Record r : rs.list()) {
			if (r.tag() != 102) continue;
			Layered l = new Layered(r);
			byte[] own = Bytes.copy(l.own(0));
			if (own.length > COUNT_AT) {
				own[COUNT_AT] = (byte) ((own[COUNT_AT] & 0xff) + by);
				l.setOwn(0, own);
				l.commit();
			}
			return;
		}
	}

	/** Appends a hidden alert formula at the end of the 119 list; its index. */
	static int appendFormula(Edit e, Report r, String name, int kind, String text, boolean enabled) throws IOException, EditError {
		Rec block = r.fieldBlock;
		if (block == null) throw new EditError(e.label() + ": the report has no field block");
		Records rs = e.doc.contents(r);
		Tslv.Record template = null;
		Rec last = null;
		for (Rec k : block.kids) if (k.tag == 119) { template = k.src; last = k; }
		Tslv.Record rec = template != null ? Records.copy(template) : ConditionHandlers.fresh119();
		Layered l = new Layered(rec);
		boolean cond = kind == 12;
		l.setOwn(l.level(113), cond ? Bytes.cat(Bytes.str(name), new byte[] {8, 0, 2}, Bytes.str(""), new byte[] {0, 0, 0, 2})
				: Bytes.cat(Bytes.str(name), new byte[] {11, 0, (byte) 0xff}, Bytes.str(""), new byte[] {0, 1, (byte) 0xff, (byte) 0xfe}));
		byte[] opt = new byte[20];
		opt[0] = (byte) kind;
		l.setOwn(l.level(118), Fx.own118(new ArrayList<>(), "", opt));
		l.setOwn(0, new byte[4]);
		l.commit();
		int pos;
		if (last != null) pos = rs.end(last.src) + 1;
		else {
			Rec after = null;
			for (Rec k : block.kids) if (k.tag == 115) after = k;
			pos = after != null ? rs.end(after.src) + 1 : rs.indexOf(block.src) + 1;
		}
		rs.insert(pos, new ArrayList<>(List.of(rec)));
		FormulaHandlers.count(block, +1);
		int index = r.formulas.size();
		writeFormula(r, rec, kind, text, enabled);
		FormulaHandlers.reload(e);
		return index;
	}

	/** Compiles an alert formula into its 119: option [0] its kind, [7] set, [3] only while the alert is enabled. */
	static void writeFormula(Report r, Tslv.Record rec, int kind, String text, boolean enabled) {
		Layered l0 = new Layered(rec);
		byte[] before = l0.own(l0.level(118));
		int b3 = optionsAt(before) + 3 < before.length ? before[optionsAt(before) + 3] : 0;
		Fx.Compiled c = Fx.write(r, rec, text, false, false, kind, FormulaChecker.Context.FORMULA);
		Layered l = new Layered(rec);
		int l118 = l.level(118);
		byte[] own = Bytes.copy(l.own(l118));
		// an alert formula that calls custom functions lists each as a dependency "@<name>", kind 0x0b, no index, and is
		// marked as one the save works out again (probe vall 0232: F reading CurrentDate)
		List<String> cfs = c.ok ? customFunctions(r, text) : new ArrayList<>();
		if (!cfs.isEmpty()) {
			int n = Bytes.u16(own, 0), q = 2;
			for (int i = 0; i < n; i++) q += Bytes.strSize(own, q) + 3;
			java.io.ByteArrayOutputStream add = new java.io.ByteArrayOutputStream();
			for (String f : cfs) {
				byte[] sn = Bytes.str("@" + f);
				add.write(sn, 0, sn.length);
				add.write(0x0b);
				add.write(0xff);
				add.write(0xff);
			}
			own = Bytes.splice(own, q, 0, add.toByteArray());
			Bytes.put16(own, 0, n + cfs.size());
		}
		int at = optionsAt(own);
		if (at >= 0 && at + 8 <= own.length) {
			// [7] is set, but not on an enabled alert's formula with a type error (probe vpdf 0047: A1_cf "Now >
			// DateTime(2000,1,1,0,0,0)" 0, its disabled copy A2_cf 1)
			own[at + 7] = (byte) (!enabled || c.ok || text.trim().isEmpty() || c.error == null || "syntax".equals(c.error.code) ? 1 : 0);
			// a text that does not compile keeps what the formula read (oracle al052)
			if (!c.ok && !text.trim().isEmpty()) own[at + 3] = (byte) b3;
			if (!enabled) own[at + 3] = 0;
			// the save works an enabled alert's formulas out, and one that reads Today is marked as reading the clock
			// (oracle: alert cases on iPaymentCreditCardStatement, AccountBalance, p3N2; a plain formula is not, x/c14 f_now)
			if (enabled && c.ok && at + 9 < own.length && (readsToday(r, text) || cfReadsToday(r, cfs))) own[at + 9] = 1;
			// a disabled alert's formulas are not marked as reading the clock (probe vpdf 0047: A2_mf ToText(CurrentDateTime))
			if (!enabled && at + 9 < own.length) own[at + 9] = 0;
			l.setOwn(l118, own);
		}
		// a message formula stays a string, a condition a Boolean, whatever the text gives
		int l113 = l.level(113);
		if (kind == 12) l.setOwn(l113, Fx.type113(l.own(l113), 8, 2, 2));
		else l.setOwn(l113, Fx.type113(l.own(l113), 11, 255, 131070));
		l.commit();
	}

	/** The custom functions a formula calls, as the report names them. */
	static List<String> customFunctions(Report r, String text) {
		List<String> out = new ArrayList<>();
		FormulaChecker.Result res = FormulaChecker.check(text, FormulaChecker.Syntax.CRYSTAL, FormulaChecker.Context.FORMULA,
				rptkit.core.FormulaReport.symbols(r));
		java.util.Collection<String> refs = res.references().get("customfunctions");
		if (refs == null) return out;
		for (String f : refs) if (!out.contains(f)) out.add(f);
		return out;
	}

	static boolean readsToday(Report r, String text) {
		return readsToday(r, text, FormulaChecker.Syntax.CRYSTAL, FormulaChecker.Context.FORMULA);
	}

	static boolean readsToday(Report r, String text, FormulaChecker.Syntax syntax, FormulaChecker.Context context) {
		FormulaChecker.Result res = FormulaChecker.check(text, syntax, context, rptkit.core.FormulaReport.symbols(r));
		for (String k : new String[] {"functions", "specialfields"}) {
			java.util.Collection<String> refs = res.references().get(k);
			if (refs != null) for (String f : refs) if (f.equalsIgnoreCase("today") || f.equalsIgnoreCase("currentdate")) return true;
		}
		return false;
	}

	/**
	 * Whether a custom function the alert calls reads today's date: such an alert is marked as the save works it out
	 * (probe f/m3: Function () CurrentDate is, Function (NumberVar x) x is not).
	 */
	static boolean cfReadsToday(Report r, List<String> cfs) {
		for (String n : cfs)
			for (Report.CustomFunction f : r.customFunctions)
				if (f.name.equalsIgnoreCase(n) && f.text != null
						&& readsToday(r, f.text, f.basic ? FormulaChecker.Syntax.BASIC : FormulaChecker.Syntax.CRYSTAL, FormulaChecker.Context.CUSTOM_FUNCTION))
					return true;
		return false;
	}

	/** Where a 118 own's option bytes start (after its dependencies and text). */
	static int optionsAt(byte[] own) {
		int n = Bytes.u16(own, 0), q = 2;
		for (int i = 0; i < n; i++) q += Bytes.strSize(own, q) + 3;
		return q + Bytes.strSize(own, q);
	}

	static void set(Edit e) throws EditError {
		Report.Alert a = find(e);
		Report r = e.scope();
		Map<String, Object> v = e.values();
		checkKeys(e, v);
		List<String> keys = Edit.hashOrder(v.keySet());
		boolean enabled = v.containsKey("Enabled") ? Val.bool(new Path("Enabled"), v.get("Enabled")) : a.enabled;
		for (String k : new String[] {"Condition", "MessageFormula"}) {
			if (!(v.get(k) instanceof String)) continue;
			String pr = problem(r, (String) v.get(k));
			if (pr != null) e.warn(e.label() + ": " + k + ": the formula has an error: " + pr);
		}
		touched(e, a.rec.src);
		try {
			Tslv.Record rec = a.rec.src;
			byte[] own = Bytes.copy(rec.body());
			int q2 = Bytes.strSize(own, 0);
			if (v.containsKey("Message")) {
				String m = v.get("Message") == null ? "" : Val.text(new Path("Message"), v.get("Message"));
				own = Bytes.splice(own, q2, Bytes.strSize(own, q2), Bytes.str(m));
			}
			if (v.containsKey("Name")) {
				String nu = v.get("Name") == null ? "" : Val.text(new Path("Name"), v.get("Name")).trim();
				if (nu.isEmpty()) throw new EditError(e.label() + ": Name cannot be empty");
				for (Report.Alert x : r.alerts) if (x != a && x.name.equalsIgnoreCase(nu)) throw new EditError(e.label() + ": an alert named " + x.name + " already exists");
				own = Bytes.splice(own, 0, Bytes.strSize(own, 0), Bytes.str(nu));
			}
			int q3 = Bytes.strSize(own, 0);
			q3 += Bytes.strSize(own, q3);
			q3 += Bytes.strSize(own, q3);
			own[q3 + 1] = (byte) (enabled ? 1 : 0);
			rec.setBody(own);
			if (a.messageFormula >= 0 && a.messageFormula < r.formulas.size()) {
				Report.Formula f = r.formulas.get(a.messageFormula);
				String t = v.containsKey("MessageFormula") ? (v.get("MessageFormula") == null ? "" : Val.text(new Path("MessageFormula"), v.get("MessageFormula"))) : f.text;
				if (v.containsKey("MessageFormula") || v.containsKey("Enabled")) writeFormula(r, f.rec.src, 13, t, enabled);
			}
			if (a.condition >= 0 && a.condition < r.formulas.size()) {
				Report.Formula f = r.formulas.get(a.condition);
				String t = v.containsKey("Condition") ? (v.get("Condition") == null ? "" : Val.text(new Path("Condition"), v.get("Condition"))) : f.text;
				if (v.containsKey("Condition") || v.containsKey("Enabled")) writeFormula(r, f.rec.src, 12, t, enabled);
			}
		} catch (RuntimeException x) {
			throw new EditError(e.label() + ": the alert does not read (" + x + ")");
		}
		FormulaHandlers.reload(e);
		if (v.containsKey("Name")) {
			String nu = Val.text(new Path("Name"), v.get("Name")).trim();
			if (!nu.equals(a.name)) renamed(e, a.name, nu);
		}
		e.change(e.label() + ": set " + String.join(", ", keys));
	}

	/**
	 * A renamed alert is taken out and added again under its new name, as the runtime does it (probe x1 0001, 0002): it
	 * goes after the other alerts, its formulas named <new>_mf and <new>_cf at the end of the formula list.
	 */
	static void renamed(Edit e, String old, String nu) throws EditError {
		Report r = e.scope();
		Report.Alert a = null;
		for (Report.Alert x : r.alerts) if (x.name.equals(nu)) a = x;
		if (a == null) return;
		Map<String, Object> v = new java.util.LinkedHashMap<>();
		v.put("Enabled", a.enabled);
		v.put("Message", a.message == null ? "" : a.message);
		String ct = a.condition >= 0 && a.condition < r.formulas.size() ? r.formulas.get(a.condition).text : "";
		String mt = a.messageFormula >= 0 && a.messageFormula < r.formulas.size() ? r.formulas.get(a.messageFormula).text : "";
		v.put("Condition", ct == null ? "" : ct);
		v.put("MessageFormula", mt == null ? "" : mt);
		Map<String, Object> rj = new java.util.LinkedHashMap<>();
		rj.put("remove", e.scopePrefix + "alert:" + nu);
		remove(new Edit(e.doc, e.number, rj, "remove", e.scopePrefix + "alert:" + nu, e.scope, e.scopePrefix, "alert", nu));
		Map<String, Object> aj = new java.util.LinkedHashMap<>();
		aj.put("add", e.scopePrefix + "alert:" + nu);
		aj.put("values", v);
		add(new Edit(e.doc, e.number, aj, "add", e.scopePrefix + "alert:" + nu, e.scope, e.scopePrefix, "alert", nu));
	}

	static void remove(Edit e) throws EditError {
		Report.Alert a = find(e);
		Report r = e.scope();
		try {
			Records rs = e.doc.contents(r);
			rs.removeGroup(a.rec.src);
			countAlerts(rs, -1);
			// its formulas, the later one first (the earlier keeps its index)
			int hi = Math.max(a.condition, a.messageFormula), lo = Math.min(a.condition, a.messageFormula);
			for (int idx : new int[] {hi, lo}) {
				Report now = e.scope();
				if (idx < 0 || idx >= now.formulas.size()) continue;
				Map<String, int[]> moves = new HashMap<>();
				for (int i = idx + 1; i < now.formulas.size(); i++) moves.put("@" + now.formulas.get(i).name + "\0" + i, new int[] {i, i - 1});
				Records rs2 = e.doc.contents(now);
				rs2.removeGroup(now.formulas.get(idx).rec.src);
				if (!moves.isEmpty()) Refs.each(Refs.streams(e.doc, now), (tag, o) -> Refs.renumber(o, moves, 1, tag));
				FormulaHandlers.count(now.fieldBlock, -1);
				FormulaHandlers.reload(e);
			}
		} catch (IOException x) {
			throw new EditError(e.label() + ": " + x.getMessage());
		}
		e.change(e.label() + ": removed");
	}
}
