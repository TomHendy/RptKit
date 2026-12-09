package rptkit.core.edit;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import rptkit.core.Tslv;
import rptkit.core.model.Rec;
import rptkit.core.model.Report;

/**
 * Custom functions (main report only): add, copy, set Text, Syntax and FormulaNullTreatment, remove. Learned from the
 * oracle (w4/logic probe x/p4):
 *
 * <ul>
 * <li>A custom function is record 335 over 118 over 113, at the end of the main report's field block, after its other
 * fields; the block's 110 counts them (own u16 at [18]).</li>
 * <li>113 own: str name, 0b 00 ff, str "", 00 01 ff fe (as a new formula's). 118 own: u16 0 dependencies, str text, 20
 * option bytes: [0] 0x0b, [16] 1 for Basic syntax, [17] 2 when nulls take the default. 335 own: 32 bytes, always the
 * same.</li>
 * <li>Its text is not checked (a text that does not compile is added without a warning). Removing one leaves the
 * formulas that call it as they are, without a warning; a formula names no dependency on one.</li>
 * <li>Messages: "customfunction X: added", "set Text", "removed"; a second one of a name: The custom function name "X"
 * is already in use.; no Text: java.lang.NullPointerException; Name: Please use method rename to modify the name of the
 * custom function.</li>
 * </ul>
 */
public final class CustomFunctionHandlers {
	private CustomFunctionHandlers() {}

	public static void register(Registry r) {
		r.verb("add", "customfunction", CustomFunctionHandlers::add);
		r.verb("set", "customfunction", CustomFunctionHandlers::set);
		r.verb("remove", "customfunction", CustomFunctionHandlers::remove);
	}

	static final String PROPS = "Connected, FormulaNullTreatment, LinkedURI, Name, Syntax, Text, Version";
	static final String[] SYNTAX = FormulaHandlers.SYNTAX;
	static final String[] NULLS = FormulaHandlers.NULLS;
	/** 335's own fields (probe x/p4, every custom function the runtime wrote). */
	static final byte[] OWN335 = hex("00000000000000000000000000000000000000000000000100000000000000000000000001");

	static byte[] hex(String s) {
		byte[] b = new byte[s.length() / 2];
		for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
		return b;
	}

	static void mainOnly(Edit e) throws EditError {
		if (!e.scopePrefix.isEmpty()) throw new EditError("customfunction belongs to the main report");
	}

	static Report.CustomFunction find(Report main, String name) {
		for (Report.CustomFunction f : main.customFunctions) if (f.name.equalsIgnoreCase(name)) return f;
		return null;
	}

	/** The 118 option bytes of a custom function. */
	static byte[] options(boolean basic, boolean defaultNulls) {
		byte[] o = new byte[20];
		o[0] = 0x0b;
		if (basic) o[16] = 1;
		if (defaultNulls) o[17] = 2;
		return o;
	}

	/** The field block's count of custom functions (110 own u16 at [18]). */
	static void count(Rec block, int by) throws EditError {
		Layered fb = new Layered(block.src);
		int lv = fb.level(110);
		byte[] b = lv < 0 ? null : Bytes.copy(fb.own(lv));
		if (b == null || b.length < 20) throw new EditError("the report's field block has a layout RptKit does not know; change its custom functions in the Crystal Reports designer");
		Bytes.put16(b, 18, Bytes.u16(b, 18) + by);
		fb.setOwn(lv, b);
		fb.commit();
	}

	static final String RME = "";

	/**
	 * A new custom function's name (probes w4/logic f/cf1, f/cf2, f/cfn): letters, digits and the underscore, not
	 * starting with a digit; not a keyword, function or special field of the formula languages; not empty.
	 */
	static void checkName(String name) throws EditError {
		if (name.isEmpty()) throw new EditError("IllegalArgumentException");
		boolean ok = !Character.isDigit(name.codePointAt(0));
		for (int i = 0; i < name.length() && ok; i = name.offsetByCodePoints(i, 1)) {
			int c = name.codePointAt(i);
			ok = Character.isLetterOrDigit(c) || c == '_';
		}
		if (!ok) throw new EditError(RME + "A custom function name can only use letters, numbers, and the underscore, and cannot begin with a number: \"" + name + "\"");
		if (rptkit.core.formula.ReservedNames.reserved(name)) throw new EditError(RME + "There is already a formula language keyword or function with the name \"" + name + "\".");
	}

	/** Version: taken when its text is a number, and not saved (the runtime shows -1). */
	static void version(Object v) throws EditError {
		if (v == null) throw new EditError("Version: a value is needed");
		try {
			Double.parseDouble(String.valueOf(v).trim());
		} catch (NumberFormatException x) {
			throw new EditError("Version: For input string: \"" + v + "\"");
		}
	}

	/** 335's own with LinkedURI as its leading str (s32 0 when none; probe f/cfo uri.rpt, set.rpt). */
	static byte[] own335(byte[] old, String uri) {
		int n = Bytes.s32(old, 0);
		int rest = n <= 0 ? 4 : 4 + n;
		byte[] head = uri == null || uri.isEmpty() ? new byte[4] : Bytes.str(uri);
		return Bytes.cat(head, Arrays.copyOfRange(old, rest, old.length));
	}

	static void add(Edit e) throws EditError {
		mainOnly(e);
		Report main = e.doc.model;
		String name = e.name;
		checkName(name);
		if (find(main, name) != null) throw new EditError("The custom function name \"" + name + "\" is already in use.");
		Map<String, Object> values = e.values();
		String text = null, uri = null;
		boolean basic = false, nulls = false;
		Object copy = e.json.get("copy");
		if (copy != null) {
			String c = String.valueOf(copy);
			if (!c.regionMatches(true, 0, "customfunction:", 0, 15)) throw new EditError("add with a copy from " + c + " is not possible in RptKit (use the Crystal Reports designer)");
			Report.CustomFunction src = find(main, c.substring(15));
			if (src == null) throw new EditError("no custom function " + c.substring(15));
			text = src.text;
			basic = src.basic;
			nulls = src.defaultForNulls;
			uri = src.linkedUri;
		}
		for (String k : Edit.hashOrder(values.keySet())) {
			Path p = new Path(k);
			switch (k) {
			case "Text":
				if (values.get(k) == null) throw new EditError("java.lang.NullPointerException");
				text = Val.text(p, values.get(k));
				break;
			case "Syntax": {
				int s = Val.enumeration(p, values.get(k), SYNTAX);
				if (s == 0) throw new EditError("The custom function syntax is not supported by the report.");
				basic = s == 2;
				break;
			}
			case "FormulaNullTreatment":
				nulls = Val.enumeration(p, values.get(k), NULLS) == 1;
				break;
			case "Name":
				if (!name.equals(Val.text(p, values.get(k)))) throw new EditError("Please use method rename to modify the name of the custom function.");
				break;
			case "Version":
				version(values.get(k));
				break;
			case "LinkedURI":
				uri = values.get(k) == null ? null : Val.text(p, values.get(k));
				break;
			default:
				throw new EditError("CustomFunction has no property " + k + " that can be set (it has " + PROPS + ")");
			}
		}
		if (text == null) throw new EditError("java.lang.NullPointerException");
		Rec block = main.fieldBlock;
		if (block == null) throw new EditError("the report has no field block; add custom functions in the Crystal Reports designer");
		Records rs = FormulaHandlers.contents(e, main);
		Tslv.Record r113 = ConditionHandlers.make(113, Bytes.cat(Bytes.str(name), new byte[] {11, 0, (byte) 255}, Bytes.str(""), new byte[] {0, 1, (byte) 0xff, (byte) 0xfe}));
		Tslv.Record r118 = ConditionHandlers.make(118, Bytes.cat(r113.toBytes(), Fx.own118(new ArrayList<>(), text, options(basic, nulls))));
		Tslv.Record r335 = ConditionHandlers.make(335, Bytes.cat(r118.toBytes(), own335(OWN335, uri)));
		// at the end of the field block: after its last field (and that field's own records)
		int pos;
		if (!block.kids.isEmpty()) pos = rs.end(block.kids.get(block.kids.size() - 1).src) + 1;
		else pos = rs.indexOf(block.src) + 1;
		List<Tslv.Record> one = new ArrayList<>();
		one.add(r335);
		rs.insert(pos, one);
		rs.changed();
		count(block, +1);
		e.change(e.label() + ": added");
	}

	static void set(Edit e) throws EditError {
		mainOnly(e);
		Report main = e.doc.model;
		Report.CustomFunction f = find(main, e.name);
		if (f == null) throw new EditError("no custom function " + e.name);
		Map<String, Object> values = e.values();
		List<String> keys = Edit.hashOrder(values.keySet());
		String text = f.text, uri = f.linkedUri;
		boolean basic = f.basic, nulls = f.defaultForNulls;
		for (String k : keys) {
			Path p = new Path(k);
			switch (k) {
			case "Text":
				if (values.get(k) == null) throw new EditError("java.lang.NullPointerException");
				text = Val.text(p, values.get(k));
				break;
			case "Syntax": {
				int s = Val.enumeration(p, values.get(k), SYNTAX);
				if (s == 0) throw new EditError("The custom function syntax is not supported by the report.");
				basic = s == 2;
				break;
			}
			case "FormulaNullTreatment":
				nulls = Val.enumeration(p, values.get(k), NULLS) == 1;
				break;
			case "Name":
				throw new EditError("Please use method rename to modify the name of the custom function.");
			case "Version":
				version(values.get(k));
				break;
			case "LinkedURI":
				uri = values.get(k) == null ? null : Val.text(p, values.get(k));
				break;
			default:
				throw new EditError("CustomFunction has no property " + k + " that can be set (it has " + PROPS + ")");
			}
		}
		if (f.rec == null || f.rec.src == null) throw new EditError("this custom function cannot be changed in RptKit (use the Crystal Reports designer)");
		Layered l = new Layered(f.rec.src);
		int l118 = l.level(118);
		if (l118 < 0) throw new EditError("this custom function has a layout RptKit does not know (use the Crystal Reports designer)");
		byte[] own = l.own(l118);
		byte[] opt = Fx.options(own);
		byte[] nopt = Arrays.copyOf(opt, opt.length);
		nopt[16] = (byte) (basic ? 1 : 0);
		nopt[17] = (byte) (nulls ? 2 : 0);
		// the dependencies stay as they are (a custom function lists none)
		int n = Bytes.u16(own, 0), q = 2;
		for (int i = 0; i < n; i++) q += Bytes.strSize(own, q) + 3;
		byte[] head = Arrays.copyOf(own, q);
		int after = q + Bytes.strSize(own, q);
		byte[] tail = Arrays.copyOfRange(own, Math.min(own.length, after + 20), own.length);
		byte[] nown = Bytes.cat(head, Bytes.str(text), nopt, tail);
		int l335 = l.level(335);
		byte[] o335 = l335 < 0 ? null : l.own(l335);
		byte[] n335 = o335 == null ? null : own335(o335, uri);
		boolean change = false;
		if (!Arrays.equals(nown, own)) {
			l.setOwn(l118, nown);
			change = true;
		}
		if (n335 != null && !Arrays.equals(n335, o335)) {
			l.setOwn(l335, n335);
			change = true;
		}
		if (change) l.commit();
		e.change(e.label() + ": set " + String.join(", ", keys));
	}

	static void remove(Edit e) throws EditError {
		mainOnly(e);
		Report main = e.doc.model;
		Report.CustomFunction f = find(main, e.name);
		if (f == null) throw new EditError("no custom function " + e.name);
		if (f.rec == null || f.rec.src == null) throw new EditError("this custom function cannot be removed in RptKit (use the Crystal Reports designer)");
		Records rs = FormulaHandlers.contents(e, main);
		rs.removeGroup(f.rec.src);
		rs.changed();
		count(main.fieldBlock, -1);
		e.change(e.label() + ": removed");
	}
}
