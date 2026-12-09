package rptkit.core;

import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;

/**
 * The saved-data streams FormulaRecordsStream, SavedRecordsStream and MemoValuesStream: batches of zlib under the main
 * key, back to back from offset 0, each encrypted from its own IV. The IV is not stored: it is four u32 words,
 * little-endian, that describe the batch (learned with the runtime as a black box, then checked on every such stream
 * of the corpus):
 * <ul>
 * <li>a batch of records or formula values: (capacity, rows in the batch, row size, batch number in its section). The
 * first section of a stream has capacity 1000 (a batch holds at most 1,000 rows); a second section of short rows (12,
 * 24 or 36 bytes) has capacity floor(10240 / row size): (853, 1, 12, 0), (426, 1, 24, 0), (284, 284, 36, 0). The
 * plaintext of a records or formula batch starts u16 kind (2 records, 5 formula values), u32 rows, u32 row size,
 * u32 capacity.</li>
 * <li>the memo values: (n, 12n, 12, 0) for every segment, n the number of values; the plaintext is each value as u32
 * byte length and UTF-16LE text with its terminating 00 00.</li>
 * </ul>
 * TotallerStream follows another rule that is not known: its keystream is one constant (KS0 begins 23 90) in every
 * file, and no IV of these forms gives it. It stays sealed.
 * <p>
 * The batches are indexed by DataSourceManager: its record 45 embeds records 109 (schema 0800, masked) that give each
 * batch's rows, a size, offset and length, one run per stream. Their (rows, size) pairs are tried first, so a batch is
 * usually found in a few hundred AES blocks; the wider search is the fallback. {@link #fixIndex} keeps the index in
 * step when a batch's compressed size changes.
 */
public final class SavedCodec {
	private SavedCodec() {}

	static final ThreadLocal<Cipher> ECB = ThreadLocal.withInitial(() -> {
		try {
			Cipher c = Cipher.getInstance("AES/ECB/NoPadding");
			c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(Crypto.rev32(Crypto.MAIN), "AES"));
			return c;
		} catch (GeneralSecurityException e) {
			throw new IllegalStateException(e);
		}
	});

	/** True for the streams this codec decodes. */
	public static boolean handles(String base) {
		return base.equals("FormulaRecordsStream") || base.equals("SavedRecordsStream") || base.equals("MemoValuesStream");
	}

	/** The IV of a batch: four u32 words, little-endian. */
	public static byte[] iv(long a, long b, long c, long d) {
		byte[] iv = new byte[16];
		long[] w = {a, b, c, d};
		for (int k = 0; k < 4; k++) for (int i = 0; i < 4; i++) iv[4 * k + i] = (byte) (w[k] >>> (8 * i));
		return iv;
	}

	/** The four words of an IV. */
	public static long[] words(byte[] iv) {
		long[] w = new long[4];
		for (int k = 0; k < 4; k++) for (int i = 0; i < 4; i++) w[k] |= (long) (iv[4 * k + i] & 0xff) << (8 * i);
		return w;
	}

	/** One batch found: its IV, its zlib bytes and plaintext. */
	public static final class Batch {
		public byte[] iv;
		public Zlib.Inflated inflated;
		public byte[] zlib;
	}

	/** Splits a stream into batches from offset 0. Stops at the first place no IV fits; the rest is the caller's tail. */
	public static List<Batch> split(String base, byte[] b) { return split(base, b, List.of()); }

	/** As {@link #split(String, byte[])}, trying first the IVs that the index's (rows, size) pairs give (DataSourceManager). */
	public static List<Batch> split(String base, byte[] b, List<long[]> hints) {
		List<Batch> out = new ArrayList<>();
		int pos = 0;
		long[] prev = null;
		while (pos < b.length - 2) {
			Batch bt = find(base, b, pos, prev, hints);
			if (bt == null) break;
			out.add(bt);
			pos += bt.zlib.length;
			prev = words(bt.iv);
		}
		return out;
	}

	/** A batch at pos: the IV forms in order of likelihood. */
	static Batch find(String base, byte[] b, int pos, long[] prev, List<long[]> hints) {
		boolean memo = base.equals("MemoValuesStream");
		Search s = new Search(b, pos);
		for (long[] h : hints) {
			long rows = h[0], size = h[1];
			if (rows <= 0 || rows > 0xFFFFFFFFL || size < 0 || size > 0xFFFFFFFFL) continue;
			if (memo && s.add(rows, 12 * rows, 12, 0)) return s.hit;
			for (long k = 0; k < 64; k++) if (s.add(1000, rows, size, k)) return s.hit;
			if (size > 0 && size <= 10240) for (long k = 0; k < 4; k++) if (s.add(10240 / size, rows, size, k)) return s.hit;
		}
		if (s.flush()) return s.hit;
		if (prev != null) {
			if (memo && s.add(prev[0], prev[1], prev[2], prev[3])) return s.hit;
			for (long r = 1; r <= prev[0]; r++) if (s.add(prev[0], r, prev[2], prev[3] + 1)) return s.hit;
			if (s.flush()) return s.hit;
		}
		if (memo) {
			for (long n = 1; n <= 2_000_000; n++) if (s.add(n, 12 * n, 12, 0)) return s.hit;
			if (s.flush()) return s.hit;
		}
		for (long size = 0; size < 20_000; size++)
			for (long r = 1; r <= 1000; r++) if (s.add(1000, r, size, 0)) return s.hit;
		if (s.flush()) return s.hit;
		for (long size = 1; size <= 4096; size++) {
			long cap = 10240 / size;
			for (long r = 1; r <= cap; r++) for (long k = 0; k < 2; k++) if (s.add(cap, r, size, k)) return s.hit;
		}
		if (s.flush()) return s.hit;
		return null;
	}

	/** Candidate IVs encrypted in blocks of 4096, filtered on the zlib header the keystream must give, then inflated. */
	static final class Search {
		final byte[] b;
		final int pos;
		final byte[] in = new byte[16 * 4096], out = new byte[16 * 4096];
		final long[][] ids = new long[4096][];
		int n;
		Batch hit;

		Search(byte[] b, int pos) { this.b = b; this.pos = pos; }

		boolean add(long a, long bb, long c, long d) {
			int o = 16 * n;
			long[] w = {a, bb, c, d};
			for (int k = 0; k < 4; k++) {
				in[o + 4 * k] = (byte) (w[k] >>> 24);
				in[o + 4 * k + 1] = (byte) (w[k] >>> 16);
				in[o + 4 * k + 2] = (byte) (w[k] >>> 8);
				in[o + 4 * k + 3] = (byte) w[k];
			}
			ids[n++] = w;
			return n == ids.length && flush();
		}

		boolean flush() {
			if (n == 0) return false;
			int m = n;
			n = 0;
			try {
				ECB.get().doFinal(in, 0, 16 * m, out, 0);
			} catch (GeneralSecurityException e) {
				throw new IllegalStateException(e);
			}
			int c0 = b[pos] & 0xff, c1 = b[pos + 1] & 0xff;
			for (int i = 0; i < m; i++) {
				// the keystream is rev32 of the block: its byte 0 is the block's byte 3
				if ((c0 ^ (out[16 * i + 3] & 0xff)) != 0x78) continue;
				int flg = c1 ^ (out[16 * i + 2] & 0xff);
				if (((0x78 << 8 | flg) % 31) != 0 || (flg & 0x20) != 0) continue;
				byte[] iv = iv(ids[i][0], ids[i][1], ids[i][2], ids[i][3]);
				byte[] pt = Report.MAIN.decrypt(iv, b, pos, b.length - pos);
				Zlib.Inflated inf = Zlib.inflate(pt, 0, pt.length);
				if (inf == null) continue;
				Batch bt = new Batch();
				bt.iv = iv;
				bt.inflated = inf;
				bt.zlib = Arrays.copyOf(pt, inf.consumed);
				hit = bt;
				return true;
			}
			return false;
		}
	}

	// ------------------------------------------------------------------------------------------ the index in DataSourceManager

	/** A record 109 inside a record 45's body: where it sits and its fields. */
	public static final class Desc {
		public int at; // offset of the record in the 45 body
		public boolean masked;
		public long rows, size, offset, length;
		public int count;
	}

	/** The batch descriptors (records 109, schema 0800) embedded in a record 45 body, in order. */
	public static List<Desc> descriptors(byte[] body) {
		List<Desc> out = new ArrayList<>();
		int i = 0;
		while (i + 8 <= body.length) {
			int fl = body[i] & 0xff;
			if ((fl == 0xf0 || fl == 0xf8) && (body[i + 1] & 0xff) == 0x6d && body[i + 2] == 0x08 && body[i + 3] == 0) {
				int len = Report.be32(body, i + 4);
				if (len >= 18 && i + 8 + len <= body.length) {
					byte[] d = Arrays.copyOfRange(body, i + 8, i + 8 + len);
					if (fl == 0xf8) for (int k = 0; k < d.length; k++) d[k] ^= 0x6d;
					Desc x = new Desc();
					x.at = i;
					x.masked = fl == 0xf8;
					x.rows = Report.be32(d, 0) & 0xFFFFFFFFL;
					x.size = Report.be32(d, 4) & 0xFFFFFFFFL;
					x.offset = Report.be32(d, 8) & 0xFFFFFFFFL;
					x.length = Report.be32(d, 12) & 0xFFFFFFFFL;
					x.count = (d[16] & 0xff) << 8 | (d[17] & 0xff);
					out.add(x);
					i += 8 + len;
					continue;
				}
			}
			i++;
		}
		return out;
	}

	/**
	 * Rewrites the offsets and lengths of the descriptors of one stream's run after its batches were encoded again.
	 * oldLayout: the old (offset, length) of each batch, in order; newLayout the new ones; shape: each batch's (rows,
	 * row size) from its IV, or null. A run is the descriptors that tile the old layout exactly, in order, with the
	 * batches' shape when given (so that two streams of one storage with the same layout cannot be mistaken: none was
	 * seen in 5,106 files). Returns the new body, or null when no run matches or nothing changed; two runs that match
	 * alike are an error.
	 */
	public static byte[] fixIndex(byte[] body, long[][] oldLayout, long[][] newLayout) { return fixIndex(body, oldLayout, newLayout, null); }

	public static byte[] fixIndex(byte[] body, long[][] oldLayout, long[][] newLayout, long[][] shape) {
		List<Desc> ds = descriptors(body);
		int start = run(ds, oldLayout, shape);
		if (start == -2) throw new IllegalStateException("saved data index: two runs of descriptors match one stream's batches");
		if (start < 0 && shape != null) start = run(ds, oldLayout, null);
		if (start == -2) throw new IllegalStateException("saved data index: two runs of descriptors match one stream's batches");
		if (start < 0) return null;
		byte[] nb = body.clone();
		boolean changed = false;
		for (int k = 0; k < oldLayout.length; k++) {
			Desc d = ds.get(start + k);
			if (d.offset == newLayout[k][0] && d.length == newLayout[k][1]) continue;
			int o = d.at + 8 + 8;
			int m = d.masked ? 0x6d : 0;
			for (int j = 0; j < 4; j++) {
				nb[o + j] = (byte) ((newLayout[k][0] >>> (24 - 8 * j)) ^ m);
				nb[o + 4 + j] = (byte) ((newLayout[k][1] >>> (24 - 8 * j)) ^ m);
			}
			changed = true;
		}
		return changed ? nb : null;
	}

	/** Where the one run of descriptors matching the layout (and shape) starts; -1 none, -2 more than one. */
	private static int run(List<Desc> ds, long[][] layout, long[][] shape) {
		int found = -1;
		for (int start = 0; start + layout.length <= ds.size(); start++) {
			boolean match = true;
			for (int k = 0; k < layout.length && match; k++) {
				Desc d = ds.get(start + k);
				match = d.offset == layout[k][0] && d.length == layout[k][1];
				if (match && shape != null) match = d.rows == shape[k][0] && d.size == shape[k][1];
			}
			if (!match) continue;
			if (found >= 0) return -2;
			found = start;
		}
		return found;
	}
}
