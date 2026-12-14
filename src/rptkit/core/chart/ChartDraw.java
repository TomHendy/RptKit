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
		int q = ChartView.highlightsAt(d);
		if (q < 0) return null;
		int h = ChartView.s32(d.b, q);
		q += 4;
		for (int k = 0; k < h; k++) {
			if (q >= d.b.length) return null;
			rptkit.core.Tslv.Record r = rptkit.core.Tslv.parse(d.b, q, d.b.length);
			q += r.headerSize() + r.length();
		}
		if (q + 4 > d.b.length) return null;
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
}
