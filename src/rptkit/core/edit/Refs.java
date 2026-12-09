package rptkit.core.edit;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import rptkit.core.Tslv;
import rptkit.core.model.Report;

/**
 * References between a scope's records by name: a field is named in other records by a string ("@total",
 * "?clientID", "#RTotal0", "Table.Field") followed by its kind and its index in its list, as
 *   u8 kind, u16 index          (a formula's dependencies, a condition formula's slot), or
 *   u16 kind, u16 index         (a field object, a text's field element, a subreport link, the DataSourceManager).
 * Removing an item from a list moves the index of every later item; renaming one changes its strings.
 */
final class Refs {
	private Refs() {}

	interface Fix {
		/** The level's new own bytes, or null when unchanged. */
		byte[] apply(int tag, byte[] own);
	}

	/** The record streams of a scope that name fields: its Contents and DataSourceManager. */
	static List<Tslv.Stream> streams(Doc doc, Report scope) throws java.io.IOException {
		List<Tslv.Stream> out = new ArrayList<>();
		out.add(doc.contents(scope).stream);
		for (rptkit.core.Report.Part p : doc.src.codec.parts) {
			String path = p.path();
			int slash = path.lastIndexOf('/');
			String st = slash < 0 ? "" : path.substring(0, slash);
			if (!st.equals(scope.storage) || !p.base().equals("DataSourceManager")) continue;
			if (p.segments.isEmpty() || p.segments.get(0).records == null) continue;
			out.add(p.segments.get(0).records);
		}
		return out;
	}

	/** Applies a fix to every level of every record of the streams; true when something changed. */
	static boolean each(List<Tslv.Stream> streams, Fix f) {
		boolean any = false;
		for (Tslv.Stream s : streams) {
			for (Tslv.Record r : s.records) {
				if (r.length() == 0) continue;
				Layered l = new Layered(r);
				boolean ch = false;
				for (int i = 0; i < l.levels(); i++) {
					int tag = i == 0 ? r.tag() : levelTag(l, i);
					byte[] n = f.apply(tag, l.own(i));
					if (n != null) { l.setOwn(i, n); ch = true; }
				}
				if (ch) { l.commit(); any = true; }
			}
		}
		return any;
	}

	static int levelTag(Layered l, int i) {
		// Layered keeps its chain private: find the tag by trying the known base tags
		for (int t : new int[] {113, 114, 118, 126, 110, 140, 155, 156, 158, 159, 165, 169, 174, 179, 184, 203, 204, 205, 214, 236, 238, 240, 242,
				244, 246, 248, 250, 252, 254, 256, 259, 263, 268, 273, 64, 65, 66}) if (l.level(t) == i) return t;
		return -1;
	}

	/** The places where a string that names a field starts: offset, and its text (null-terminated MUTF-8). */
	static List<int[]> names(byte[] b) {
		List<int[]> out = new ArrayList<>();
		for (int q = 0; q + 6 <= b.length; q++) {
			int n = Bytes.s32(b, q);
			if (n < 2 || n > 600 || q + 4 + n > b.length || b[q + 4 + n - 1] != 0) continue;
			int c = b[q + 4] & 0xff;
			if (c < 0x20) continue;
			boolean ok = true;
			for (int i = q + 4; i < q + 4 + n - 1; i++) if (b[i] == 0) { ok = false; break; }
			if (!ok) continue;
			out.add(new int[] {q, n});
		}
		return out;
	}

	static String text(byte[] b, int q, int n) { return new String(b, q + 4, n - 1, java.nio.charset.StandardCharsets.UTF_8); }

	/**
	 * Moves the indexes of named fields: for each string in the map (as the records write it, "@total") followed by
	 * its kind and an index equal to from[0], the index becomes from[1].
	 */
	static byte[] renumber(byte[] own, Map<String, int[]> moves, int kind) { return renumber(own, moves, kind, -1); }

	/**
	 * As above; a field object (159), a text's field element (196) (u8 kind form) and the DataSourceManager's field
	 * reference (64, under its 8 records: u16 index, u8 kind) keep the index a second time in their last three bytes,
	 * which moves with it.
	 */
	static byte[] renumber(byte[] own, Map<String, int[]> moves, int kind, int tag) {
		byte[] b = null;
		// an alert (336) names its condition and message formulas by index only: two u16s 14 and 12 bytes from its end,
		// before u16 3 and 8 zero bytes (oracle rtm 0029: 0014 0013 -> 0012 0011 when two formulas before them go)
		if (tag == 336 && kind == 1 && own.length >= 14 && Bytes.s32(own, own.length - 8) == 0 && Bytes.s32(own, own.length - 4) == 0) {
			for (int at : new int[] {own.length - 14, own.length - 12}) {
				int v = Bytes.u16(own, at);
				for (int[] m : moves.values()) {
					if (m[0] != v) continue;
					if (b == null) b = Bytes.copy(own);
					Bytes.put16(b, at, m[1]);
					break;
				}
			}
			if (b != null) own = b;
		}
		for (int[] at : names(own)) {
			String s = text(own, at[0], at[1]);
			int e = at[0] + 4 + at[1];
			byte[] cur = b == null ? own : b;
			// names need not be unique (condition formulas share theirs): a move is keyed by name and old index
			if (e + 3 <= cur.length && (cur[e] & 0xff) == kind) {
				int[] m = moves.get(s + "\0" + Bytes.u16(cur, e + 1));
				if (m == null) m = moves.get(s);
				if (m == null) m = hidden(s, moves, Bytes.u16(cur, e + 1));
				if (m != null && Bytes.u16(cur, e + 1) == m[0]) {
					if (b == null) b = Bytes.copy(own);
					Bytes.put16(b, e + 1, m[1]);
					if ((tag == 159 || tag == 196 || (tag == 64 && (b[b.length - 1] & 0xff) == kind)) && b.length - 3 >= e + 3 && Bytes.u16(b, b.length - 3) == m[0]) Bytes.put16(b, b.length - 3, m[1]);
					continue;
				}
			}
			if (e + 4 <= cur.length && cur[e] == 0 && (cur[e + 1] & 0xff) == kind) {
				int[] m = moves.get(s + "\0" + Bytes.u16(cur, e + 2));
				if (m == null) m = moves.get(s);
				if (m == null) m = hidden(s, moves, Bytes.u16(cur, e + 2));
				if (m != null && Bytes.u16(cur, e + 2) == m[0]) {
					if (b == null) b = Bytes.copy(own);
					Bytes.put16(b, e + 2, m[1]);
					if ((tag == 159 || tag == 196 || (tag == 64 && (b[b.length - 1] & 0xff) == kind)) && b.length - 3 >= e + 4 && Bytes.u16(b, b.length - 3) == m[0]) Bytes.put16(b, b.length - 3, m[1]);
				}
			}
		}
		return b;
	}

	/**
	 * A reference to a hidden formula by a name the formula list does not give it: a runtime-written report names its
	 * condition formulas "@-suppressObject-1" where they refer to them, and "Object_Visibility" in the formula list
	 * (w/savelosses/rt_fin/AccountBalance.rpt). Such a reference follows the formula at its index. Without this, removing a
	 * formula left these references one past their formula, and the runtime could not load the report ("Error loading field
	 * definition by index"; w3/cli-verify, AccountBalance X_Language).
	 */
	static int[] hidden(String s, Map<String, int[]> moves, int index) {
		if (!s.startsWith("@-")) return null;
		for (int[] m : moves.values()) if (m[0] == index) return m;
		return null;
	}

	/** True when a string equal to one of these (case ignored) is in the bytes. */
	static boolean mentions(byte[] own, String s) {
		for (int[] at : names(own)) if (text(own, at[0], at[1]).equalsIgnoreCase(s)) return true;
		return false;
	}

	/**
	 * True when the string at q (n bytes with its terminator) is a reference: followed by kind and index, as u8 kind,
	 * u16 index or u16 kind, u16 index. index -1: any index.
	 */
	static boolean isRef(byte[] b, int q, int n, int kind, int index) {
		int e = q + 4 + n;
		if (e + 3 <= b.length && (b[e] & 0xff) == kind && (index < 0 || Bytes.u16(b, e + 1) == index)) return true;
		return e + 4 <= b.length && b[e] == 0 && (b[e + 1] & 0xff) == kind && (index < 0 || Bytes.u16(b, e + 2) == index);
	}

	/**
	 * True when the bytes name the field as a reference ("@x" with kind 1 and its index, case ignored), not as text that
	 * only looks like one (a text object's words or a parameter's description "@x").
	 */
	static boolean refers(byte[] own, String name, int kind, int index) {
		for (int[] at : names(own)) if (text(own, at[0], at[1]).equalsIgnoreCase(name) && isRef(own, at[0], at[1], kind, index)) return true;
		return false;
	}

	/** The own bytes of every level of a record (its base records unfolded and, in designer form, decoded). */
	static List<byte[]> levels(Tslv.Record r) {
		List<byte[]> out = new ArrayList<>();
		if (r.length() == 0) return out;
		Layered l = new Layered(r);
		for (int i = 0; i < l.levels(); i++) out.add(l.own(i));
		return out;
	}

	/** {@link #refers} on any level of a record. */
	static boolean refers(Tslv.Record r, String name, int kind, int index) {
		for (byte[] own : levels(r)) if (refers(own, name, kind, index)) return true;
		return false;
	}

	/**
	 * Replaces the references to a formula: a string equal to old ("@x", exactly) followed by kind 1 and the formula's
	 * index, and a summary's name "<Op> of @x" followed by kind 2. Strings that only look like a reference (a text
	 * object's words "@x", a parameter's description) stay (oracle: the runtime leaves them).
	 */
	static byte[] rename(byte[] own, String old, String nu, int index) {
		List<int[]> at = names(own);
		byte[] b = own;
		// from the end, so earlier offsets stay valid
		for (int i = at.size() - 1; i >= 0; i--) {
			int q = at.get(i)[0], n = at.get(i)[1];
			if (q + 4 + n > b.length) continue;
			String s = text(b, q, n);
			String r = null;
			if (s.equals(old) && isRef(b, q, n, 1, index)) r = nu;
			else if (s.endsWith(" of " + old) && s.indexOf(' ') == s.length() - old.length() - 4 && isRef(b, q, n, 2, -1))
				r = s.substring(0, s.length() - old.length()) + nu;
			if (r == null) continue;
			b = Bytes.splice(b, q, 4 + n, Bytes.str(r));
		}
		return b == own ? null : b;
	}
}
