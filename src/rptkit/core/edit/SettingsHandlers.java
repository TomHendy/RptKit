package rptkit.core.edit;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import rptkit.core.ReportSettings;
import rptkit.core.Tslv;
import rptkit.core.model.Rec;
import rptkit.core.model.Report;

/**
 * set options, printoptions and summaryinfo: the report-wide settings (main report only). Learned from the oracle
 * (w4/logic probes x/p1, x/p3, x/p5, x/p6, x/p7; layouts in {@link ReportSettings}):
 *
 * <ul>
 * <li>One change line names every property set, in RptKit's order ("options: set A, B"); an empty values object gives
 * "options: set ". The first property that does not convert fails the edit, and nothing is set.</li>
 * <li>Options the file keeps: the ReportOptions record 352 (flags), the report body 102 ([46] suppress printing if no
 * records, [48] show all headers on drill-down, the initial report part), the report record 100 (save flags). The
 * rest (ConvertDateTimeType, MaxNumOfRecords, ReportStyle, ...) are taken and not saved: the change line only.</li>
 * <li>Print options: a value equal to the current one changes nothing. Any other value makes the runtime write its
 * print settings back: margins left to the printer (0x80000000) become 360 each, and the printer settings record 7
 * (under 5) holds at least orientation, paper size, paper length and width (in tenths of a millimetre, from the paper
 * size) and duplex (mask 0x100f; a new 7 is portrait, letter, simplex, and 5's own becomes 1). Then the value set is
 * written: orientation and duplex "Default" take their field out of the mask; paper size "Default" is 0 with length
 * and width 0. PaperSource, ContentWidth, ContentHeight, DriverName and PortName are not saved. Settings a designer
 * saved under a record 1 stay there, and only the orientation, paper size and duplex set change in them.</li>
 * <li>Summary info: the SummaryInformation property set (VT_LPWSTR strings). IsSavingWithPreview is not saved.</li>
 * </ul>
 */
public final class SettingsHandlers {
	private SettingsHandlers() {}

	public static void register(Registry r) {
		for (String k : new String[] {"options", "printoptions", "summaryinfo"}) {
			r.verb("set", k, SettingsHandlers::set);
			r.verb("add", k, e -> { mainOnly(e); throw new EditError("cannot add a " + e.kind); });
			r.verb("remove", k, e -> { mainOnly(e); throw new EditError("cannot remove a " + e.kind); });
		}
	}

	static void mainOnly(Edit e) throws EditError {
		if (!e.scopePrefix.isEmpty()) throw new EditError(e.kind + " belongs to the main report");
	}

	// ---- the properties ------------------------------------------------------------------------------------

	static final String[] OPTIONS = {"CanSelectDistinctRecords", "CanSetTableLocation", "ConvertDBNullToDefault", "ConvertDateTimeType",
			"ConvertOtherNullToDefault", "CreateGroupTree", "EnableAsyncQuery", "EnablePushDownGroupBy", "EnableSaveDataWithReport",
			"EnableSaveSummariesWithReport", "EnableSelectDistinctRecords", "EnableTranslateDOSMemos", "EnableTranslateDOSStrings",
			"EnableUseCaseInsensitiveSQLData", "EnableUseDummyData", "EnableUseIndexForSpeed", "EnableVerifyOnEveryPrint", "ErrorOnMaxNumOfRecords",
			"InitialDataContext", "InitialReportPartName", "MaxNumOfRecords", "NumOfBrowsingRecords", "NumOfCachedBatches", "RefreshCEProperties",
			"ReportStyle", "RespectKeepGroupTogetherOnFirstPage", "RowsetBatchSize", "ShowAllHeadersOnDrillDown", "ShowTriggeredAlerts",
			"SuppressPrintingIfNoRecords", "VerifyStoredProcOnFirstRefresh", "ZoomMode"};
	static final List<String> INTS = Arrays.asList("MaxNumOfRecords", "NumOfBrowsingRecords", "NumOfCachedBatches", "RowsetBatchSize");
	static final List<String> TEXTS = Arrays.asList("InitialDataContext", "InitialReportPartName");
	static final String[] DATE_TIME = Val.type(new String[] {"ToString", "ToDate", "KeepDateTimeType"}, "ConvertDateTimeType");
	static final String[] ZOOM = Val.type(new String[] {"fitBothSides", "fitOneSide", "fitFullSize"}, "ZoomMode");
	static final String[] STYLES = Val.type(ReportSettings.REPORT_STYLES.clone(), "ReportStyle");
	/** Option -> offset of its flag byte in record 352's own fields (EnableUseCaseInsensitiveSQLData is stored inverted). */
	static final Map<String, Integer> R352 = new LinkedHashMap<>();
	static {
		R352.put("EnableUseIndexForSpeed", 1);
		R352.put("ConvertDBNullToDefault", 4);
		R352.put("EnableUseCaseInsensitiveSQLData", 12);
		R352.put("CreateGroupTree", 16);
		R352.put("EnableAsyncQuery", 20);
		R352.put("EnableSelectDistinctRecords", 22);
		R352.put("EnableVerifyOnEveryPrint", 26);
		R352.put("ConvertOtherNullToDefault", 28);
		R352.put("VerifyStoredProcOnFirstRefresh", 30);
		R352.put("RespectKeepGroupTogetherOnFirstPage", 34);
	}

	static final String[] PRINT = {"ContentHeight", "ContentWidth", "DissociatePageSizeAndPrinterPaperSize", "DriverName", "PageMargins", "PaperOrientation",
			"PaperSize", "PaperSource", "PortName", "PrinterDuplex", "PrinterName", "PrinterType"};
	static final String[] MARGINS = {"Bottom", "Left", "Right", "Top"};
	static final String[] SIZES = Val.type(ReportSettings.PAPER_SIZES.clone(), "PaperSize");
	static final String[] ORIENT = Val.type(ReportSettings.ORIENTATIONS.clone(), "PaperOrientation");
	static final String[] DUPLEX = Val.type(ReportSettings.DUPLEX.clone(), "PrinterDuplex");
	static final String[] SOURCES = Val.type(new String[] {"Upper", "Lower", "Middle", "Manual", "Envelope", "EnvManual", "Auto", "Tractor", "SmallFmt",
			"LargeFmt", "LargeCapacity", "Cassette", "FormSource"}, "PaperSource");
	/**
	 * Paper length and width in tenths of a millimetre the runtime writes for each paper size (by its DEVMODE number;
	 * oracle probe x/p6, every size).
	 */
	static final int[][] PAPER = {{0, 0}, {2790, 2150}, {2790, 2150}, {4310, 2790}, {2790, 4310}, {3550, 2150}, {2150, 1390}, {2660, 1840},
			{4200, 2960}, {2960, 2100}, {2960, 2100}, {2100, 1470}, {3530, 2500}, {2560, 1820}, {3300, 2150}, {2750, 2150}, {3550, 2530},
			{4310, 2790}, {2790, 2150}, {2250, 980}, {2410, 1040}, {2630, 1140}, {2790, 1200}, {2920, 1260}, {5580, 4310}, {8630, 5580},
			{11170, 8630}, {2200, 1100}, {2290, 1620}, {4570, 3230}, {3230, 2290}, {1620, 1130}, {2290, 1130}, {3530, 2500}, {2500, 1760},
			{1250, 1760}, {2300, 1100}, {1900, 980}, {1650, 920}, {2790, 3770}, {3040, 2150}, {3300, 2150}};

	static final String[] SUMMARY = {"Author", "Comments", "IsSavingWithPreview", "Keywords", "Subject", "Title"};
	static final Map<String, Integer> PIDS = new LinkedHashMap<>();
	static {
		PIDS.put("Title", 2);
		PIDS.put("Subject", 3);
		PIDS.put("Author", 4);
		PIDS.put("Keywords", 5);
		PIDS.put("Comments", 6);
	}

	// ---- set ------------------------------------------------------------------------------------------------

	static void set(Edit e) throws EditError {
		mainOnly(e);
		Map<String, Object> vals = e.values();
		List<String> keys = Edit.hashOrder(vals.keySet());
		Report main = e.doc.model;
		Map<String, Object> conv = new LinkedHashMap<>();
		switch (e.kind) {
		case "options":
			for (String k : keys) conv.put(k, option(new Path(k), vals.get(k)));
			break;
		case "printoptions":
			for (String k : keys) conv.put(k, printOption(main, new Path(k), vals.get(k)));
			break;
		default:
			for (String k : keys) conv.put(k, summary(new Path(k), vals.get(k)));
			break;
		}
		switch (e.kind) {
		case "options": applyOptions(e, main, conv); break;
		case "printoptions": applyPrint(e, main, conv); break;
		default: applySummary(e, main, conv); break;
		}
		e.change(e.label() + ": set " + String.join(", ", keys));
	}

	static String has(String what, String[] names) { return what + " (it has " + String.join(", ", names) + ")"; }

	static Object option(Path p, Object v) throws EditError {
		String n = p.name(0);
		if (p.size() != 1 || !Arrays.asList(OPTIONS).contains(n)) throw new EditError(has("ReportOptions has no property " + n + " that can be set", OPTIONS));
		if (INTS.contains(n)) return Val.integer(p, v);
		if (TEXTS.contains(n)) { String s = Val.text(p, v); return s == null ? "" : s; }
		if (n.equals("ConvertDateTimeType")) return Val.enumeration(p, v, DATE_TIME);
		if (n.equals("ZoomMode")) return Val.enumeration(p, v, ZOOM);
		if (n.equals("ReportStyle")) return Val.enumeration(p, v, STYLES);
		return Val.bool(p, v);
	}

	static Object printOption(Report main, Path p, Object v) throws EditError {
		String n = p.name(0);
		if (!Arrays.asList(PRINT).contains(n)) throw new EditError(has("PrintOptions has no property " + n + " that can be set", PRINT));
		if (n.equals("PageMargins")) {
			if (p.size() == 1) throw new EditError("PageMargins: a IPageMargins cannot be given as a value; set its properties instead");
			if (p.size() != 2 || !Arrays.asList(MARGINS).contains(p.name(1))) throw new EditError(has("PageMargins has no property " + p.name(1) + " that can be set", MARGINS));
			int m = Val.integer(p, v);
			if (m < 0) throw new EditError("Invalid argument");
			return m;
		}
		if (p.size() != 1) throw new EditError(n + ": a " + n + " cannot be given properties here");
		switch (n) {
		case "ContentHeight": case "ContentWidth": return Val.integer(p, v);
		case "DissociatePageSizeAndPrinterPaperSize": return Val.bool(p, v);
		case "DriverName": case "PortName": { String s = Val.text(p, v); return s == null ? "" : s; }
		case "PaperOrientation": return Val.enumeration(p, v, ORIENT);
		case "PaperSize": {
			int i = Val.enumeration(p, v, SIZES);
			if (i >= PAPER.length) throw new EditError(""); // "User": the runtime fails with no message
			return i;
		}
		case "PaperSource": return Val.enumeration(p, v, SOURCES);
		case "PrinterDuplex": return Val.enumeration(p, v, DUPLEX);
		case "PrinterName": throw new EditError(""); // the runtime fails with no message (probe p_PrinterName)
		default: throw new EditError("PrinterType: a PrinterType cannot be given as a value; set its properties instead");
		}
	}

	static Object summary(Path p, Object v) throws EditError {
		String n = p.name(0);
		if (p.size() != 1 || !Arrays.asList(SUMMARY).contains(n)) throw new EditError(has("SummaryInfo has no property " + n + " that can be set", SUMMARY));
		if (n.equals("IsSavingWithPreview")) return Val.bool(p, v);
		if (v == null) return "";
		if (v instanceof String) return v;
		if (v instanceof JsonIn.Num || v instanceof Boolean) return v.toString();
		// a list or an object is written as its JSON text, compact (probe f/cf2 30-35)
		StringBuilder b = new StringBuilder();
		json(b, v);
		return b.toString();
	}

	static void json(StringBuilder b, Object v) {
		if (v == null) b.append("null");
		else if (v instanceof String) {
			b.append('"');
			for (char c : ((String) v).toCharArray()) {
				if (c == '"' || c == '\\') b.append('\\').append(c);
				else if (c < 0x20) b.append(String.format("\\u%04x", (int) c));
				else b.append(c);
			}
			b.append('"');
		} else if (v instanceof java.util.List) {
			b.append('[');
			boolean first = true;
			for (Object x : (java.util.List<?>) v) {
				if (!first) b.append(',');
				first = false;
				json(b, x);
			}
			b.append(']');
		} else if (v instanceof Map) {
			b.append('{');
			boolean first = true;
			for (Map.Entry<?, ?> x : ((Map<?, ?>) v).entrySet()) {
				if (!first) b.append(',');
				first = false;
				json(b, String.valueOf(x.getKey()));
				b.append(':');
				json(b, x.getValue());
			}
			b.append('}');
		} else b.append(v);
	}

	// ---- records --------------------------------------------------------------------------------------------

	/** A record's own fields opened for editing; null when they are not the model's (a layout not seen). */
	static final class Own {
		final Layered l;
		final int level;
		byte[] b;

		Own(Rec r) throws EditError {
			if (r == null || r.src == null) throw new EditError("this report's settings record cannot be changed in RptKit (use the Crystal Reports designer)");
			l = new Layered(r.src);
			level = l.level(r.tag);
			if (level < 0 || !Arrays.equals(l.own(level), Arrays.copyOfRange(r.body, r.own, r.body.length)))
				throw new EditError("this report's settings record cannot be changed in RptKit (use the Crystal Reports designer)");
			b = Bytes.copy(l.own(level));
		}

		void commit() {
			if (Arrays.equals(b, l.own(level))) return;
			l.setOwn(level, b);
			l.commit();
		}
	}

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

	/**
	 * Whether the runtime saves a change of EnableSelectDistinctRecords (probes x/p9 to x/p12, 27 reports): 0 when the
	 * report reads a command (the change is taken and not saved), 1 when it reads no table or only tables over ODBC,
	 * JDBC or an OLE DB provider (saved, and the data is read again at the save), -1 otherwise (an ADO connection that
	 * names no provider: not saved in the reports seen, but not known in general).
	 */
	static int distinct(Report main) {
		boolean other = false;
		for (Report.Table t : main.tables) {
			if (t.kind == 7) return 0;
			String dll = t.driver == null ? "" : t.driver.toLowerCase(java.util.Locale.ROOT);
			boolean provider = false;
			for (Object[] p : t.properties) if ("Provider".equals(p[0]) && p[1] != null && !"".equals(p[1])) provider = true;
			if (!(dll.equals("crdb_odbc.dll") || dll.equals("crdb_jdbc.dll") || dll.equals("crdb_ado.dll") && provider)) other = true;
		}
		return other ? -1 : 1;
	}

	/** Options whose change makes the runtime read the data again at the save, so the saved data goes (probe x/p8). */
	static final List<String> REQUERY = Arrays.asList("EnableAsyncQuery", "EnableUseCaseInsensitiveSQLData", "EnableUseIndexForSpeed");

	/**
	 * The options whose change makes the runtime read the data again, as the report was opened; the save compares them
	 * with the report as saved, so a change turned back in the same edit list keeps the saved data (as the runtime does:
	 * probe f/tog, EnableUseIndexForSpeed false then true on 5_bar_chart_original.rpt).
	 */
	@SuppressWarnings("unchecked")
	static void requeryAtSave(Edit e, Map<String, Object> was) {
		if (e.doc.state.containsKey("options.requery")) return;
		Map<String, Object> keep = new LinkedHashMap<>();
		for (String n : REQUERY) keep.put(n, was.get(n));
		keep.put("EnableSelectDistinctRecords", was.get("EnableSelectDistinctRecords"));
		e.doc.state.put("options.requery", keep);
		e.doc.saveHooks.put("options", (doc, changes, warnings, errors) -> {
			Map<String, Object> now = ReportSettings.options(doc.model);
			Map<String, Object> first = (Map<String, Object>) doc.state.get("options.requery");
			for (Map.Entry<String, Object> x : first.entrySet())
				if (!String.valueOf(x.getValue()).equals(String.valueOf(now.get(x.getKey())))) {
					doc.dropSavedData("Database connectivity is unsupported.");
					return;
				}
		});
	}

	static void applyOptions(Edit e, Report main, Map<String, Object> conv) throws EditError {
		Map<String, Object> now = ReportSettings.options(main);
		boolean requery = false;
		for (String n : REQUERY) if (conv.containsKey(n) && !conv.get(n).equals(now.get(n))) requery = true;
		String sd = "EnableSelectDistinctRecords";
		if (conv.containsKey(sd) && !conv.get(sd).equals(now.get(sd))) {
			int d = distinct(main);
			if (d < 0) throw new EditError(sd + ": whether this report's database takes it is known only to Crystal Reports (set it in the Crystal Reports designer)");
			if (d == 0) {
				conv = new LinkedHashMap<>(conv);
				conv.remove(sd);
			} else requery = true;
		}
		Own o352 = null, o102 = null, o100 = null;
		for (Map.Entry<String, Object> x : conv.entrySet()) {
			String n = x.getKey();
			Object v = x.getValue();
			Integer at = R352.get(n);
			if (at != null || n.equals("ZoomMode")) {
				if (o352 == null) {
					Rec r = kid(main.body, 352);
					if (r == null) throw new EditError(n + ": this report has no options record; set it in the Crystal Reports designer");
					o352 = new Own(r);
				}
				int byteVal = n.equals("ZoomMode") ? (Integer) v : ((Boolean) v ^ n.equals("EnableUseCaseInsensitiveSQLData")) ? 1 : 0;
				int off = at == null ? 10 : at;
				if (off >= o352.b.length) throw new EditError(n + ": this report's options record is shorter than RptKit knows; set it in the Crystal Reports designer");
				o352.b[off] = (byte) byteVal;
			} else if (n.equals("SuppressPrintingIfNoRecords") || n.equals("ShowAllHeadersOnDrillDown")) {
				if (o102 == null) o102 = new Own(main.body);
				o102.b[n.equals("SuppressPrintingIfNoRecords") ? 46 : 48] = (byte) ((Boolean) v ? 1 : 0);
			} else if (n.equals("InitialReportPartName")) {
				if (o102 == null) o102 = new Own(main.body);
				o102.b = partName(o102.b, (String) v);
			} else if (n.equals("EnableSaveSummariesWithReport") || n.equals("EnableSaveDataWithReport")) {
				if (o100 == null) o100 = new Own(report(main));
				int at100 = 20 + (o100.b.length > 10 && o100.b[10] == 1 ? 1 : 0);
				int flags = Bytes.s32(o100.b, at100);
				int bit = n.equals("EnableSaveDataWithReport") ? 2 : 1;
				boolean on = (flags & bit) != 0;
				if (on == (Boolean) v) continue;
				if (bit == 2 && ((Boolean) v || !SdkSave.applies(e.doc)))
					throw new EditError(n + ": saving the data with the report is turned " + ((Boolean) v ? "on" : "off") + " only in the Crystal Reports designer");
				if (bit == 2) e.doc.discardData = true;
				Bytes.put32(o100.b, at100, (Boolean) v ? flags | bit : flags & ~bit);
			}
			// the rest the runtime takes and does not save
		}
		if (o352 != null) o352.commit();
		if (o102 != null) o102.commit();
		if (o100 != null) o100.commit();
		if (requery) requeryAtSave(e, now);
	}

	/**
	 * The initial report part in record 102 (the runtime's form, after the bytes d1 65): s32 n, then n bytes: s32 1, u8 0,
	 * str name, s32 1, u8 0 (probes o_InitialReportPartName, o_part). No name: n = 0.
	 */
	static byte[] partName(byte[] b, String name) throws EditError {
		int at = -1;
		for (int i = 60; i + 6 <= b.length; i++) if ((b[i] & 0xff) == 0xd1 && b[i + 1] == 0x65) { at = i + 2; break; }
		if (at < 0) throw new EditError("InitialReportPartName: in a report the designer saved, it is set only in the Crystal Reports designer");
		int n = Bytes.s32(b, at);
		if (n < 0 || at + 4 + n > b.length) throw new EditError("InitialReportPartName: a layout RptKit does not know; set it in the Crystal Reports designer");
		String cur = "";
		if (n > 0) {
			int q = at + 4 + 5;
			String s = Bytes.str(b, q);
			cur = s == null ? "" : s;
		}
		if (cur.equals(name)) return b;
		byte[] blob = name.isEmpty() ? new byte[0] : Bytes.cat(new byte[] {0, 0, 0, 1, 0}, Bytes.str(name), new byte[] {0, 0, 0, 1, 0});
		byte[] nn = new byte[4];
		Bytes.put32(nn, 0, blob.length);
		return Bytes.splice(b, at, 4 + n, Bytes.cat(nn, blob));
	}

	// ---- print options --------------------------------------------------------------------------------------

	static void applyPrint(Edit e, Report main, Map<String, Object> conv) throws EditError {
		Map<String, Object> cur = ReportSettings.printOptions(main);
		@SuppressWarnings("unchecked")
		Map<String, Object> curM = (Map<String, Object>) cur.get("PageMargins");
		// what differs from the current settings
		Map<String, Object> diff = new LinkedHashMap<>();
		for (Map.Entry<String, Object> x : conv.entrySet()) {
			String n = x.getKey();
			Object v = x.getValue(), now;
			switch (n) {
			case "PaperOrientation": now = cur.get(n); v = ORIENT[(Integer) v]; break;
			case "PaperSize": now = cur.get(n); v = SIZES[(Integer) v]; break;
			case "PaperSource": now = cur.get(n); v = SOURCES[(Integer) v]; break;
			case "PrinterDuplex": now = cur.get(n); v = DUPLEX[(Integer) v]; break;
			default: now = n.startsWith("PageMargins.") ? curM.get(n.substring(12)) : cur.get(n);
			}
			if (!String.valueOf(now).equals(String.valueOf(v))) diff.put(n, x.getValue());
		}
		if (diff.isEmpty()) return;
		Rec body = main.body;
		Own o102 = new Own(body);
		// margins: the printer's become 360 each, then the ones set
		int[] m = {main.page.marginLeft, main.page.marginRight, main.page.marginTop, main.page.marginBottom};
		if (main.page.defaultMargins) m = new int[] {360, 360, 360, 360};
		for (Map.Entry<String, Object> x : diff.entrySet()) {
			String n = x.getKey();
			if (!n.startsWith("PageMargins.")) continue;
			int i = Arrays.asList("Left", "Right", "Top", "Bottom").indexOf(n.substring(12));
			m[i] = (Integer) x.getValue();
		}
		if (m[0] + m[1] >= main.page.width || m[2] + m[3] >= main.page.height) throw new EditError("Invalid argument");
		for (int i = 0; i < 4; i++) Bytes.put32(o102.b, 3 + 4 * i, m[i]);
		// the page record's flag
		Own o398 = null;
		if (diff.containsKey("DissociatePageSizeAndPrinterPaperSize")) {
			Rec page = kid(body, 398);
			if (page == null) throw new EditError("DissociatePageSizeAndPrinterPaperSize: this report has no page record; add one in the Crystal Reports designer");
			o398 = new Own(page);
			int tail = Math.max(0, o398.b.length - 42);
			o398.b[o398.b.length - 1 - tail] = (byte) ((Boolean) diff.get("DissociatePageSizeAndPrinterPaperSize") ? 1 : 0);
		}
		// the printer settings record 7, under 5 (no printer) or 3 (a named printer: the runtime's save turns it into a 5,
		// with the form name emptied); with neither, a 5 is added after the body's 351
		Rec r5 = kid(body, 5), r3 = kid(body, 3);
		// a designer-saved file with no printer may hold a record 1 there instead: the runtime puts the 5 group in its
		// place (SampleReport.rpt and two more of the Samples)
		Rec r1 = r5 == null && r3 == null ? kid(body, 1) : null;
		Rec r17 = r1 == null ? null : kid(r1, 7);
		if (r1 != null && r1.kids.size() > (r17 == null ? 0 : 1)) throw new EditError("this report's printer record holds more than its settings; set its print options in the Crystal Reports designer");
		if (r17 != null) {
			// with its settings under the 1, the SDK keeps them there and changes only the fields set
			byte[] b7 = devmodeSet(r17, diff);
			o102.commit();
			if (o398 != null) o398.commit();
			if (b7 != null) {
				Own o7 = new Own(r17);
				o7.b = b7;
				o7.commit();
			}
			return;
		}
		Rec holder = r5 != null ? r5 : r3;
		Rec r7 = holder == null ? null : kid(holder, 7);
		if (holder != null && holder.kids.size() > (r7 == null ? 0 : 1)) throw new EditError("this report's printer record holds more than its settings; set its print options in the Crystal Reports designer");
		if (r7 != null && main.designerForm) {
			// the SDK changes only the fields set (exact/s orient, margins)
			byte[] b7 = devmodeSet(r7, diff);
			o102.commit();
			if (o398 != null) o398.commit();
			if (b7 != null) {
				Own o7 = new Own(r7);
				o7.b = b7;
				o7.commit();
			}
			return;
		}
		int[] dm = ReportSettings.devmode(r7);
		byte[] formTail = new byte[0];
		boolean form = false;
		if (r7 != null) {
			// mask, a u16 for each field, then the form name when the first u16 is 1
			Own o7 = new Own(r7);
			int bits = Integer.bitCount(Bytes.u16(o7.b, 2));
			form = Bytes.u16(o7.b, 0) != 0;
			int at = 4 + 2 * bits;
			if (form) {
				if (o7.b.length < at + 4 || o7.b.length != at + Bytes.strSize(o7.b, at)) throw new EditError("this report's printer settings have a layout RptKit does not know; set its print options in the Crystal Reports designer");
				formTail = r5 != null ? Arrays.copyOfRange(o7.b, at, o7.b.length) : Bytes.str("");
			} else if (o7.b.length != at) throw new EditError("this report's printer settings have a layout RptKit does not know; set its print options in the Crystal Reports designer");
		}
		// the record holds at least orientation, size, length, width and duplex (portrait, letter, simplex when absent);
		// the print quality goes when a y resolution is there (probes x/p6, x/p7; the harness: AccountBalance.rpt, BOM.rpt,
		// CustomerEquipmentCard_HANA.rpt, ServiceContract.rpt, JournalEntry.rpt)
		if (dm[0] < 0) dm[0] = 1;
		if (dm[1] < 0) dm[1] = 1;
		if (dm[12] < 0) dm[12] = 1;
		if (dm[13] >= 0) dm[10] = -1;
		for (Map.Entry<String, Object> x : diff.entrySet()) {
			int v = x.getValue() instanceof Integer ? (Integer) x.getValue() : 0;
			switch (x.getKey()) {
			case "PaperOrientation": dm[0] = v == 0 ? -1 : v; break;
			case "PaperSize": dm[1] = v; break;
			case "PrinterDuplex": dm[12] = v == 0 ? -1 : v; break;
			default: break;
			}
		}
		int size = dm[1];
		int[] lw = size >= 0 && size < PAPER.length ? PAPER[size] : size < 0 ? PAPER[1] : new int[] {dm[2], dm[3]};
		dm[2] = lw[0];
		dm[3] = lw[1];
		java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
		int mask = 0;
		for (int bit = 0; bit < 16; bit++) if (dm[bit] >= 0) mask |= 1 << bit;
		out.write(0);
		out.write(form ? 1 : 0);
		out.write(mask >> 8);
		out.write(mask);
		for (int bit = 0; bit < 16; bit++) if (dm[bit] >= 0) { out.write(dm[bit] >> 8); out.write(dm[bit]); }
		out.write(formTail, 0, formTail.length);
		byte[] b7 = out.toByteArray();
		o102.commit();
		if (o398 != null) o398.commit();
		if (r5 != null && r7 != null) {
			Own o7 = new Own(r7);
			o7.b = b7;
			o7.commit();
			return;
		}
		Records rs;
		try {
			rs = e.doc.contents(main);
		} catch (java.io.IOException x) {
			throw new EditError("the printer settings cannot be added in RptKit (use the Crystal Reports designer; " + x.getMessage() + ")");
		}
		if (r5 != null) {
			Own o5 = new Own(r5);
			if (o5.b.length == 2) { o5.b[1] = 1; o5.commit(); }
			int at = rs.indexOf(r5.src);
			if (at < 0) throw new EditError("the printer settings cannot be added in RptKit (use the Crystal Reports designer)");
			List<Tslv.Record> add = new ArrayList<>();
			add.add(like(r5.src, 7, b7));
			rs.insert(at + 1, add);
			rs.changed();
			return;
		}
		// a new 5 group: 5 (own 0001), 7, the closing 6; in place of the 3 group (or the 1), or after the 351
		Tslv.Record tmpl;
		int at;
		Rec old = r3 != null ? r3 : r1;
		if (old != null) {
			tmpl = old.src;
			at = rs.indexOf(old.src);
			if (at < 0) throw new EditError("the printer settings cannot be changed in RptKit (use the Crystal Reports designer)");
			rs.removeGroup(old.src);
		} else {
			Rec r351 = kid(body, 351);
			tmpl = r351 != null ? r351.src : body.src;
			at = r351 != null ? rs.end(r351.src) + 1 : rs.indexOf(body.src) + 1;
			if (at <= 0) throw new EditError("the printer settings cannot be added in RptKit (use the Crystal Reports designer)");
		}
		List<Tslv.Record> add = new ArrayList<>();
		add.add(like(tmpl, 5, new byte[] {0, 1}));
		add.add(like(tmpl, 7, b7));
		// the closing record in the header form of the body's own (a designer-saved file's records carry a schema word)
		add.add(like(rs.list().get(rs.end(body.src)), 6, new byte[0]));
		rs.insert(at, add);
		rs.changed();
	}

	/** Record 7's own with the orientation, paper size and duplex of diff written in, or null when none is set. */
	static byte[] devmodeSet(Rec r7, Map<String, Object> diff) throws EditError {
		Own o7 = new Own(r7);
		int[] dm = ReportSettings.devmode(r7);
		int at = 4 + 2 * Integer.bitCount(Bytes.u16(o7.b, 2));
		boolean form = Bytes.u16(o7.b, 0) != 0;
		if (form ? o7.b.length < at + 4 || o7.b.length != at + Bytes.strSize(o7.b, at) : o7.b.length != at)
			throw new EditError("this report's printer settings have a layout RptKit does not know; set its print options in the Crystal Reports designer");
		boolean set = false;
		for (Map.Entry<String, Object> x : diff.entrySet()) {
			int v = x.getValue() instanceof Integer ? (Integer) x.getValue() : 0;
			switch (x.getKey()) {
			case "PaperOrientation": dm[0] = v == 0 ? -1 : v; set = true; break;
			case "PaperSize":
				dm[1] = v;
				if (dm[2] >= 0 || dm[3] >= 0) {
					dm[2] = PAPER[v][0];
					dm[3] = PAPER[v][1];
				}
				set = true;
				break;
			case "PrinterDuplex": dm[12] = v == 0 ? -1 : v; set = true; break;
			default: break;
			}
		}
		if (!set) return null;
		java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
		int mask = 0;
		for (int bit = 0; bit < 16; bit++) if (dm[bit] >= 0) mask |= 1 << bit;
		out.write(o7.b, 0, 2);
		out.write(mask >> 8);
		out.write(mask);
		for (int bit = 0; bit < 16; bit++) if (dm[bit] >= 0) { out.write(dm[bit] >> 8); out.write(dm[bit]); }
		out.write(o7.b, at, o7.b.length - at);
		return out.toByteArray();
	}

	/** A new record of a tag below 256 in the header form of another record of the same stream. */
	static Tslv.Record like(Tslv.Record tmpl, int tag, byte[] body) {
		Tslv.Record r = Records.copy(tmpl);
		r.flag &= ~7;
		r.b1 = tag;
		r.setBody(body);
		return r;
	}

	// ---- summary info ---------------------------------------------------------------------------------------

	static void applySummary(Edit e, Report main, Map<String, Object> conv) throws EditError {
		Map<Integer, String> texts = new LinkedHashMap<>();
		for (Map.Entry<String, Object> x : conv.entrySet()) {
			Integer pid = PIDS.get(x.getKey());
			if (pid == null) continue; // IsSavingWithPreview: the runtime does not save it
			if (!ReportSettings.summaryText(main, pid).equals(x.getValue())) texts.put(pid, (String) x.getValue());
		}
		if (texts.isEmpty()) return;
		String path = ReportSettings.summaryPath(main);
		rptkit.core.Report.Part part = path == null ? null : e.doc.src.codec.part(path);
		ReportSettings.PropertySet ps = part == null ? null : ReportSettings.PropertySet.read(part.raw);
		if (ps == null) throw new EditError("this report has no summary information RptKit can write; set it in the Crystal Reports designer");
		for (Map.Entry<Integer, String> x : texts.entrySet()) ps.setText(x.getKey(), x.getValue());
		part.raw = ps.write();
		if (part.entry != null) part.entry.data = part.raw;
	}
}
