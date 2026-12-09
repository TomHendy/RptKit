package rptkit.core.edit;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import rptkit.core.Cfb;
import rptkit.core.Tslv;
import rptkit.core.model.Rec;
import rptkit.core.model.Report;

/**
 * BLOB field objects: a database image field added as a field becomes a picture that shows each record's image
 * (oracle probes bl1..bl9 on fixtures made by the oracle from samples with a table holding a blob field; notes.txt).
 * - The object group is 177 (over 174 over 158), 190 placement, 253, 237, 9 (scale 1000 by 1000 of 1440 twips),
 *   closed by 178. 177 own: str the field ("Emp.Photo"), u8 0 (a database field), u16 its index in the field block's
 *   115 list, u16 1440, u16 1440 (the picture's own size: an inch square), s32 k, u16 1, u16 0, u16 k.
 * - k names the object's placeholder picture, the stream "zlibBLOB kl" beside the scope's Contents: k is one more than
 *   the highest there, from 2. Its content is the runtime's fixed placeholder (a 96 x 96 bitmap; the stored bytes are
 *   the same in every report, its blob streams having no salt).
 * - A field the field block does not list yet gets its 115 (over 114 over 113: str the field's name, u8 14, u16 255,
 *   str "", s32 0x7fffffff; own s32 the table field's id) after the last 115, and the block's 110 counts it (u16 [2]).
 *   The saved data does not hold the new field: it is dropped, with rptkit's warning.
 * - A copy gets its own k and stream; removing the object takes its stream away.
 */
final class BlobParts {
	private BlobParts() {}

	static final String GROUP = ""
			+ "d0b100000070d0ae0000004bd09e00000041000005a0000005a000000000000000000000000750686f746f3100ffffffff11"
			+ "51d16500000000000000010000000000000000000000000100ffffffffffffffff000000000000000a456d702e50686f746f"
			+ "0000000b05a005a000000002000100000002d0be0000000400000000d0fd000000a1d0fc0000002b00010006000100000000"
			+ "000000010000000001000000000000010000000000000000010006000000000000000000010000ffff000000010000ffff00"
			+ "0000010000ffff000000010000ffff000000010000ffff000000010000ffff000000010000ffff000000010000ffff000000"
			+ "010000ffff000000010000ffff000000010000ffff000000010000ffff000000010000ffff000000010000ffffd0ed000000"
			+ "80d0ec000000220000000000000000000000000000ffffffff00000014010000000000000000000000000000010000ffff00"
			+ "0000010000ffff000000010000ffff000000010000ffff000000010000ffff000000010000ffff000000010000ffff000000"
			+ "010000ffff000000010000ffff000000010000ffff000000010000ffffd009000000200000000000000000000003e8000003"
			+ "e80000000000000000000000000000000010b2";

	static final String PLACEHOLDER = ""
			+ "c28b6713fd16e62886de7e0e8b47bbb254cf9e993f7e71f9d677c4417e7563a5dee3ded5d0450a9f27f6c677bb2ba56c7b49"
			+ "f89a19057c6412848eb73d1254f4a845f6983b1ebff3eb84b0bb3dca4950ae4b014e32bbd9e9504c84bbd284949151a2409c"
			+ "f75898ac49f417c3df690a24156a9f502453bb10dd10c1050c47c3f89ca1dfec24d13625aa724a37025b7f9be6533d1291aa";

	/** The new BLOB field object's group for a field reference (its 115 added first when the block lacks it). */
	static List<Tslv.Record> group(Edit e, NewObjects.FieldRef fr) throws EditError {
		Report r = e.scope();
		if (fr.newDbField != null) {
			try {
				addField(e, r, fr.newDbField);
			} catch (IOException x) {
				throw new EditError(e.label() + ": " + x.getMessage());
			}
			e.doc.dropSavedData("Database connectivity is unsupported.");
		}
		List<Tslv.Record> g = NewObjects.group(GROUP);
		int k = newStream(e, null);
		setOwn(g, fr.ref, fr.index, k);
		changed(e);
		return g;
	}

	/**
	 * The runtime numbers a scope's BLOB field objects again at the save, in the order their records come in its Contents,
	 * from 2, and their placeholder streams with them (setP: a second BLOB field put in a page header section that comes
	 * before the report header's in the file takes 2, the first one 3). Called by every edit that adds, copies or
	 * removes one.
	 */
	static void changed(Edit e) {
		@SuppressWarnings("unchecked")
		java.util.Set<String> scopes = (java.util.Set<String>) e.doc.state.computeIfAbsent("blobScopes", k -> new java.util.LinkedHashSet<String>());
		scopes.add(e.scope().storage);
		e.doc.saveHooks.put("blobs", BlobParts::save);
	}

	static void save(Doc doc, List<String> changes, List<String> warnings, List<String> errors) {
		@SuppressWarnings("unchecked")
		java.util.Set<String> scopes = (java.util.Set<String>) doc.state.get("blobScopes");
		if (scopes == null) return;
		List<Report> all = new ArrayList<>();
		all.add(doc.model);
		all.addAll(doc.model.subreports);
		for (Report r : all) {
			if (!scopes.contains(r.storage)) continue;
			try {
				renumber(doc, r);
			} catch (IOException x) {
				errors.add("save: " + x.getMessage());
			}
		}
	}

	static void renumber(Doc doc, Report r) throws IOException {
		Records rs = doc.contents(r);
		rptkit.core.Report codec = doc.src.codec;
		String st = r.storage, prefix = st.isEmpty() ? "" : st + "/";
		List<Tslv.Record> objs = new ArrayList<>();
		for (Tslv.Record x : rs.list()) if (x.tag() == 177) objs.add(x);
		List<byte[]> data = new ArrayList<>();
		boolean same = true;
		for (int i = 0; i < objs.size(); i++) {
			byte[] own = new Layered(objs.get(i)).own(0);
			int q = Bytes.strSize(own, 0);
			int k = own.length >= q + 17 ? Bytes.s32(own, q + 7) : -1;
			Cfb.Entry x = codec.cfb.find(prefix + "zlibBLOB " + k + "l");
			data.add(x != null && x.isStream() ? x.data : NewObjects.hex(PLACEHOLDER));
			same &= k == i + 2;
		}
		Cfb.Entry parent = st.isEmpty() ? codec.cfb.entries.get(0) : codec.cfb.find(st);
		int streams = 0;
		for (Cfb.Entry x : codec.cfb.children(parent)) if (x.isStream() && x.name.startsWith("zlibBLOB ")) streams++;
		if (same && streams == objs.size()) return;
		for (java.util.Iterator<rptkit.core.Report.Part> it = codec.parts.iterator(); it.hasNext();) {
			rptkit.core.Report.Part p = it.next();
			if (p.path().startsWith(prefix + "zlibBLOB ") && p.path().indexOf('/', prefix.length()) < 0) {
				codec.cfb.remove(p.path());
				it.remove();
			}
		}
		for (int i = 0; i < objs.size(); i++) {
			int k = i + 2;
			codec.addPart(codec.cfb.addStream(st, "zlibBLOB " + k + "l", data.get(i)));
			Layered l = new Layered(objs.get(i));
			byte[] own = Bytes.copy(l.own(0));
			int q = Bytes.strSize(own, 0);
			if (own.length < q + 17) continue;
			Bytes.put32(own, q + 7, k);
			Bytes.put16(own, q + 15, k);
			l.setOwn(0, own);
			l.commit();
		}
		doc.src.rescan();
	}

	static void setOwn(List<Tslv.Record> g, String ref, int index, int k) {
		Layered l = new Layered(g.get(0));
		byte[] own = Bytes.cat(Bytes.str(ref), new byte[] {0, (byte) (index >>> 8), (byte) index,
				0x05, (byte) 0xa0, 0x05, (byte) 0xa0, (byte) (k >>> 24), (byte) (k >>> 16), (byte) (k >>> 8), (byte) k, 0, 1, 0, 0,
				(byte) (k >>> 8), (byte) k});
		l.setOwn(0, own);
		l.commit();
	}

	/** Points a copied group at a new placeholder stream (a copy of the source's when it has one). */
	static void copy(Edit e, Report.Obj o, List<Tslv.Record> g) throws EditError {
		Layered l = new Layered(g.get(0));
		byte[] own = Bytes.copy(l.own(0));
		int q = Bytes.strSize(own, 0);
		if (own.length < q + 17) throw new EditError(e.label() + ": the BLOB field object's record is too short");
		byte[] data = streamData(e, Bytes.s32(own, q + 7));
		int k = newStream(e, data);
		Bytes.put32(own, q + 7, k);
		Bytes.put16(own, q + 15, k);
		l.setOwn(0, own);
		l.commit();
		changed(e);
	}

	/** The k of a BLOB field object (or -1). */
	static int number(Report.Obj o) {
		byte[] own = new Layered(o.rec.src).own(0);
		int q = Bytes.strSize(own, 0);
		return own.length >= q + 11 ? Bytes.s32(own, q + 7) : -1;
	}

	/** Takes away the placeholder stream of a BLOB field object being removed. */
	static void drop(Edit e, Report scope, Report.Obj o) {
		int k = number(o);
		if (k < 0) return;
		rptkit.core.Report codec = e.doc.src.codec;
		String path = (scope.storage.isEmpty() ? "" : scope.storage + "/") + "zlibBLOB " + k + "l";
		for (java.util.Iterator<rptkit.core.Report.Part> it = codec.parts.iterator(); it.hasNext();) {
			rptkit.core.Report.Part p = it.next();
			if (p.path().equals(path)) {
				codec.cfb.remove(p.path());
				it.remove();
			}
		}
		e.doc.src.rescan();
		changed(e);
	}

	static byte[] streamData(Edit e, int k) {
		String st = e.scope().storage;
		Cfb.Entry x = e.doc.src.codec.cfb.find((st.isEmpty() ? "" : st + "/") + "zlibBLOB " + k + "l");
		return x != null && x.isStream() ? x.data.clone() : null;
	}

	/** Adds "zlibBLOB kl" (stored bytes as given, or the placeholder) beside the scope's Contents; returns k. */
	static int newStream(Edit e, byte[] stored) throws EditError {
		String st = e.scope().storage;
		rptkit.core.Report codec = e.doc.src.codec;
		Cfb.Entry parent = st.isEmpty() ? codec.cfb.entries.get(0) : codec.cfb.find(st);
		int k = 1;
		for (Cfb.Entry x : codec.cfb.children(parent)) {
			if (!x.isStream() || !x.name.startsWith("zlibBLOB ") || !x.name.endsWith("l")) continue;
			try { k = Math.max(k, Integer.parseInt(x.name.substring(9, x.name.length() - 1).trim())); } catch (NumberFormatException ignore) {}
		}
		k++;
		try {
			codec.addPart(codec.cfb.addStream(st, "zlibBLOB " + k + "l", stored != null ? stored : NewObjects.hex(PLACEHOLDER)));
			e.doc.src.rescan();
		} catch (RuntimeException x) {
			throw new EditError(e.label() + ": " + x.getMessage());
		}
		return k;
	}

	/** Adds a blob field's 115 to the scope's field block, after the last 115, and counts it. */
	static void addField(Edit e, Report r, Report.DbField d) throws IOException, EditError {
		Rec block = r.fieldBlock;
		if (block == null) throw new EditError(e.label() + ": the report has no field block");
		Records rs = e.doc.contents(r);
		Rec last = null;
		for (Rec k : block.kids) if (k.tag == 115) last = k;
		Tslv.Record r113 = NewObjects.rec(113, Bytes.cat(Bytes.str(d.name), new byte[] {14, 0, (byte) 0xff}, Bytes.str(""),
				new byte[] {0x7f, (byte) 0xff, (byte) 0xff, (byte) 0xff}));
		Tslv.Record r114 = NewObjects.rec(114, r113, new byte[0]);
		Tslv.Record r115 = NewObjects.rec(115, r114, new byte[] {(byte) (d.id >>> 24), (byte) (d.id >>> 16), (byte) (d.id >>> 8), (byte) d.id});
		int pos = last != null ? rs.end(last.src) + 1 : rs.indexOf(block.src) + 1;
		List<Tslv.Record> one = new ArrayList<>();
		one.add(r115);
		rs.insert(pos, one);
		Layered fb = new Layered(block.src);
		int lv = fb.level(110);
		if (lv >= 0) {
			byte[] b = Bytes.copy(fb.own(lv));
			Bytes.put16(b, 2, Bytes.u16(b, 2) + 1);
			fb.setOwn(lv, b);
			fb.commit();
		}
	}
}
