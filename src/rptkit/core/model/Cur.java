package rptkit.core.model;

/** A cursor over a record body. Integers are big-endian unless named le. Reads past the end give 0 or "". */
public final class Cur {
	public final byte[] b;
	public int p;

	public Cur(byte[] b, int p) {
		this.b = b;
		this.p = p;
	}

	public boolean more() { return p < b.length; }

	public int left() { return b.length - p; }

	public int u8() { return p < b.length ? b[p++] & 0xff : (p++ * 0); }

	public boolean bool() { return u8() != 0; }

	public int u16() { return (u8() << 8) | u8(); }

	public int s16() { return (short) u16(); }

	public int u16le() { int lo = u8(); return lo | (u8() << 8); }

	public int s32() { return (u16() << 16) | u16(); }

	public long u32() { return s32() & 0xffffffffL; }

	public double f64() {
		long hi = u32(), lo = u32();
		return Double.longBitsToDouble((hi << 32) | lo);
	}

	public Cur skip(int n) { p += n; return this; }

	/** A string: 4-byte length including the NUL, then the bytes. Length 0 gives null. */
	public String str() {
		int n = s32();
		if (n <= 0) return n == 0 ? null : "";
		if (p + n > b.length) { p = b.length; return ""; }
		String s = Rec.text(b, p, n);
		p += n;
		return s;
	}

	/** A string or "" for absent. */
	public String s() {
		String s = str();
		return s == null ? "" : s;
	}

	public byte[] bytes(int n) {
		byte[] r = new byte[Math.max(0, Math.min(n, b.length - p))];
		System.arraycopy(b, p, r, 0, r.length);
		p += n;
		return r;
	}

	/** Whether a string can be read here (a sane length that fits and ends in NUL). */
	public boolean strAhead() {
		if (p + 4 > b.length) return false;
		int n = ((b[p] & 0xff) << 24) | ((b[p + 1] & 0xff) << 16) | ((b[p + 2] & 0xff) << 8) | (b[p + 3] & 0xff);
		return n >= 1 && p + 4 + n <= b.length && b[p + 4 + n - 1] == 0;
	}
}
