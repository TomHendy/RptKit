package rptkit.core.edit;

import java.util.Map;
import rptkit.core.chart.Tf3;

/**
 * Gradient fills on a chart's areas and series ("Template:Fill@<DEST>[#<ELEMENT>]" on chart:), written as the chart
 * engine's export writes them (oracle saves, fix/fp in the work notes): the colour record (STDDRAW_COLORINSTREC) gets
 * Maytag 1 and is followed by SFX_SFXRECORD (LayerCount 1), SFX_LAYERSTRUCT (Layer 0, EffectType 14) and
 * SFX_ADVWASHRECORD (Layer 0, the colours, the offsets, the angle, WashType). "none" takes the fill off. Picture and
 * texture fills need the runtime.
 *
 * A linear gradient is kept in the engine's form: an angle of 0, 225, 270 or 315 and an offset, the given angle and
 * the one opposite it giving the same record with the colours the other way round (oracle: 0 and 180 are both Angle 0
 * with OffsetX 100, the colours swapped for 0; 45 and 225 are 225 with OffsetX 100; 90 and 270 are 270 with OffsetY
 * 100; 135 and 315 are 315 with both offsets 100). A radial one is WashType 9 with its offsets (50 and 50 by default),
 * a rectangular one WashType 10 with offsets 50 and 50.
 */
final class ChartFills {
	private ChartFills() {}

	static final int COLOR = Tf3.tagId("STDDRAW_COLORINSTREC"), ALPHA = Tf3.tagId("STDDRAW_COLORINSTREC_3");
	static final int SFX = 10000, LAYER = 10001, PICTURE = 10003, TEXTURE = 10009, WASH = 10011;

	static boolean fillRecord(int id) {
		return id == SFX || id == LAYER || id == PICTURE || id == TEXTURE || id == WASH;
	}

	/** Sets the fill of one area or series; spec is "DEST[#ELEMENT]". Errors in the oracle's words (probes fix/fp). */
	static void set(Edit e, Tf3 tf, String spec, Object v) throws EditError {
		String pre = e.label() + ": ";
		String dest = spec, el = null;
		int h = spec.indexOf('#');
		if (h >= 0) {
			dest = spec.substring(0, h);
			el = spec.substring(h + 1);
		}
		if (!dest.equals("LOOK_AREACOLORS") && !dest.equals("LOOK_VARISERCOLORS"))
			throw new EditError(pre + "a fill is set on an area (LOOK_AREACOLORS) or a series (LOOK_VARISERCOLORS), not " + dest);
		int destId = Tf3.destId(dest);
		int elId = -1;
		if (el != null) {
			try {
				elId = Integer.parseInt(el.trim());
			} catch (NumberFormatException x) {
				elId = -3;
			}
		}
		int ci = -1;
		for (int i = 0; i < tf.recs.size() && ci < 0; i++) {
			Tf3.Rec r = tf.recs.get(i);
			if (r.id == COLOR && r.dest() == destId && r.element() == elId) ci = i;
		}
		if (ci < 0) throw new EditError(pre + "the template has no colour record STDDRAW_COLORINSTREC@" + spec + " to fill");
		// a word is the Type alone ("none", or "gradient" with no colours)
		Map<?, ?> m = v instanceof Map ? (Map<?, ?>) v : java.util.Collections.emptyMap();
		Object t = v instanceof Map ? m.get("Type") : v;
		String type = t == null ? "missing" : ChartHandlers.text(t).trim();
		String lt = type.toLowerCase(java.util.Locale.ROOT);
		// a picture file that is not there: the oracle's error (fills cases, "no such picture: x.png")
		if (lt.equals("picture") && m.get("File") != null && !new java.io.File(ChartHandlers.text(m.get("File"))).isFile())
			throw new EditError(pre + "no such picture: " + ChartHandlers.text(m.get("File")));
		if (lt.equals("picture") || lt.equals("texture"))
			throw new EditError(pre + "Template:Fill@" + spec + ": not possible in RptKit (use the Crystal Reports designer; a " + lt + " fill: the chart engine writes its picture)");
		if (!lt.equals("none") && !lt.equals("gradient"))
			throw new EditError(pre + "Type must be gradient, picture, texture or none, not " + type);
		Tf3.Rec color = tf.recs.get(ci);
		int[] w = lt.equals("gradient") ? gradient(pre, m) : null;
		int at = ci + 1;
		if (at < tf.recs.size() && tf.recs.get(at).id == ALPHA && same(tf.recs.get(at), color)) at++;
		// a new fill replaces the area's old one
		while (at < tf.recs.size() && fillRecord(tf.recs.get(at).id) && same(tf.recs.get(at), color)) tf.recs.remove(at);
		if (w == null) {
			Tf3.set(color, "Maytag", "0");
			return;
		}
		Tf3.set(color, "Maytag", "1");
		Tf3.Rec sfx = record(SFX, 8, color), layer = record(LAYER, 32, color), wash = record(WASH, 30, color);
		sfx.put16(6, 1);
		layer.put16(6, 14);
		Tf3.set(wash, "StartColor", hex(w[0]));
		Tf3.set(wash, "EndColor", hex(w[1]));
		wash.put16(18, w[2]);
		wash.put16(20, w[3]);
		wash.put16(22, w[4]);
		wash.put16(28, w[5]);
		tf.recs.add(at, wash);
		tf.recs.add(at, layer);
		tf.recs.add(at, sfx);
	}

	static boolean same(Tf3.Rec a, Tf3.Rec b) {
		return a.dest() == b.dest() && a.element() == b.element();
	}

	static Tf3.Rec record(int id, int length, Tf3.Rec like) {
		Tf3.Rec r = new Tf3.Rec(id, new byte[length]);
		r.put16(0, like.u16(0));
		r.put16(2, like.u16(2));
		return r;
	}

	static String hex(int c) {
		return String.format("#%06X", c & 0xffffff);
	}

	/** {start colour, end colour, OffsetX, OffsetY, Angle, WashType} of a gradient's settings. */
	static int[] gradient(String pre, Map<?, ?> m) throws EditError {
		for (Object k : m.keySet()) {
			String n = String.valueOf(k);
			if (!n.equals("Type") && !n.equals("StartColor") && !n.equals("EndColor") && !n.equals("Style") && !n.equals("Angle")
					&& !n.equals("OffsetX") && !n.equals("OffsetY"))
				throw new EditError(pre + "unknown fill setting " + n);
		}
		String style = m.get("Style") == null ? "linear" : ChartHandlers.text(m.get("Style")).trim();
		String ls = style.toLowerCase(java.util.Locale.ROOT);
		if (!ls.equals("linear") && !ls.equals("radial") && !ls.equals("rectangular"))
			throw new EditError(pre + "Style must be linear, radial or rectangular, not " + style);
		for (String n : new String[] {"Angle", "OffsetX", "OffsetY"}) {
			boolean ok = n.equals("Angle") ? ls.equals("linear") : ls.equals("radial");
			if (m.containsKey(n) && !ok) throw new EditError(pre + n + " is not a setting of a " + ls + " gradient");
		}
		int start = color(pre, "StartColor", m.get("StartColor")), end = color(pre, "EndColor", m.get("EndColor"));
		switch (ls) {
		case "linear": {
			int a = number(pre, "Angle", m.get("Angle"), 0);
			if (a % 45 != 0 || a < 0 || a >= 360) throw new EditError(pre + "Angle must be 0, 45, 90, ... or 315, not " + ChartHandlers.text(m.get("Angle")));
			int[][] form = {{0, 100, 0}, {225, 100, 0}, {270, 0, 100}, {315, 100, 100}};
			int[] f = form[(a % 180) / 45];
			boolean swap = f[0] == a;
			return new int[] {swap ? end : start, swap ? start : end, f[1], f[2], f[0], 14};
		}
		case "radial": {
			int x = offset(pre, "OffsetX", m.get("OffsetX")), y = offset(pre, "OffsetY", m.get("OffsetY"));
			// the centre is the middle or a corner (oracle: OffsetX 0 alone, with OffsetY 50 by default, is refused)
			if ((x == 50) != (y == 50))
				throw new EditError(pre + "a radial gradient's OffsetX and OffsetY are both 50 (the middle) or each 0 or 100 (a corner)");
			return new int[] {start, end, x, y, 0, 9};
		}
		default: return new int[] {start, end, 50, 50, 0, 10};
		}
	}

	static int offset(String pre, String name, Object v) throws EditError {
		int x = number(pre, name, v, 50);
		if (x != 0 && x != 50 && x != 100) throw new EditError(pre + name + " must be 0, 50 or 100, not " + ChartHandlers.text(v));
		return x;
	}

	static int color(String pre, String name, Object v) throws EditError {
		if (v == null) throw new EditError(pre + "a gradient needs " + name + " (#RRGGBB)");
		try {
			return Tf3.color(ChartHandlers.text(v));
		} catch (IllegalArgumentException x) {
			throw new EditError(pre + name + " must be #RRGGBB: " + ChartHandlers.text(v));
		}
	}

	static int number(String pre, String name, Object v, int def) throws EditError {
		if (v == null) return def;
		String s = ChartHandlers.text(v);
		try {
			return Integer.parseInt(s.trim());
		} catch (NumberFormatException x) {
			throw new EditError(pre + name + " must be a number, not " + s);
		}
	}
}
