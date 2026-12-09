package rptkit.core;

import java.io.ByteArrayOutputStream;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/** zlib (RFC 1950) inflate and deflate through java.util.zip. */
public final class Zlib {
	private Zlib() {}

	/** An inflated zlib stream and how many input bytes it took (header to Adler-32 inclusive). */
	public static final class Inflated {
		public final byte[] data;
		public final int consumed;
		Inflated(byte[] data, int consumed) { this.data = data; this.consumed = consumed; }
	}

	/** Inflates one complete zlib stream that starts at off; null if the bytes are not one. */
	public static Inflated inflate(byte[] in, int off, int len) {
		if (len < 2 || (in[off] & 0x0f) != 8 || (((in[off] & 0xff) << 8 | (in[off + 1] & 0xff)) % 31) != 0) return null;
		Inflater inf = new Inflater();
		try {
			inf.setInput(in, off, len);
			ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(64, len * 4));
			byte[] buf = new byte[65536];
			while (!inf.finished()) {
				int n = inf.inflate(buf);
				if (n == 0 && (inf.needsInput() || inf.needsDictionary())) return null;
				out.write(buf, 0, n);
			}
			return new Inflated(out.toByteArray(), len - inf.getRemaining());
		} catch (DataFormatException e) {
			return null;
		} finally {
			inf.end();
		}
	}

	public static byte[] deflate(byte[] data, int level) {
		Deflater d = new Deflater(level);
		try {
			d.setInput(data);
			d.finish();
			ByteArrayOutputStream out = new ByteArrayOutputStream(data.length / 2 + 64);
			byte[] buf = new byte[65536];
			while (!d.finished()) out.write(buf, 0, d.deflate(buf));
			return out.toByteArray();
		} finally {
			d.end();
		}
	}

	/**
	 * A level that matches the compression class named in a zlib header (FLG bits 7-6: 0 fastest, 1 fast, 2 default,
	 * 3 best): 1, 3, 6 or 9. The designer's streams say 1 (it uses level 3), the runtime's 2 (level 6).
	 */
	public static int headerLevel(byte[] zlib) {
		if (zlib == null || zlib.length < 2) return 6;
		switch ((zlib[1] & 0xff) >>> 6) { case 0: return 1; case 1: return 3; case 3: return 9; default: return 6; }
	}

	/** Levels tried, in order, when looking for the one that reproduces given compressed bytes. */
	static final int[] LEVELS = {3, 6, 2, 1, 4, 5, 7, 8, 9, 0};

	/** The zlib level that reproduces compressed exactly from data, or -1. */
	public static int findLevel(byte[] data, byte[] compressed) {
		for (int lv : LEVELS) if (java.util.Arrays.equals(deflate(data, lv), compressed)) return lv;
		return -1;
	}
}
