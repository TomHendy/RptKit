package rptkit.core.edit;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import rptkit.core.Tslv;
import rptkit.core.model.Report;

/**
 * What a subreport keeps outside its object, and its removal with the object (oracle probe s1: CustomerEquipmentCard
 * PageHeaderSection2, which holds Subreport1, removed; layout work directory notes):
 * - its storage "Subdocument N" (N: the 163 object's own s32 [0]) with all its streams;
 * - the main report's list of subdocuments: a record nested in the top record 100's own bytes (flag d0 or f8, tag 0;
 *   body s32, s32, s32, u16 n, n s32 subdocument numbers, u16 (and in designer files two more bytes));
 * - the main DataSourceManager's 43 (over 66: u16 n, n times s32 subdocument number and u16 0, then u16 1, s32 1);
 * - the ReportParametersStream: each 59 group (own [4..5] counts its 48 groups) holds a 48 group per scope; a
 *   subreport's 48 has 20 own bytes, its subdocument number at [4..5]. Those go; a 59 left without any goes too, and the
 *   303's own [0..1] counts the 59s.
 * The PromptManager is written anew by every runtime save (new ids and order): not touched.
 */
final class SubreportParts {
	private SubreportParts() {}

	/**
	 * Refuses, as the runtime does, to remove a subreport object when a parameter its links made ("Pm-...") is still used
	 * by the subreport's formulas once the link's own selection clause is gone, in a subreport that also has a link
	 * selecting on a formula (setS and set D: e1.rpt, a link without a selection whose parameter the record selection
	 * names: "The field, \"Pm-@dateUsageEnd\", cannot be deleted because it is in use."; one report only).
	 */
	static void checkRemovable(Edit e, Report.Obj o) throws EditError {
		if (o.tag != 163 || o.subdocument <= 0) return;
		Report sub = null;
		for (Report x : e.doc.model.subreports) if (x.storage.equals("Subdocument " + o.subdocument)) sub = x;
		if (sub == null) return;
		// only seen with a link that selects on a formula (e1.rpt: {@dateDue} -> {?Pm-@dateDue} selects {@dateDue});
		// the same links without it are removed (setS: 63 removals of tree_4_invoice_original's kin)
		boolean formulaSelect = false;
		for (String[] l : o.links) if (l.length > 2 && l[2] != null && l[2].contains("@")) formulaSelect = true;
		if (!formulaSelect) return;
		List<String> texts = new ArrayList<>();
		for (Report.Formula f : sub.formulas) if (f.text != null) texts.add(f.text);
		if (!texts.contains(sub.recordSelection)) texts.add(sub.recordSelection);
		if (!texts.contains(sub.groupSelection)) texts.add(sub.groupSelection);
		for (String[] l : o.links) {
			String par = l[0];
			if (par == null || !par.startsWith("Pm-")) continue;
			String want = ("{?" + par + "}").toLowerCase(java.util.Locale.ROOT);
			int uses = 0;
			for (String t : texts) {
				String lt = t == null ? "" : t.toLowerCase(java.util.Locale.ROOT);
				for (int at = lt.indexOf(want); at >= 0; at = lt.indexOf(want, at + 1)) uses++;
			}
			if (l.length > 2 && l[2] != null && !l[2].isEmpty()) uses--;
			if (uses > 0) throw new EditError(e.label() + ": The field, \"" + par + "\", cannot be deleted because it is in use.");
		}
	}

	/** Removes what the subreport shown by a 163 object keeps outside it (the object's own records are not touched). */
	static void drop(Edit e, Report.Obj o) {
		if (o.tag != 163 || o.subdocument <= 0) return;
		int n = o.subdocument;
		rptkit.core.Report codec = e.doc.src.codec;
		String st = "Subdocument " + n;
		if (codec.cfb.find(st) != null) codec.cfb.remove(st);
		codec.parts.removeIf(p -> p.storage().equals(st) || p.path().startsWith(st + "/"));
		try {
			Records main = e.doc.contents(e.doc.model);
			for (Tslv.Record r : main.list()) {
				if (r.tag() != 100) continue;
				byte[] b = topList(r.body(), n, -1);
				if (b != null) r.setBody(b);
				break;
			}
		} catch (IOException x) {
			throw new IllegalStateException(x);
		}
		for (rptkit.core.Report.Part p : codec.parts) {
			if (!p.storage().isEmpty() || p.segments.isEmpty() || p.segments.get(0).records == null) continue;
			if (p.base().equals("DataSourceManager")) { dsm(p, n, -1); p.segments.get(0).edited = true; }
			if (p.base().equals("ReportParametersStream")) { rps(p, n); p.segments.get(0).edited = true; }
		}
	}

	/** The offset of the nested subdocument list record in a 100 body, or -1. */
	static int nested(byte[] b) {
		for (int i = 0; i + 8 < b.length; i++) {
			int f = b[i] & 0xff;
			if ((f & 0xc0) != 0xc0 || (f & 4) != 0 || (f & 3) != 0 || b[i + 1] != 0) continue;
			int h = 2 + ((f & 0x20) != 0 ? 2 : 0);
			if (i + h + 4 > b.length) continue;
			int len = Bytes.s32(b, i + h);
			int q = i + h + 4;
			if (len < 14 || q + len > b.length) continue;
			int cnt = Bytes.u16(b, q + 12);
			if (cnt > 1000 || 14 + 4 * cnt > len) continue;
			return i;
		}
		return -1;
	}

	/**
	 * The 100 body with subdocument n taken out of its list (remove: add &lt; 0), or a new number add put last; null when
	 * there is no list.
	 */
	static byte[] topList(byte[] b, int remove, int add) {
		int i = nested(b);
		if (i < 0) return null;
		int f = b[i] & 0xff;
		int h = 2 + ((f & 0x20) != 0 ? 2 : 0);
		int len = Bytes.s32(b, i + h);
		int q = i + h + 4;
		int cnt = Bytes.u16(b, q + 12);
		b = Bytes.copy(b);
		if (add > 0) {
			byte[] x = new byte[4];
			Bytes.put32(x, 0, add);
			b = Bytes.splice(b, q + 14 + 4 * cnt, 0, x);
			Bytes.put16(b, q + 12, cnt + 1);
			Bytes.put32(b, i + h, len + 4);
			return b;
		}
		for (int k = 0; k < cnt; k++) {
			int at = q + 14 + 4 * k;
			if (Bytes.s32(b, at) != remove) continue;
			b = Bytes.splice(b, at, 4, new byte[0]);
			Bytes.put16(b, q + 12, cnt - 1);
			Bytes.put32(b, i + h, len - 4);
			return b;
		}
		return null;
	}

	/** The subdocument numbers the main report lists (record 100). */
	static List<Integer> listed(byte[] b) {
		List<Integer> out = new ArrayList<>();
		int i = nested(b);
		if (i < 0) return out;
		int f = b[i] & 0xff;
		int q = i + 2 + ((f & 0x20) != 0 ? 2 : 0) + 4;
		int cnt = Bytes.u16(b, q + 12);
		for (int k = 0; k < cnt; k++) out.add(Bytes.s32(b, q + 14 + 4 * k));
		return out;
	}

	/** DataSourceManager 43 over 66: takes subdocument n out of its list (remove), or adds a number last (add &gt; 0). */
	static void dsm(rptkit.core.Report.Part p, int remove, int add) {
		for (Tslv.Record r : p.segments.get(0).records.records) {
			if (r.tag() != 43 || r.length() == 0) continue;
			Layered l = new Layered(r);
			int lv = l.level(66);
			if (lv < 0) continue;
			byte[] b = Bytes.copy(l.own(lv));
			if (b.length < 2) continue;
			int cnt = Bytes.u16(b, 0);
			if (2 + 6 * cnt > b.length) continue;
			if (add > 0) {
				byte[] x = new byte[6];
				Bytes.put32(x, 0, add);
				b = Bytes.splice(b, 2 + 6 * cnt, 0, x);
				Bytes.put16(b, 0, cnt + 1);
			} else {
				boolean found = false;
				for (int k = 0; k < cnt; k++) {
					if (Bytes.s32(b, 2 + 6 * k) != remove) continue;
					b = Bytes.splice(b, 2 + 6 * k, 6, new byte[0]);
					Bytes.put16(b, 0, cnt - 1);
					found = true;
					break;
				}
				if (!found) continue;
			}
			l.setOwn(lv, b);
			l.commit();
		}
	}

	/** ReportParametersStream: the 48 groups of subdocument n go, and a 59 group left empty. */
	static void rps(rptkit.core.Report.Part p, int n) {
		Tslv.Stream s = p.segments.get(0).records;
		Records rs = new Records(s, "ReportParametersStream");
		List<Tslv.Record> l = s.records;
		Tslv.Record top = null, group = null;
		List<Tslv.Record[]> gone = new ArrayList<>(); // [48, its 59]
		for (Tslv.Record r : l) {
			if (r.tag() == 303 && r.length() > 0) top = r;
			if (r.tag() == 59 && r.length() > 0) group = r;
			if (r.tag() == 48 && r.length() == 20 && Bytes.u16(r.body(), 4) == n && group != null) gone.add(new Tslv.Record[] {r, group});
		}
		List<Tslv.Record> emptied = new ArrayList<>();
		for (Tslv.Record[] g : gone) {
			rs.removeGroup(g[0]);
			// an 8-byte 59 counts its 48 groups at [4..5]; a 12-byte one (CustomerEquipmentCard's first) does not
			byte[] b = g[1].body();
			if (b.length == 8) {
				Bytes.put16(b, 4, Math.max(0, Bytes.u16(b, 4) - 1));
				g[1].setBody(b);
			}
			int left = 0;
			for (Tslv.Record x : rs.group(g[1])) if (x.tag() == 48 && x.length() > 0) left++;
			if (left == 0 && !emptied.contains(g[1])) emptied.add(g[1]);
		}
		for (Tslv.Record g : emptied) {
			rs.removeGroup(g);
			if (top != null) {
				byte[] b = top.body();
				Bytes.put16(b, 0, Math.max(0, Bytes.u16(b, 0) - 1));
				top.setBody(b);
			}
		}
	}

	// ------------------------------------------------------------------------------------------- copies

	/**
	 * A copy of a subreport object is a subreport of its own (oracle probes sc1..sc8 and the probecopy.py run over 40
	 * reports, layout work directory notes):
	 * - its storage "Subdocument N" (N one more than the highest there is) holds copies of the original's Contents,
	 *   QESession, PromptManager and CHART streams (under the original's names), not its saved data;
	 * - in its Contents, the 100 own takes the new name and zeroes its u16 pair after the name's 8 ff bytes and u16
	 *   (0003 0001 in the original), the selection formulas are named "Record Selection" and "Group Selection", the
	 *   saved data's 67 and 97 groups go, and each crobj:// GUID (a command's parameter) is a new one, in its
	 *   PromptManager too;
	 * - the main report lists N last (record 100), and the ReportParametersStream group that holds the original's 48
	 *   holds one for N (own [4..5]) after its last, its count (59 own [4..5]) one more;
	 * - the object is a copy of the original's object group (format, links), renamed, its 163 own s32 [0] N.
	 * Saved data: see saveCopies.
	 */
	static void copy(Edit e, Report.Obj o, Report.Section s, java.util.Map<String, Object> values) throws EditError {
		Doc doc = e.doc;
		String name = newName(e);
		rptkit.core.Report codec = doc.src.codec;
		String from = "Subdocument " + o.subdocument;
		int n = next(codec);
		String st = "Subdocument " + n;
		try {
			// the object
			Report main = doc.model;
			Records rs = doc.contents(main);
			List<Tslv.Record> g = Records.copy(rs.group(o.rec.src));
			NewObjects.base158(g.get(0), null, null, e.name);
			Layered l = new Layered(g.get(0));
			byte[] own = Bytes.copy(l.own(0));
			Bytes.put32(own, 0, n);
			l.setOwn(0, own);
			l.commit();
			if (!SdkDefaults.on(e)) ObjectAddHandlers.runtimeForm(g);
			NewObjects.ownFormulas(e, main, g);
			NewObjects.insertObject(e, s, g);
			// the main report's list
			for (Tslv.Record r : rs.list()) {
				if (r.tag() != 100) continue;
				byte[] b = topList(r.body(), -1, n);
				if (b != null) r.setBody(b);
				break;
			}
			rs.changed();
			// the storage
			codec.cfb.addStorage("", st);
			List<rptkit.core.Report.Part> src = new ArrayList<>();
			for (rptkit.core.Report.Part p : codec.parts) if (p.storage().equals(from)) src.add(p);
			java.util.Map<String, String> guids = new java.util.LinkedHashMap<>();
			rptkit.core.Report.Part contents = null;
			for (String want : new String[] {"Contents", "QESession", "PromptManager"}) {
				for (rptkit.core.Report.Part p : src) {
					if (!p.base().equals(want)) continue;
					rptkit.core.Report.Part q = codec.addPart(codec.cfb.addStream(st, p.entry.name, p.raw.clone()));
					if (want.equals("Contents")) { contents = q; subContents(q, name, guids, true); }
					if (want.equals("PromptManager")) newGuids(q, guids);
				}
			}
			// a chart's records name its CHART stream by its number: the copy keeps the original's (the runtime numbers them
			// again, with the chart records to match: "CHART 2l")
			for (rptkit.core.Report.Part p : src) if (p.base().equals("CHART")) codec.addPart(codec.cfb.addStream(st, p.entry.name, p.raw.clone()));
			// its pictures' embeddings and BLOB fields' placeholder pictures, under the same names (layout verification cases
			// 0059, 0060: "Subdocument 4/Embedding 1" with the original's Ole, CompObj and CONTENTS)
			for (rptkit.core.Report.Part p : src) if (p.base().equals("zlibBLOB")) codec.addPart(codec.cfb.addStream(st, p.entry.name, p.raw.clone()));
			// its Flash objects' movies, under the same names (the 386 records name them; verification case v1 0102)
			for (rptkit.core.Report.Part p : src) if (p.base().equals("FlashObject")) codec.addPart(codec.cfb.addStream(st, p.entry.name, p.raw.clone()));
			rptkit.core.Cfb.Entry fromEntry = codec.cfb.find(from);
			if (fromEntry != null) {
				for (rptkit.core.Cfb.Entry x : codec.cfb.children(fromEntry)) {
					if (!x.isStorage() || !x.name.startsWith("Embedding ")) continue;
					rptkit.core.Cfb.Entry ns = codec.cfb.addStorage(st, x.name);
					if (x.clsid != null) ns.clsid = x.clsid.clone();
					for (rptkit.core.Cfb.Entry y : codec.cfb.children(x))
						if (y.isStream()) codec.addPart(codec.cfb.addStream(st + "/" + x.name, y.name, y.data.clone()));
				}
			}
			if (contents == null) throw new IOException(from + " has no Contents");
			// the parameters stream
			for (rptkit.core.Report.Part p : codec.parts) {
				if (!p.storage().isEmpty() || !p.base().equals("ReportParametersStream") || p.segments.isEmpty() || p.segments.get(0).records == null) continue;
				if (rpsCopy(p, o.subdocument, n)) p.segments.get(0).edited = true;
			}
			doc.src.rescan();
			doc.reload();
		} catch (IOException | RuntimeException x) {
			throw new EditError(e.label() + ": " + x.getMessage());
		}
		GuidelineHandlers.copied(doc, "Subdocument " + o.subdocument, st);
		made(doc, COPIES, n);
	}

	/** Notes a subreport this edit list made (key COPIES or IMPORTS), for the save's saved data rule. */
	static void made(Doc doc, String key, int n) {
		@SuppressWarnings("unchecked")
		java.util.Set<Integer> ns = (java.util.Set<Integer>) doc.state.computeIfAbsent(key, k -> new java.util.LinkedHashSet<Integer>());
		ns.add(n);
		doc.saveHooks.put(COPIES, SubreportParts::saveCopies);
	}

	/** The new subreport's name: "subreport", or the object's name. */
	static String newName(Edit e) throws EditError {
		Object sn = e.json.get("subreport");
		String name = sn == null ? e.name : String.valueOf(sn);
		if (name.isEmpty() || name.indexOf('/') >= 0)
			throw new EditError(e.label() + ": a subreport's name cannot be empty or contain \"/\": \"" + name + "\"");
		for (Report x : e.doc.model.subreports)
			if (x.name.equalsIgnoreCase(name)) throw new EditError(e.label() + ": there is already a subreport " + x.name);
		return name;
	}

	/** One more than the highest subdocument number in the file. */
	static int next(rptkit.core.Report codec) {
		int n = 0;
		for (rptkit.core.Cfb.Entry x : codec.cfb.entries)
			if (x.type == rptkit.core.Cfb.STORAGE && x.name.startsWith("Subdocument ")) {
				try { n = Math.max(n, Integer.parseInt(x.name.substring(12).trim())); } catch (NumberFormatException ignore) {}
			}
		return n + 1;
	}

	static final String COPIES = "subreports.copied", IMPORTS = "subreports.imported";

	/**
	 * The runtime cannot keep the saved data when a copy of a subreport is in a section that is not suppressed at the save,
	 * unless the copy shows on demand (setC1: 46 of the 47 copies in reports with saved data, whether or not the original
	 * had saved records of its own; layout verification cases 0066 and 0069: copy then EnableOnDemand, or copy then
	 * remove, keep the data). One copy into a suppressed section (rp1.rpt) dropped it too. An imported subreport has no
	 * saved data either, and is taken the same way.
	 */
	static void saveCopies(Doc doc, List<String> changes, List<String> warnings, List<String> errors) {
		for (String key : new String[] {COPIES, IMPORTS}) {
			@SuppressWarnings("unchecked")
			java.util.Set<Integer> ns = (java.util.Set<Integer>) doc.state.get(key);
			if (ns == null) continue;
			for (Report.Section s : doc.model.sections())
				for (Report.Obj x : s.objects)
					if (x.tag == 163 && ns.contains(x.subdocument) && !x.onDemand && !s.format.suppress) {
						doc.dropSavedDataAs("save: the report's saved data cannot be kept with these edits ("
								+ (key.equals(COPIES) ? "a copied subreport's data is read again" : "a new subreport's data is read") + " from its database), so it is saved "
								+ "without its data: it shows data again once it is refreshed against its database");
						return;
					}
		}
	}

	/**
	 * The runtime grows the section a subreport copy goes into twice (setC1, 70 copies; layout verification cases 0059,
	 * 0060):
	 * - as the copy goes in, at its original's place: to hold the original's bottom and 40 twips more (a copy given
	 *   Top 0 into another section still grows it to the original's Top + Height + 40: cpcmd, rb, x.rpt);
	 * - after its values, to hold the copy's bottom and 80 twips more when the copy has no bottom line or shadow, else its
	 *   border's room (40 for a single line: imp2's Imp, Top 40 + Height 300 in a section of 380, stays 380).
	 */
	static void fitPlace(Edit e, Report.Section s, Report.Obj original) throws EditError {
		Report.Section cur = Parts.section(e.scope(), s.name);
		if (cur == null) return;
		int need = original.top + Math.max(0, original.height) + Math.max(40, NewObjects.borderMargin(original, original.bottomLine, original.dropShadow));
		int[] hc = NewObjects.heightCount(cur.rec.src);
		if (need > hc[0]) {
			NewObjects.setHeightCount(cur.rec.src, need, null);
			NewObjects.reload(e);
		}
	}

	static void fitCopy(Edit e, String name) throws EditError {
		Report.Obj o = Parts.object(e.scope(), name);
		if (o == null || o.section == null) return;
		int room = o.bottomLine == 0 && !o.dropShadow ? 80 : NewObjects.borderMargin(o, o.bottomLine, o.dropShadow);
		int need = o.top + Math.max(0, o.height) + room;
		int[] hc = NewObjects.heightCount(o.section.rec.src);
		if (need > hc[0]) {
			NewObjects.setHeightCount(o.section.rec.src, need, null);
			NewObjects.reload(e);
		}
	}

	/**
	 * The new subreport's Contents: its name and no saved data; in a copy also the runtime's selection names and new
	 * command GUIDs (an import keeps the file's, also when the file is imported twice: probes i1, i2, i7).
	 */
	static void subContents(rptkit.core.Report.Part q, String name, java.util.Map<String, String> guids, boolean copy) throws IOException {
		if (q.segments.isEmpty() || q.segments.get(0).records == null) throw new IOException("the subreport's Contents does not decode");
		Tslv.Stream stream = q.segments.get(0).records;
		Records rs = new Records(stream, "Contents");
		for (Tslv.Record r : new ArrayList<>(rs.list())) {
			int t = r.tag();
			if (t == 100) {
				// (the runtime's copy also has 0000 0000 for the u16 pair after the name's 8 ff bytes and u16, 0003 0001 in
				// the original; with the rest of the copy as it is here the runtime does not open a report that has them
				// zero, so they are kept)
				r.setBody(Bytes.setStr(r.body(), 7, name));
			} else if (t == 119 && copy) {
				Layered l = new Layered(r);
				int lv = l.level(113);
				if (lv < 0) continue;
				byte[] b = l.own(lv);
				String nm = Bytes.str(b, 0);
				if (nm.equals("Record_Selection") || nm.equals("Group_Selection")) {
					l.setOwn(lv, Bytes.setStr(b, 0, nm.replace('_', ' ')));
					l.commit();
				}
			} else if (t == 122 && copy) {
				byte[] b = r.body();
				String text = new String(b, java.nio.charset.StandardCharsets.ISO_8859_1);
				int at = 0;
				boolean changed = false;
				while ((at = text.indexOf("crobj://", at)) >= 0) {
					int g0 = at + 8;
					if (g0 + 36 > text.length()) break;
					String old = text.substring(g0, g0 + 36);
					String nw = guids.computeIfAbsent(old, x -> java.util.UUID.randomUUID().toString());
					byte[] nb = nw.getBytes(java.nio.charset.StandardCharsets.ISO_8859_1);
					System.arraycopy(nb, 0, b, g0, 36);
					changed = true;
					at = g0 + 36;
				}
				if (changed) r.setBody(b);
			}
		}
		// the saved data's groups at the top level: 67 and 97
		List<Tslv.Record> top = new ArrayList<>();
		java.util.ArrayDeque<Integer> ends = new java.util.ArrayDeque<>();
		List<Tslv.Record> l = rs.list();
		for (int i = 0; i < l.size(); i++) {
			while (!ends.isEmpty() && i > ends.peek()) ends.pop();
			Tslv.Record r = l.get(i);
			int end = rs.end(r);
			if (ends.isEmpty() && (r.tag() == 67 || r.tag() == 97) && end > i) top.add(r);
			if (end > i) ends.push(end);
		}
		for (Tslv.Record r : top) rs.removeGroup(r);
		q.segments.get(0).edited = true;
	}

	/** The PromptManager's segments with the GUIDs the Contents changed. */
	static void newGuids(rptkit.core.Report.Part q, java.util.Map<String, String> guids) {
		if (guids.isEmpty()) return;
		for (rptkit.core.Report.Segment g : q.segments) {
			if (g.plain == null) continue;
			String t = new String(g.plain, java.nio.charset.StandardCharsets.ISO_8859_1);
			String u = t;
			for (java.util.Map.Entry<String, String> x : guids.entrySet()) u = u.replace(x.getKey(), x.getValue());
			if (!u.equals(t)) g.plain = u.getBytes(java.nio.charset.StandardCharsets.ISO_8859_1);
		}
	}

	/** ReportParametersStream: a 48 for subdocument n after the last of the 59 group that holds one for the original. */
	static boolean rpsCopy(rptkit.core.Report.Part p, int orig, int n) {
		Tslv.Stream s = p.segments.get(0).records;
		Records rs = new Records(s, "ReportParametersStream");
		// the 59 group that lists the scopes (8 own bytes, its count at [4..5]; the runtime adds the copy there, not to a
		// 12-byte 59 that also holds the original: layout verification case 0066 on CustomerEquipmentCard)
		Tslv.Record group = null, src = null, cur = null;
		for (Tslv.Record r : s.records) {
			if (r.tag() == 59 && r.length() > 0) cur = r;
			if (r.tag() == 48 && r.length() == 20 && Bytes.u16(r.body(), 4) == orig && cur != null && (src == null || (group.length() != 8 && cur.length() == 8))) {
				src = r;
				group = cur;
			}
		}
		if (src == null) return false;
		List<Tslv.Record> g = Records.copy(rs.group(src));
		byte[] b = g.get(0).body();
		Bytes.put16(b, 4, n);
		g.get(0).setBody(b);
		rs.insert(rs.end(group), g);
		byte[] gb = group.body();
		if (gb.length == 8) {
			Bytes.put16(gb, 4, Bytes.u16(gb, 4) + 1);
			group.setBody(gb);
		}
		return true;
	}
}
