package rptkit.core.chart;

import java.util.ArrayList;
import java.util.List;
import rptkit.core.Json.Obj;
import rptkit.core.model.Rec;
import rptkit.core.model.Report;

/**
 * The charts of a report scope: each chart object (record 180), its definition records (296 > 284 > 294, 289) and its
 * template (the storage's CHART streams, one per chart in the order the charts are stored).
 */
public final class Charts {
	private Charts() {}

	public static final class Chart {
		public Report scope;
		public Report.Obj obj;
		public Rec rec; // 180
		public int index; // among the scope's charts, in record order
		public String streamPath; // "CHART 3l" or "Subdocument 2/CHART 9l"
		private Tf3 tf3;
		private boolean tf3Read;

		public Tf3 template() {
			if (!tf3Read) {
				tf3Read = true;
				byte[] b = templateBytes();
				if (b != null && Tf3.is(b)) tf3 = Tf3.read(b);
			}
			return tf3;
		}

		public byte[] templateBytes() {
			if (streamPath == null) return null;
			rptkit.core.Report.Part p = scope.source.codec.part(streamPath);
			if (p == null || p.segments.isEmpty()) return null;
			return p.segments.get(0).plain;
		}
	}

	/** Every chart record of a scope, in record order. */
	public static List<Rec> chartRecords(Report r) {
		List<Rec> out = new ArrayList<>();
		if (r.top != null) for (Rec t : r.top) collect(t, out);
		return out;
	}

	private static void collect(Rec x, List<Rec> out) {
		if (x.tag == 180) out.add(x);
		for (Rec k : x.kids) collect(k, out);
	}

	/** The CHART stream paths of a scope's storage, by stream number. */
	public static List<String> chartStreams(Report r) {
		List<String[]> found = new ArrayList<>();
		for (rptkit.core.Report.Part p : r.source.codec.parts) {
			if (!p.base().equals("CHART") || !p.storage().equals(r.storage)) continue;
			String n = p.entry.name;
			String num = n.substring(6, n.length() - (n.endsWith("l") ? 1 : 0));
			found.add(new String[] {num, p.path()});
		}
		found.sort((a, b) -> Long.compare(parse(a[0]), parse(b[0])));
		List<String> out = new ArrayList<>();
		for (String[] f : found) out.add(f[1]);
		return out;
	}

	static long parse(String s) {
		try {
			return Long.parseLong(s.trim());
		} catch (NumberFormatException e) {
			return Long.MAX_VALUE;
		}
	}

	public static Chart find(Report r, String name) {
		List<Rec> recs = chartRecords(r);
		for (Report.Section s : r.sections()) {
			for (Report.Obj o : s.objects) {
				if (!"Chart".equals(o.kind) || !o.name.equalsIgnoreCase(name)) continue;
				Chart c = new Chart();
				c.scope = r;
				c.obj = o;
				c.rec = o.rec;
				c.index = recs.indexOf(o.rec);
				c.streamPath = streamOf(r, recs, o.rec);
				return c;
			}
		}
		return null;
	}

	/**
	 * The CHART stream of a chart record. Its definition record (289) names the stream by number. A chart whose number
	 * names no stream (0 in designer-saved and older files) takes, in record order, the streams that no numbered chart
	 * names, in stream order; null when those do not pair up one to one.
	 */
	public static String streamOf(Report r, List<Rec> recs, Rec chart) {
		List<String> streams = chartStreams(r);
		java.util.Map<Integer, String> byNumber = new java.util.HashMap<>();
		for (String p : streams) {
			String b = p.substring(p.lastIndexOf('/') + 1);
			long n = parse(b.substring(6, b.length() - (b.endsWith("l") ? 1 : 0)));
			if (n > 0 && n < Integer.MAX_VALUE) byNumber.put((int) n, p);
		}
		List<String> unclaimed = new ArrayList<>(streams);
		List<Rec> unnumbered = new ArrayList<>();
		String own = null;
		for (Rec x : recs) {
			Rec d = x.find(289);
			int n = d == null ? 0 : streamNumber(ChartView.def(d.body));
			String p = n > 0 ? byNumber.get(n) : null;
			if (p != null) {
				unclaimed.remove(p);
				if (x == chart) own = p;
			} else unnumbered.add(x);
		}
		if (own != null) return own;
		int i = unnumbered.indexOf(chart);
		if (i < 0 || unnumbered.size() != unclaimed.size()) return null;
		return unclaimed.get(i);
	}

	/**
	 * The number of the CHART stream that holds a chart's template, as its definition record (289) gives it: a u32 at
	 * settings +84, plus 1 in a 3D chart's record and 2 in a pie's or doughnut's (their settings blocks are longer);
	 * 0 when unknown. Learned from the runtime's saves (w4/charts runs/new2: the runtime opens "CHART <n>l").
	 */
	public static int streamNumber(ChartView.Def d) {
		if (d == null) return 0;
		int at = d.settings + 84 + shiftOf(d);
		byte[] b = d.b;
		if (at < 0 || at + 4 > b.length) return 0;
		return (b[at] & 0xff) << 24 | (b[at + 1] & 0xff) << 16 | (b[at + 2] & 0xff) << 8 | (b[at + 3] & 0xff);
	}

	/** How far a definition record's later settings sit past a bar chart's (3D 1, pie and doughnut 2). */
	public static int shiftOf(ChartView.Def d) {
		return d.pie() ? 2 : d.type == 5 || d.type == 6 ? 1 : 0;
	}

	/** The chart's definition record (289), decoded; null when it has none. */
	public static ChartView.Def def(Chart c) {
		Rec r = c.rec.find(289);
		return r == null ? null : ChartView.def(r.body);
	}

	public static Obj designer(Chart c) {
		ChartView.Def d = def(c);
		return d == null ? new Obj("(ChartDesigner)") : ChartView.designer(d);
	}

	public static Obj chartProperties(Chart c) {
		byte[] t = c.templateBytes();
		return ChartView.properties(c.template(), def(c), c.obj.width, c.obj.height, t == null ? 0 : t.length);
	}
}
