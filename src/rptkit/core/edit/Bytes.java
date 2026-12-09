package rptkit.core.edit;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Big-endian field access on record bodies, including the length-prefixed strings ("str": s32 length counting the NUL). */
public final class Bytes {
	private Bytes() {}

	public static int u8(byte[] b, int o) { return o < b.length ? b[o] & 0xff : 0; }
	public static int u16(byte[] b, int o) { return (u8(b, o) << 8) | u8(b, o + 1); }
	public static int s32(byte[] b, int o) { return (u16(b, o) << 16) | u16(b, o + 2); }

	public static void put8(byte[] b, int o, int v) { b[o] = (byte) v; }
	public static void put16(byte[] b, int o, int v) { b[o] = (byte) (v >>> 8); b[o + 1] = (byte) v; }
	public static void put32(byte[] b, int o, int v) { put16(b, o, v >>> 16); put16(b, o + 2, v); }

	/** The length in bytes of the str at o (4 + its length). */
	public static int strSize(byte[] b, int o) { int n = s32(b, o); return 4 + Math.max(0, n); }

	public static String str(byte[] b, int o) {
		int n = s32(b, o);
		if (n <= 0) return n == 0 ? null : "";
		int end = o + 4 + n;
		while (end > o + 4 && b[end - 1] == 0) end--;
		return new String(b, o + 4, end - o - 4, StandardCharsets.UTF_8);
	}

	/** A str: s32 length counting the NUL, the UTF-8 bytes, NUL; null gives length 0. */
	public static byte[] str(String s) {
		if (s == null) return new byte[] {0, 0, 0, 0};
		byte[] t = s.getBytes(StandardCharsets.UTF_8);
		byte[] r = new byte[4 + t.length + 1];
		put32(r, 0, t.length + 1);
		System.arraycopy(t, 0, r, 4, t.length);
		return r;
	}

	/** b with the bytes at [o, o+n) replaced by x. */
	public static byte[] splice(byte[] b, int o, int n, byte[] x) {
		byte[] r = new byte[b.length - n + x.length];
		System.arraycopy(b, 0, r, 0, o);
		System.arraycopy(x, 0, r, o, x.length);
		System.arraycopy(b, o + n, r, o + x.length, b.length - o - n);
		return r;
	}

	/** b with the str at o replaced. */
	public static byte[] setStr(byte[] b, int o, String s) { return splice(b, o, strSize(b, o), str(s)); }

	public static byte[] cat(byte[]... parts) {
		ByteArrayOutputStream o = new ByteArrayOutputStream();
		for (byte[] p : parts) o.write(p, 0, p.length);
		return o.toByteArray();
	}

	public static byte[] copy(byte[] b) { return Arrays.copyOf(b, b.length); }
}
