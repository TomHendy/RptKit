package rptkit.core.model;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import rptkit.core.Tslv;

/**
 * One record of a decoded stream (a TSLV record). A record has a tag, an optional
 * schema word and a body. Its body may begin with the record of the type it extends (its
 * "base", e.g. a FormulaFieldDefinition 119 holds a 118 which holds a 113); the bytes after
 * the base are the record's own. The records are framed and grouped by the codec ({@link Tslv}):
 * a group's opening record holds the records up to its closing record as kids.
 */
public final class Rec {
	public final int tag;
	public final int schema; // -1 when absent
	public final int flags;
	public final int offset;
	public final byte[] body; // XOR already undone
	public Rec base; // the embedded base record, or null
	public int own; // where the record's own fields start in body
	public final List<Rec> kids = new ArrayList<>();
	public Rec parent;
	/** The codec's record this was read from (for a base record: the record parsed from its holder's body). */
	public Tslv.Record src;

	Rec(int tag, int schema, int flags, int offset, byte[] body) {
		this.tag = tag;
		this.schema = schema;
		this.flags = flags;
		this.offset = offset;
		this.body = body;
	}

	/** Header length plus body length, from offset. */
	public int size; // header plus body, in the buffer it was read from

	/** The base record of the given tag, searching down the chain of bases. */
	public Rec base(int t) {
		for (Rec r = base; r != null; r = r.base) if (r.tag == t) return r;
		return null;
	}

	/** This record or one of its bases with the given tag. */
	public Rec self(int t) { return tag == t ? this : base(t); }

	/** A cursor over this record's own fields. */
	public Cur cur() { return new Cur(body, own); }

	public Rec kid(int t) {
		for (Rec k : kids) if (k.tag == t) return k;
		return null;
	}

	public List<Rec> kids(int t) {
		List<Rec> r = new ArrayList<>();
		for (Rec k : kids) if (k.tag == t) r.add(k);
		return r;
	}

	/** The first descendant (children, depth first) with the tag. */
	public Rec find(int t) {
		for (Rec k : kids) {
			if (k.tag == t) return k;
			Rec f = k.find(t);
			if (f != null) return f;
		}
		return null;
	}

	public void findAll(int t, List<Rec> out) {
		for (Rec k : kids) {
			if (k.tag == t) out.add(k);
			k.findAll(t, out);
		}
	}

	/** A record of the codec's parse, its body unmasked; bases: look for the base record inside the body. */
	static Rec of(Tslv.Record x, boolean bases) {
		Rec r = new Rec(x.tag(), x.schema, x.flag, x.offset, x.body());
		r.size = x.headerSize() + x.length();
		r.src = x;
		if (bases) r.findBase();
		return r;
	}

	/**
	 * The model's view of the codec's record tree ({@link Tslv#tree}): each group's opening record with its children as
	 * kids (the closing record is left out), and the base record found in each body.
	 */
	public static List<Rec> tree(List<Tslv.Node> nodes) {
		List<Rec> out = new ArrayList<>();
		for (Tslv.Node n : nodes) {
			Rec r = of(n.open, true);
			if (n.children != null) {
				for (Rec k : tree(n.children)) {
					k.parent = r;
					r.kids.add(k);
				}
			}
			out.add(r);
		}
		return out;
	}

	/** A stream's records in order, with no tree and no bases (own fields start at 0). */
	public static List<Rec> flat(Tslv.Stream s) {
		List<Rec> out = new ArrayList<>();
		for (Tslv.Record x : s.records) out.add(of(x, false));
		return out;
	}

	/** A body that starts with a whole record with a 4-byte length holds its base record. */
	void findBase() {
		if (body.length < 6 || (body[0] & 0xc0) != 0xc0) return;
		Tslv.Record x = Tslv.parse(body, 0, body.length);
		if (x == null || x.tag() == 0) return;
		Rec b = of(x, true);
		base = b;
		own = b.size;
	}

	/** Raw MUTF-8/UTF-8 text with a 4-byte big-endian length that counts a terminating NUL. */
	static String text(byte[] b, int o, int n) {
		int end = o + n;
		while (end > o && b[end - 1] == 0) end--;
		return new String(b, o, end - o, StandardCharsets.UTF_8);
	}

	@Override
	public String toString() { return "Rec(" + tag + (schema >= 0 ? " s" + Integer.toHexString(schema) : "") + " len=" + body.length + ")"; }
}
