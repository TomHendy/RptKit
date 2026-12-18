package rptkit.core.edit;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import rptkit.core.Cfb;
import rptkit.core.Tslv;
import rptkit.core.model.Rec;
import rptkit.core.model.Report;
import rptkit.core.model.Source;

/**
 * A new subreport from a report file ("kind": "subreport", "file"; with no file, from the blank report "new" makes), as
 * the runtime's import makes it (oracle probes i1..i6, sz: blank and grouped reports, one with a stored procedure and a
 * parameter, one with page header and footer sections of its own names, one with a subreport, imported into report
 * header, page header, detail and footer sections 220 to 1100 high; the results read again by a second save):
 * - the file's report is "Subdocument N" (N one more than the highest there is): its Contents, QESession, PromptManager,
 *   chart and BLOB streams and its pictures' embeddings, not its saved data;
 * - in its Contents the page header's sections go last in the report header area and the page footer's last in the
 *   report footer area, renamed "ReportHeaderSection&lt;k&gt;" and "ReportFooterSection&lt;k&gt;" (k the first free;
 *   the sections keep their print order), and the page area pair (132) goes; so do the printer settings (group 5) and
 *   the main report's flag (102 own [22] 1, a subreport's 0); 102 own u16 [41..42] counts the area pairs;
 * - its font records follow the file's (see fonts), the pictures of the moved sections have their scales worked out
 *   again (see rescale), it is stamped as imported now (322), and its command parameters keep their GUIDs;
 * - the file's own subreports are left out, as the runtime's import leaves them;
 * - the object is the runtime's new subreport object: at 0, 0, as wide as the page less its margins and as high as its
 *   section, which grows to 760 twips at least (sections of 220, 600 and 740 read 760; 800, 1000 and 1100 keep theirs),
 *   and, read again, to the object's bottom and its single border's 40; the main report lists N last (100).
 */
final class SubreportImport {
	private SubreportImport() {}

	static final int LEAST = 760;

	static final String[] STREAMS = {"Contents", "QESession", "PromptManager", "CHART", "zlibBLOB", "BLOB", "FlashObject"};

	static void add(Edit e, Report.Section s, Map<String, Object> values) throws EditError {
		Doc doc = e.doc;
		if (!e.scopePrefix.isEmpty()) throw new EditError(e.label() + ": a subreport cannot hold a subreport");
		String name = SubreportParts.newName(e);
		Object fo = e.json.get("file");
		byte[] file;
		String fileName;
		if (fo == null) {
			file = NewReport.build();
			fileName = "new.rpt";
		} else {
			if (!(fo instanceof String) || ((String) fo).isEmpty())
				throw new EditError(e.label() + ": give the report file to import (\"file\": <path>), or none for an empty subreport");
			Path p = Paths.get((String) fo);
			if (!Files.isRegularFile(p)) throw new EditError(e.label() + ": no such file: " + fo);
			try {
				file = Files.readAllBytes(p);
			} catch (IOException x) {
				throw new EditError(e.label() + ": no such file: " + fo);
			}
			fileName = p.getFileName().toString();
		}
		List<String> left = new ArrayList<>(), moved;
		Source from;
		try {
			Doc src = new Doc(file, fileName);
			dropSubreports(e, src, left);
			moved = asSubreport(src);
			from = Source.read(src.encode());
		} catch (IOException | RuntimeException x) {
			throw new EditError(e.label() + ": " + fileName + ": " + x.getMessage());
		}
		rptkit.core.Report codec = doc.src.codec;
		int n = SubreportParts.next(codec);
		String st = "Subdocument " + n;
		Map<String, int[]> faces = new LinkedHashMap<>(doc.model.fontFamilies);
		try {
			Records rs = doc.contents(doc.model);
			List<Tslv.Record> g = NewObjects.group(Templates.SUBREPORT);
			NewObjects.base158(g.get(0), s.width, s.height, e.name);
			Layered l = new Layered(g.get(0));
			byte[] own = Bytes.copy(l.own(0));
			Bytes.put32(own, 0, n);
			l.setOwn(0, own);
			l.commit();
			NewObjects.insertObject(e, s, g);
			for (Tslv.Record r : rs.list()) {
				if (r.tag() != 100) continue;
				byte[] b = SubreportParts.topList(r.body(), -1, n);
				if (b != null) r.setBody(b);
				break;
			}
			rs.changed();
			codec.cfb.addStorage("", st);
			for (String want : STREAMS) {
				for (rptkit.core.Report.Part p : from.codec.parts) {
					if (!p.storage().isEmpty() || !p.base().equals(want)) continue;
					rptkit.core.Report.Part q = codec.addPart(codec.cfb.addStream(st, p.entry.name, p.raw.clone()));
					if (!want.equals("Contents")) continue;
					SubreportParts.subContents(q, name, new LinkedHashMap<>(), false);
					Records sr = new Records(q.segments.get(0).records, "Contents");
					fonts(sr, faces);
					stamp(sr);
				}
			}
			for (Cfb.Entry x : from.codec.cfb.children(from.codec.cfb.entries.get(0))) {
				if (!x.isStorage() || !x.name.startsWith("Embedding ")) continue;
				Cfb.Entry ns = codec.cfb.addStorage(st, x.name);
				if (x.clsid != null) ns.clsid = x.clsid.clone();
				for (Cfb.Entry y : from.codec.cfb.children(x))
					if (y.isStream()) codec.addPart(codec.cfb.addStream(st + "/" + x.name, y.name, y.data.clone()));
			}
			doc.src.rescan();
			doc.reload();
			Report sub = doc.scope(name);
			if (sub != null)
				for (Report.Section x : sub.sections()) if (moved.contains(x.name)) for (Report.Obj o : x.objects) rescale(codec, st, o);
		} catch (IOException | RuntimeException x) {
			throw new EditError(e.label() + ": " + x.getMessage());
		}
		SubreportParts.made(doc, SubreportParts.IMPORTS, n);
		Report.Section cur = Parts.section(e.scope(), s.name);
		int[] hc = NewObjects.heightCount(cur.rec.src);
		if (hc[0] < LEAST) {
			NewObjects.setHeightCount(cur.rec.src, LEAST, null);
			NewObjects.reload(e);
		}
		for (String k : ObjectAddHandlers.ADD_ONLY) values.remove(k);
		ObjectAddHandlers.applyValues(e, e.name, values);
		NewObjects.fit(e, e.name);
		if (!left.isEmpty())
			e.warn(e.label() + ": " + fileName + " has subreports of its own (" + String.join(", ", left) + "); a subreport cannot hold one, so they are left out");
	}

	/** Takes the file's subreport objects out, and their subreports with them. */
	static void dropSubreports(Edit e, Doc src, List<String> names) throws IOException {
		while (true) {
			Report.Obj o = null;
			for (Report.Section x : src.model.sections())
				for (Report.Obj y : x.objects) if (o == null && y.tag == 163 && y.subdocument > 0) o = y;
			if (o == null) return;
			for (Report r : src.model.subreports) if (r.storage.equals("Subdocument " + o.subdocument)) names.add(r.name);
			// the runtime reads the file first: its section grows to hold the object, and keeps that (probe i5)
			int need = o.top + Math.max(0, o.height) + NewObjects.borderMargin(o, o.bottomLine, o.dropShadow);
			if (need > NewObjects.heightCount(o.section.rec.src)[0]) NewObjects.setHeightCount(o.section.rec.src, need, null);
			Edit se = new Edit(src, e.number, new LinkedHashMap<>(), "remove", "object:" + o.name, src.model, "", "object", o.name);
			NewObjects.removeObjects(se, Collections.singletonList(o));
			src.reload();
		}
	}

	/** The file's main report made a subreport's (its Contents only; see the class notes); the moved sections' names. */
	static List<String> asSubreport(Doc src) throws IOException {
		Report r = src.model;
		Records rs = src.contents(r);
		Report.Area rh = area(r, "ReportHeader"), rf = area(r, "ReportFooter"), ph = area(r, "PageHeader"), pf = area(r, "PageFooter");
		if (rh == null || rf == null) throw new IOException("the report has no report header or footer");
		Set<String> names = new HashSet<>();
		for (Report.Area a : r.areas) {
			names.add(a.name.toLowerCase(Locale.ROOT));
			for (Report.Section x : a.sections) {
				if (a != ph && a != pf) names.add(x.name.toLowerCase(Locale.ROOT));
				for (Report.Obj o : x.objects) names.add(o.name.toLowerCase(Locale.ROOT));
			}
		}
		List<Report.Section> heads = ph == null ? new ArrayList<>() : ph.sections, feet = pf == null ? new ArrayList<>() : pf.sections;
		List<List<Tslv.Record>> hg = new ArrayList<>(), fg = new ArrayList<>();
		for (Report.Section x : heads) hg.add(rs.group(x.rec.src));
		for (Report.Section x : feet) fg.add(rs.group(x.rec.src));
		Report.Area pa = ph != null ? ph : pf;
		boolean pair = pa != null && pa.pair != null;
		if (pair) rs.removeGroup(pa.pair.src);
		List<String> moved = new ArrayList<>();
		append(rs, rh, heads, hg, 141, "ReportHeaderSection", names, moved);
		append(rs, rf, feet, fg, 143, "ReportFooterSection", names, moved);
		for (Tslv.Record x : rs.list()) {
			if (x.tag() != 5 || x.length() == 0) continue;
			rs.removeGroup(x);
			break;
		}
		for (Tslv.Record x : rs.list()) {
			if (x.tag() != 102 || x.length() == 0) continue;
			byte[] b = x.body();
			if (b.length > 42) {
				b[22] = 0;
				if (pair) Bytes.put16(b, 41, Math.max(0, Bytes.u16(b, 41) - 1));
				x.setBody(b);
			}
			break;
		}
		rs.changed();
		return moved;
	}

	/**
	 * A font record (8: str face, u8 family, u8 pitch, ...) takes the family and pitch of the file's first record of its
	 * face, as the runtime writes every record of a face (probe i2: the imported field objects' Times New Roman, family
	 * 0, reads the main report's 16).
	 */
	static void fonts(Records sr, Map<String, int[]> faces) {
		for (Tslv.Record r : sr.list()) {
			if (r.tag() != 8 || r.length() == 0) continue;
			byte[] b = r.body();
			int at = Bytes.strSize(b, 0);
			if (at + 2 > b.length) continue;
			int[] f = faces.computeIfAbsent(Bytes.str(b, 0), k -> new int[] {b[at] & 0xff, b[at + 1] & 0xff});
			if ((b[at] & 0xff) == f[0] && (b[at + 1] & 0xff) == f[1]) continue;
			b[at] = (byte) f[0];
			b[at + 1] = (byte) f[1];
			r.setBody(b);
		}
	}

	/**
	 * A picture in a moved section has its scale worked out again, as in a copy (probe i7: a page footer's picture at 999
	 * reads 1000; one in a detail section keeps its 999).
	 */
	static void rescale(rptkit.core.Report codec, String st, Report.Obj o) {
		if (o.tag != 175 || o.rec.kid(189) == null || o.rec.kid(9) == null) return;
		Tslv.Record pf = o.rec.kid(9).src;
		byte[] fb = pf.body();
		Cfb.Entry ce = codec.cfb.find(st + "/Embedding " + Bytes.s32(o.rec.kid(189).src.body(), 0) + "/CONTENTS");
		int[] sc = PictureParts.copyScale(ce == null ? null : ce.data, fb, o.width, o.height);
		if (sc == null) return;
		Bytes.put32(fb, 8, sc[0]);
		Bytes.put32(fb, 12, sc[1]);
		pf.setBody(fb);
	}

	static final int JULIAN_1970 = 2440587;

	/**
	 * 322 own: str the import location, then when the subreport was saved and when it was imported (s32 Julian day, s32
	 * second of the day, local time; ff bytes when never imported), both now (probes i1, i2, i4, i7).
	 */
	static void stamp(Records sr) {
		java.time.LocalDateTime now = java.time.LocalDateTime.now();
		byte[] t = new byte[8];
		Bytes.put32(t, 0, (int) (now.toLocalDate().toEpochDay() + JULIAN_1970));
		Bytes.put32(t, 4, now.toLocalTime().toSecondOfDay());
		for (Tslv.Record r : sr.list()) {
			if (r.tag() != 322 || r.length() == 0) continue;
			byte[] b = r.body();
			int at = Bytes.strSize(b, 0);
			if (at + 17 > b.length) continue;
			System.arraycopy(t, 0, b, at, 8);
			System.arraycopy(t, 0, b, at + 9, 8);
			r.setBody(b);
		}
	}

	static Report.Area area(Report r, String kind) {
		for (Report.Area a : r.areas) if (a.kind.equals(kind)) return a;
		return null;
	}

	/** Moved sections (their groups, already out of the list) go last in an area, each a section of its kind (tag). */
	static void append(Records rs, Report.Area a, List<Report.Section> secs, List<List<Tslv.Record>> groups, int tag, String prefix, Set<String> names,
			List<String> moved) {
		if (groups.isEmpty()) return;
		byte[] own155 = null;
		for (Rec k : a.sections.get(0).rec.kids) if (k.tag == 157) own155 = new Layered(k.src).ownOf(155);
		int at = rs.end(a.sections.get(a.sections.size() - 1).rec.src) + 1;
		int place = a.sections.size();
		for (int i = 0; i < groups.size(); i++) {
			List<Tslv.Record> g = groups.get(i);
			retag(g.get(0), tag);
			retag(g.get(g.size() - 1), tag + 1);
			String nm = null;
			for (int k = 1; nm == null; k++) if (!names.contains((prefix + k).toLowerCase(Locale.ROOT))) nm = prefix + k;
			names.add(nm.toLowerCase(Locale.ROOT));
			moved.add(nm);
			Layered w = new Layered(g.get(0));
			w.setOwnOf(140, Bytes.setStr(w.ownOf(140), 8, nm));
			w.commit();
			for (Rec k : secs.get(i).rec.kids) {
				if (k.tag != 157) continue;
				Layered l = new Layered(k.src);
				l.setOwnOf(157, new byte[] {(byte) (place >> 8), (byte) place});
				if (own155 != null) l.setOwnOf(155, own155.clone());
				l.commit();
			}
			rs.insert(at, g);
			at += g.size();
			place++;
		}
		SectionAddHandlers.setAreaCount(a, place);
	}

	static void retag(Tslv.Record r, int tag) {
		byte[] b = r.body();
		r.flag = (r.flag & ~3) | (tag >> 8 & 3);
		r.b1 = tag & 0xff;
		r.setBody(b);
	}
}
