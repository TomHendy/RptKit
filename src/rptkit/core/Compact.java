package rptkit.core;

/**
 * A position or size in the compact form of placements: a u16 below 0x8000, otherwise a u32 with its top bit set.
 *
 * A cross-tab keeps its corner (184 [16..19]), each level's size and box (203 [4..11]) and each cell's box and size
 * (214 [8..15]) this way (oracle saves: Top 32000 is 7d00; 33000 is 800080e8; 70000 is 80011170), so whatever
 * follows moves by two bytes for each value of 0x8000 or more.
 */
public final class Compact {
	private Compact() {}

	/** The size of the value at o: 2 or 4. */
	public static int size(byte[] b, int o) {
		return o < b.length && (b[o] & 0x80) != 0 ? 4 : 2;
	}

	/** The value at o. */
	public static int get(byte[] b, int o) {
		if (o + 2 > b.length) return 0;
		int v = ((b[o] & 0xff) << 8) | (b[o + 1] & 0xff);
		if ((v & 0x8000) == 0) return v;
		int lo = o + 4 <= b.length ? ((b[o + 2] & 0xff) << 8) | (b[o + 3] & 0xff) : 0;
		return ((v & 0x7fff) << 16) | lo;
	}

	/** Where the i-th of the values from o starts. */
	public static int at(byte[] b, int o, int i) {
		for (int k = 0; k < i; k++) o += size(b, o);
		return o;
	}

	/** The bytes the n values from o take beyond two each. */
	public static int extra(byte[] b, int o, int n) {
		return at(b, o, n) - o - 2 * n;
	}

	/** The value's bytes. */
	public static byte[] enc(int v) {
		if (v >= 0 && v < 0x8000) return new byte[] {(byte) (v >> 8), (byte) v};
		return new byte[] {(byte) ((v >>> 24) | 0x80), (byte) (v >> 16), (byte) (v >> 8), (byte) v};
	}

	/** A copy of b with the i-th of the values from o set to v (b grows or shrinks by two bytes as the form needs). */
	public static byte[] set(byte[] b, int o, int i, int v) {
		int p = at(b, o, i), n = size(b, p);
		byte[] x = enc(v);
		byte[] out = new byte[b.length - n + x.length];
		System.arraycopy(b, 0, out, 0, p);
		System.arraycopy(x, 0, out, p, x.length);
		System.arraycopy(b, p + n, out, p + x.length, b.length - p - n);
		return out;
	}

	/**
	 * A copy of b for reading at fixed offsets: the n values from o take two bytes each (one of 0x8000 or more reads
	 * as 0x7fff).
	 */
	public static byte[] narrow(byte[] b, int o, int n) {
		if (o >= b.length || extra(b, o, n) == 0) return b;
		byte[] out = b;
		for (int i = 0; i < n; i++) {
			int p = o + 2 * i;
			if (p >= out.length || size(out, p) == 2) continue;
			out = set(out, o, i, 0x7fff);
		}
		return out;
	}
}
