package rptkit.core;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * rptkit-core saveddata &lt;rpt&gt; [--values]: what a report's saved data holds, per storage (the main report, each
 * subreport): its batches of saved records and formula values (kind, rows, row size, capacity, the batch's number in
 * its section, stored and inflated size), the memo values, and whether the totals are there (TotallerStream, kept as
 * stored). "rows" is the number of saved records. --values also lists each memo value's text.
 */
public final class SavedDataCommand {
	private SavedDataCommand() {}

	public static int run(String[] a, PrintStream out) {
		if (a.length < 2) {
			System.err.println("usage: rptkit saveddata <rpt> [--values]");
			return 2;
		}
		boolean values = a.length > 2 && a[2].equals("--values");
		Report r;
		try {
			r = Report.read(Paths.get(a[1]));
		} catch (IOException | RuntimeException e) {
			System.err.println("error: " + a[1] + ": " + e.getMessage());
			return 1;
		}
		Map<String, List<Report.Part>> byStorage = new LinkedHashMap<>();
		for (Report.Part p : r.parts) {
			String b = p.base();
			if (SavedCodec.handles(b) || b.equals("TotallerStream") || b.equals("ConstantRecordsStream"))
				byStorage.computeIfAbsent(p.storage(), k -> new ArrayList<>()).add(p);
		}
		Json j = new Json(true).obj().put("file", a[1]).put("savedData", !byStorage.isEmpty()).arr("scopes");
		int rc = 0;
		for (Map.Entry<String, List<Report.Part>> e : byStorage.entrySet()) {
			j.obj().put("storage", e.getKey().isEmpty() ? "(main report)" : e.getKey());
			long rows = -1;
			j.arr("streams");
			for (Report.Part p : e.getValue()) {
				j.obj().put("stream", p.path()).put("kind", p.kind).put("size", p.raw.length);
				if (p.kind.equals("saved")) {
					j.arr("batches");
					long off = 0;
					for (Report.Segment s : p.segments) {
						long[] w = SavedCodec.words(s.iv);
						j.obj().put("offset", off).put("length", s.zlib.length).put("plainSize", s.plain.length);
						off += s.zlib.length;
						if (p.base().equals("MemoValuesStream")) {
							List<String> vs = memo(s.plain);
							j.put("values", vs == null ? -1 : vs.size());
							if (values && vs != null) { j.arr("text"); for (String v : vs) j.val(v); j.endArr(); }
						} else {
							int kind = s.plain.length >= 2 ? (s.plain[0] & 0xff | (s.plain[1] & 0xff) << 8) : -1;
							j.put("batchKind", kind == 2 ? "records" : kind == 3 ? "records (second section)" : kind == 5 ? "formula values" : String.valueOf(kind));
							j.put("rows", w[1]).put("rowSize", w[2]).put("capacity", w[0]).put("number", w[3]);
							if (kind == 2 && p.base().equals("SavedRecordsStream")) rows = Math.max(rows, 0) + w[1];
						}
						j.endObj();
					}
					j.endArr();
					if (p.rawTail.length > 0) { j.put("storedTail", p.rawTail.length); rc = Math.max(rc, 3); }
				} else if (p.kind.equals("sealed")) {
					j.put("note", p.note);
				}
				j.endObj();
			}
			j.endArr();
			if (rows >= 0) j.put("rows", rows);
			j.endObj();
		}
		j.endArr().endObj();
		out.println(j);
		return rc;
	}

	/** The memo values of a batch: u32 byte length, then that many bytes of UTF-16LE ending in 00 00. Null if it does not frame. */
	static List<String> memo(byte[] b) {
		List<String> vs = new ArrayList<>();
		int i = 0;
		while (i < b.length) {
			if (i + 4 > b.length) return null;
			long n = (b[i] & 0xff) | (b[i + 1] & 0xff) << 8 | (b[i + 2] & 0xff) << 16 | (long) (b[i + 3] & 0xff) << 24;
			i += 4;
			if (n > b.length - i || (n & 1) != 0) return null;
			int len = (int) n;
			int end = len >= 2 && b[i + len - 2] == 0 && b[i + len - 1] == 0 ? len - 2 : len;
			vs.add(new String(b, i, end, StandardCharsets.UTF_16LE));
			i += len;
		}
		return vs;
	}
}
