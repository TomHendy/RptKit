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
import rptkit.core.model.Rec;
import rptkit.core.model.Report;

/**
 * "add", "set" and "remove sqlexpression:<name>": SQL Expression fields ({%name}).
 *
 * A SQL Expression is a 129 in the field block, after the running totals (learned from the oracle: w3/logic x/oc/p3
 * sq00-sq14): over 113 (str name, u8 type, u16 length (a string's characters, its bytes / 2), str "", s32 bytes), str
 * the SQL, u8 0, u8 1, u16 count, then each database field it names (str "Table.Field", u8 0, u16 its 115). 110 own
 * [16..17] counts them. Objects and formulas name one as "%name" with kind 10 and its index. The database is never
 * opened: the type is given.
 */
public final class SqlExpressionHandlers {
	private SqlExpressionHandlers() {}

	public static void register(Registry r) {
		r.verb("add", "sqlexpression", SqlExpressionHandlers::add);
		r.verb("set", "sqlexpression", SqlExpressionHandlers::set);
		r.verb("remove", "sqlexpression", SqlExpressionHandlers::remove);
	}

	static final String KEYS = "Name, Text, Type, Length";
	static final int COUNT_AT = 16; // 110 own: u16 the SQL Expressions
	static final int KIND = 10; // their reference kind

	static Report.SqlExpression find(Report r, String name) {
		for (Report.SqlExpression x : r.sqlExpressions) if (x.name.equalsIgnoreCase(name.trim())) return x;
		return null;
	}

	/** The type a value gives: xsd names as inspect shows them. */
	static int type(Edit e, Object v) throws EditError {
		String t = Val.text(new Path("Type"), v);
		t = t == null ? "" : t.trim();
		for (int vt : new int[] {0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 15}) if (rptkit.core.Inspect.valueType(vt).equalsIgnoreCase(t)) return vt;
		throw new EditError(e.label() + ": Type " + t + " is not a type of a SQL Expression's value (xsd:string, xsd:long, xsd:decimal, currency, xsd:boolean, xsd:date, xsd:time, xsd:dateTime ...)");
	}

	/** Bytes of a value of the type (a string's given by Length). */
	static int bytes(int vt) {
		switch (vt) {
		case 0: case 1: return 1;
		case 2: case 3: return 2;
		case 4: case 5: return 4;
		case 8: return 1;
		case 9: return 4;
		case 10: return 8;
		default: return 8;
		}
	}

	static byte[] own113(String name, int vt, int bytes) {
		int chars = vt == 11 ? bytes / 2 : bytes;
		return Bytes.cat(Bytes.str(name), new byte[] {(byte) vt, (byte) (chars >> 8), (byte) chars}, Bytes.str(""),
				new byte[] {(byte) (bytes >> 24), (byte) (bytes >> 16), (byte) (bytes >> 8), (byte) bytes});
	}

	static final Pattern FIELD = Pattern.compile("\"([^\"]+)\"\\s*\\.\\s*\"([^\"]+)\"|\\[([^\\]]+)\\]\\s*\\.\\s*\\[([^\\]]+)\\]|\\b([A-Za-z_][A-Za-z0-9_]*)\\.([A-Za-z_][A-Za-z0-9_]*)\\b");

	/** The database fields the SQL names, as "Table.Field" with the report's own spelling, in the order named. */
	static List<String> fields(Report r, String sql) {
		List<String> out = new ArrayList<>();
		Matcher m = FIELD.matcher(sql);
		while (m.find()) {
			String t = m.group(1) != null ? m.group(1) : m.group(3) != null ? m.group(3) : m.group(5);
			String f = m.group(2) != null ? m.group(2) : m.group(4) != null ? m.group(4) : m.group(6);
			for (Report.Table tb : r.tables) {
				if (!tb.alias.equalsIgnoreCase(t)) continue;
				for (Report.DbField d : tb.fields) {
					String name = tb.alias + "." + d.name;
					if (d.name.equalsIgnoreCase(f) && !out.contains(name)) out.add(name);
				}
			}
		}
		return out;
	}

	/** 129's own fields after 113: the SQL and its fields; a field the block lacks joins it. */
	static byte[] own(Edit e, String sql) throws EditError {
		Report r = e.scope();
		List<String> fs = fields(r, sql);
		java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
		byte[] t = Bytes.str(sql);
		o.write(t, 0, t.length);
		o.write(0);
		o.write(1);
		o.write(fs.size() >> 8);
		o.write(fs.size());
		for (String f : fs) {
			int i = ConditionHandlers.dbIndex(e.scope(), f);
			if (i < 0) {
				NewObjects.FieldRef x = NewObjects.fieldOrNew(e, e.scope(), "{" + f + "}");
				if (x != null && x.newDbField != null) NewObjects.addDbField(e, e.scope(), x, false);
				i = ConditionHandlers.dbIndex(e.scope(), f);
			}
			byte[] s = Bytes.str(f);
			o.write(s, 0, s.length);
			o.write(0);
			o.write(Math.max(0, i) >> 8);
			o.write(Math.max(0, i));
		}
		return o.toByteArray();
	}

	static void count(Rec block, int by) {
		Layered l = new Layered(block.src);
		byte[] own = Bytes.copy(l.ownOf(110));
		Bytes.put16(own, COUNT_AT, Bytes.u16(own, COUNT_AT) + by);
		l.setOwnOf(110, own);
		l.commit();
	}

	static void add(Edit e) throws EditError {
		Report r = e.scope();
		String name = e.name.trim();
		if (name.isEmpty()) throw new EditError(e.label() + ": a SQL Expression needs a name (sqlexpression:<name>)");
		Report.SqlExpression dup = find(r, name);
		if (dup != null) throw new EditError(e.label() + ": there is already a SQL Expression " + dup.name);
		Map<String, Object> v = e.values();
		for (String k : v.keySet())
			if (!(", " + KEYS + ",").contains(", " + k + ",")) throw new EditError(e.label() + ": SQLExpressionField has no property " + k + " that can be set (it has " + KEYS + ")");
		String text;
		int vt, bytes;
		Object copy = e.json.get("copy");
		if (copy != null) {
			String c = String.valueOf(copy);
			if (!c.regionMatches(true, 0, "sqlexpression:", 0, 14)) throw new EditError(e.label() + ": a SQL Expression is copied from another (sqlexpression:<name>)");
			Report.SqlExpression from = find(r, c.substring(14));
			if (from == null) throw new EditError(e.label() + ": no SQL Expression " + c.substring(14));
			text = from.text == null ? "" : from.text;
			vt = from.valueType;
			bytes = from.length;
		} else {
			if (!v.containsKey("Text") || !v.containsKey("Type"))
				throw new EditError(e.label() + ": a SQL Expression needs Text, its SQL, and Type, the type of its value (the designer asks the database for it)");
			text = null;
			vt = 0;
			bytes = 0;
		}
		if (v.containsKey("Text")) text = Val.text(new Path("Text"), v.get("Text"));
		if (text == null || text.trim().isEmpty()) throw new EditError(e.label() + ": a SQL Expression's Text is its SQL, not empty");
		if (v.containsKey("Type")) {
			vt = type(e, v.get("Type"));
			bytes = bytes(vt);
		}
		if (vt == 11) {
			if (v.containsKey("Length")) bytes = Val.integer(new Path("Length"), v.get("Length"));
			else if (copy == null || v.containsKey("Type")) throw new EditError(e.label() + ": a string SQL Expression needs Length, its bytes (twice its characters)");
		}
		byte[] own = own(e, text);
		r = e.scope();
		try {
			Records rs = e.doc.contents(r);
			Tslv.Record rec = NewObjects.rec(129, NewObjects.rec(113, own113(name, vt, bytes)), own);
			Rec after = null;
			for (Rec k : r.fieldBlock.kids) if (k.tag == 129 || k.tag == 128 || k.tag == 122 || k.tag == 121 || k.tag == 127 || k.tag == 120 || k.tag == 119 || k.tag == 115) after = k;
			int pos = after != null ? rs.end(after.src) + 1 : rs.indexOf(r.fieldBlock.src) + 1;
			rs.insert(pos, new ArrayList<>(List.of(rec)));
			count(r.fieldBlock, +1);
		} catch (IOException x) {
			throw new EditError(e.label() + ": " + x.getMessage());
		}
		FormulaHandlers.reload(e);
		e.change(e.label() + ": added");
	}

	static void set(Edit e) throws EditError {
		Report r = e.scope();
		Report.SqlExpression x = find(r, e.name);
		if (x == null) throw new EditError(e.label() + ": no SQL Expression " + e.name);
		Map<String, Object> v = e.values();
		List<String> keys = Edit.hashOrder(v.keySet());
		for (String k : keys)
			if (!(", " + KEYS + ",").contains(", " + k + ",")) throw new EditError(e.label() + ": SQLExpressionField has no property " + k + " that can be set (it has " + KEYS + ")");
		Tslv.Record rec = x.rec.src;
		Layered l = new Layered(rec);
		int lv = l.level(113);
		String name = x.name;
		int vt = x.valueType, bytes = x.length;
		if (v.containsKey("Type")) {
			vt = type(e, v.get("Type"));
			if (vt != x.valueType) bytes = bytes(vt);
		}
		if (v.containsKey("Length")) bytes = Val.integer(new Path("Length"), v.get("Length"));
		if (v.containsKey("Type") || v.containsKey("Length")) l.setOwn(lv, own113(name, vt, bytes));
		if (v.containsKey("Text")) {
			String t = Val.text(new Path("Text"), v.get("Text"));
			if (t == null || t.trim().isEmpty()) throw new EditError(e.label() + ": a SQL Expression's Text is its SQL, not empty");
			l.setOwn(0, own(e, t));
		}
		l.commit();
		if (v.containsKey("Name")) {
			String nu = Val.text(new Path("Name"), v.get("Name"));
			nu = nu == null ? "" : nu.trim();
			if (nu.isEmpty()) throw new EditError(e.label() + ": Name cannot be empty");
			Report.SqlExpression other = find(r, nu);
			if (other != null && other != x) throw new EditError(e.label() + ": there is already a SQL Expression " + other.name);
			if (!nu.equals(x.name)) rename(e, r, x, nu);
		}
		FormulaHandlers.reload(e);
		e.change(e.label() + ": set " + String.join(", ", keys));
	}

	/** Its 113 name, "%old" references (kind 10) and {%old} in formula texts. */
	static void rename(Edit e, Report r, Report.SqlExpression x, String nu) throws EditError {
		String old = x.name;
		Layered l = new Layered(x.rec.src);
		int lv = l.level(113);
		l.setOwn(lv, Bytes.setStr(l.own(lv), 0, nu));
		l.commit();
		try {
			Pattern t = Pattern.compile("\\{%" + Pattern.quote(old) + "\\}");
			String rep = Matcher.quoteReplacement("{%" + nu + "}");
			for (Tslv.Record rec : e.doc.contents(r).list()) {
				if (rec.tag() != 119 || rec.length() == 0) continue;
				Layered fl = new Layered(rec);
				int l118 = fl.level(118);
				if (l118 < 0) continue;
				byte[] own = fl.own(l118);
				int n = Bytes.u16(own, 0), q = 2;
				for (int i = 0; i < n; i++) q += Bytes.strSize(own, q) + 3;
				String text = Bytes.str(own, q);
				if (text == null) continue;
				String t2 = t.matcher(text).replaceAll(rep);
				if (t2.equals(text)) continue;
				fl.setOwn(l118, Bytes.setStr(own, q, t2));
				fl.commit();
			}
			Refs.each(Refs.streams(e.doc, r), (tag, own) -> {
				byte[] b = own;
				List<int[]> at = Refs.names(b);
				for (int i = at.size() - 1; i >= 0; i--) {
					int q = at.get(i)[0], n = at.get(i)[1];
					if (q + 4 + n > b.length) continue;
					if (!Refs.text(b, q, n).equals("%" + old) || !Refs.isRef(b, q, n, KIND, -1)) continue;
					b = Bytes.splice(b, q, 4 + n, Bytes.str("%" + nu));
				}
				return b == own ? null : b;
			});
		} catch (IOException ex) {
			throw new EditError(e.label() + ": " + ex.getMessage());
		}
	}

	/** True when a formula or a record names it. */
	static boolean used(Edit e, Report r, Report.SqlExpression x) throws IOException {
		Pattern t = Pattern.compile("\\{%" + Pattern.quote(x.name) + "\\}", Pattern.CASE_INSENSITIVE);
		for (Report.Formula f : r.formulas) if (f.text != null && t.matcher(f.text).find()) return true;
		if (r.recordSelection != null && t.matcher(r.recordSelection).find()) return true;
		if (r.groupSelection != null && t.matcher(r.groupSelection).find()) return true;
		for (Tslv.Stream s : Refs.streams(e.doc, r)) {
			for (Tslv.Record rec : s.records) {
				if (rec.length() == 0 || rec == x.rec.src) continue;
				for (byte[] own : Refs.levels(rec))
					for (int[] at : Refs.names(own))
						if (Refs.text(own, at[0], at[1]).equalsIgnoreCase("%" + x.name) && Refs.isRef(own, at[0], at[1], KIND, -1)) return true;
			}
		}
		return false;
	}

	static void remove(Edit e) throws EditError {
		Report r = e.scope();
		Report.SqlExpression x = find(r, e.name);
		if (x == null) throw new EditError(e.label() + ": no SQL Expression " + e.name);
		try {
			if (used(e, r, x)) throw new EditError(e.label() + ": The field, \"" + x.name + "\", cannot be deleted because it is in use.");
			int idx = r.sqlExpressions.indexOf(x);
			Map<String, int[]> moves = new HashMap<>();
			for (int i = idx + 1; i < r.sqlExpressions.size(); i++) moves.put("%" + r.sqlExpressions.get(i).name + "\0" + i, new int[] {i, i - 1});
			e.doc.contents(r).removeGroup(x.rec.src);
			if (!moves.isEmpty()) Refs.each(Refs.streams(e.doc, r), (tag, o) -> Refs.renumber(o, moves, KIND, tag));
			count(r.fieldBlock, -1);
		} catch (IOException ex) {
			throw new EditError(e.label() + ": " + ex.getMessage());
		}
		FormulaHandlers.reload(e);
		e.change(e.label() + ": removed");
	}

	static String lower(String s) { return s.toLowerCase(Locale.ROOT); }
}
