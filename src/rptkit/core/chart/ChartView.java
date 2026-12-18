package rptkit.core.chart;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import rptkit.core.Json.Obj;

/**
 * What chart: and designer: show for a chart, read from its definition record (289) and its template (3TF).
 *
 * chart: lists the chart type's regions and properties in a fixed order (ChartProps). Most values follow from the
 * template: fonts, the legend, the riser width, stacking and the value axis scale; the labels come from the
 * definition's titles.
 */
public final class ChartView {
	private ChartView() {}

	// ---------------------------------------------------------------------------------------------- definition (289)

	/** The decoded start of a chart definition record (289). */
	public static final class Def {
		public byte[] b;
		public int type, subtype;
		public final String[] titles = new String[8]; // title, subtitle, footnote, -, -, group, data, series
		public final int[] titleAt = new int[9]; // where each title (and the faces after them) starts
		public final String[] faces = new String[8];
		public int settings; // offset of the settings block
		public int tail = -1; // offset after the two face names that follow the settings block

		public int set(int i) { return settings + i < b.length ? b[settings + i] & 0xff : 0; }

		public int tail(int i) { return tail >= 0 && tail + i < b.length ? b[tail + i] & 0xff : 0; }

		public boolean pie() { return type == 3 || type == 4; }
	}

	static int s32(byte[] b, int o) {
		return o + 4 <= b.length ? (b[o] & 0xff) << 24 | (b[o + 1] & 0xff) << 16 | (b[o + 2] & 0xff) << 8 | (b[o + 3] & 0xff) : 0;
	}

	public static Def def(byte[] b) {
		Def d = new Def();
		d.b = b;
		d.type = b[0] & 0xff;
		int o;
		if ((b[1] & 0x80) != 0) {
			d.subtype = (b[1] & 0xff) << 8 | (b[2] & 0xff);
			o = 3;
		} else {
			d.subtype = b[1] & 0xff;
			o = 2;
		}
		for (int k = 0; k < 8; k++) {
			d.titleAt[k] = o;
			int n = s32(b, o);
			o += 4;
			if (n <= 0) d.titles[k] = n == 0 ? null : "";
			else {
				d.titles[k] = new String(b, o, Math.max(0, Math.min(n - 1, b.length - o)), StandardCharsets.UTF_8);
				o += n;
			}
		}
		d.titleAt[8] = o;
		for (int k = 0; k < 8; k++) {
			int n = s32(b, o);
			o += 4;
			if (n > 0) {
				d.faces[k] = new String(b, o, Math.max(0, Math.min(n - 1, b.length - o)), StandardCharsets.UTF_8);
				o += n;
			}
		}
		d.settings = o;
		// the two face names after the settings block: where the type's settings end, else the first that reads as two names
		d.tail = faces(b, o + 110 + (d.pie() ? 2 : d.type == 5 || d.type == 6 ? 1 : 0));
		for (int st = o + 8; d.tail < 0 && st < b.length - 8; st++) d.tail = faces(b, st);
		return d;
	}

	/** Where the tail starts when two face names start at {@code st}; -1 when they do not. */
	static int faces(byte[] b, int st) {
		int n = s32(b, st);
		if (n < 1 || n > 33 || st + 4 + n > b.length || b[st + 4 + n - 1] != 0) return -1;
		for (int k = st + 4; k < st + 4 + n - 1; k++) if (b[k] < 32 || b[k] >= 127) return -1;
		int n2 = s32(b, st + 4 + n);
		return n2 < 1 || n2 > 33 ? -1 : st + 4 + n + 4 + n2;
	}

	// ---------------------------------------------------------------------------------------------- template look-up

	/** A template's records by "NAME@DEST#ELEMENT" (element empty when none), with their attributes. */
	static final class Look {
		final Map<String, Map<String, String>> at = new HashMap<>();
		final Map<String, String> fontNames = new HashMap<>();

		Look(Tf3 t) {
			if (t == null) return;
			for (Tf3.Rec r : t.recs) {
				String dn = r.destName();
				int el = r.element();
				String key = r.name() + "@" + (dn == null ? "" : dn) + "#" + (el < 0 ? "" : String.valueOf(el));
				if (at.containsKey(key)) continue;
				Map<String, String> a = Tf3.attributes(r);
				at.put(key, a);
				if (r.name().equals("STDDRAW_FONTNAMEINFO") && "GRAPH_FONTMASTER".equals(dn) && el >= 0) fontNames.put(String.valueOf(el), a.get("Name"));
			}
		}

		String get(String rec, String attr) {
			Map<String, String> a = at.get(rec);
			return a == null ? null : a.get(attr);
		}

		int num(String rec, String attr, int dflt) {
			String v = get(rec, attr);
			if (v == null) return at.containsKey(rec) ? 0 : dflt;
			try {
				return Integer.parseInt(v.trim());
			} catch (NumberFormatException e) {
				return dflt;
			}
		}

		byte[] data(String rec) {
			if (!at.containsKey(rec)) return null;
			String h = get(rec, "Data");
			return h == null ? new byte[0] : Tf3.unhex(h);
		}
	}

	// ---------------------------------------------------------------------------------------------- the type

	/** The chart: type ("bar", "pie", ...), from the template's graph type and the definition's type. */
	public static String type(Tf3 t, Def d) {
		Look l = new Look(t);
		int g = l.num("LOOK_NGRAPHTYPE@#", "Value", 18), s = l.num("LOOK_SUBTYPE@#", "Value", 2);
		return type(g, s, d == null ? 0 : d.type);
	}

	static String type(int g, int s, int defType) {
		switch (g) {
		case 18: case 25: return defType == 11 ? "numeric_x_bar" : "bar";
		case 35: case 31: return "line";
		case 17: case 24: return "surface";
		case 36: case 38: return s == 6 ? "donut" : "pie";
		case 0: case 5: case 9: case 10: return "3dbar";
		case 7: case 8: case 16: return "3dsurface";
		case 21: case 28: return "bubble";
		case 32: case 42: return "scatter";
		case 41: return "radar_line";
		case 60: return "funnel";
		case 59: return "gauge";
		case 30: case 34: return "histogram";
		case 23: return "gantt_start_end";
		case 37: return "stock_hl";
		default: return "bar";
		}
	}

	// ---------------------------------------------------------------------------------------------- chart:

	static final Map<String, List<String[]>> PROPS = new LinkedHashMap<>();
	static {
		for (String line : ChartProps.DATA) {
			String[] f = line.split("\t", -1);
			PROPS.computeIfAbsent(f[0], k -> new ArrayList<>()).add(f);
		}
	}

	static final String[][] FONT_DESTS = {
		{"root/title", "LOOK_TITLE"}, {"root/subtitle", "LOOK_SUBTITLE"}, {"root/footnote", "LOOK_FOOTNOTE"},
		{"root/xaxis/title", "LOOK_TITLEXAXIS"}, {"root/yaxis/title", "LOOK_TITLEY1AXIS"}, {"root/yaxis2/title", "LOOK_TITLEY2AXIS"},
		{"root/legend", "LOOK_HEADER4"}, {"root/xaxis/axislabels", "LOOK_HEADER2"}, {"root/yaxis/axislabels", "LOOK_LABEL3"},
		{"root/yaxis2/axislabels", "LOOK_HEADER3"}};

	/** The chart: view of a chart: {"Type": "pfjgraphics/<type>", "Regions": {...}}. */
	public static Obj properties(Tf3 t, Def d, int width, int height, int templateSize) {
		Look l = new Look(t);
		String type = type(t, d);
		Map<String, String> v = new HashMap<>(); // "region|prop" or "region|@vis" -> value
		// sizes
		v.put("root|twipwidth", String.valueOf(width));
		v.put("root|twipheight", String.valueOf(height));
		v.put("root|3tf", "(chart template, " + templateSize + " bytes: rptkit inspect <report> template:<chart>)");
		if (l.at.containsKey("LOOK_NINTRAGRPTHICK@#")) v.put("root|riserwidth", String.valueOf(100 - l.num("LOOK_NINTRAGRPTHICK@#", "Value", 0)));
		int sub = l.num("LOOK_SUBTYPE@#", "Value", 2);
		v.put("root|horizontalOrientation", String.valueOf(horizontal(l.num("LOOK_NGRAPHTYPE@#", "Value", 18))));
		String bg = l.get("STDDRAW_COLORINSTREC@LOOK_AREACOLORS#1", "Color");
		if (bg != null) v.put("root|bgcolor", "9999".equals(l.get("STDDRAW_COLORINSTREC@LOOK_AREACOLORS#1", "SpectrumBin")) ? "" : "0;[" + rgb(bg) + "]");
		int[] grid = grids(l);
		v.put("root/yaxis/majorgrid|display", String.valueOf(grid[0] != 0));
		v.put("root/yaxis/majorgrid|@vis", grid[0] != 0 ? "1" : "0");
		v.put("root/yaxis/minorgrid|display", String.valueOf(grid[1] != 0));
		v.put("root/yaxis/minorgrid|@vis", grid[1] != 0 ? "1" : "0");
		v.put("root/xaxis/majorgrid|display", String.valueOf(grid[2] != 0));
		v.put("root/xaxis/majorgrid|@vis", grid[2] != 0 ? "1" : "0");
		v.put("root/xaxis/minorgrid|display", String.valueOf(grid[3] != 0));
		v.put("root/xaxis/minorgrid|@vis", grid[3] != 0 ? "1" : "0");
		v.put("root|stacked", String.valueOf(sub == 1));
		v.put("root|stacked/100%", String.valueOf(sub == 3));
		// legend
		if (l.at.containsKey("LOOK_BLEGENDWANTED@#")) {
			boolean on = l.num("LOOK_BLEGENDWANTED@#", "Value", 0) == 1;
			v.put("root/legend|display", String.valueOf(on));
			v.put("root/legend|@vis", on ? "1" : "0");
		}
		if (l.at.containsKey("DEFAULT_LEGEND_POSITION@#")) {
			int p = l.num("DEFAULT_LEGEND_POSITION@#", "Value", 1);
			v.put("root/legend|position", p == 3 ? "bottom" : p == 0 ? "custom" : "right");
		}
		// titles shown: the template's LOOK_BSHOW* records
		String[][] shows = {{"root/title", "LOOK_BSHOWTITLE"}, {"root/subtitle", "LOOK_BSHOWSUBTITLE"}, {"root/footnote", "LOOK_BSHOWFOOTNOTE"},
			{"root/xaxis/title", "LOOK_BSHOWXAXISTITLE"}, {"root/yaxis/title", "LOOK_BSHOWY1AXISTITLE"}, {"root/yaxis2/title", "LOOK_BSHOWY2AXISTITLE"}};
		for (String[] sh : shows) if (l.at.containsKey(sh[1] + "@#")) v.put(sh[0] + "|@vis", l.num(sh[1] + "@#", "Value", 1) != 0 ? "1" : "0");
		// fonts
		for (String[] fd : FONT_DESTS) {
			String f = font(l, fd[1], height);
			if (f != null) v.put(fd[0] + "|font", f);
		}
		// titles
		if (d != null) {
			v.put("root/title|label", nz(d.titles[0]));
			v.put("root/subtitle|label", nz(d.titles[1]));
			v.put("root/footnote|label", nz(d.titles[2]));
			v.put("root/xaxis/title|label", nz(d.titles[5]));
			v.put("root/yaxis/title|label", nz(d.titles[6]));
			if (d.tail >= 0) {
				String auto = String.valueOf(d.tail(77) == 1);
				v.put("root/footnote|autotext", auto);
				v.put("root/subtitle|autotext", auto);
			}
		}
		// axis scales
		String[][] axes = {{"xaxis", "DLOOK_X1DATA"}, {"yaxis", "DLOOK_Y1DATA"}, {"yaxis2", "DLOOK_Y2DATA"}};
		for (String[] ax : axes) {
			byte[] b = l.data("DATAAXISCLASS@" + ax[1] + "#");
			if (b == null) continue;
			b = java.util.Arrays.copyOf(b, Math.max(b.length, 64));
			v.put("root/" + ax[0] + "/scale|manualhashcount", String.valueOf(b[20] & 0xff));
			boolean manual = b[0] == 1;
			v.put("root/" + ax[0] + "/scale|scalemaxauto", String.valueOf(!manual));
			v.put("root/" + ax[0] + "/scale|scaleminauto", String.valueOf(!manual));
			if (manual) {
				v.put("root/" + ax[0] + "/scale|scalemin", String.valueOf(f64(b, 2)));
				v.put("root/" + ax[0] + "/scale|scalemax", String.valueOf(f64(b, 10)));
			}
		}
		Obj out = new Obj("(Chart)");
		out.put("Type", "pfjgraphics/" + type);
		Obj regions = new Obj("(Regions)");
		out.put("Regions", regions);
		Obj props = null;
		for (String[] f : PROPS.getOrDefault(type, PROPS.get("bar"))) {
			if (f.length == 3) {
				Obj r = new Obj("(Region)");
				r.put("Visibility", v.getOrDefault(f[1] + "|@vis", f[2]));
				props = new Obj("(Properties)");
				r.put("Properties", props);
				regions.put(f[1], r);
			} else if (props != null) {
				Obj p = new Obj("(Property)");
				p.put("Type", f[3]);
				p.put("Value", v.getOrDefault(f[1] + "|" + f[2], f[4]));
				props.put(f[2], p);
			}
		}
		return out;
	}

	static String rgb(String col) {
		return Integer.parseInt(col.substring(1, 3), 16) + ";" + Integer.parseInt(col.substring(3, 5), 16) + ";" + Integer.parseInt(col.substring(5, 7), 16) + ";0";
	}

	/** Grid lines: value axis major, minor; group axis major, minor (the first byte of the axes' look records). */
	static int[] grids(Look l) {
		byte[] y = l.data("AXISLOOKCLASS_2@LOOK_Y1AXIS#"), x = l.data("AXISLOOKCLASS_2@LOOK_O1AXIS#");
		int yb = y == null || y.length == 0 ? 0 : y[0] & 0xff, xb = x == null || x.length == 0 ? 0 : x[0] & 0xff;
		return new int[] {yb & 4, yb & 8, xb & 8, xb & 4};
	}

	static String grid(int major, int minor) {
		return major != 0 && minor != 0 ? "Both" : major != 0 ? "Major" : minor != 0 ? "Minor" : "None";
	}

	// ---------------------------------------------------------------------------------------------- object:<chart>

	static final Map<String, String> STYLE_TYPES = new HashMap<>();
	static {
		String[] t = {"bar", "Bar", "numeric_x_bar", "Numeric", "line", "Line", "surface", "Area", "pie", "Pie", "donut", "Doughnut",
				"3dbar", "3DRiser", "3dsurface", "3DSurface", "bubble", "Bubble", "scatter", "XYScatter", "radar_line", "Radar",
				"funnel", "Funnel", "gauge", "Gauge", "histogram", "Histogram", "gantt_start_end", "Gantt", "stock_hl", "Stock"};
		for (int i = 0; i < t.length; i += 2) STYLE_TYPES.put(t[i], t[i + 1]);
	}

	/** The graph types drawn across: bars, areas, lines, histograms, scatters and bubbles. */
	static boolean horizontal(int g) {
		return g == 24 || g == 25 || g == 28 || g == 30 || g == 31 || g == 32;
	}

	/** The definition's types, which the SDK's ChartStyle.Type reads. */
	static final String[] DEF_TYPES = {"bar", "line", "surface", "pie", "donut", "3dbar", "3dsurface", "scatter", "radar_line", "bubble",
		"stock_hl", "numeric_x_bar", "gauge", "gantt_start_end", "funnel", "histogram"};

	static String subtype(String type, int g, int s) {
		switch (type) {
		case "bar": return s == 1 ? "BarStacked" : s == 3 ? "BarPercent" : "Bar";
		case "numeric_x_bar": return "NumericBar";
		case "line": return s == 1 ? "LineStacked" : s == 3 ? "LinePercent" : "Line";
		case "surface": return s == 1 ? "AreaStacked" : s == 3 ? "AreaPercent" : "Area";
		case "pie": return g == 36 ? "PieMultiple" : "Pie";
		case "donut": return g == 36 ? "DoughnutMultiple" : "Doughnut";
		case "3dbar": return g == 10 ? "ThreeDPyramid" : g == 9 ? "ThreeDOctagon" : g == 5 ? "ThreeDCutCorners" : "ThreeDBar";
		case "3dsurface": return g == 7 ? "ThreeDSurfaceHoneycomb" : g == 8 ? "ThreeDSurfaceWithSides" : "ThreeDSurface";
		case "scatter": return "Scatter";
		case "stock_hl": return "StockHighLow";
		default: return STYLE_TYPES.getOrDefault(type, "Bar");
		}
	}

	/** True when the chart draws one pie (or doughnut) per series value: its definition then has a series group. */
	public static boolean multiple(Tf3 t) {
		return new Look(t).num("LOOK_NGRAPHTYPE@#", "Value", 18) == 36;
	}

	/** The ChartStyle of object:<chart>. */
	public static Obj chartStyle(Tf3 t, Def d) {
		Look l = new Look(t);
		int g = l.num("LOOK_NGRAPHTYPE@#", "Value", 18), s = l.num("LOOK_SUBTYPE@#", "Value", 2);
		String type = d != null && d.type >= 0 && d.type < DEF_TYPES.length ? DEF_TYPES[d.type] : type(g, s, 0);
		Obj o = new Obj("(ChartStyle)");
		o.put("BarSize", new Obj("(BarSize)"));
		o.put("ChartDataPoint", new Obj("(ChartDataPoint)"));
		int[] grid = grids(l);
		o.put("DataAxisGridLine", grid(grid[0], grid[1]));
		byte[] b = l.data("DATAAXISCLASS@DLOOK_Y1DATA#");
		boolean manual = b != null && b.length > 0 && b[0] == 1;
		if (manual) b = java.util.Arrays.copyOf(b, Math.max(b.length, 32));
		o.put("DataAxisMaxValue", manual ? f64(b, 10) : 150.0);
		o.put("DataAxisMinValue", manual ? f64(b, 2) : 0.0);
		o.put("DataAxisNumberFormat", "CustomNumberFormat");
		o.put("DataValueNumberFormat", "CustomNumberFormat");
		o.put("EnableDataAxisAutoRange", !manual);
		o.put("EnableDepthEffect", false);
		o.put("EnableShowLegend", l.num("LOOK_BLEGENDWANTED@#", "Value", 0) == 1);
		o.put("EnableShowMarkers", l.num("SERDEPLOOKCLASS_002@LOOK_VASERDEPLOOK#0", "DataLineType", 1) != 2);
		o.put("GroupAxisGridLine", grid(grid[2], grid[3]));
		o.put("IsVertical", !horizontal(g));
		o.put("LegendLayout", new Obj("(LegendLayout)"));
		o.put("LegendPosition", new Obj("(LegendPosition)"));
		o.put("MarkerShape", new Obj("(MarkerShape)"));
		o.put("MarkerSize", new Obj("(MarkerSize)"));
		o.put("PieSize", new Obj("(PieSize)"));
		o.put("SeriesAxisGridLine", "None");
		o.put("SliceDetachment", new Obj("(SliceDetachment)"));
		o.put("Subtype", subtype(type, g, s));
		o.put("Template", null);
		o.put("TextDefaultOption", false);
		Obj to = new Obj("(ChartTextOptions)");
		String[][] text = {{"DataLabelFont", null}, {"DataTitle", "6"}, {"DataTitleFont", null}, {"Footnote", "2"}, {"FootnoteFont", null},
				{"GroupLabelFont", null}, {"GroupTitle", "5"}, {"GroupTitleFont", null}, {"LegendFont", null}, {"SeriesLabelFont", null},
				{"SeriesTitle", "7"}, {"SeriesTitleFont", null}, {"Subtitle", "1"}, {"SubtitleFont", null}, {"Title", "0"}, {"TitleFont", null}};
		for (String[] x : text) {
			if (x[1] == null) to.put(x[0], "(FontColor)");
			else to.put(x[0], d == null ? "" : nz(d.titles[Integer.parseInt(x[1])]));
		}
		o.put("TextOptions", to);
		o.put("Type", STYLE_TYPES.getOrDefault(type, "Bar"));
		o.put("ViewingAngle", new Obj("(ViewingAngle)"));
		return o;
	}

	static final Map<String, String> GRAPHICS = new HashMap<>();
	static {
		for (int i = 0; i + 1 < ChartProps.GRAPHIC.length; i += 2) GRAPHICS.put(ChartProps.GRAPHIC[i], ChartProps.GRAPHIC[i + 1]);
	}

	/** The GraphicInstance of object:<chart>, as far as depth 3 (the charting engine's own objects past that are not kept). */
	@SuppressWarnings("unchecked")
	public static Object graphicInstance(Tf3 t, Def d) {
		String json = GRAPHICS.get(type(t, d));
		if (json == null) return null;
		return toObj(rptkit.core.edit.JsonIn.parse(json), "(GraphicInstance)");
	}

	@SuppressWarnings("unchecked")
	static Object toObj(Object v, String label) {
		if (v instanceof Map) {
			Obj o = new Obj(label);
			for (Map.Entry<String, Object> e : ((Map<String, Object>) v).entrySet()) o.put(e.getKey(), toObj(e.getValue(), "(" + e.getKey() + ")"));
			return o;
		}
		if (v instanceof List) {
			List<Object> l = new ArrayList<>();
			for (Object x : (List<Object>) v) l.add(toObj(x, null));
			return l;
		}
		return v;
	}

	static String nz(String s) { return s == null ? "" : s; }

	static double f64(byte[] b, int o) {
		long x = 0;
		for (int i = 7; i >= 0; i--) x = x << 8 | (b[o + i] & 0xff);
		return Double.longBitsToDouble(x);
	}

	/** A text font of the chart: {name, size in points (Double), face bits (1 bold, 2 italic, 4 underline, 8 strikeout), 0xRRGGBB}. */
	public static Object[] textFont(Tf3 t, String region, int height) {
		Look l = new Look(t);
		for (String[] fd : FONT_DESTS) {
			if (!fd[0].equals(region)) continue;
			String f = font(l, fd[1], height);
			if (f == null) return null;
			String[] p = f.substring(1, f.length() - 4).split("\\];\\[");
			String[] c = p[3].split(";");
			int rgb = Integer.parseInt(c[0]) << 16 | Integer.parseInt(c[1]) << 8 | Integer.parseInt(c[2]);
			return new Object[] {p[0], Double.parseDouble(p[1]), Integer.parseInt(p[2]), rgb};
		}
		return null;
	}

	/** "[name];[size];[face];[r;g;b;0];[]", the size scaled to the chart's height. */
	static String font(Look l, String dest, int height) {
		String fk = "STDDRAW_FONTINSTREC_6@" + dest + "#";
		if (!l.at.containsKey(fk)) return null;
		double raw = l.num(fk, "Size", 0) * (height / 20.0) / 32767.0;
		double p = Math.floor(raw * 4 + 0.5) / 4;
		String size = String.format(java.util.Locale.ROOT, "%.2f", p).replaceAll("0+$", "");
		if (size.endsWith(".")) size += "0";
		String col = l.get("STDDRAW_COLORINSTREC@" + dest + "#", "Color");
		if (col == null) col = "#000000";
		String rgb = rgb(col);
		String face = l.get(fk, "TextFace");
		String idx = l.get(fk, "FontIndex");
		String name = l.fontNames.getOrDefault(idx == null ? "0" : idx, "?");
		return "[" + name + "];[" + size + "];[" + (face == null ? "0" : face) + "];[" + rgb + "];[]";
	}

	// ---------------------------------------------------------------------------------------------- designer:

	/** The Chart Expert's settings, in the order designer: lists them. */
	public static final String[] DESIGNER_KEYS = {"LegendPosition", "DataLabels", "ColorMode", "ViewingAngle", "BarSize", "PieSize",
		"SliceDetachment", "PieLegendLayout", "MarkerSize", "MarkerShape", "TransparentBackground", "Aliases", "Highlights"};

	static final String[] LEGEND = {"placeRight", "placeLeft", "placeBottom", "customPlacement"};
	static final String[] LABELS = {"none", "showLabel", "showValue", "customLabel", "showLabelAndValue"};
	static final String[] COLOR_MODE = {"color", "blackAndWhite"};
	static final String[] VIEW = {"customView", "standardView", "tallView", "topView", "distortedView", "shortView", "groupEyeView",
		"groupEmphasisView", "fewSeriesView", "fewGroupsView", "distortedStdView", "thickGroupsView", "shorterView", "thickSeriesView",
		"thickStdView", "birdsEyeView", "maxView"};
	static final String[] VIEW_ORDER = {"standardView", "tallView", "topView", "distortedView", "shortView", "groupEyeView",
		"groupEmphasisView", "fewSeriesView", "fewGroupsView", "distortedStdView", "thickGroupsView", "shorterView", "thickSeriesView",
		"thickStdView", "birdsEyeView", "maxView", "customView"};
	static final String[] BAR = {"minimumBarSize", "smallBarSize", "averageBarSize", "largeBarSize", "maximumBarSize"};
	static final String[] PIE = {"maximumPieSize", "largePieSize", "averagePieSize", "smallPieSize", "minimumPieSize"}; // x16
	static final String[] SLICE = {"noDetachment", "smallestSlice", "largestSlice"};
	static final String[] PIE_LEGEND = {"percentLayout", "amountLayout", "bothLayout", "noneLayout"};
	static final String[] MARKER_SIZE = {"smallMarkers", "mediumSmallMarkers", "mediumMarkers", "mediumLargeMarkers", "largeMarkers"};
	static final String[] MARKER_SHAPE = {"noMarker", "rectangleShape", null, null, "circleShape", "diamondShape", null, null, "triangleShape",
		"customMarkerShape"};
	static final String[] MARKER_SHAPE_ORDER = {"noMarker", "rectangleShape", "circleShape", "diamondShape", "triangleShape", "customMarkerShape"};

	static boolean threeD(Def d) { return d.type == 5 || d.type == 6; }

	/** Where a setting's byte is in the settings block (-1: not kept for this chart type). */
	static int at(Def d, String key) {
		boolean pie = d.pie();
		switch (key) {
		case "LegendPosition": return 2;
		case "BarSize": return 5;
		case "PieSize": return pie ? 6 : -1;
		case "SliceDetachment": return pie ? 7 : -1;
		case "MarkerSize": return pie ? 8 : 6;
		case "MarkerShape": return pie ? 9 : 7;
		case "ColorMode": return pie ? 83 : 81;
		case "DataLabels": return pie ? 84 : 82;
		case "ViewingAngle": return threeD(d) ? 84 : -1;
		default: return -1;
		}
	}

	static String name(String[] names, int i, String dflt) { return i >= 0 && i < names.length && names[i] != null ? names[i] : dflt; }

	/** One designer setting as designer: shows it. */
	public static Object designerValue(Def d, String key) {
		switch (key) {
		case "LegendPosition": return name(LEGEND, d.set(2), "placeRight");
		case "DataLabels": return name(LABELS, d.set(at(d, key)), "none");
		case "ColorMode": return name(COLOR_MODE, d.set(at(d, key)), "color");
		case "ViewingAngle": {
			if (!threeD(d)) return "birdsEyeView";
			int v = d.set(84);
			return v == 0 ? "birdsEyeView" : name(VIEW, v, "birdsEyeView");
		}
		case "BarSize": return name(BAR, d.set(5), "largeBarSize");
		case "PieSize": return name(PIE, ((d.pie() ? Math.max(d.set(6), d.tail(21)) : d.tail(21)) + 8) / 16, "largePieSize");
		case "SliceDetachment": return d.pie() ? name(SLICE, d.set(7), "noDetachment") : "noDetachment";
		case "PieLegendLayout": return name(PIE_LEGEND, d.tail(90), "percentLayout");
		case "MarkerSize": {
			int v = d.set(at(d, key));
			return v < MARKER_SIZE.length ? MARKER_SIZE[v] : String.valueOf(v);
		}
		case "MarkerShape": return name(MARKER_SHAPE, d.set(at(d, key)), "rectangleShape");
		case "TransparentBackground": return String.valueOf(d.tail(95) == 1);
		case "Aliases": {
			Obj a = new Obj("(Aliases)");
			int q = aliasAt(d);
			if (q < 0) return a;
			int n = s32(d.b, q);
			q += 4;
			for (int k = 0; k < n && q + 4 <= d.b.length; k++) {
				String[] kk = new String[1];
				q = str(d.b, q, kk);
				String[] vv = new String[1];
				q = str(d.b, q, vv);
				a.put(kk[0] == null ? "" : kk[0], vv[0] == null ? "" : vv[0]);
			}
			return a;
		}
		case "Highlights": return highlights(d);
		default: return null;
		}
	}

	/**
	 * One color highlight of the Chart Expert. The list follows the aliases: an s32 count, then one record 191 per
	 * highlight. Its body is a u8 condition (0 is "is equal to"), a record 344 holding an empty record 343 and the value
	 * (an s32 string), two zero bytes, the color (a COLORREF, big-endian), two zero bytes, the field (its stored name, an
	 * s32 string), and the field reference's u8 kind, s16 index and two zero bytes. The designer masks the three records
	 * and gives them a schema word (flags f8 and f9); the Java runtime writes them plain (d0 and d1).
	 */
	public static final class Highlight {
		public int condition;
		public String value;
		public int rgb;
		public String field;
		public int kind, index;

		public String fieldForm() { return "{" + field + "}"; }

		public String color() { return String.format("#%06X", rgb); }

		public String conditionName() { return condition == 0 ? "equalTo" : "condition " + condition; }
	}

	/** The color highlights, or null when the list does not read as one. */
	public static List<Highlight> readHighlights(Def d) {
		int q = highlightsAt(d);
		if (q < 0) return null;
		int h = s32(d.b, q);
		q += 4;
		if (h < 0 || h > 4096) return null;
		List<Highlight> out = new ArrayList<>();
		for (int k = 0; k < h; k++) {
			rptkit.core.Tslv.Record r = rptkit.core.Tslv.parse(d.b, q, d.b.length);
			if (r == null || r.tag() != 191) return null;
			q += r.headerSize() + r.length();
			Highlight x = readHighlight(r.body());
			if (x == null) return null;
			out.add(x);
		}
		return out;
	}

	static Highlight readHighlight(byte[] b) {
		if (b.length < 1) return null;
		Highlight x = new Highlight();
		x.condition = b[0] & 0xff;
		rptkit.core.Tslv.Record v = rptkit.core.Tslv.parse(b, 1, b.length);
		if (v == null || v.tag() != 344) return null;
		byte[] vb = v.body();
		rptkit.core.Tslv.Record t = rptkit.core.Tslv.parse(vb, 0, vb.length);
		if (t == null || t.tag() != 343) return null;
		String[] s = new String[1];
		str(vb, t.headerSize() + t.length(), s);
		x.value = s[0] == null ? "" : s[0];
		int q = 1 + v.headerSize() + v.length();
		if (q + 12 > b.length) return null;
		x.rgb = (b[q + 5] & 0xff) << 16 | (b[q + 4] & 0xff) << 8 | (b[q + 3] & 0xff);
		q = str(b, q + 8, s);
		if (s[0] == null || q + 5 > b.length) return null;
		x.field = s[0];
		x.kind = b[q] & 0xff;
		x.index = (short) ((b[q + 1] & 0xff) << 8 | (b[q + 2] & 0xff));
		return x;
	}

	static List<Object> highlights(Def d) {
		List<Object> out = new ArrayList<>();
		List<Highlight> hs = readHighlights(d);
		if (hs == null) return out;
		for (Highlight x : hs) {
			Obj o = new Obj("(Highlight)");
			o.put("Field", x.fieldForm());
			o.put("Condition", x.conditionName());
			o.put("Value", x.value);
			o.put("Color", x.color());
			out.add(o);
		}
		return out;
	}

	/** Where the highlights' count is: after the aliases. */
	static int highlightsAt(Def d) {
		int q = aliasAt(d);
		if (q < 0) return -1;
		int n = s32(d.b, q);
		q += 4;
		for (int k = 0; k < 2 * n; k++) q = str(d.b, q, new String[1]);
		return q + 4 <= d.b.length ? q : -1;
	}

	/**
	 * A definition with the highlights replaced: a new byte array, or null when the list does not read. New records
	 * take the form of the chart's first highlight, or the designer's form when it has none.
	 */
	public static byte[] withHighlights(Def d, List<Highlight> hs) {
		int q = highlightsAt(d);
		if (q < 0 || readHighlights(d) == null) return null;
		int end = q + 4;
		int[] form = {0xf8, 0x0700};
		for (int k = 0, h = s32(d.b, q); k < h; k++) {
			rptkit.core.Tslv.Record r = rptkit.core.Tslv.parse(d.b, end, d.b.length);
			if (k == 0) form = new int[] {r.flag & ~3, r.schema};
			end += r.headerSize() + r.length();
		}
		java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
		o.write(d.b, 0, q);
		putS32(o, hs.size());
		for (Highlight x : hs) highlightRecord(x, form).write(o);
		o.write(d.b, end, d.b.length - end);
		return o.toByteArray();
	}

	static rptkit.core.Tslv.Record record(int tag, int[] form, byte[] body) {
		rptkit.core.Tslv.Record r = new rptkit.core.Tslv.Record();
		r.flag = form[0] | (tag >> 8 & 3);
		r.b1 = tag & 0xff;
		r.schema = (form[0] & 0x20) != 0 ? form[1] : -1;
		r.stored = new byte[0];
		r.setBody(body);
		return r;
	}

	static rptkit.core.Tslv.Record highlightRecord(Highlight x, int[] form) {
		java.io.ByteArrayOutputStream v = new java.io.ByteArrayOutputStream();
		record(343, form, new byte[0]).write(v);
		putStr(v, x.value);
		java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
		o.write(x.condition);
		record(344, form, v.toByteArray()).write(o);
		o.write(new byte[] {0, 0, 0, (byte) x.rgb, (byte) (x.rgb >> 8), (byte) (x.rgb >> 16), 0, 0}, 0, 8);
		putStr(o, x.field);
		o.write(new byte[] {(byte) x.kind, (byte) (x.index >> 8), (byte) x.index, 0, 0}, 0, 5);
		return record(191, form, o.toByteArray());
	}

	/** Where the alias count is: 114 bytes into the tail. */
	static int aliasAt(Def d) { return d.tail >= 0 && d.tail + 118 <= d.b.length ? d.tail + 114 : -1; }

	static int str(byte[] b, int q, String[] out) {
		int n = s32(b, q);
		q += 4;
		if (n <= 0) { out[0] = n == 0 ? null : ""; return q; }
		out[0] = new String(b, q, Math.max(0, Math.min(n - 1, b.length - q)), StandardCharsets.UTF_8);
		return q + n;
	}

	public static Obj designer(Def d) {
		Obj o = new Obj("(ChartDesigner)");
		for (String k : DESIGNER_KEYS) o.put(k, designerValue(d, k));
		return o;
	}

	/** The values a setting takes, as the warning lists them; null for a setting not set this way. */
	public static String choices(String key) {
		switch (key) {
		case "LegendPosition": return "one of " + String.join(", ", LEGEND);
		case "DataLabels": return "one of " + String.join(", ", LABELS);
		case "ColorMode": return "one of " + String.join(", ", COLOR_MODE);
		case "ViewingAngle": return "one of " + String.join(", ", VIEW_ORDER);
		case "BarSize": return "one of " + String.join(", ", BAR);
		case "PieSize": return "one of " + String.join(", ", PIE);
		case "SliceDetachment": return "one of " + String.join(", ", SLICE);
		case "PieLegendLayout": return "one of " + String.join(", ", PIE_LEGEND);
		case "MarkerSize": return "one of " + String.join(", ", MARKER_SIZE);
		case "MarkerShape": return "one of " + String.join(", ", MARKER_SHAPE_ORDER);
		case "TransparentBackground": return "true or false";
		default: return null;
		}
	}

	static int index(String[] names, String v) {
		for (int i = 0; i < names.length; i++) if (v.equals(names[i])) return i;
		return -1;
	}

	/**
	 * Sets one setting in the definition's bytes (d.b, changed in place); false when the value is not one the setting
	 * takes. A setting this chart type does not keep (a 2D chart's ViewingAngle, a bar chart's SliceDetachment) is
	 * accepted and changes nothing, as the runtime's save does.
	 */
	public static boolean designerSet(Def d, String key, String v) {
		int code;
		switch (key) {
		case "LegendPosition": code = index(LEGEND, v); break;
		case "DataLabels": code = index(LABELS, v); break;
		case "ColorMode": code = index(COLOR_MODE, v); break;
		case "ViewingAngle": code = index(VIEW, v); break;
		case "BarSize": code = index(BAR, v); break;
		case "PieSize": code = index(PIE, v); if (code >= 0) code *= 16; break;
		case "SliceDetachment": code = index(SLICE, v); break;
		case "PieLegendLayout": code = index(PIE_LEGEND, v); break;
		case "MarkerSize":
			code = index(MARKER_SIZE, v);
			if (code < 0 && v.matches("\\d{1,3}") && Integer.parseInt(v) <= 255) code = Integer.parseInt(v);
			break;
		case "MarkerShape": code = index(MARKER_SHAPE, v); break;
		case "TransparentBackground": code = v.equals("true") ? 1 : v.equals("false") ? 0 : -1; break;
		default: return false;
		}
		if (code < 0) return false;
		switch (key) {
		case "PieSize":
			put(d, d.tail, 21, code);
			if (d.pie()) put(d, d.settings, 6, code);
			return true;
		case "PieLegendLayout": put(d, d.tail, 90, code); return true;
		case "TransparentBackground": put(d, d.tail, 95, code); return true;
		default: {
			int a = at(d, key);
			if (a >= 0) put(d, d.settings, a, code);
			return true;
		}
		}
	}

	static void put(Def d, int base, int i, int v) {
		if (base >= 0 && base + i < d.b.length) d.b[base + i] = (byte) v;
	}

	/** The template's legend position for a designer one (right 1, left 2, bottom 3, custom 0). */
	public static int templateLegend(String v) {
		switch (v) {
		case "placeLeft": return 2;
		case "placeBottom": return 3;
		case "customPlacement": return 0;
		default: return 1;
		}
	}

	/** A definition with the aliases replaced: a new byte array. */
	public static byte[] withAliases(Def d, java.util.List<String[]> pairs) {
		int q = aliasAt(d);
		if (q < 0) return null;
		int n = s32(d.b, q);
		int end = q + 4;
		for (int k = 0; k < 2 * n; k++) end = str(d.b, end, new String[1]);
		java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
		o.write(d.b, 0, q);
		putS32(o, pairs.size());
		for (String[] p : pairs) {
			putStr(o, p[0]);
			putStr(o, p[1]);
		}
		o.write(d.b, end, d.b.length - end);
		return o.toByteArray();
	}

	static void putS32(java.io.ByteArrayOutputStream o, int v) {
		o.write(v >>> 24);
		o.write(v >>> 16);
		o.write(v >>> 8);
		o.write(v);
	}

	static void putStr(java.io.ByteArrayOutputStream o, String s) {
		byte[] b = s.getBytes(StandardCharsets.UTF_8);
		putS32(o, b.length + 1);
		o.write(b, 0, b.length);
		o.write(0);
	}

	/** A definition with title i (0 title, 1 subtitle, 2 footnote, 5 group, 6 data, 7 series) replaced. */
	public static byte[] withTitle(Def d, int i, String text) {
		int from = d.titleAt[i], to = d.titleAt[i + 1];
		java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
		o.write(d.b, 0, from);
		if (text == null) putS32(o, 0);
		else putStr(o, text);
		o.write(d.b, to, d.b.length - to);
		return o.toByteArray();
	}
}
