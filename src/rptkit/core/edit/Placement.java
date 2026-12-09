package rptkit.core.edit;

/**
 * Record 190, an object's placement: left, then top, each a u16 below 0x8000 and otherwise a u32 with its top bit set
 * (the oracle's saves: Top 32768 is 0000 80008000, Top 40000 0000 80009c40, Left 70000 80011170 0000).
 */
final class Placement {
	private Placement() {}

	/** The largest placement value the form holds. */
	static final int MAX = 0x7fffffff;

	/** {left, top} of a 190 body. */
	static int[] read(byte[] b) {
		int[] at = {0};
		int left = value(b, at), top = value(b, at);
		return new int[] {left, top};
	}

	private static int value(byte[] b, int[] at) {
		if (at[0] + 2 > b.length) return 0;
		int v = Bytes.u16(b, at[0]);
		at[0] += 2;
		if ((v & 0x8000) == 0) return v;
		int lo = at[0] + 2 <= b.length ? Bytes.u16(b, at[0]) : 0;
		at[0] += 2;
		return ((v & 0x7fff) << 16) | lo;
	}

	/** The 190 body of a placement. */
	static byte[] write(int left, int top) {
		return Bytes.cat(enc(left), enc(top));
	}

	private static byte[] enc(int v) {
		if (v >= 0 && v < 0x8000) return new byte[] {(byte) (v >> 8), (byte) v};
		return new byte[] {(byte) ((v >>> 24) | 0x80), (byte) (v >> 16), (byte) (v >> 8), (byte) v};
	}

	/** Sets left and/or top (null keeps) of a 190 record. */
	static void set(rptkit.core.Tslv.Record r, Integer left, Integer top) {
		int[] lt = read(r.body());
		r.setBody(write(left != null ? left : lt[0], top != null ? top : lt[1]));
	}

	/** {end section, right, bottom, extend} of a 169 own. */
	static int[] lineEnd(byte[] b) {
		int[] at = {2};
		int right = value(b, at), bottom = value(b, at);
		int ext = at[0] + 1 < b.length ? b[at[0] + 1] & 0xff : 0;
		return new int[] {Bytes.u16(b, 0), right, bottom, ext};
	}

	/** A 169 own with end section, right, bottom and extend changed (null keeps); its other bytes are kept. */
	static byte[] lineEnd(byte[] b, Integer section, Integer right, Integer bottom, Integer extend) {
		int[] at = {2};
		value(b, at);
		value(b, at);
		int[] v = lineEnd(b);
		byte[] rest = java.util.Arrays.copyOfRange(b, Math.min(at[0], b.length), b.length);
		if (extend != null && rest.length >= 2) rest[1] = (byte) (int) extend;
		int sec = section != null ? section : v[0];
		return Bytes.cat(new byte[] {(byte) (sec >> 8), (byte) sec}, enc(right != null ? right : v[1]), enc(bottom != null ? bottom : v[2]), rest);
	}
}
