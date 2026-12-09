package rptkit.core.model;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * The QESession's records as a tree. A QESession record's body holds its own fields with its child records in
 * between, so the children are found by their headers: a record of the known grammar (session 1 > data source 2 and
 * link 10; data source 2 > property 9 and table 3; table 3 > field 4 and command parameter 7; property 9 > value 11 >
 * 12; parameter 7 > 12), a flag with a 4-byte length (bits 7-6 set, no extended type), a schema word on all but 11
 * and 12, and a length that fits. Each level's body is unmasked with its own tag when flag bit 3 is set, so a child
 * is read from its parent's plain body. {@link #encode} writes the same bytes back when nothing changed, and new
 * lengths for the records whose bodies changed.
 */
public final class QeTree {
	private QeTree() {}

	/** One record: header form, tag, schema (-1 none), and its plain body as fields (byte[]) and children (Node). */
	public static final class Node {
		public int flag, tag, schema = -1;
		public final List<Object> items = new ArrayList<>();

		public Node(int flag, int tag, int schema) {
			this.flag = flag;
			this.tag = tag;
			this.schema = schema;
		}

		/** The children of a tag, in order. */
		public List<Node> kids(int t) {
			List<Node> out = new ArrayList<>();
			for (Object o : items) if (o instanceof Node && ((Node) o).tag == t) out.add((Node) o);
			return out;
		}

		public Node kid(int t) {
			for (Object o : items) if (o instanceof Node && ((Node) o).tag == t) return (Node) o;
			return null;
		}

		/** The fields before the first child (or all of them). */
		public byte[] head() {
			return items.isEmpty() || !(items.get(0) instanceof byte[]) ? new byte[0] : (byte[]) items.get(0);
		}

		public void setHead(byte[] b) {
			if (!items.isEmpty() && items.get(0) instanceof byte[]) items.set(0, b);
			else items.add(0, b);
		}

		/** The plain body. */
		public byte[] body() {
			ByteArrayOutputStream o = new ByteArrayOutputStream();
			for (Object it : items) {
				if (it instanceof byte[]) o.write((byte[]) it, 0, ((byte[]) it).length);
				else ((Node) it).write(o);
			}
			return o.toByteArray();
		}

		void write(ByteArrayOutputStream o) {
			byte[] b = body();
			o.write(flag);
			o.write(tag);
			if ((flag & 0x20) != 0) { o.write(schema >>> 8); o.write(schema); }
			int n = b.length;
			o.write(n >>> 24); o.write(n >>> 16); o.write(n >>> 8); o.write(n);
			if ((flag & 8) != 0) for (int i = 0; i < n; i++) b[i] ^= (byte) tag;
			o.write(b, 0, n);
		}

		public byte[] toBytes() { ByteArrayOutputStream o = new ByteArrayOutputStream(); write(o); return o.toByteArray(); }

		/** A deep copy. */
		public Node copy() {
			Node n = new Node(flag, tag, schema);
			for (Object it : items) n.items.add(it instanceof byte[] ? ((byte[]) it).clone() : ((Node) it).copy());
			return n;
		}
	}

	/** The child tags each parent can hold. */
	static boolean allowed(int parent, int tag) {
		switch (parent) {
			case 1: return tag == 2 || tag == 10;
			case 2: return tag == 9 || tag == 3;
			case 3: return tag == 4 || tag == 7;
			case 9: return tag == 11;
			case 11: case 7: return tag == 12;
			default: return false;
		}
	}

	/** Parses the plain body of a record of tag parentTag into fields and children. */
	public static List<Object> parse(int parentTag, byte[] b) {
		List<Object> items = new ArrayList<>();
		int p = 0, raw = 0;
		while (p < b.length) {
			int f = b[p] & 0xff;
			Node n = null;
			int next = -1;
			if ((f & 0xC0) == 0xC0 && (f & 4) == 0 && p + 6 <= b.length) {
				int tag = b[p + 1] & 0xff;
				boolean sch = (f & 0x20) != 0;
				if (allowed(parentTag, tag) && sch == (tag != 11 && tag != 12)) {
					int q = p + 2, schema = -1;
					if (sch) { schema = ((b[q] & 0xff) << 8) | (b[q + 1] & 0xff); q += 2; }
					if (q + 4 <= b.length) {
						long len = ((long) (b[q] & 0xff) << 24) | ((b[q + 1] & 0xff) << 16) | ((b[q + 2] & 0xff) << 8) | (b[q + 3] & 0xff);
						q += 4;
						if (q + len <= b.length) {
							byte[] body = java.util.Arrays.copyOfRange(b, q, q + (int) len);
							if ((f & 8) != 0) for (int i = 0; i < body.length; i++) body[i] ^= (byte) tag;
							n = new Node(f, tag, schema);
							n.items.addAll(parse(tag, body));
							next = q + (int) len;
						}
					}
				}
			}
			if (n != null) {
				if (raw < p) items.add(java.util.Arrays.copyOfRange(b, raw, p));
				items.add(n);
				p = next;
				raw = p;
			} else p++;
		}
		if (raw < b.length) items.add(java.util.Arrays.copyOfRange(b, raw, b.length));
		return items;
	}

	/** The session: record 1 of a QESession (its body parsed). */
	public static Node session(rptkit.core.Tslv.Record r1) {
		Node n = new Node(r1.flag, r1.tag(), r1.schema);
		n.items.addAll(parse(1, r1.body()));
		return n;
	}

	// ---- field access -------------------------------------------------------------------------------------

	/** A reader over a field run. */
	public static final class Cur {
		public final byte[] b;
		public int p;

		public Cur(byte[] b, int p) { this.b = b; this.p = p; }

		public int s32() { int v = QeTree.B.s32(b, p); p += 4; return v; }

		public int u8() { return b[p++] & 0xff; }

		public int u16() { int v = QeTree.B.u16(b, p); p += 2; return v; }

		/** A QE string: s32 byte count (with the NUL), the bytes; 0 is empty. */
		public String str() {
			int n = s32();
			if (n <= 0) return null;
			int end = p + n, e = end;
			while (e > p && b[e - 1] == 0) e--;
			String s = new String(b, p, e - p, StandardCharsets.UTF_8);
			p = end;
			return s;
		}

		public void skipStr() { int n = s32(); if (n > 0) p += n; }

		public boolean more() { return p < b.length; }
	}

	/** A QE string's bytes: null is a zero count with no bytes; otherwise the UTF-8 bytes and a NUL ("" is the NUL alone). */
	public static byte[] str(String s) {
		if (s == null) return new byte[4];
		byte[] t = s.getBytes(StandardCharsets.UTF_8);
		byte[] r = new byte[4 + t.length + 1];
		QeTree.B.put32(r, 0, t.length + 1);
		System.arraycopy(t, 0, r, 4, t.length);
		return r;
	}

	public static byte[] s32(int v) { byte[] r = new byte[4]; QeTree.B.put32(r, 0, v); return r; }

	/** Reads a record's items in sequence: fields across the field runs, and children in their places. */
	public static final class Seq {
		final List<Object> items;
		int i;
		byte[] cur;
		int p;

		public Seq(List<Object> items) { this.items = items; }

		private byte[] raw(int n) {
			while (cur == null || p >= cur.length) {
				if (i >= items.size() || !(items.get(i) instanceof byte[])) throw new IllegalStateException("fields expected");
				cur = (byte[]) items.get(i++);
				p = 0;
			}
			if (p + n > cur.length) throw new IllegalStateException("field crosses a record");
			byte[] r = java.util.Arrays.copyOfRange(cur, p, p + n);
			p += n;
			return r;
		}

		public int s32() { return QeTree.B.s32(raw(4), 0); }

		public int u8() { return raw(1)[0] & 0xff; }

		public byte[] bytes(int n) { return n == 0 ? new byte[0] : raw(n); }

		/** A str; null when its count is 0 (an empty one with its NUL is ""). */
		public String str() {
			int n = s32();
			if (n <= 0) return null;
			byte[] b = raw(n);
			int e = b.length;
			while (e > 0 && b[e - 1] == 0) e--;
			return new String(b, 0, e, StandardCharsets.UTF_8);
		}

		public Node node(int tag) {
			if (cur != null && p < cur.length) throw new IllegalStateException("record expected");
			if (i >= items.size() || !(items.get(i) instanceof Node) || ((Node) items.get(i)).tag != tag) throw new IllegalStateException("record " + tag + " expected");
			cur = null;
			return (Node) items.get(i++);
		}

		/** True when the next item is a child of that tag. */
		public boolean atNode(int tag) {
			if (cur != null && p < cur.length) return false;
			return i < items.size() && items.get(i) instanceof Node && ((Node) items.get(i)).tag == tag;
		}

		/** The fields left in the current run (or the next run when the current one is used up), up to the next child. */
		public byte[] rest() {
			if (cur != null && p < cur.length) { byte[] r = java.util.Arrays.copyOfRange(cur, p, cur.length); p = cur.length; return r; }
			if (i < items.size() && items.get(i) instanceof byte[]) { cur = (byte[]) items.get(i++); p = cur.length; return cur.clone(); }
			return new byte[0];
		}

		/** True when everything was read. */
		public boolean done() { return (cur == null || p >= cur.length) && i >= items.size(); }

		/** The items not read yet (the current run's rest first). */
		public List<Object> remaining() {
			List<Object> out = new ArrayList<>();
			if (cur != null && p < cur.length) out.add(java.util.Arrays.copyOfRange(cur, p, cur.length));
			for (int k = i; k < items.size(); k++) out.add(items.get(k));
			return out;
		}
	}

	/** Builds a record's items: fields are joined into runs, children placed between them. */
	public static final class Out {
		public final List<Object> items = new ArrayList<>();
		private final ByteArrayOutputStream run = new ByteArrayOutputStream();

		public Out bytes(byte[] b) { run.write(b, 0, b.length); return this; }

		public Out s32(int v) { return bytes(QeTree.s32(v)); }

		public Out str(String s) { return bytes(QeTree.str(s)); }

		public Out node(Node n) { flush(); items.add(n); return this; }

		public Out all(List<Object> its) {
			for (Object o : its) { if (o instanceof byte[]) bytes((byte[]) o); else node((Node) o); }
			return this;
		}

		private void flush() { if (run.size() > 0) { items.add(run.toByteArray()); run.reset(); } }

		public List<Object> done() { flush(); return items; }
	}

	public static String hex(byte[] b) {
		StringBuilder s = new StringBuilder();
		for (byte x : b) s.append(String.format("%02x", x & 0xff));
		return s.toString();
	}

	/** Big-endian access. */
	public static final class B {
		private B() {}

		public static int u8(byte[] b, int o) { return o < b.length ? b[o] & 0xff : 0; }

		public static int u16(byte[] b, int o) { return (u8(b, o) << 8) | u8(b, o + 1); }

		public static int s32(byte[] b, int o) { return (u16(b, o) << 16) | u16(b, o + 2); }

		public static void put32(byte[] b, int o, int v) { b[o] = (byte) (v >>> 24); b[o + 1] = (byte) (v >>> 16); b[o + 2] = (byte) (v >>> 8); b[o + 3] = (byte) v; }

		public static byte[] cat(byte[]... parts) {
			int n = 0;
			for (byte[] p : parts) n += p.length;
			byte[] r = new byte[n];
			int o = 0;
			for (byte[] p : parts) { System.arraycopy(p, 0, r, o, p.length); o += p.length; }
			return r;
		}
	}
}
