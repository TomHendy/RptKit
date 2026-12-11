package rptkit.core.edit;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;
import rptkit.core.Tslv;

/**
 * A record and the chain of base records inside its body (a 253 holds a 252, a 119 holds a 118 that holds a 113),
 * opened for editing. Level 0 is the record itself, level n-1 the deepest base. Each level's own bytes can be read
 * and replaced; {@link #commit} writes the chain back into the record's body, recomputing every base's length (a
 * base keeps its flag, type, schema word and masking, so the stored form does not change).
 *
 * A base is found as the model finds it: a body that starts with a whole record with a 4-byte length.
 */
public final class Layered {
	public final Tslv.Record top;
	private final List<Tslv.Record> chain = new ArrayList<>();
	private final List<byte[]> own = new ArrayList<>();

	public Layered(Tslv.Record r) {
		top = r;
		Tslv.Record cur = r;
		byte[] body = r.body();
		while (true) {
			chain.add(cur);
			Tslv.Record base = base(body);
			if (base == null) { own.add(body); break; }
			int n = base.headerSize() + base.length();
			own.add(java.util.Arrays.copyOfRange(body, n, body.length));
			cur = base;
			body = base.body();
		}
	}

	/** The base record at the start of a body, or null. */
	static Tslv.Record base(byte[] body) {
		if (body.length < 6 || (body[0] & 0xc0) != 0xc0) return null;
		Tslv.Record x = Tslv.parse(body, 0, body.length);
		if (x == null || x.tag() == 0) return null;
		return x;
	}

	public int levels() { return chain.size(); }

	public int tag(int level) { return chain.get(level).tag(); }

	/** The level whose record has this tag, or -1. */
	public int level(int tag) {
		for (int i = 0; i < chain.size(); i++) if (chain.get(i).tag() == tag) return i;
		return -1;
	}

	public byte[] own(int level) { return own.get(level); }

	public byte[] ownOf(int tag) {
		int l = level(tag);
		if (l < 0) throw new IllegalStateException("record " + top.tag() + " has no base " + tag);
		return own.get(l);
	}

	public void setOwn(int level, byte[] b) { own.set(level, b); }

	public void setOwnOf(int tag, byte[] b) {
		int l = level(tag);
		if (l < 0) throw new IllegalStateException("record " + top.tag() + " has no base " + tag);
		own.set(l, b);
	}

	/**
	 * The fields of the level with this tag and of all its bases as one run, deepest base first (the catalogue's
	 * "flat" offsets).
	 */
	public byte[] flat(int tag) {
		int l = level(tag);
		ByteArrayOutputStream o = new ByteArrayOutputStream();
		for (int i = chain.size() - 1; i >= l; i--) o.write(own.get(i), 0, own.get(i).length);
		return o.toByteArray();
	}

	/** Writes a flat run back (same layout as {@link #flat}; each level keeps its own length unless the last grows). */
	public void setFlat(int tag, byte[] flat) {
		int l = level(tag);
		int p = 0;
		for (int i = chain.size() - 1; i >= l; i--) {
			int n = i == l ? flat.length - p : own.get(i).length;
			own.set(i, java.util.Arrays.copyOfRange(flat, p, p + n));
			p += n;
		}
	}

	/** Writes the chain back into the top record's body. */
	public void commit() {
		byte[] body = own.get(chain.size() - 1);
		for (int i = chain.size() - 2; i >= 0; i--) {
			Tslv.Record b = chain.get(i + 1);
			b.setBody(body);
			byte[] head = b.toBytes();
			byte[] mine = own.get(i);
			byte[] nb = new byte[head.length + mine.length];
			System.arraycopy(head, 0, nb, 0, head.length);
			System.arraycopy(mine, 0, nb, head.length, mine.length);
			body = nb;
		}
		top.setBody(body);
	}
}
