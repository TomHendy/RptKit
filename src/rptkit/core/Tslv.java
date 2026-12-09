package rptkit.core;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * TSLV records (type, schema, length, value), the framing of every decoded report stream, kept losslessly.
 *
 * Header: a flag byte, then
 *   bit 2 clear: the type is ((flag &amp; 3) &lt;&lt; 8) | byte 1;   bit 2 set: byte 1 is stored as is and a
 *   2-byte big-endian type follows;
 *   bit 5: a 2-byte big-endian schema word follows;
 *   bits 7-6: the size of the big-endian length field (0, 1, 2 or 4 bytes; no field = length 0);
 *   bit 3: the body is stored XOR (type &amp; 0xff);
 *   bit 4: no known meaning; kept.
 * (ref: Chunks/TslvReader.cs; checked on all 490 decoded streams of the corpus, which parse exactly to their
 * end.) A record keeps its flag byte, byte 1, type, schema and the stored body bytes, so it re-emits exactly.
 *
 * The flat record list is grouped into a tree: an opening record and the zero-length record that closes it
 * later at the same level (Contents 141..142 = a section, ReportInfo 0..1, ...). Which types pair is a table per
 * stream, learned from the corpus: for each type that only ever occurs with length 0, the opener is the largest
 * lower type whose count matches it in every stream and that keeps every stream properly nested. All TSLV streams of
 * the 68 corpus files and of 1,062 runtime-written files nest with these tables, and every zero-length record
 * outside QESession closes a group. Most pairs are T..T+1; DataSourceManager and
 * ReportParametersStream also have T..T+2 and T..T+3. Streams without a table use T..T+1. The tree is a view: the
 * records stay in order and re-emit as they were. Bodies that themselves frame as records with schema words are
 * shown as embedded records.
 */
public final class Tslv {
	private Tslv() {}

	public static final class Record {
		public int flag, b1, ext;
		public int schema = -1;
		/** The body as stored (masked when flag bit 3 is set). */
		public byte[] stored;
		/** Where the record started in the stream it was parsed from. */
		public int offset;

		public int tag() { return (flag & 4) != 0 ? ext : ((flag & 3) << 8) | b1; }
		public boolean masked() { return (flag & 8) != 0; }
		public int lengthSize() { int b = (flag >>> 6) & 3; return b == 3 ? 4 : b; }
		public int length() { return stored.length; }

		public byte[] body() {
			if (!masked()) return stored.clone();
			byte[] b = new byte[stored.length];
			int m = tag() & 0xff;
			for (int i = 0; i < b.length; i++) b[i] = (byte) (stored[i] ^ m);
			return b;
		}

		/** Replaces the body; widens the length field if the new body needs it. */
		public void setBody(byte[] body) {
			byte[] s = body.clone();
			if (masked()) { int m = tag() & 0xff; for (int i = 0; i < s.length; i++) s[i] ^= m; }
			stored = s;
			int need = s.length == 0 ? lengthSize() : s.length < 0x100 ? 1 : s.length < 0x10000 ? 2 : 4;
			if (need > lengthSize()) flag = (flag & 0x3f) | (need == 1 ? 0x40 : need == 2 ? 0x80 : 0xc0);
		}

		public int headerSize() { return 2 + ((flag & 4) != 0 ? 2 : 0) + ((flag & 0x20) != 0 ? 2 : 0) + lengthSize(); }

		public void write(ByteArrayOutputStream out) {
			out.write(flag);
			out.write(b1);
			if ((flag & 4) != 0) { out.write(ext >>> 8); out.write(ext); }
			if ((flag & 0x20) != 0) { out.write(schema >>> 8); out.write(schema); }
			int ls = lengthSize(), n = stored.length;
			for (int i = ls - 1; i >= 0; i--) out.write(n >>> (8 * i));
			out.write(stored, 0, stored.length);
		}

		public byte[] toBytes() { ByteArrayOutputStream o = new ByteArrayOutputStream(); write(o); return o.toByteArray(); }
	}

	/** Parses one record at off; null if its header or body does not fit before end. */
	public static Record parse(byte[] b, int off, int end) {
		if (off + 2 > end) return null;
		Record r = new Record();
		r.offset = off;
		r.flag = b[off] & 0xff;
		r.b1 = b[off + 1] & 0xff;
		int q = off + 2;
		if ((r.flag & 4) != 0) {
			if (q + 2 > end) return null;
			r.ext = (b[q] & 0xff) << 8 | (b[q + 1] & 0xff);
			q += 2;
		}
		if ((r.flag & 0x20) != 0) {
			if (q + 2 > end) return null;
			r.schema = (b[q] & 0xff) << 8 | (b[q + 1] & 0xff);
			q += 2;
		}
		int ls = r.lengthSize();
		if (q + ls > end) return null;
		long len = 0;
		for (int i = 0; i < ls; i++) len = len << 8 | (b[q + i] & 0xff);
		q += ls;
		if (len > end - q) return null;
		r.stored = Arrays.copyOfRange(b, q, q + (int) len);
		return r;
	}

	/** A parsed stream: the records in order, and whatever bytes at the end did not frame as a record. */
	public static final class Stream {
		public final List<Record> records = new ArrayList<>();
		public byte[] tail = new byte[0];

		public byte[] toBytes() {
			ByteArrayOutputStream o = new ByteArrayOutputStream();
			for (Record r : records) r.write(o);
			o.write(tail, 0, tail.length);
			return o.toByteArray();
		}

		public List<Node> tree() { return Tslv.tree(records); }

		public List<Node> tree(String streamBase) { return Tslv.tree(records, streamBase); }
	}

	public static Stream parseAll(byte[] b) { return parseAll(b, 0, b.length); }

	public static Stream parseAll(byte[] b, int off, int end) {
		Stream s = new Stream();
		int p = off;
		while (p < end) {
			Record r = parse(b, p, end);
			if (r == null) break;
			s.records.add(r);
			p += r.headerSize() + r.length();
		}
		s.tail = Arrays.copyOfRange(b, p, end);
		return s;
	}

	/** A group in the record tree: an opening record, its children and its closing record (null for a leaf). */
	public static final class Node {
		public Record open;
		public List<Node> children;
		public Record close;
	}

	private static Map<Integer, Integer> table(int... pairs) {
		Map<Integer, Integer> m = new HashMap<>();
		for (int i = 0; i < pairs.length; i += 2) m.put(pairs[i], pairs[i + 1]);
		return m;
	}

	private static Map<Integer, Integer> adjacent(int... openers) {
		Map<Integer, Integer> m = new HashMap<>();
		for (int o : openers) m.put(o, o + 1);
		return m;
	}

	/** Opener type -> closer type, per stream (the name up to its first space). */
	static final Map<String, Map<Integer, Integer>> PAIRS = new HashMap<>();
	static {
		PAIRS.put("Contents", adjacent(1, 3, 5, 67, 97, 100, 102, 111, 130, 132, 134, 136, 138, 141, 143, 145, 147, 149, 151, 153,
				159, 161, 163, 165, 167, 170, 172, 175, 180, 185, 192, 194, 196, 206, 210, 215, 219, 223, 229, 234, 257, 260, 264, 266,
				269, 271, 276, 278, 284, 294, 296, 319, 323, 362, 377, 379, 382, 390, 393, 395, 398,
				// seen only in runtime-written files
				177, 231, 287, 386, 388));
		Map<Integer, Integer> dsm = table(1, 2, 3, 4, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 21, 22, 24, 25, 26, 27, 28, 30, 31, 32, 33,
				34, 36, 37, 39, 40, 42, 44, 47, 45, 46, 48, 51, 55, 56, 61, 62, 80, 81, 82, 83, 84, 85, 86, 87, 110, 111, 117, 118, 126, 127,
				132, 133, 229, 230, 319, 320,
				88, 89, 231, 232); // the last two pairs seen only in runtime-written files
		PAIRS.put("DataSourceManager", dsm);
		PAIRS.put("ReportParametersStream", table(48, 51, 59, 60, 303, 304));
		PAIRS.put("AnalysisGridsStream", table(100, 101, 104, 105, 106, 107));
		PAIRS.put("ViewInformationStream", table(305, 306, 307, 308, 309, 310));
		PAIRS.put("ReportInfo", table(0, 1));
		PAIRS.put("QESession", table());
	}

	/** The tree with the pair table of a stream (its name up to the first space); T..T+1 when it has none. */
	public static List<Node> tree(List<Record> recs, String streamBase) {
		return tree(recs, PAIRS.get(streamBase));
	}

	public static List<Node> tree(List<Record> recs) { return tree(recs, (Map<Integer, Integer>) null); }

	public static List<Node> tree(List<Record> recs, Map<Integer, Integer> pairs) {
		Map<Integer, List<Integer>> zeroByTag = new HashMap<>(), byTag = new HashMap<>();
		for (int i = 0; i < recs.size(); i++) {
			Record r = recs.get(i);
			byTag.computeIfAbsent(r.tag(), k -> new ArrayList<>()).add(i);
			if (r.length() == 0) zeroByTag.computeIfAbsent(r.tag(), k -> new ArrayList<>()).add(i);
		}
		List<Node> out = new ArrayList<>();
		build(recs, 0, recs.size(), out, zeroByTag, byTag, pairs);
		return out;
	}

	private static void build(List<Record> recs, int from, int to, List<Node> out, Map<Integer, List<Integer>> zero, Map<Integer, List<Integer>> byTag,
			Map<Integer, Integer> pairs) {
		int i = from;
		while (i < to) {
			Node n = new Node();
			n.open = recs.get(i);
			int j = match(recs, i, to, zero, byTag, pairs);
			if (j < 0) { out.add(n); i++; continue; }
			n.children = new ArrayList<>();
			build(recs, i + 1, j, n.children, zero, byTag, pairs);
			n.close = recs.get(j);
			out.add(n);
			i = j + 1;
		}
	}

	/** The index of the zero-length record that closes record i before to, or -1. */
	private static int match(List<Record> recs, int i, int to, Map<Integer, List<Integer>> zero, Map<Integer, List<Integer>> byTag,
			Map<Integer, Integer> pairs) {
		int t = recs.get(i).tag();
		Integer closeTag = pairs == null ? Integer.valueOf(t + 1) : pairs.get(t);
		if (closeTag == null) return -1;
		List<Integer> closes = zero.get(closeTag);
		if (closes == null) return -1;
		int ci = lowerBound(closes, i + 1);
		if (ci >= closes.size() || closes.get(ci) >= to) return -1;
		List<Integer> opens = byTag.get(t);
		int oi = lowerBound(opens, i + 1);
		int depth = 0;
		while (ci < closes.size() && closes.get(ci) < to) {
			int c = closes.get(ci);
			while (oi < opens.size() && opens.get(oi) < c) { depth++; oi++; }
			if (depth == 0) return c;
			depth--;
			ci++;
		}
		return -1;
	}

	private static int lowerBound(List<Integer> l, int v) {
		int lo = 0, hi = l.size();
		while (lo < hi) { int m = (lo + hi) >>> 1; if (l.get(m) < v) lo = m + 1; else hi = m; }
		return lo;
	}

	/** The records framed inside a body, when the whole body frames as records that all carry a schema word. */
	public static List<Record> embedded(byte[] body) {
		if (body.length < 4) return null;
		Stream s = parseAll(body);
		if (s.tail.length != 0 || s.records.isEmpty()) return null;
		for (Record r : s.records) if (r.schema < 0) return null;
		return s.records;
	}
}
