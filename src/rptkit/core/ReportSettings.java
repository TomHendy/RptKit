package rptkit.core;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import rptkit.core.Json.Obj;
import rptkit.core.model.Cur;
import rptkit.core.model.Rec;
import rptkit.core.model.Report;

/**
 * The report-wide settings inspect shows as options, printoptions and summaryinfo, the font table (font:) and custom
 * functions, read from the records. Learned from the oracle (w4/logic: sweep of 214 reports, probes x/p1, x/p3, x/p4):
 *
 * <ul>
 * <li>352 in the report body (ReportOptions): own [1] use indexes for speed, [4] convert database nulls, [10] zoom (1 fit
 * one side, 2 fit full size, 0 fit both sides), [12] 1 = case-sensitive SQL data, [16] create group tree, [20] asynchronous
 * query, [22] select distinct records, [26] verify on every print, [28] convert other nulls, [30] verify stored
 * procedures on first refresh, [34] respect keep group together on the first page.</li>
 * <li>102 (report body) own: [3], [7], [11], [15] s32 margins (0x80000000 the printer's, shown as 360); [46] suppress
 * printing if no records; [48] show all headers on drill-down; [84..87] s32 n, then n bytes: s32, u8, str initial report
 * part name, s32 (runtime form).</li>
 * <li>100 (report) own, runtime form ([1] 0x0c; the designer's 0x0e form has one byte more before): [20..23] s32 2 save
 * data with the report, 1 save summaries; [30..33] s32 n, then n bytes: 8 bytes date, s32, u16 m, m x s32, u16 saving
 * with preview.</li>
 * <li>398 (page): s32 width, s32 height (twips), ..., the last byte 1 when the page size is dissociated from the printer's
 * paper. No 398: a letter page, not dissociated.</li>
 * <li>7 (printer settings, under 5 "no printer" or 3 a named printer): u16 1 when a form name follows, u16 mask of
 * DEVMODE fields (bit 0x1 orientation, 0x2 paper size, 0x4 length, 0x8 width, 0x10 scale, 0x100 copies, 0x200 source,
 * 0x400 quality, 0x800 colour, 0x1000 duplex, 0x2000 y resolution, 0x4000 TrueType option, 0x8000 collate), then a u16
 * for each field set, in bit order. No 7: portrait, letter, simplex.</li>
 * <li>SummaryInformation (OLE property set): title 2, subject 3, author 4, keywords 5, comments 6.</li>
 * <li>Font records 8: str face, u8 family, u8 pitch (Model: {@link Report#fontFamilies}).</li>
 * </ul>
 */
public final class ReportSettings {
	private ReportSettings() {}

	static Rec kid(Rec r, int tag) {
		if (r == null) return null;
		for (Rec k : r.kids) if (k.tag == tag) return k;
		return null;
	}

	static Rec report(Report main) {
		if (main.top == null) return null;
		for (Rec t : main.top) if (t.tag == 100) return t;
		return null;
	}

	static int at(Rec r, int i) {
		if (r == null) return -1;
		int p = r.own + i;
		return p >= 0 && p < r.body.length ? r.body[p] & 0xff : -1;
	}

	static int s32(Rec r, int i) {
		if (r == null || r.own + i + 4 > r.body.length) return Integer.MIN_VALUE;
		return new Cur(r.body, r.own + i).s32();
	}

	/** The 100 record's own offset shift: 1 when [10] is 1 (designer-saved reports and some runtime-written ones), else 0. */
	static int shift(Rec rep) {
		return at(rep, 10) == 1 ? 1 : 0;
	}

	/** 100 own: the save flags (2 saved data, 1 saved summaries). */
	public static int saveFlags(Report main) {
		Rec rep = report(main);
		int v = s32(rep, 20 + shift(rep));
		return v == Integer.MIN_VALUE ? 3 : v;
	}

	static final String[] ZOOM = {"fitBothSides", "fitOneSide", "fitFullSize"};
	public static final String[] REPORT_STYLES = {"None", "Standard", "LeadingBreak", "TrailingBreak", "Table", "DropTable", "ExecutiveLeadingBreak",
			"ExecutiveTrailingBreak", "Shade", "RedBlueBorder", "MaroonTealBox"};

	public static Obj options(Report main) {
		Rec body = main.body;
		Rec o352 = kid(body, 352);
		Obj o = new Obj("(ReportOptions)");
		int flags = saveFlags(main);
		o.put("CanSelectDistinctRecords", false);
		o.put("CanSetTableLocation", true);
		o.put("ConvertDBNullToDefault", at(o352, 4) == 1);
		o.put("ConvertDateTimeType", "KeepDateTimeType");
		o.put("ConvertOtherNullToDefault", at(o352, 28) == 1);
		o.put("CreateGroupTree", o352 == null || at(o352, 16) != 0);
		o.put("EnableAsyncQuery", at(o352, 20) == 1);
		o.put("EnablePushDownGroupBy", false);
		o.put("EnableSaveDataWithReport", (flags & 2) != 0);
		o.put("EnableSaveSummariesWithReport", (flags & 1) != 0);
		o.put("EnableSelectDistinctRecords", at(o352, 22) == 1);
		o.put("EnableTranslateDOSMemos", false);
		o.put("EnableTranslateDOSStrings", false);
		o.put("EnableUseCaseInsensitiveSQLData", at(o352, 12) != 1);
		o.put("EnableUseDummyData", false);
		o.put("EnableUseIndexForSpeed", o352 == null || at(o352, 1) != 0);
		o.put("EnableVerifyOnEveryPrint", at(o352, 26) == 1);
		o.put("ErrorOnMaxNumOfRecords", true);
		o.put("InitialDataContext", "");
		o.put("InitialReportPartName", initialPart(body));
		o.put("MaxNumOfRecords", 100);
		o.put("NumOfBrowsingRecords", 100);
		o.put("NumOfCachedBatches", -1);
		o.put("RefreshCEProperties", false);
		o.put("ReportStyle", "None");
		o.put("RespectKeepGroupTogetherOnFirstPage", at(o352, 34) == 1);
		o.put("RowsetBatchSize", 100);
		o.put("ShowAllHeadersOnDrillDown", at(body, 48) == 1);
		o.put("ShowTriggeredAlerts", true);
		o.put("SuppressPrintingIfNoRecords", at(body, 46) == 1);
		o.put("VerifyStoredProcOnFirstRefresh", at(o352, 30) == 1);
		int z = at(o352, 10);
		o.put("ZoomMode", z >= 0 && z < ZOOM.length ? ZOOM[z] : "fitFullSize");
		return o;
	}

	/** 102 own [84..87] s32 n, then n bytes: s32, u8, str name, s32 (oracle probe o_InitialReportPartName). */
	static String initialPart(Rec body) {
		int n = s32(body, 84);
		if (n <= 0 || n == Integer.MIN_VALUE || body.own + 88 + n > body.body.length) return "";
		try {
			Cur c = new Cur(body.body, body.own + 88);
			c.s32();
			c.u8();
			String s = c.s();
			return s == null ? "" : s;
		} catch (RuntimeException e) {
			return "";
		}
	}

	// ---- print options ------------------------------------------------------------------------

	public static final String[] PAPER_SIZES = {"Default", "PaperLetter", "PaperLetterSmall", "PaperTabloid", "PaperLedger", "PaperLegal", "PaperStatement",
			"PaperExecutive", "PaperA3", "PaperA4", "PaperA4Small", "PaperA5", "PaperB4", "PaperB5", "PaperFolio", "PaperQuarto", "Paper10x14", "Paper11x17",
			"PaperNote", "PaperEnvelope9", "PaperEnvelope10", "PaperEnvelope11", "PaperEnvelope12", "PaperEnvelope14", "PaperCsheet", "PaperDsheet",
			"PaperEsheet", "PaperEnvelopeDL", "PaperEnvelopeC5", "PaperEnvelopeC3", "PaperEnvelopeC4", "PaperEnvelopeC6", "PaperEnvelopeC65",
			"PaperEnvelopeB4", "PaperEnvelopeB5", "PaperEnvelopeB6", "PaperEnvelopeItaly", "PaperEnvelopeMonarch", "PaperEnvelopePersonal",
			"PaperFanfoldUS", "PaperFanfoldStdGerman", "PaperFanfoldLegalGerman", "User"};
	/** The page width and height, in twips, of each paper size in portrait, as the runtime works them out. */
	static final int[][] PAGE = {{0, 0}, {12240, 15840}, {12240, 15840}, {15840, 24480}, {24480, 15840}, {12240, 20160}, {7920, 12240}, {10440, 15120},
			{16839, 23814}, {11907, 16839}, {11907, 16839}, {8391, 11907}, {14175, 20071}, {10319, 14571}, {12240, 18720}, {12190, 15592},
			{14400, 20160}, {15840, 24480}, {12240, 15840}, {5580, 12780}, {5940, 13680}, {6480, 14940}, {6840, 15840}, {7200, 16560},
			{24480, 31680}, {31680, 48960}, {48960, 63360}, {6237, 12474}, {9185, 12984}, {18370, 25968}, {12984, 18370}, {6463, 9185},
			{6463, 12984}, {14175, 20015}, {9979, 14175}, {9979, 7087}, {6237, 13041}, {5580, 10800}, {5220, 9360}, {21420, 15840},
			{12240, 17280}, {12240, 18720}};
	/** The paper sources by their DEVMODE number, from 1. */
	public static final String[] PAPER_SOURCES = {"Upper", "Lower", "Middle", "Manual", "Envelope", "EnvManual", "Auto", "Tractor", "SmallFmt", "LargeFmt",
			"LargeCapacity", null, null, "Cassette", "FormSource"};
	public static final String[] DUPLEX = {"Default", "Simplex", "Vertical", "Horizontal"};
	public static final String[] ORIENTATIONS = {"Default", "Portrait", "Landscape"};

	/** The printer settings record 7 (under 5, 3 or 1 in the report body), or null. */
	public static Rec printer(Rec body) {
		if (body == null) return null;
		for (Rec k : body.kids) {
			if (k.tag != 3 && k.tag != 5 && k.tag != 1) continue;
			for (Rec s : k.kids) if (s.tag == 7) return s;
		}
		return null;
	}

	/** The DEVMODE fields record 7 sets, by bit (index 0..15); absent ones are -1. */
	public static int[] devmode(Rec r7) {
		int[] v = new int[16];
		java.util.Arrays.fill(v, -1);
		if (r7 == null) return v;
		try {
			Cur c = r7.cur();
			c.u16();
			int mask = c.u16();
			for (int bit = 0; bit < 16; bit++) {
				if ((mask & (1 << bit)) == 0) continue;
				if (c.left() < 2) break;
				v[bit] = c.u16();
			}
		} catch (RuntimeException e) {
			// a layout not seen: what was read stands
		}
		return v;
	}

	public static Obj printOptions(Report main) {
		Report.Page pg = main.page;
		Rec body = main.body;
		Rec page = kid(body, 398);
		int[] dm = devmode(printer(body));
		int left = pg.defaultMargins ? 360 : pg.marginLeft, right = pg.defaultMargins ? 360 : pg.marginRight;
		int top = pg.defaultMargins ? 360 : pg.marginTop, bottom = pg.defaultMargins ? 360 : pg.marginBottom;
		Obj o = new Obj("(PrintOptions)");
		o.put("ContentHeight", pg.height - top - bottom);
		o.put("ContentWidth", pg.width - left - right);
		o.put("DissociatePageSizeAndPrinterPaperSize", dissociated(page));
		o.put("DriverName", "DISPLAY");
		Obj m = new Obj("(PageMargins)");
		m.put("Bottom", bottom);
		m.put("Left", left);
		m.put("Right", right);
		m.put("Top", top);
		o.put("PageMargins", m);
		int orient = dm[0];
		o.put("PaperOrientation", orient == 2 ? "Landscape" : "Portrait");
		int size = dm[1];
		o.put("PaperSize", size >= 1 && size < PAPER_SIZES.length - 1 ? PAPER_SIZES[size] : "PaperLetter");
		int src = dm[9];
		o.put("PaperSource", src >= 1 && src <= PAPER_SOURCES.length && PAPER_SOURCES[src - 1] != null && src != 15 ? PAPER_SOURCES[src - 1] : "Auto");
		o.put("PortName", "");
		int dup = dm[12];
		o.put("PrinterDuplex", dup >= 1 && dup <= 3 ? DUPLEX[dup] : "Simplex");
		o.put("PrinterName", "");
		o.put("PrinterType", "noPrinter");
		return o;
	}

	/**
	 * The page, width then height: the printer's paper turned for landscape, unless the page record dissociates the
	 * page from it or the paper size is not known (corpus probe against the SDK's PageContentWidth and Height).
	 */
	public static int[] pageSize(Rec body, int width, int height) {
		Rec page = kid(body, 398);
		if (dissociated(page)) return new int[] {width, height};
		int[] dm = devmode(printer(body));
		int size = dm[1];
		if (size >= 1 && size < PAGE.length) { width = PAGE[size][0]; height = PAGE[size][1]; }
		else if (page != null) return new int[] {width, height};
		return dm[0] == 2 ? new int[] {height, width} : new int[] {width, height};
	}

	static boolean dissociated(Rec page) {
		return page != null && page.body.length > page.own && page.body[page.body.length - 1 - trailing(page)] != 0;
	}

	/** 398's trailing zero bytes after the dissociate flag (some files have four more). */
	static int trailing(Rec page) {
		int n = page.body.length - page.own;
		// width, height, then four (s32 1, u16 0, u16 0xffff) slots and u16 flag: 8 + 32 + 2 = 42
		return Math.max(0, n - 42);
	}

	// ---- summary info ---------------------------------------------------------------------------

	static final byte[] FMTID_SUMMARY = {(byte) 0xe0, (byte) 0x85, (byte) 0x9f, (byte) 0xf2, (byte) 0xf9, 0x4f, 0x68, 0x10, (byte) 0xab, (byte) 0x91, 0x08, 0x00, 0x2b, 0x27,
			(byte) 0xb3, (byte) 0xd9};

	/** The SummaryInformation stream's path in the main report, or null. */
	public static String summaryPath(Report main) {
		if (main.source == null) return null;
		for (String p : main.source.paths()) if (p.indexOf('/') < 0 && p.endsWith("SummaryInformation") && !p.endsWith("DocumentSummaryInformation")) return p;
		return null;
	}

	/** A string property of the summary information property set, or "". */
	public static String summaryText(Report main, int pid) {
		String path = summaryPath(main);
		if (path == null) return "";
		byte[] b = main.source.raw(path);
		try {
			PropertySet ps = PropertySet.read(b);
			return ps == null ? "" : ps.text(pid);
		} catch (RuntimeException e) {
			return "";
		}
	}

	/** 100 own: the u16 at the end of the blob after the save flags (the preview flag), true when it cannot be read. */
	static boolean savingWithPreview(Report main) {
		Rec rep = report(main);
		if (rep == null) return true;
		try {
			// a runtime-written file may have the designer's shift and still the block (photos.rpt)
			Cur c = new Cur(rep.body, rep.own + 30 + shift(rep));
			int n = c.s32();
			if (n < 16 || n > c.left()) return true;
			int end = c.p + n;
			c.skip(8);
			c.s32();
			int m = c.u16();
			c.skip(4 * m);
			if (c.p + 2 != end) return true;
			return c.u16() != 0;
		} catch (RuntimeException e) {
			return true;
		}
	}

	/**
	 * 100 own: the number of u32 entries listed in the save blob (after its 8-byte time and an s32), or -1 when it cannot
	 * be read. Its meaning is not known; an alert formula that fails is worked out at the save (and the saved data lost)
	 * only on reports listing fewer than 2 (probe f/am.json: 0 and 1 lose it, 2, 3 and 5 keep it).
	 */
	public static int savedBlobCount(Report main) {
		Rec rep = report(main);
		if (rep == null) return -1;
		try {
			Cur c = new Cur(rep.body, rep.own + 30 + shift(rep));
			int n = c.s32();
			if (n < 16 || n > c.left()) return -1;
			c.skip(8);
			c.s32();
			return c.u16();
		} catch (RuntimeException e) {
			return -1;
		}
	}

	public static Obj summaryInfo(Report main) {
		Obj o = new Obj("(SummaryInfo)");
		o.put("Author", summaryText(main, 4));
		o.put("Comments", summaryText(main, 6));
		o.put("IsSavingWithPreview", savingWithPreview(main));
		o.put("Keywords", summaryText(main, 5));
		o.put("Subject", summaryText(main, 3));
		o.put("Title", summaryText(main, 2));
		return o;
	}

	/** An OLE property set (MS-OLEPS), as far as summary information needs: one section's properties, raw. */
	public static final class PropertySet {
		byte[] head; // the stream header up to the first section (28 bytes + 20 per section)
		byte[] fmtid;
		int sectionOffset;
		byte[] rest; // the bytes after the first section
		public final List<Integer> ids = new ArrayList<>();
		public final List<byte[]> values = new ArrayList<>(); // type word and value, padded to 4
		boolean otherSections;
		int oldSize;

		static int le32(byte[] b, int p) { return (b[p] & 0xff) | (b[p + 1] & 0xff) << 8 | (b[p + 2] & 0xff) << 16 | (b[p + 3] & 0xff) << 24; }

		static void put32(byte[] b, int p, int v) {
			b[p] = (byte) v;
			b[p + 1] = (byte) (v >> 8);
			b[p + 2] = (byte) (v >> 16);
			b[p + 3] = (byte) (v >> 24);
		}

		public static PropertySet read(byte[] b) {
			if (b == null || b.length < 48) return null;
			int sets = le32(b, 24);
			if (sets < 1) return null;
			PropertySet ps = new PropertySet();
			ps.fmtid = java.util.Arrays.copyOfRange(b, 28, 44);
			if (!java.util.Arrays.equals(ps.fmtid, FMTID_SUMMARY)) return null;
			int off = le32(b, 44);
			ps.sectionOffset = off;
			ps.head = java.util.Arrays.copyOfRange(b, 0, off);
			ps.otherSections = sets > 1;
			int size = le32(b, off), n = le32(b, off + 4);
			ps.oldSize = size;
			int[] pids = new int[n], offs = new int[n];
			for (int i = 0; i < n; i++) {
				pids[i] = le32(b, off + 8 + 8 * i);
				offs[i] = le32(b, off + 12 + 8 * i);
			}
			for (int i = 0; i < n; i++) {
				// a value runs to the next value's offset (in offset order), or to the section's end
				int end = size;
				for (int j = 0; j < n; j++) if (offs[j] > offs[i] && offs[j] < end) end = offs[j];
				ps.ids.add(pids[i]);
				ps.values.add(java.util.Arrays.copyOfRange(b, off + offs[i], off + end));
			}
			ps.rest = java.util.Arrays.copyOfRange(b, Math.min(b.length, off + size), b.length);
			return ps;
		}

		public String text(int pid) {
			int i = ids.indexOf(pid);
			if (i < 0) return "";
			byte[] v = values.get(i);
			int type = le32(v, 0);
			int len = le32(v, 4);
			if (type == 0x1f) {
				int n = Math.max(0, Math.min(len * 2, v.length - 8));
				String s = new String(v, 8, n, StandardCharsets.UTF_16LE);
				int z = s.indexOf('\0');
				return z >= 0 ? s.substring(0, z) : s;
			}
			if (type == 0x1e) {
				int n = Math.max(0, Math.min(len, v.length - 8));
				String s = new String(v, 8, n, java.nio.charset.Charset.forName("windows-1252"));
				int z = s.indexOf('\0');
				return z >= 0 ? s.substring(0, z) : s;
			}
			return "";
		}

		/** Sets a string property as the runtime writes them (VT_LPWSTR, length in characters with the NUL, padded to 4). */
		public void setText(int pid, String s) {
			byte[] u = (s + "\0").getBytes(StandardCharsets.UTF_16LE);
			int pad = (4 - u.length % 4) % 4;
			byte[] v = new byte[8 + u.length + pad];
			put32(v, 0, 0x1f);
			put32(v, 4, s.length() + 1);
			System.arraycopy(u, 0, v, 8, u.length);
			int i = ids.indexOf(pid);
			if (i >= 0) values.set(i, v);
			else {
				// in id order among the ids above 1, as the runtime lists them
				int at = ids.size();
				for (int k = 0; k < ids.size(); k++) if (ids.get(k) > pid && ids.get(k) != 0) { at = k; break; }
				ids.add(at, pid);
				values.add(at, v);
			}
		}

		public byte[] write() {
			java.io.ByteArrayOutputStream sec = new java.io.ByteArrayOutputStream();
			int n = ids.size();
			int pos = 8 + 8 * n;
			byte[] table = new byte[8 + 8 * n];
			for (int i = 0; i < n; i++) {
				put32(table, 8 + 8 * i, ids.get(i));
				put32(table, 12 + 8 * i, pos);
				pos += values.get(i).length;
			}
			put32(table, 0, pos);
			put32(table, 4, n);
			sec.write(table, 0, table.length);
			for (byte[] v : values) sec.write(v, 0, v.length);
			byte[] s = sec.toByteArray();
			byte[] h = head.clone();
			if (otherSections) {
				// later sections move by the change in this one's size
				int sets = le32(h, 24);
				for (int k = 1; k < sets; k++) {
					int o = 44 + 20 * k;
					if (o + 4 <= h.length) put32(h, o, le32(h, o) + s.length - oldSize);
				}
			}
			java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
			out.write(h, 0, h.length);
			out.write(s, 0, s.length);
			out.write(rest, 0, rest.length);
			return out.toByteArray();
		}
	}

	// ---- fonts and custom functions -----------------------------------------------------------

	/** font: lists every face; font:<name> the one named (case ignored), or an empty list. */
	public static List<Object> fonts(Report main, String name) {
		List<Object> l = new ArrayList<>();
		for (String f : main.fonts) {
			if (!name.isEmpty() && !f.equalsIgnoreCase(name)) continue;
			int[] fp = main.fontFamilies.get(f);
			Obj o = new Obj("(FontFace)");
			o.put("Name", f);
			o.put("Family", fp == null ? 0 : fp[0]);
			o.put("Pitch", fp == null ? 0 : fp[1]);
			l.add(o);
		}
		return l;
	}

	public static Obj customFunction(Report main, String name) {
		for (Report.CustomFunction f : main.customFunctions) {
			if (!f.name.equalsIgnoreCase(name)) continue;
			Obj o = new Obj("(CustomFunction)");
			o.put("Connected", f.linkedUri != null);
			o.put("FormulaNullTreatment", f.defaultForNulls ? "Default" : "Exception");
			o.put("LinkedURI", f.linkedUri);
			o.put("Name", f.name);
			o.put("Syntax", f.basic ? "Basic" : "Crystal");
			o.put("Text", f.text);
			o.put("Version", -1);
			return o;
		}
		return null;
	}

	static String lower(String s) { return s.toLowerCase(Locale.ROOT); }

}
