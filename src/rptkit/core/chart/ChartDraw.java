package rptkit.core.chart;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * What the chart engine writes into a template when it draws the chart without data, as the runtime opens a report:
 * the sample data's ranges, the series colors from the report's palette, the font sizes rounded to the points the
 * engine draws, and the legend and title switches the definition record (289) gives.
 */
public final class ChartDraw {
	private ChartDraw() {}

	static final int DATASERIES = 6022, SSBOX = 6023, DATAAXIS = 6024, CONTEXT = 1039, COLOR = 9001, FONT = 9017;
	static final int DATARANGE = 3001, BOXRANGE = 3003, Y1DATA = 3028, SERDEP = 3032, SERIES_COLORS = 0x0854;
	static final int LEGEND = 2030, SERIES_HEADER = 3018, GROUPS_HEADER = 3020, AUTOPLACEMENT = 2235, NULL_BEHAVIOR = 2236;
	static final Set<Integer> SHOWN = set(2047, 2048, 2049, 2050, 2051, 2052);
	static final int LEGEND_POSITION = 1061, LEGEND_LAYOUT = 2035, PIE_SERDEP = 6026, AREA_COLORS = 2007, PIE_CONTEXT = 0x085f;
	static final int LEGEND_ELEMENTS = 2034, HASH = 6011, Y1_MAJOR = 2149, Y2_MAJOR = 2150, Y1_MINOR = 2155, Y2_MINOR = 2156;
	static final int SERIES_LOOK = 6061, SERIES_LOOK_DEST = 2139, TIME_AXIS = 10300, FONT_NAME = 9008, FONT_MASTER = 1021;
	static final int BLADE_DEPTH = 6007;

	/** Where the definition record's ten fonts go in the template, by chart kind: destination << 16 | element. */
	static final int[][] AXIS_MAP = {{f(2015)}, {f(2016)}, {f(2027)}, {f(2021)}, {f(2022), f(2023)}, {}, {f(2020)},
		{f(2018), f(2025)}, {f(2026), f(2019)}, {}};
	static final int[][] ROUND_MAP = {{f(2015)}, {f(2016)}, {f(2027)}, {f(2017)}, {}, {}, {f(2020)}, {f(2024)}, {}, {}};
	static final int[][] THREE_D_MAP = {{f(2015)}, {f(2016)}, {f(2027)}, {f3(5)}, {f3(6), f3(7)}, {f3(4)}, {f(2020)}, {f3(1)},
		{f3(2), f3(3)}, {f3(0)}};
	/** Where the SDK reads a chart's ten fonts when it changes the chart's type, by chart kind (-1: not read). */
	static final int[] AXIS_READ = {f(2015), f(2016), f(2027), f(2021), f(2022), -1, f(2020), f(2025), f(2026), -1};
	static final int[] ROUND_READ = {f(2015), f(2016), f(2027), f(2017), -1, -1, f(2020), f(2024), -1, -1};
	static final int[] THREE_D_READ = {f(2015), f(2016), f(2027), f3(5), f3(6), f3(4), f(2020), f3(1), f3(2), f3(0)};
	/** Where each font's weight starts in the definition's tail; italic, underline and strikeout follow it. */
	static final int[] STYLE = {26, 31, 36, 41, 47, 52, 57, 62, -1, 67};

	static int f(int dest) { return dest << 16 | 0xffff; }

	static int f3(int element) { return 2107 << 16 | element; }

	static final Set<Integer> PIE_FONTS = set(2015, 2016, 2017, 2020, 2024, 2027);
	static final Set<Integer> THREE_D_FONTS = set(2015, 2016, 2020, 2027, 2107);
	static final Set<Integer> AXIS_FONTS = set(2015, 2016, 2020, 2021, 2022, 2025, 2026, 2027);
	static final int[][] AXIS_COPIES = {{2018, 2025}, {2019, 2026}, {2023, 2022}};

	static Set<Integer> set(Integer... v) { return new HashSet<>(Arrays.asList(v)); }

	/** A chart as the runtime opened it: its type family, layout, place among the report's charts, and 289 settings. */
	public static final class Chart {
		public String family;
		public boolean group;
		public int ordinal;
		public int[] palette;
		public boolean legend;
	}

	static final String[] FAMILIES = {"bar", "line", "surface", "pie", "donut", "3dbar", "3dsurface", "scatter", "radar_line", "bubble",
		"stock_hl", "numeric_x_bar", "gauge", "gantt_start_end", "funnel", "histogram"};

	/** The type family of a definition record's chart type. */
	public static String family(ChartView.Def d) {
		return d.type >= 0 && d.type < FAMILIES.length ? FAMILIES[d.type] : "bar";
	}

	public static void draw(Tf3 t, Chart c) {
		values(t, c);
		structure(t, c);
	}

	/** The values the drawing writes, each record in place. */
	public static void values(Tf3 t, Chart c) {
		String f = c.family;
		boolean pie = f.equals("pie") || f.equals("donut") || f.equals("funnel") || f.equals("gauge");
		boolean threeD = f.equals("3dbar") || f.equals("3dsurface");
		boolean roundGroup = c.group && (f.equals("pie") || f.equals("donut"));
		int rows = roundGroup ? 3 : f.equals("numeric_x_bar") ? 8 : 5;
		int dsCols = f.equals("bubble") ? 7 : f.equals("scatter") || f.equals("gantt_start_end") ? 6 : 5;
		int boxCols = f.equals("bubble") ? 7 : f.equals("scatter") || f.equals("gantt_start_end") || f.equals("stock_hl") ? 6 : 5;
		int colored = roundGroup || f.equals("line") || f.equals("surface") || f.equals("radar_line") ? 1 : 3;
		boolean counted = !pie && !f.equals("line");
		Map<Integer, Integer> sizes = new HashMap<>();
		for (Tf3.Rec x : t.recs) if (x.id == FONT && x.data.length >= 10 && x.u16(0) == 0xffff) sizes.putIfAbsent(x.u16(2), x.u16(8));
		for (Tf3.Rec x : t.recs) {
			int d = x.data.length >= 4 ? x.u16(2) : -1;
			if (x.id == DATASERIES && d == DATARANGE && x.data.length >= 14) {
				put(x, 4, c.ordinal, 3, 5, rows, dsCols);
			} else if (x.id == SSBOX && d == BOXRANGE && x.data.length >= 12) {
				put(x, 4, 5, 3, boxCols, rows);
			} else if (x.id == CONTEXT && x.data.length >= 6 && x.u16(4) == 2) {
				x.put16(4, 0);
			} else if (x.id == DATAAXIS && d == Y1DATA && x.data.length >= 48) {
				Arrays.fill(x.data, 32, 48, (byte) 0);
			} else if (x.id == COLOR && d == SERIES_COLORS && x.data.length >= 16 && c.palette != null) {
				int e = x.u16(0);
				if (e < colored && e < c.palette.length) {
					int rgb = c.palette[e];
					x.data[10] = 0;
					x.data[11] = (byte) (rgb >> 16);
					x.data[12] = 0;
					x.data[13] = (byte) (rgb >> 8);
					x.data[14] = 0;
					x.data[15] = (byte) rgb;
				}
			} else if (x.id == FONT && x.data.length >= 10) {
				Integer s = null;
				if (pie ? PIE_FONTS.contains(d) : threeD ? THREE_D_FONTS.contains(d) : AXIS_FONTS.contains(d)) s = x.u16(8);
				if (!pie && !threeD && x.u16(0) == 0xffff) for (int[] p : AXIS_COPIES) if (p[0] == d) s = sizes.get(p[1]);
				if (s != null) x.put16(8, size(s));
			} else if (x.id == LEGEND && x.data.length >= 2) {
				x.put16(0, c.legend ? 1 : 0);
			} else if (x.id == LEGEND_ELEMENTS && x.data.length >= 2 && counted) {
				x.put16(0, 1);
			} else if (SHOWN.contains(x.id) && x.data.length >= 2) {
				x.put16(0, 1);
			} else if (x.id == SERIES_HEADER && x.data.length >= 2) {
				x.put16(0, 5);
			} else if (x.id == GROUPS_HEADER && x.data.length >= 2) {
				x.put16(0, 4);
			}
		}
	}

	/**
	 * The records the drawing adds or takes away: a version 9 template becomes version 10 (with its null behavior), and
	 * the series-dependent records of the series the drawing leaves out go, each with the empty record before it.
	 */
	public static void structure(Tf3 t, Chart c) {
		if (t.header.length >= 18 && t.header[14] == '9' && t.header[15] == 0) {
			t.header[14] = '1';
			t.header[15] = '0';
			for (int i = 0; i < t.recs.size(); i++)
				if (t.recs.get(i).id == AUTOPLACEMENT) {
					t.recs.add(i + 1, new Tf3.Rec(NULL_BEHAVIOR, new byte[4]));
					break;
				}
		}
		String f = c.family;
		if (f.equals("numeric_x_bar")) grow(t, 6);
		if (!(f.equals("bar") || f.equals("3dbar") || f.equals("3dsurface") || f.equals("bubble") || f.equals("scatter")
				|| f.equals("gantt_start_end"))) return;
		List<Tf3.Rec> kept = new ArrayList<>();
		for (int i = 0; i < t.recs.size(); i++) {
			Tf3.Rec x = t.recs.get(i);
			if (x.id == 0 && x.data.length == 0 && i + 1 < t.recs.size() && undrawn(t.recs.get(i + 1), 3)) continue;
			if (!undrawn(x, 3)) kept.add(x);
		}
		t.recs.clear();
		t.recs.addAll(kept);
	}

	/** Copies of the first series' series-dependent records, each after an empty record, until there are {@code n} series. */
	static void grow(Tf3 t, int n) {
		List<Tf3.Rec> first = new ArrayList<>();
		int last = -1, count = 0;
		for (int i = 0; i < t.recs.size(); i++) {
			Tf3.Rec x = t.recs.get(i);
			if (!x.hasDest() || x.u16(2) != SERDEP || x.u16(0) == 0xffff) continue;
			if (x.u16(0) == 0) first.add(x);
			count = Math.max(count, x.u16(0) + 1);
			last = i;
		}
		if (first.isEmpty()) return;
		for (int e = count; e < n; e++) {
			List<Tf3.Rec> add = new ArrayList<>();
			add.add(new Tf3.Rec(0, new byte[0]));
			for (Tf3.Rec x : first) {
				Tf3.Rec y = x.copy();
				y.put16(0, e);
				add.add(y);
			}
			t.recs.addAll(last + 1, add);
			last += add.size();
		}
	}

	/**
	 * What the runtime writes into the template of a chart an edit changed, from the definition record's settings: the
	 * legend's place (a custom place keeps the template's), the legend layout of a pie, gauge or funnel, the size of a
	 * pie or gauge, a pie's undetached slices, the background's transparency, a 3D chart's view, the value axes' grids,
	 * the series' line type, the bars' depth, the fonts' styles and character sets, and a cleared time axis. {@code was}
	 * is the template as the report was opened.
	 */
	public static void sync(Tf3 t, ChartView.Def d, Tf3 was) {
		String place = String.valueOf(ChartView.designerValue(d, "LegendPosition"));
		Integer legend = place.equals("customPlacement") ? null : ChartView.templateLegend(place);
		if (legend == null) for (Tf3.Rec x : was.recs) if (x.id == LEGEND_POSITION && x.data.length >= 2) legend = x.u16(0);
		boolean round = d.pie(), pieLook = round || d.type == 12;
		int layout = 5 - Math.max(0, ChartView.index(ChartView.PIE_LEGEND, String.valueOf(ChartView.designerValue(d, "PieLegendLayout"))));
		int size = (d.tail(21) + 8) / 16, margin = 8 * (size < ChartView.PIE.length ? size : 1);
		boolean clear = (d.tail(94) << 8 | d.tail(95)) != 0;
		for (Tf3.Rec x : t.recs) {
			if (x.id == LEGEND_POSITION && x.data.length >= 2 && legend != null) x.put16(0, legend);
			else if (kind(d) == 1 && x.id == LEGEND_LAYOUT && x.data.length >= 2) x.put16(0, layout);
			else if (pieLook && x.id == CONTEXT && x.data.length >= 14 && x.u16(2) == PIE_CONTEXT) put(x, 6, margin, margin, margin, margin);
			else if (round && x.id == PIE_SERDEP && x.data.length >= 6) x.put16(4, x.u16(4) & ~0x20);
			else if (x.id == COLOR && x.data.length >= 10 && x.u16(2) == AREA_COLORS && x.u16(0) == 1) x.put16(8, clear ? 9999 : 0);
		}
		String view = (d.type == 5 || d.type == 6) && d.set(84) < VIEWS.length ? VIEWS[d.set(84)] : null;
		if (view != null)
			for (String p : view.split(",")) {
				int id = Integer.parseInt(p.substring(0, 4));
				byte[] v = hex(p.substring(5));
				for (Tf3.Rec x : t.recs)
					if (x.id == id && x.data.length == v.length && (v.length == 2 || x.u16(2) == ((v[3] & 0xff) << 8 | (v[2] & 0xff)))) x.data = v.clone();
			}
		boolean threeD = d.type == 5 || d.type == 6, axes = !threeD && !round && d.type != 12 && d.type != 14;
		int line = lineType(d), shown = d.set(0) << 8 | d.set(1);
		for (Tf3.Rec x : t.recs) {
			int at = x.data.length >= 4 ? x.u16(2) : -1;
			if (x.id == LEGEND && x.data.length >= 2) x.put16(0, threeD ? shown & ~1 : shown == 0 ? 0 : shown | 1);
			else if ((axes || threeD) && x.id == DATAAXIS && x.data.length >= 26 && (at == Y1DATA || at == Y2DATA && axes)) axis(x, d, at == Y1DATA ? 0 : 1);
			else if (threeD && x.id == AXIS_LOOK && at == Y1_AXIS && x.data.length >= 12 && d.set(66) != 0) x.put16(10, divisions(d, 0));
			else if (axes && x.id == HASH && x.data.length >= 8 && (at == Y1_MAJOR || at == Y1_MINOR || at == Y2_MAJOR || at == Y2_MINOR)) {
				int grid = d.set(at == Y1_MAJOR || at == Y1_MINOR ? 10 : 11);
				x.put16(6, at == Y1_MAJOR || at == Y2_MAJOR ? grid >> 1 & 1 : grid & 1);
			} else if (x.id == SERIES_LOOK && at == SERIES_LOOK_DEST && x.data.length >= 10 && (line > 0 || x.u16(8) == 0))
				x.put16(8, line > 0 ? line : 3);
			else if (x.id == TIME_AXIS && known(d) && x.data.length >= 32) Arrays.fill(x.data, 4, 32, (byte) 0);
			else if (x.id == BLADE_DEPTH && x.data.length >= 6 && depth(d)) x.put16(4, 1);
		}
		Tf3.Rec graph = null, name = null;
		for (Tf3.Rec x : t.recs) {
			if (x.id == GRAPH_TYPE && graph == null && x.data.length >= 2) graph = x;
			if (x.id == GRAPH_NAME && name == null) name = x;
		}
		for (int k = 0; graph != null && k < ACROSS.length; k++) {
			if (graph.u16(0) != ACROSS[k][0] && graph.u16(0) != ACROSS[k][1]) continue;
			int up = d.set(4) != 0 ? 1 : 0;
			graph.put16(0, ACROSS[k][up]);
			if (name != null) {
				Arrays.fill(name.data, (byte) 0);
				String s = ACROSS_NAMES[k][up];
				for (int i = 0; i < s.length() && 2 * i + 2 <= name.data.length; i++) name.put16(2 * i, s.charAt(i));
			}
			break;
		}
		fonts(t, d, null);
	}

	static int kind(ChartView.Def d) { return d.type == 5 || d.type == 6 ? 2 : d.pie() || d.type == 12 || d.type == 14 ? 1 : 0; }

	/** The fonts whose pitch a kind of chart's definition does not keep. */
	static final int[][] UNPITCHED = {{4, 8}, {}, {3, 4, 5, 8, 9}};

	static void unpitch(ChartView.Def d, int kind) {
		if (d.tail >= 0) for (int f : UNPITCHED[kind]) if (d.tail + 2 * f + 1 < d.b.length) d.b[d.tail + 2 * f + 1] = 0;
	}

	/**
	 * The fonts the SDK carries from a chart's template into the new type's when it changes the chart's type: each
	 * font's face and size, and its color (the titles' and footnote's set as chosen; the data labels' to the label only),
	 * then the definition's styles and character sets, before and after the pitches the new kind does not keep are
	 * cleared in {@code d}. {@code was} and {@code d} are the definition before and after.
	 */
	public static void retype(Tf3 t, Tf3 from, ChartView.Def was, ChartView.Def d) {
		unpitch(d, kind(was));
		int[] read = kind(was) == 2 ? THREE_D_READ : kind(was) == 1 ? ROUND_READ : AXIS_READ;
		int[][] write = kind(d) == 2 ? THREE_D_MAP : kind(d) == 1 ? ROUND_MAP : AXIS_MAP;
		Map<Integer, Tf3.Rec> srcFonts = new HashMap<>(), srcColors = new HashMap<>(), srcMasters = new HashMap<>(), fonts = new HashMap<>(),
				colors = new HashMap<>();
		for (Tf3.Rec x : from.recs) {
			if (x.id == FONT && x.data.length >= 30) srcFonts.putIfAbsent(x.u16(2) << 16 | x.u16(0), x);
			else if (x.id == COLOR && x.data.length >= 16) srcColors.putIfAbsent(x.u16(2) << 16 | x.u16(0), x);
			else if (x.id == FONT_NAME && x.data.length >= 72 && x.u16(2) == FONT_MASTER) srcMasters.put(x.u16(0), x);
		}
		for (Tf3.Rec x : t.recs) {
			if (x.id == FONT && x.data.length >= 30) fonts.putIfAbsent(x.u16(2) << 16 | x.u16(0), x);
			else if (x.id == COLOR && x.data.length >= 16) colors.putIfAbsent(x.u16(2) << 16 | x.u16(0), x);
		}
		String[] names = new String[write.length];
		for (int k = 0; k < write.length; k++) {
			Tf3.Rec f = read[k] < 0 ? null : srcFonts.get(read[k]), c = read[k] < 0 ? null : srcColors.get(read[k]);
			if (f == null) continue;
			Tf3.Rec m = srcMasters.get(f.u16(4));
			if (m != null) names[k] = faceName(m);
			for (int at : write[k]) {
				Tf3.Rec x = fonts.get(at), y = colors.get(at);
				if (x != null) x.put16(8, at == f3(5) ? Math.max(f.u16(8), MIN_GROUP_TITLE_3D) : f.u16(8));
				if (y == null || c == null || y.data.length != c.data.length) continue;
				if (k <= 2) {
					y.put16(6, 0xfffe);
					y.put16(8, 0);
					System.arraycopy(c.data, 10, y.data, 10, 6);
				} else if (at != f(2019)) System.arraycopy(c.data, 4, y.data, 4, c.data.length - 4);
			}
		}
		fonts(t, d, names);
		unpitch(d, kind(d));
		fonts(t, d, names);
	}

	/** A 3D chart's group title is no smaller than 8 points. */
	static final int MIN_GROUP_TITLE_3D = 1259;

	static final int GRAPH_TYPE = 2001, GRAPH_NAME = 2002, Y2DATA = 3029, AXIS_LOOK = 6060, Y1_AXIS = 2061;
	/** The graph types drawn across and upright, by settings +4. */
	static final int[][] ACROSS = {{0x19, 0x12}, {0x1f, 0x23}, {0x18, 0x11}, {0x1e, 0x22}, {0x20, 0x2a}, {0x1c, 0x15}};
	static final String[][] ACROSS_NAMES = {{"HBars", "Bars"}, {"HLines", "Lines"}, {"HArea", "Area"}, {"HHistogram", "Histogram"},
		{"HScatter", "Scatter"}, {"HBubble", "Bubble"}};

	/**
	 * A value axis (0 Y1, 1 Y2) from the settings: its range (the lower of the two values first), whether it is set by
	 * hand, a flag and its divisions.
	 */
	static void axis(Tf3.Rec x, ChartView.Def d, int y) {
		double a = Double.longBitsToDouble(be64(d, 12 + 16 * y)), b = Double.longBitsToDouble(be64(d, 20 + 16 * y));
		le64(x, 6, Double.doubleToRawLongBits(Math.min(a, b)));
		le64(x, 14, Double.doubleToRawLongBits(Math.max(a, b)));
		x.put16(4, d.set(63 + y) == 0 ? 1 : 0);
		x.data[22] = (byte) d.set(66 + y);
		if (d.type != 5 && d.type != 6 || d.set(66) != 0) x.put16(24, divisions(d, y));
		if (x.data.length >= 56) x.put16(54, d.tail(91 + y) != 0 ? 1 : 0);
	}

	/** An axis's divisions (settings +69 for Y1, +73 for Y2, a 32-bit count): its low 16 bits, 0 taken as 1. */
	static int divisions(ChartView.Def d, int y) {
		int n = d.set(71 + 4 * y) << 8 | d.set(72 + 4 * y);
		return n == 0 ? 1 : n;
	}

	static long be64(ChartView.Def d, int at) {
		long v = 0;
		for (int i = 0; i < 8; i++) v = v << 8 | d.set(at + i);
		return v;
	}

	static void le64(Tf3.Rec x, int at, long v) {
		for (int i = 0; i < 8; i++) x.data[at + i] = (byte) (v >>> 8 * i);
	}

	/** How many subtypes each chart type has: subtype codes are the type's code times ten plus their index. */
	static final int[] SUBTYPES = {6, 6, 6, 4, 3, 4, 3, 4, 3, 2, 2, 4, 1, 1, 1};

	/** Whether the definition's subtype is one of its type's (the runtime's retype to some types keeps the old one). */
	static boolean known(ChartView.Def d) {
		return d.type < SUBTYPES.length && d.subtype / 10 == d.type && d.subtype % 10 < SUBTYPES[d.type];
	}

	/** The series' line type (1 markers, 2 lines, 3 both) a line chart's subtype draws; 0 when the template's stands. */
	static int lineType(ChartView.Def d) {
		if (d.type == 1 || d.subtype / 10 == 1) return d.subtype >= 13 && d.subtype <= 15 ? 3 : 2;
		return d.subtype == 111 ? 3 : 0;
	}

	/**
	 * Each font's style and character set from the definition's tail. A font whose pitch and character set differ from
	 * its face's points at the face's entry that has them, made after the others (and written into the font) when none has.
	 */
	static void fonts(Tf3 t, ChartView.Def d, String[] names) {
		if (d.tail < 0) return;
		int[][] map = d.type == 5 || d.type == 6 ? THREE_D_MAP : d.pie() || d.type == 12 || d.type == 14 ? ROUND_MAP : AXIS_MAP;
		Map<Integer, Tf3.Rec> masters = new HashMap<>(), fonts = new HashMap<>();
		int last = -1;
		for (int i = 0; i < t.recs.size(); i++) {
			Tf3.Rec x = t.recs.get(i);
			if (x.id == FONT_NAME && x.data.length >= 72 && x.u16(2) == FONT_MASTER) {
				masters.put(x.u16(0), x);
				last = i;
			} else if (x.id == FONT && x.data.length >= 30) fonts.putIfAbsent(x.u16(2) << 16 | x.u16(0), x);
		}
		for (int k = 0; k < map.length; k++) {
			int pitch = d.tail(2 * k + 1), charset = Math.max(1, d.tail(2 * k));
			int face = -1;
			if (STYLE[k] >= 0) {
				int w = STYLE[k], s = w + (k == 3 ? 3 : 2);
				face = ((d.tail(w) << 8 | d.tail(w + 1)) == 700 ? 1 : 0) | (d.tail(s) != 0 ? 2 : 0) | (d.tail(s + 1) != 0 ? 4 : 0)
					| (d.tail(s + 2) != 0 ? 8 : 0);
			}
			for (int at : map[k]) {
				Tf3.Rec x = fonts.get(at);
				if (x == null) continue;
				if (face >= 0) x.put16(20, x.u16(20) & ~0xf | face);
				Tf3.Rec now = masters.get(x.u16(4));
				String name = names != null && names[k] != null ? names[k] : now == null ? null : faceName(now);
				if (name == null || now != null && (now.data[68] & 0xff) == pitch && (now.data[69] & 0xff) == charset && faceName(now).equals(name))
					continue;
				int found = -1;
				for (int m = 0; m < masters.size() && found < 0; m++) {
					Tf3.Rec y = masters.get(m);
					if (y != null && (y.data[68] & 0xff) == pitch && (y.data[69] & 0xff) == charset && faceName(y).equals(name)) found = m;
				}
				if (found < 0) {
					found = masters.size();
					byte[] b = new byte[72];
					for (int i = 0; i < name.length() && 2 * i + 6 <= 68; i++) {
						b[4 + 2 * i] = (byte) name.charAt(i);
						b[5 + 2 * i] = (byte) (name.charAt(i) >> 8);
					}
					b[68] = (byte) pitch;
					b[69] = (byte) charset;
					b[70] = 1;
					Tf3.Rec y = new Tf3.Rec(FONT_NAME, b);
					y.put16(0, found);
					y.put16(2, FONT_MASTER);
					t.recs.add(++last, y);
					masters.put(found, y);
					x.put16(26, pitch);
					x.put16(28, charset);
				}
				x.put16(4, found);
			}
		}
	}

	static String faceName(Tf3.Rec master) {
		StringBuilder s = new StringBuilder();
		for (int i = 4; i + 1 < 68; i += 2) {
			char c = (char) (master.u16(i));
			if (c == 0) break;
			s.append(c);
		}
		return s.toString();
	}

	/** Each 3D view by its code in the definition record (standardView 1 to maxView 16): the records it sets, id and data. */
	static final String[] VIEWS = {null,
		""
			+ "6012:ffff310806ffffff46f6fffff812ffff,6013:ffff32085a828c800a270440ddef5014e8d3f5bf33535a7f4b40fdbf6"
			+ "5daa3dc22d5a03f0a0f9a5df7f60540e86b96cb460700c0d2a6ea1ed93c0240e15e99b7ea7af73f1de8a1b60d63004000000"
			+ "00000c082c0000000000068a0c052b81e856beee040,6012:ffff3308401f000030150000401f0000,6012:ffff3408f4010"
			+ "000d402000058020000,2104:9001,2105:4c02",
		""
			+ "6012:ffff310806ffffff46f6fffff812ffff,6013:ffff320810b1c1c2495af93f789ca223b97cedbf0f5ebbb4e130ebbf4"
			+ "33d7d04fef0af3fb323d5777ed1f63f51f701486de2f6bfdb5031cedf04f43f2c0e677e3587f13f44c02154a959f23f00000"
			+ "0000050a4c0000000000088b3c00000000020c9e140,6012:ffff330840200000303f0000901e0000,6012:ffff3408c8010"
			+ "000a8060000fc010000,2104:e0fb,2105:0c01",
		""
			+ "6012:ffff310806ffffff46f6fffff812ffff,6013:ffff320834a2b437f8a200407dcc07043ad300c065170caeb9a3d5bfe"
			+ "5773f13060a913f1e8997a77345df3ff67b629d2a7f07c00892770e65080140e46a64575a660040c34659bf9998d63f00000"
			+ "00000c082c0000000000068a0c000000000c0eee040,6012:ffff3308301a000010410000d0190000,6012:ffff340818010"
			+ "000f40100001c010000,2104:40fe,2105:9cf0",
		""
			+ "6012:ffff310806ffffff46f6ffff7fa5ffff,6013:ffff320857056a3178f808409ca38e8eab3100c056d28a6f289c05c08"
			+ "649021e62cdaa3f0fb6d8edb3aa0d40290989b48dbf05c0d28e1b7e37fd0a4087fd9e58a70afd3fd7be805eb85304409a999"
			+ "99999e175c0000000000038a8c0000000000001e840,6012:ffff3308401f0000c8320000201c0000,6012:ffff340864000"
			+ "0006400000064000000,2104:a0ff,2105:0cfd",
		""
			+ "6012:ffff310806ffffff46f6fffff812ffff,6013:ffff3208de3b6a4c88990840d4ee5701be5bf9bfcb660e492dd4febf8"
			+ "d7e349c3237b33fbad91f28b7ed084068ec4b361e8c03c0c6a2e9ec64f00340115322895ec6fd3fac74779d0d99034000000"
			+ "00000c082c0000000000068a0c00000000080eee040,6012:ffff3308701d000080090000501d0000,6012:ffff3408b4010"
			+ "000f4010000f8010000,2104:6001,2105:0c00",
		""
			+ "6012:ffff310806ffffff46f6ffffef64ffff,6013:ffff32088a7269fcc26bf93f450da661f888f9bf48a30227db8008c03"
			+ "5cf11f92ea5c4bf7e54c37e4fac0a40b7b585e7a522fdbf0f62670a9d970b4084d382177d85ec3fd4f19881ca38f53fb29de"
			+ "fa7c6cb6240000000000068a0c0000000000028d640,6012:ffff3308401f0000800c0000401f0000,6012:ffff340864000"
			+ "0006400000064000000,2104:b0f9,2105:1c05",
		""
			+ "6012:ffff310806ffffff46f6fffff812ffff,6013:ffff32088cbd175fb4c7f83f276a696e8530eebff48c7dc9c6c309c0c"
			+ "aa99d616a4b8d3fbdfbe3bd6a650c406688635ddc86f0bf10ccd1e3f7d60a407aa52c431cebda3fedd5c743dfddf73f00000"
			+ "000000099c0000000000068a0c00000000060eee040,6012:ffff3308a01b0000101b0000a0230000,6012:ffff340858020"
			+ "000900100002c010000,2104:6000,2105:ac00",
		""
			+ "6012:ffff310806ffffff46f6ffff4826ffff,6013:ffff320890c01f7efedb00406b0c3a2174d0ecbff6b3588ae44b02c07"
			+ "2fe261422e0b43f9b5775560b4c0840eca012d731eef1bf97ae601bf1a403401041d5e8d580e53f02486de2e4feff3f00000"
			+ "00000c082c0000000000068a0c000000000001adf40,6012:ffff3308f00a0000201f000040360000,6012:ffff340890010"
			+ "000e803000090010000,2104:a006,2105:ec01",
		""
			+ "6012:ffff310806ffffff46f6fffff812ffff,6013:ffff3208501c40bfef3f094071218fe046caf3bff2d3b837bf61fdbf5"
			+ "94fadbeba2ac23ffa5fae450b700a40bc22f8df4ab6ffbf5470784144aa0140ba15c26a2ce1f83fa20914b18801064000000"
			+ "00000c082c0000000000068a0c00000000040eee040,6012:ffff3308802a00009018000060090000,6012:ffff340890010"
			+ "000280300002c010000,2104:70fc,2105:8c00",
		""
			+ "6012:ffff310806ffffff46f6ffff7fa5ffff,6013:ffff320866fa25e2add304402368cc24ea45f1bf38f92d3a596a00c06"
			+ "71b6e765a6d94bfff058200199a08404d83a279004bfabfd28c45d3d98902401d1d5723bbd2f33fbd55d7a19a52024000000"
			+ "00000c06240000000000068a0c00000000000dbc940,6012:ffff3308401f0000a00f0000401f0000,6012:ffff340864000"
			+ "0006400000064000000,2104:8000,2105:ac0e",
		""
			+ "6012:ffff310806ffffff46f6fffff812ffff,6013:ffff320821cd58349d1d0e4002469737876be0bf3b70ce88d25ef5bf9"
			+ "59ba8a5b915c43ff7065f984c150f4074efe192e3cef0bfd0d556ec2fbbf63f091a33897ac1ed3fbdc62e51bd350d4000000"
			+ "0000079c3c0000000000068a0c00000000060c6ea40,6012:ffff33084023000050140000d0200000,6012:ffff3408e4020"
			+ "000c80000002c010000,2104:e01b,2105:fc02",
		""
			+ "6012:ffff310806ffffff46f6ffff7fa5ffff,6013:ffff3208f8aa9509bfd4074096ea025e6618fabf71395e81e889fcbf1"
			+ "05ce509849db23f4f90d8ee1e200740226c787aa52c04c02c0fd253e45003402ba1bb24cecafe3f37e2c96e6634024000000"
			+ "00000c082c0000000000068a0c0cdcccccc4cdcc940,6012:ffff3308601d0000a0050000401d0000,6012:ffff340814000"
			+ "0003801000058000000,2104:3005,2105:5c0d",
		""
			+ "6012:ffff310806ffffff46f6fffff812ffff,6013:ffff32089548a297512cd93f6d57e883656cf8bfb5a9ba4736770fc01"
			+ "fa0fb7266bbe3bf21ae9cbd331a0f4004013274ec20f9bf4d6551d845b1104064cbf27519fee63ff702b34291eec13f00000"
			+ "0000087c940000000000068a0c0000000000017e140,6012:ffff3308401e000030130000501f0000,6012:ffff340890000"
			+ "00028010000ec010000,2104:00d9,2105:3c03",
		""
			+ "6012:ffff310806ffffff46f6ffff2704ffff,6013:ffff3208eaec6470947c0240f9ba0cffe9c6f4bfa3073e062b8e00c0c"
			+ "82764e76d6c963fcb129d6516e1064051888043a852fcbfac5791d101890340e4a08499b63ff33fdbbfb2d2a494ff3f00000"
			+ "00000908ac0000000000068a0c000000000c0fde140,6012:ffff3308e01a0000201a0000c01a0000,6012:ffff3408a8020"
			+ "000dc030000ec020000,2104:e0ff,2105:0c00",
		""
			+ "6012:ffff310806ffffff46f6fffff812ffff,6013:ffff3208f8fa5a971a010b40909f8d5c377514c0efaeb321ff5c11c0b"
			+ "613252191b6dc3f72f8a41309161440630e828e564516c0821fd5b0dfc31a40f2ed5d83bef4014002452c62d881044014ae4"
			+ "7e17af463c00000000000d09bc00000000060eee040,6012:ffff3308200c0000180a000060100000,6012:ffff340804000"
			+ "000080000000c000000,2104:60fe,2105:bcfd",
		""
			+ "6012:ffff310806ffffff46f6fffff812ffff,6013:ffff32083c84f1d3b837fa3f0053060e68e9ebbf0daa0d4e44fff7bf4"
			+ "95057d2e528933fe8f527f1b9930040dc114e0b5ef4f2bf13b9e00cfebefb3ffdbb3e73d6a7e93f1137a79201e0f63f00000"
			+ "00000c899c0000000000068a0c000000000201ae140,6012:ffff330880300000f0240000002e0000,6012:ffff340888000"
			+ "000f8000000c8000000,2104:b002,2105:cc01"};

	static byte[] hex(String h) {
		byte[] b = new byte[h.length() / 2];
		for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(h.substring(2 * i, 2 * i + 2), 16);
		return b;
	}

	static boolean undrawn(Tf3.Rec x, int n) {
		return x.hasDest() && x.u16(2) == SERDEP && x.u16(0) != 0xffff && x.u16(0) >= n;
	}

	static void put(Tf3.Rec x, int at, int... v) {
		for (int i = 0; i < v.length; i++) x.put16(at + 2 * i, v[i]);
	}

	/** A font size (1/32767 of a 216-point chart) as the engine draws it: in whole pixels, then in tenths of a point. */
	public static int size(int s) {
		long tenths = Math.round(s * 2160.0 / 32767);
		long px = Math.round(tenths * 2 / 15.0);
		return (int) ((px * 15 + 1) / 2 * 32766 / 2160);
	}

	/** The palette a chart's definition record (289) keeps after its highlights, as RGB values; null when it has none. */
	public static int[] palette(ChartView.Def d) {
		int q = paletteAt(d);
		if (q < 0) return null;
		int n = ChartView.s32(d.b, q);
		q += 4;
		if (n <= 0 || q + 4 * n > d.b.length) return null;
		int[] p = new int[n];
		for (int k = 0; k < n; k++) {
			int ref = ChartView.s32(d.b, q + 4 * k);
			p[k] = (ref & 0xff) << 16 | (ref & 0xff00) | (ref >> 16 & 0xff);
		}
		return p;
	}

	public static int paletteAt(ChartView.Def d) {
		int q = ChartView.highlightsAt(d);
		if (q < 0) return -1;
		int h = ChartView.s32(d.b, q);
		q += 4;
		for (int k = 0; k < h; k++) {
			if (q >= d.b.length) return -1;
			rptkit.core.Tslv.Record r = rptkit.core.Tslv.parse(d.b, q, d.b.length);
			if (r == null) return -1;
			q += r.headerSize() + r.length();
		}
		return q + 4 <= d.b.length ? q : -1;
	}

	/** The switch after the palette that turns the bars' depth on. */
	static boolean depth(ChartView.Def d) {
		int q = paletteAt(d);
		if (q < 0) return false;
		q += 4 + 4 * Math.max(0, ChartView.s32(d.b, q));
		return q + 2 <= d.b.length && (d.b[q] != 0 || d.b[q + 1] != 0);
	}
}
