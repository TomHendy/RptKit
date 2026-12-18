package rptkit.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * A .rpt file decoded stream by stream, and encoded back.
 *
 * Stream kinds (checked on the 68-file corpus and on 1,062 runtime-written files):
 *   salted      Contents, DataSourceManager, ReportParametersStream, AnalysisGridsStream, ViewInformationStream,
 *               DynamicGraphicIndexStream (detected by structure, not by name):
 *               a TSLV header record of type 0xFFFF with a 24-byte body (u16 isEncrypted, u16 version,
 *               u16 useFixedKey, IV[16], u16), then zlib, encrypted with the main key and that IV when
 *               isEncrypted is not 0. The designer stores the record masked (flag fc, schema word), the runtime
 *               plain (d4, or f4 with a schema word).
 *   qesession   QESession: "QENG", u32 LE 1, u16 BE payload offset (0x26), u32 BE 3, u32 BE inflated size,
 *               u16 u16, IV[16], then zlib encrypted with the QE key.
 *   chart       CHART: zlib encrypted with the main key and the IV of the Contents stream in its storage.
 *   prompts     PromptManager: one or more zlib streams back to back, each encrypted on its own with the main key
 *               and IV 0^16. The Contents beside it indexes the segments (record 365: four u32 offset/length
 *               pairs), and encode keeps that index in step.
 *   blob        FlashObject, zlibBLOB, DynamicGraphicValueStream (pictures, Flash data): like PromptManager, zlib
 *               segments back to back, each encrypted from IV 0^16 with the main key (DynamicGraphicValueStream holds
 *               one per picture, indexed by the DynamicGraphicIndexStream beside it: record 125 ends with the
 *               picture's u32 inflated size, offset, length; encode keeps it in step). A stream of a name not listed
 *               here that decodes this way end to end is a blob too.
 *   saved       FormulaRecordsStream, SavedRecordsStream, MemoValuesStream: batches of encrypted zlib, each from an IV
 *               that describes the batch (SavedCodec)
 *   sealed      TotallerStream (and a saved-data stream whose batch IV is not found): encrypted zlib whose
 *               IV is not stored in the file. Kept byte for byte.
 *   tslv        ReportInfo: plain TSLV records.
 *   plain       everything else (SummaryInformation, ConstantRecordsStream, OLE Embedding streams): not encrypted
 *               by Crystal; kept as is.
 */
public final class Report {
	public final Cfb cfb;
	public final List<Part> parts = new ArrayList<>();

	/**
	 * One zlib stream inside a stream, with the key/IV that encrypt it.
	 *
	 * To change the content, either replace (or change) {@link #plain}, or change {@link #records} and set
	 * {@link #edited}. A changed plaintext wins over the records. {@link Report#encode} then compresses the new
	 * plaintext and keeps the stream's cross-references (the PromptManager index) in step.
	 */
	public static final class Segment {
		public byte[] iv; // null = not encrypted
		public byte[] zlib; // the compressed bytes as stored
		public byte[] plain; // inflated
		byte[] orig; // the plaintext as decoded (or as last encoded): what zlib holds
		public byte[] after = new byte[0]; // decrypted bytes after the zlib stream's end, within the same encryption
		public Tslv.Stream records; // when the plaintext frames as TSLV records exactly
		public int level = -2; // the zlib level that reproduces zlib from orig (-1 none, -2 not looked for)
		public boolean edited; // the records were changed on purpose (by a cross-stream fix-up or an edit)

		public int level() { if (level == -2) level = Zlib.findLevel(orig, zlib); return level; }

		/** True when the plaintext (not the records) was changed since it was decoded. */
		public boolean plainChanged() { return !Arrays.equals(plain, orig); }
	}

	public static final class Part {
		public Cfb.Entry entry;
		public String kind;
		public byte[] raw;
		public Tslv.Record header; // salted
		public byte[] qeHead; // qesession: the bytes before the IV
		public final List<Segment> segments = new ArrayList<>();
		public byte[] rawTail = new byte[0]; // stored bytes after the last segment that decode as none (prompts)
		public String note;

		public String path() { return entry.path; }
		public String base() { String n = entry.name; int sp = n.indexOf(' '); return sp < 0 ? n : n.substring(0, sp); }
		public String storage() { int k = entry.path.lastIndexOf('/'); return k < 0 ? "" : entry.path.substring(0, k); }
		public boolean decoded() { return !segments.isEmpty(); }

		/** The salted header's body, unmasked. */
		public byte[] headerBody() { return header.body(); }
	}

	public Report(Cfb cfb) {
		this.cfb = cfb;
		for (Cfb.Entry e : cfb.streams()) {
			Part p = new Part();
			p.entry = e;
			p.raw = e.data;
			parts.add(p);
		}
		decodeAll();
	}

	public static Report read(Path p) throws IOException { return new Report(Cfb.read(p)); }

	/** A part for a stream added to the container since it was read, decoded as the streams read were (a CHART after its storage's Contents). */
	public Part addPart(Cfb.Entry e) {
		Part p = new Part();
		p.entry = e;
		p.raw = e.data;
		parts.add(p);
		decode(p);
		return p;
	}

	// ---------------------------------------------------------------------------------------------- decoding

	static final Crypto MAIN = new Crypto(Crypto.MAIN), QE = new Crypto(Crypto.QE);

	private void decodeAll() {
		// the saved data after its storage's DataSourceManager (its index gives the batches' IVs), CHART after Contents
		for (Part p : parts) if (!p.base().equals("CHART") && !SavedCodec.handles(p.base())) decode(p);
		for (Part p : parts) if (SavedCodec.handles(p.base())) decode(p);
		for (Part p : parts) if (p.base().equals("CHART")) decode(p);
	}

	/** The (rows, size) of each batch DataSourceManager indexes in a storage, already decoded; empty when there is none. */
	private List<long[]> savedHints(String storage) {
		List<long[]> out = new ArrayList<>();
		for (Part q : parts) {
			if (!q.base().equals("DataSourceManager") || !q.storage().equals(storage) || q.segments.isEmpty() || q.segments.get(0).records == null) continue;
			for (Tslv.Record r : q.segments.get(0).records.records) {
				if (r.tag() != 45 || r.length() == 0) continue;
				for (SavedCodec.Desc d : SavedCodec.descriptors(r.body())) out.add(new long[] {d.rows, d.size});
			}
		}
		return out;
	}

	public Part part(String path) {
		for (Part p : parts) if (p.path().equals(path)) return p;
		return null;
	}

	/** The IV of the Contents stream in a storage, or null. */
	public byte[] contentsIv(String storage) {
		Part c = part(storage.isEmpty() ? "Contents" : storage + "/Contents");
		if (c == null || !"salted".equals(c.kind) || c.segments.isEmpty()) return null;
		return c.segments.get(0).iv;
	}

	private void decode(Part p) {
		byte[] b = p.raw;
		String base = p.base();
		try {
			Tslv.Record h = b.length >= 8 ? Tslv.parse(b, 0, b.length) : null;
			if (h != null && h.tag() == 0xFFFF && h.length() == 24) {
				p.kind = "salted";
				p.header = h;
				byte[] body = h.body();
				int start = h.headerSize() + 24;
				boolean enc = (body[0] | body[1]) != 0;
				Segment s = segment(enc ? MAIN : null, enc ? Arrays.copyOfRange(body, 6, 22) : null, b, start, b.length, true);
				if (s == null) throw new IOException("does not inflate");
				p.segments.add(s);
			} else if (b.length >= 38 && b[0] == 'Q' && b[1] == 'E' && b[2] == 'N' && b[3] == 'G') {
				p.kind = "qesession";
				int pay = (b[8] & 0xff) << 8 | (b[9] & 0xff);
				if (pay < 16 + 10 || pay > b.length) throw new IOException("bad QENG payload offset " + pay);
				p.qeHead = Arrays.copyOf(b, pay - 16);
				Segment s = segment(QE, Arrays.copyOfRange(b, pay - 16, pay), b, pay, b.length, true);
				if (s == null) throw new IOException("does not inflate");
				p.segments.add(s);
			} else if (base.equals("CHART")) {
				p.kind = "chart";
				byte[] iv = contentsIv(p.storage());
				Segment s = iv == null ? null : segment(MAIN, iv, b, 0, b.length, false); // a TIFFGRAPH chart template, not TSLV
				if (s == null) throw new IOException("does not inflate under its Contents IV");
				p.segments.add(s);
			} else if (base.equals("PromptManager")) {
				p.kind = "prompts";
				if (!zeroIvSegments(p)) throw new IOException("does not inflate under IV 0");
			} else if (ZERO_IV_BLOBS.contains(base)) {
				p.kind = "blob";
				if (!zeroIvSegments(p)) throw new IOException("does not inflate under IV 0");
			} else if (SavedCodec.handles(base) && savedSegments(p)) {
				p.kind = "saved";
			} else if (base.equals("TotallerStream") || SavedCodec.handles(base)) {
				p.kind = "sealed";
				p.note = base.equals("TotallerStream") ? "encrypted from an IV whose rule is not known; kept as stored"
						: "no batch IV found; kept as stored";
			} else if (base.equals("ReportInfo")) {
				Tslv.Stream st = Tslv.parseAll(b);
				p.kind = st.tail.length == 0 ? "tslv" : "plain";
				if (st.tail.length == 0) {
					Segment s = new Segment();
					s.plain = b;
					s.orig = b.clone();
					s.records = st;
					p.segments.add(s);
				}
			} else {
				p.kind = "plain";
				// a stream of a name not met yet that is made of IV-0 segments end to end is a blob too
				if (probeBlob(p)) { p.kind = "blob"; p.note = "unknown stream name; decodes as IV-0 zlib segments"; }
			}
		} catch (IOException | RuntimeException ex) {
			p.segments.clear();
			p.note = "not decoded: " + ex.getMessage();
			p.kind = "undecoded-" + (p.kind == null ? "unknown" : p.kind);
		}
	}

	/**
	 * The batches of a saved-data stream (see {@link SavedCodec}): segments back to back from offset 0, each from its own
	 * IV. Bytes after the last batch found are kept as {@link Part#rawTail}.
	 */
	private boolean savedSegments(Part p) {
		byte[] b = p.raw;
		List<SavedCodec.Batch> bs = SavedCodec.split(p.base(), b, savedHints(p.storage()));
		if (bs.isEmpty()) return false;
		int pos = 0;
		for (SavedCodec.Batch bt : bs) {
			Segment s = new Segment();
			s.iv = bt.iv;
			s.zlib = bt.zlib;
			s.plain = bt.inflated.data;
			s.orig = s.plain.clone();
			p.segments.add(s);
			pos += bt.zlib.length;
		}
		p.rawTail = Arrays.copyOfRange(b, pos, b.length);
		return true;
	}

	/** Streams made of zlib segments under the main key and IV 0 that hold pictures or Flash data (not TSLV). */
	static final java.util.Set<String> ZERO_IV_BLOBS = new java.util.HashSet<>(Arrays.asList("FlashObject", "zlibBLOB", "DynamicGraphicValueStream"));

	/**
	 * Splits a stream into zlib segments that each start a fresh encryption from IV 0^16 with the main key, back to back
	 * from offset 0. Whatever does not decode after the last segment is kept as {@link Part#rawTail}.
	 */
	private static boolean zeroIvSegments(Part p) {
		byte[] b = p.raw;
		int pos = 0;
		while (pos < b.length) {
			Segment s = segment(MAIN, new byte[16], b, pos, b.length, false);
			if (s == null) break;
			pos += s.zlib.length; // the next segment starts where this zlib stream ends, from IV 0 again
			s.after = new byte[0];
			p.segments.add(s);
		}
		p.rawTail = Arrays.copyOfRange(b, pos, b.length);
		return !p.segments.isEmpty();
	}

	/** True when a stream not otherwise known decodes completely as IV-0 segments (names starting with a control character are OLE's own). */
	private static boolean probeBlob(Part p) {
		String n = p.entry.name;
		if (n.isEmpty() || n.charAt(0) < 0x20 || n.equals("CONTENTS") || p.base().equals("ConstantRecordsStream") || p.raw.length < 8) return false;
		if (!zeroIvSegments(p)) return false;
		if (p.rawTail.length == 0) return true;
		p.segments.clear();
		p.rawTail = new byte[0];
		return false;
	}

	/**
	 * Adds a segment of plaintext after a prompts or blob part's last one, compressed at that one's level. It is stored
	 * at the old end with length 0, the place an index (PromptManager's 365) gives it before encode moves it.
	 */
	public static Segment append(Part p, byte[] plain) {
		Segment last = p.segments.get(p.segments.size() - 1);
		Segment s = new Segment();
		s.iv = last.iv;
		s.zlib = new byte[0];
		s.plain = plain;
		s.orig = new byte[0];
		int lv = last.level();
		s.level = lv >= 0 ? lv : Zlib.headerLevel(last.zlib);
		p.segments.add(s);
		return s;
	}

	/** Decrypts (when key != null) and inflates the zlib stream at from..to; tslv: frame the plaintext as records. */
	private static Segment segment(Crypto key, byte[] iv, byte[] b, int from, int to, boolean tslv) {
		byte[] pt = key == null ? Arrays.copyOfRange(b, from, to) : key.decrypt(iv, b, from, to - from);
		Zlib.Inflated inf = Zlib.inflate(pt, 0, pt.length);
		if (inf == null) return null;
		Segment s = new Segment();
		s.iv = iv;
		s.zlib = Arrays.copyOf(pt, inf.consumed);
		s.plain = inf.data;
		s.orig = inf.data.clone();
		s.after = Arrays.copyOfRange(pt, inf.consumed, pt.length);
		if (tslv) {
			Tslv.Stream st = Tslv.parseAll(s.plain);
			if (st.tail.length == 0 && !st.records.isEmpty()) s.records = st;
		}
		return s;
	}

	// ---------------------------------------------------------------------------------------------- encoding

	/** How {@link #encode} treats each stream. */
	public static final class Options {
		/** Re-emit each TSLV plaintext from its records (instead of reusing the inflated bytes). */
		public boolean fromRecords = true;
		/** -3 = reuse the stored zlib bytes when the plaintext is unchanged; -1 = deflate at the level that reproduces
		 * the stored bytes (or reuse them if no level does), and for a changed plaintext the stored bytes' level;
		 * 0..9 = deflate at this level. */
		public int level = -1;
		/** New random IVs for the salted streams and QESession (CHART follows its Contents). */
		public boolean freshIv;
		/** When not null, the level option applies only to these stream paths (the rest keep their own level). */
		public java.util.Set<String> only;
	}

	/** Statistics of one encode. */
	public static final class Stats {
		public int streams, decoded, sealed, plain, plaintextSame, plaintextDiff, plaintextEdited, zlibSame, zlibReused, streamSame;
		public int promptIndexFixed, graphicIndexFixed, savedIndexFixed;
		public final List<String> problems = new ArrayList<>();
	}

	/** Encodes every decoded stream back into its entry's data. */
	public Stats encode(Options o) {
		Stats st = new Stats();
		Map<String, byte[]> newContentsIv = new HashMap<>();
		// The segmented streams first (their layout is indexed elsewhere), then the indexes (Contents for PromptManager,
		// DynamicGraphicIndexStream for DynamicGraphicValueStream), then the rest; CHART last so it sees its Contents' new IV
		List<Part> order = new ArrayList<>();
		for (Part p : parts) if (p.kind.equals("prompts") || p.kind.equals("blob") || p.kind.equals("saved")) order.add(p);
		for (Part p : parts) if (p.base().equals("Contents") || p.base().equals("DynamicGraphicIndexStream")) order.add(p);
		for (Part p : parts) if (!order.contains(p) && !p.base().equals("CHART")) order.add(p);
		for (Part p : parts) if (p.base().equals("CHART")) order.add(p);
		layouts.clear();
		savedLayouts.clear();
		for (Part p : order) {
			st.streams++;
			if (p.decoded() && p.base().equals("Contents")) fixPromptIndex(p, layouts.get(layoutKey(p.storage(), "PromptManager", "")), st);
			if (p.decoded() && p.base().equals("DynamicGraphicIndexStream")) fixGraphicIndex(p, graphicLayout(p), st);
			if (p.decoded() && p.base().equals("DataSourceManager")) fixSavedIndex(p, st);
			byte[] out;
			if (!p.decoded()) {
				out = p.raw;
				if (p.kind.equals("sealed")) st.sealed++; else st.plain++;
			} else {
				st.decoded++;
				out = encodePart(p, o, st, newContentsIv);
			}
			if (Arrays.equals(out, p.raw)) st.streamSame++;
			p.entry.data = out;
			p.raw = out;
		}
		return st;
	}

	/**
	 * Per segmented stream (storage, name, number): the old (offset, length) of each segment -> its new
	 * {offset, length, plaintext length, old plaintext length}, from the encode of that stream.
	 */
	private final Map<String, Map<Long, long[]>> layouts = new HashMap<>();

	private static String layoutKey(String storage, String base, String number) { return storage + "\0" + base + "\0" + number; }

	private static String number(Part p) { String n = p.entry.name; int sp = n.indexOf(' '); return sp < 0 ? "" : n.substring(sp + 1); }

	/** The layout of the DynamicGraphicValueStream an index stream describes: the one of the same number, else the only one in its storage. */
	private Map<Long, long[]> graphicLayout(Part index) {
		Map<Long, long[]> m = layouts.get(layoutKey(index.storage(), "DynamicGraphicValueStream", number(index)));
		if (m != null) return m;
		Map<Long, long[]> only = null;
		int n = 0;
		for (Part q : parts) if (q.base().equals("DynamicGraphicValueStream") && q.storage().equals(index.storage())) { n++; only = layouts.get(layoutKey(q.storage(), q.base(), number(q))); }
		return n == 1 ? only : null;
	}

	/** The records of a segment, ready to be changed: a changed plaintext is framed again first. Null if it does not frame. */
	private static Tslv.Stream editableRecords(Segment s) {
		if (s.plainChanged()) {
			Tslv.Stream st = Tslv.parseAll(s.plain);
			if (st.tail.length != 0 || st.records.isEmpty()) return null;
			s.records = st;
		}
		return s.records;
	}

	/** After a fix-up changed records: a changed plaintext takes the change too (it wins over the records). */
	private static void recordsFixed(Segment s) {
		s.edited = true;
		if (s.plainChanged()) s.plain = s.records.toBytes();
	}

	/**
	 * Each storage's Contents holds the layout of the PromptManager beside it: a top-level record of type 365 whose
	 * 32-byte body is four big-endian (u32 offset, u32 length) pairs, one per segment, (0, 0) for none. The runtime
	 * finds the segments through it, so it must follow when a segment's compressed size changes.
	 */
	private void fixPromptIndex(Part contents, Map<Long, long[]> layout, Stats st) {
		if (layout == null) return;
		Segment s = contents.segments.get(0);
		Tslv.Stream recs = editableRecords(s);
		if (recs == null) return;
		boolean any = false;
		for (Tslv.Record r : recs.records) {
			if (r.tag() != 365 || r.length() != 32) continue;
			byte[] b = r.body();
			boolean changed = false;
			for (int i = 0; i < 32; i += 8) {
				long off = be32(b, i) & 0xFFFFFFFFL, len = be32(b, i + 4) & 0xFFFFFFFFL;
				if (off == 0 && len == 0) continue;
				long[] nw = layout.get(off << 32 | len);
				if (nw == null || (nw[0] == off && nw[1] == len)) continue;
				put32be(b, i, (int) nw[0]);
				put32be(b, i + 4, (int) nw[1]);
				changed = true;
			}
			if (changed) { r.setBody(b); any = true; st.promptIndexFixed++; }
		}
		if (any) recordsFixed(s);
	}

	/**
	 * DynamicGraphicIndexStream (a salted stream) indexes the pictures of the DynamicGraphicValueStream beside it:
	 * one record of type 125 per picture, whose body ends with three big-endian u32: the picture's inflated size,
	 * then the (offset, length) of its zlib segment. It must follow when a segment's size changes.
	 */
	private void fixGraphicIndex(Part index, Map<Long, long[]> layout, Stats st) {
		if (layout == null) return;
		Segment s = index.segments.get(0);
		Tslv.Stream recs = editableRecords(s);
		if (recs == null) return;
		boolean any = false;
		for (Tslv.Record r : recs.records) {
			if (r.tag() != 125 || r.length() < 12) continue;
			byte[] b = r.body();
			int k = b.length - 12;
			long size = be32(b, k) & 0xFFFFFFFFL, off = be32(b, k + 4) & 0xFFFFFFFFL, len = be32(b, k + 8) & 0xFFFFFFFFL;
			long[] nw = layout.get(off << 32 | len);
			if (nw == null) continue;
			long newSize = size == nw[3] ? nw[2] : size;
			if (nw[0] == off && nw[1] == len && newSize == size) continue;
			put32be(b, k, (int) newSize);
			put32be(b, k + 4, (int) nw[0]);
			put32be(b, k + 8, (int) nw[1]);
			r.setBody(b);
			any = true;
			st.graphicIndexFixed++;
		}
		if (any) recordsFixed(s);
	}

	/** Per storage: the old and new (offset, length) of each batch of each saved-data stream whose layout changed. */
	private final Map<String, List<long[][][]>> savedLayouts = new HashMap<>();

	/** DataSourceManager's record 45 indexes the saved-data batches (SavedCodec): it follows when a batch's size changes. */
	private void fixSavedIndex(Part dsm, Stats st) {
		List<long[][][]> ls = savedLayouts.get(dsm.storage());
		if (ls == null || ls.isEmpty()) return;
		Segment s = dsm.segments.get(0);
		Tslv.Stream recs = editableRecords(s);
		if (recs == null) return;
		boolean any = false;
		for (long[][][] l : ls) {
			for (Tslv.Record r : recs.records) {
				if (r.tag() != 45 || r.length() == 0) continue;
				byte[] nb = SavedCodec.fixIndex(r.body(), l[0], l[1], l[2]);
				if (nb == null) continue;
				r.setBody(nb);
				any = true;
				st.savedIndexFixed++;
				break;
			}
		}
		if (any) recordsFixed(s);
	}

	/** The plaintext to encode: a changed plaintext, else the records re-emitted, else the plaintext as decoded. */
	private byte[] plainOf(Segment s, Options o, Stats st, String what) {
		if (s.plainChanged()) { st.plaintextEdited++; return s.plain; }
		if (o.fromRecords && s.records != null) {
			byte[] re = s.records.toBytes();
			if (Arrays.equals(re, s.orig)) st.plaintextSame++;
			else if (s.edited) st.plaintextEdited++;
			else { st.plaintextDiff++; st.problems.add(what + ": records re-emit " + re.length + " bytes, plaintext " + s.orig.length + " (set Segment.edited after changing records)"); }
			return re;
		}
		st.plaintextSame++;
		return s.plain;
	}

	/**
	 * The compressed form of plain. level: -3 = reuse the stored bytes when the plaintext is unchanged; -1 = the level
	 * that reproduces the stored bytes (reuse them if none does), and for a changed plaintext the level found for the
	 * stored bytes, else the one their header names; 0..9 = that level.
	 */
	private byte[] zlibOf(Segment s, byte[] plain, int level, Stats st) {
		boolean same = Arrays.equals(plain, s.orig);
		byte[] z;
		if (level == -3 && same) { z = s.zlib; st.zlibReused++; }
		else if (level >= 0) z = Zlib.deflate(plain, level);
		else if (same) {
			int lv = s.level();
			if (lv >= 0) z = Zlib.deflate(plain, lv);
			else { z = s.zlib; st.zlibReused++; }
		} else {
			int lv = s.level();
			z = Zlib.deflate(plain, lv >= 0 ? lv : Zlib.headerLevel(s.zlib));
		}
		if (Arrays.equals(z, s.zlib)) st.zlibSame++;
		return z;
	}

	/** After a segment is encoded: what it now holds becomes its decoded state, so encode can run again. */
	private static void commit(Segment s, byte[] plain, byte[] z, byte[] iv, boolean tslv) {
		boolean changed = !Arrays.equals(plain, s.orig);
		if (!Arrays.equals(z, s.zlib)) s.level = -2;
		s.zlib = z;
		s.iv = iv;
		s.plain = plain;
		s.orig = plain.clone();
		s.edited = false;
		if (changed && tslv) {
			Tslv.Stream st = Tslv.parseAll(plain);
			s.records = st.tail.length == 0 && !st.records.isEmpty() ? st : null;
		}
	}

	private static byte[] cat(byte[] a, byte[] b) {
		byte[] r = Arrays.copyOf(a, a.length + b.length);
		System.arraycopy(b, 0, r, a.length, b.length);
		return r;
	}

	private byte[] encodePart(Part p, Options o, Stats st, Map<String, byte[]> newContentsIv) {
		if (o.only != null && !o.only.contains(p.path())) {
			Options k = new Options();
			k.fromRecords = o.fromRecords;
			k.freshIv = o.freshIv;
			o = k;
		}
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		switch (p.kind) {
			case "salted": {
				Segment s = p.segments.get(0);
				byte[] plain = plainOf(s, o, st, p.path());
				byte[] z = zlibOf(s, plain, o.level, st);
				byte[] iv = s.iv;
				if (iv != null && o.freshIv) iv = Crypto.randomIv();
				if (p.base().equals("Contents")) newContentsIv.put(p.storage(), iv);
				Tslv.Record h = p.header;
				if (iv != null) {
					byte[] body = h.body();
					System.arraycopy(iv, 0, body, 6, 16);
					h.setBody(body);
				}
				h.write(out);
				byte[] zz = cat(z, s.after);
				byte[] pay = iv == null ? zz : MAIN.encrypt(iv, zz);
				out.write(pay, 0, pay.length);
				commit(s, plain, z, iv, true);
				break;
			}
			case "qesession": {
				Segment s = p.segments.get(0);
				byte[] plain = plainOf(s, o, st, p.path());
				byte[] z = zlibOf(s, plain, o.level, st);
				byte[] iv = o.freshIv ? Crypto.randomIv() : s.iv;
				byte[] head = p.qeHead;
				// the header's inflated size (r2-C; equal to it in every QESession seen)
				if (head.length >= 18 && be32(head, 14) == s.orig.length) put32be(head, 14, plain.length);
				out.write(head, 0, head.length);
				out.write(iv, 0, 16);
				byte[] pay = QE.encrypt(iv, cat(z, s.after));
				out.write(pay, 0, pay.length);
				commit(s, plain, z, iv, true);
				break;
			}
			case "chart": {
				Segment s = p.segments.get(0);
				byte[] plain = plainOf(s, o, st, p.path());
				byte[] z = zlibOf(s, plain, o.level, st);
				byte[] iv = newContentsIv.getOrDefault(p.storage(), s.iv);
				if (iv == null) iv = s.iv;
				byte[] pay = MAIN.encrypt(iv, cat(z, s.after));
				out.write(pay, 0, pay.length);
				commit(s, plain, z, iv, false);
				break;
			}
			case "prompts":
			case "blob": {
				Map<Long, long[]> layout = new HashMap<>();
				layouts.put(layoutKey(p.storage(), p.base(), p.kind.equals("prompts") ? "" : number(p)), layout);
				long oldOff = 0;
				for (Segment s : p.segments) {
					byte[] plain = plainOf(s, o, st, p.path());
					byte[] z = zlibOf(s, plain, o.level, st);
					byte[] pay = MAIN.encrypt(new byte[16], z);
					layout.put(oldOff << 32 | s.zlib.length, new long[] {out.size(), pay.length, plain.length, s.orig.length});
					oldOff += s.zlib.length;
					out.write(pay, 0, pay.length);
					commit(s, plain, z, s.iv, false);
				}
				out.write(p.rawTail, 0, p.rawTail.length);
				break;
			}
			case "saved": {
				// a batch's IV describes its layout, never a fresh one; an unchanged batch keeps its stored bytes, so
				// DataSourceManager's index of them stays right (fixSavedIndex follows a changed one)
				long[][] oldL = new long[p.segments.size()][], newL = new long[p.segments.size()][];
				// each batch's (rows, row size), as its IV gives them: the index's descriptors hold the same (not
				// the memo values', whose IV is of another form)
				long[][] shape = p.base().equals("MemoValuesStream") ? null : new long[p.segments.size()][];
				long oldOff = 0;
				int k = 0;
				for (Segment s : p.segments) {
					byte[] plain = plainOf(s, o, st, p.path());
					byte[] z = Arrays.equals(plain, s.orig) ? s.zlib : zlibOf(s, plain, -1, st);
					if (z == s.zlib) st.zlibReused++;
					byte[] pay = MAIN.encrypt(s.iv, z);
					oldL[k] = new long[] {oldOff, s.zlib.length};
					if (shape != null) { long[] w = SavedCodec.words(s.iv); shape[k] = new long[] {w[1], w[2]}; }
					newL[k] = new long[] {out.size(), pay.length};
					oldOff += s.zlib.length;
					k++;
					out.write(pay, 0, pay.length);
					commit(s, plain, z, s.iv, false);
				}
				out.write(p.rawTail, 0, p.rawTail.length);
				if (!Arrays.deepEquals(oldL, newL)) savedLayouts.computeIfAbsent(p.storage(), x -> new ArrayList<>()).add(new long[][][] {oldL, newL, shape});
				break;
			}
			case "tslv": {
				Segment s = p.segments.get(0);
				byte[] plain = plainOf(s, o, st, p.path());
				out.write(plain, 0, plain.length);
				commit(s, plain, null, null, true);
				break;
			}
			default:
				return p.raw;
		}
		byte[] b = out.toByteArray();
		if (p.kind.equals("qesession")) p.qeHead = Arrays.copyOf(b, p.qeHead.length);
		return b;
	}

	/** Encodes and serializes the whole file. */
	public byte[] toBytes(Options o, Stats[] stats) {
		Stats st = encode(o);
		if (stats != null) stats[0] = st;
		return cfb.toBytes();
	}

	static int be32(byte[] b, int o) { return (b[o] & 0xff) << 24 | (b[o + 1] & 0xff) << 16 | (b[o + 2] & 0xff) << 8 | (b[o + 3] & 0xff); }
	static void put32be(byte[] b, int o, int v) { b[o] = (byte) (v >>> 24); b[o + 1] = (byte) (v >>> 16); b[o + 2] = (byte) (v >>> 8); b[o + 3] = (byte) v; }

	/** A file-name-safe form of a stream path. */
	public static String safeName(String path) {
		StringBuilder sb = new StringBuilder();
		for (char c : path.toCharArray()) {
			if (c == '/') sb.append("__");
			else if (c < 0x20) sb.append(String.format("%%%02X", (int) c));
			else if (c == '\\' || c == ':' || c == '*' || c == '?' || c == '"' || c == '<' || c == '>' || c == '|') sb.append('_');
			else sb.append(c);
		}
		return sb.toString();
	}

	static String latin(byte[] b) { return new String(b, StandardCharsets.ISO_8859_1); }
}
