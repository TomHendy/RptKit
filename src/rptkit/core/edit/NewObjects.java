package rptkit.core.edit;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import rptkit.core.Inspect;
import rptkit.core.Tslv;
import rptkit.core.model.GroupRecord;
import rptkit.core.model.Rec;
import rptkit.core.model.Report;

/**
 * Making and placing new records: record groups from {@link Templates}, the runtime's plain record form, the field
 * references of field objects, and the bookkeeping a section keeps of its objects (count, height) and a scope of its
 * sections (print-order indexes in lines, boxes and guidelines).
 *
 * Learned from the oracle (the runtime-based RptKit, black box; x/batch*.txt in the work directory):
 * - a new object goes last in its section's list; the section's 140 own [4..7] counts its objects;
 * - the section grows to hold the new object (height = top + height when that is more);
 * - 159 own: str reference, u8 kind, u16 index, s32 0, u16 0, u16 index, u8 kind (special fields: the index is the
 *   place of the code's 120 record in the field block, and the reference the field's display name);
 * - a field heading is a text object (165 own last byte 1) with a 358 record naming the field object; its text is
 *   the field's name (without the table, "@", "?" or "#");
 * - the runtime writes plain records: flag d0 (4-byte length), no schema word; a closing record is flag 10, no length.
 */
final class NewObjects {
	private NewObjects() {}

	/**
	 * A new object's name, as the runtime takes it when it makes the object (after the kind's own checks): it starts
	 * with a letter and holds letters, digits and underscores (oracle probes w4/charts n1, n2: "C-x", "T x", "T.x"
	 * refused, "Café", "C_1", "c" taken; "1C", "_C", "1 x" refused as not starting with a letter).
	 */
	static void checkName(Edit e) throws EditError {
		String n = e.name;
		if (n.isEmpty()) return;
		if (!Character.isLetter(n.codePointAt(0)))
			throw new EditError(e.label() + ": The name of area, section and report object must start with alphabetic character.");
		for (int i = 0; i < n.length(); i = n.offsetByCodePoints(i, 1)) {
			int c = n.codePointAt(i);
			if (!Character.isLetterOrDigit(c) && c != '_')
				throw new EditError(e.label() + ": The characters of area, section and report object name must be alphabetic, numeric, or underscore '_'.");
		}
	}

	static byte[] hex(String s) {
		byte[] b = new byte[s.length() / 2];
		for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
		return b;
	}

	/** A template's records (fresh objects each time). */
	static List<Tslv.Record> group(String hex) {
		Tslv.Stream s = Tslv.parseAll(hex(hex));
		if (s.tail.length != 0) throw new IllegalStateException("template does not frame");
		return new ArrayList<>(s.records);
	}

	/** A record in the runtime's plain form. */
	static Tslv.Record rec(int tag, byte[] body) {
		Tslv.Record r = new Tslv.Record();
		if (tag > 0x3ff) { r.flag = 0xd4; r.ext = tag; r.b1 = 0; }
		else { r.flag = 0xd0 | (tag >> 8 & 3); r.b1 = tag & 0xff; }
		r.stored = body.clone();
		return r;
	}

	/** A record whose body starts with its base record (also in plain form): base's own bytes, then own. */
	static Tslv.Record rec(int tag, Tslv.Record base, byte[] own) {
		return rec(tag, Bytes.cat(base.toBytes(), own));
	}

	/** The closing record of a group opened by tag. */
	static Tslv.Record close(int tag) {
		int t = tag + 1;
		Tslv.Record r = new Tslv.Record();
		if (t > 0x3ff) { r.flag = 0x14; r.ext = t; }
		else { r.flag = 0x10 | (t >> 8 & 3); r.b1 = t & 0xff; }
		r.stored = new byte[0];
		return r;
	}

	static Tslv.Record first(List<Tslv.Record> g, int tag) {
		for (Tslv.Record r : g) if (r.tag() == tag) return r;
		return null;
	}

	/** Sets the 158 base of an object record: width, height (null keeps), name (null keeps). */
	static void base158(Tslv.Record top, Integer w, Integer h, String name) {
		Layered l = new Layered(top);
		byte[] b = l.ownOf(158);
		if (w != null) Bytes.put32(b, 0, w);
		if (h != null) Bytes.put32(b, 4, h);
		if (name != null) b = Bytes.setStr(b, 16, name);
		l.setOwnOf(158, b);
		l.commit();
	}

	static String name158(Tslv.Record top) {
		return Bytes.str(new Layered(top).ownOf(158), 16);
	}

	/** Sets the 190 placement of a group (left, top; null keeps). */
	static void place(List<Tslv.Record> g, Integer left, Integer top) {
		Placement.set(first(g, 190), left, top);
	}

	/**
	 * Readies a template group for a new object: placement 0, 0 (the templates were taken where the probes put them),
	 * and the font family of Times New Roman: 16 (roman) on text objects, and on field objects in reports that have fonts
	 * of their own; 0 on field objects in a report without any (the oracle's blank report, probes ftypes and txd).
	 */
	static void fresh(List<Tslv.Record> g, int family) {
		place(g, 0, 0);
		for (Tslv.Record r : g) {
			if (r.tag() != 8) continue;
			byte[] b = r.body();
			int n = Bytes.strSize(b, 0);
			if ("Times New Roman".equals(Bytes.str(b, 0))) { b[n] = (byte) family; r.setBody(b); }
		}
	}

	// ------------------------------------------------------------------------------------------- guidelines

	/**
	 * Guidelines (264 over 263, in 102) hold guides (271 over 268: u16, s32 position, u16 number of attachments), each
	 * followed by its attachments (274 over 273: u16 section in print order, u16 object's place in the section's list,
	 * ...). When an object goes, its attachments go and the later objects of its section move up one place; when a
	 * section goes, so do the attachments in it (oracle saves rmf, rms).
	 */
	static void objectsGone(Edit e, int section, List<Integer> places) throws IOException {
		Records rs = e.doc.contents(e.scope());
		List<Tslv.Record> l = rs.list();
		Tslv.Record guide = null;
		boolean changed = false;
		for (int i = 0; i < l.size(); i++) {
			Tslv.Record r = l.get(i);
			// a guideline (271 under 264, or 269 under a section's own 266 in designer files) counts its attachments
			if (r.tag() == 271 || r.tag() == 269) { guide = r; continue; }
			if (r.tag() != 274) continue;
			Layered a = new Layered(r);
			int lv = a.level(273);
			if (lv < 0) continue;
			byte[] b = a.own(lv);
			if (b.length < 4 || Bytes.u16(b, 0) != section) continue;
			int k = Bytes.u16(b, 2);
			if (places == null || places.contains(k)) {
				l.remove(i--);
				changed = true;
				if (guide != null) {
					Layered gl = new Layered(guide);
					int g = gl.level(268);
					if (g >= 0) {
						byte[] gb = gl.own(g);
						if (gb.length >= 6) { Bytes.put16(gb, 4, Math.max(0, Bytes.u16(gb, 4) - 1)); gl.setOwn(g, gb); gl.commit(); }
					}
				}
				continue;
			}
			int less = 0;
			for (int p : places) if (p < k) less++;
			if (less > 0) { Bytes.put16(b, 2, k - less); a.setOwn(lv, b); a.commit(); }
		}
		if (changed) rs.changed();
	}

	// ------------------------------------------------------------------------------------------- condition formulas

	/**
	 * A copy gets condition formulas of its own: every set condition formula slot (str "@name", u8 1, u16 index into the
	 * field block's 119 list) in the copied records points to a new 119, a copy of the source's formula under a new
	 * name, put after the last 119 (so no index moves) and counted in 110 own [4..5]. The runtime does the same (oracle
	 * probe cf1: a copy of TitleSerialNo1 adds "-suppressObject-12" at the end of the list and its slot names it);
	 * sharing the source's 119 would make a later edit of one object's formula change the other's.
	 */
	static void ownFormulas(Edit e, Report scope, List<Tslv.Record> g) throws IOException {
		Rec block = scope.fieldBlock;
		if (block == null) return;
		Records rs = e.doc.contents(scope);
		Tslv.Record last = null;
		int count = 0;
		for (Rec k : block.kids) if (k.tag == 119) { last = k.src; count++; }
		if (last == null) return;
		java.util.Set<String> names = new java.util.HashSet<>();
		for (Report.Formula f : scope.formulas) names.add(f.name.toLowerCase(Locale.ROOT));
		int added = 0;
		for (Tslv.Record r : g) {
			if (r.length() == 0) continue;
			Layered l = new Layered(r);
			byte[] own = l.own(0);
			List<Integer> at = slots(own);
			if (at == null) continue;
			boolean changed = false;
			for (int i = at.size() - 1; i >= 0; i--) {
				int q = at.get(i);
				int n = Bytes.strSize(own, q);
				if (Bytes.u8(own, q + n) != 1) continue;
				int idx = Bytes.u16(own, q + n + 1);
				if (idx >= scope.formulas.size()) continue;
				Report.Formula f = scope.formulas.get(idx);
				String ref = Bytes.str(own, q);
				if (!ref.equalsIgnoreCase("@" + f.name)) continue;
				String hook = hook(r.tag(), i);
				if (hook == null) {
					java.util.regex.Matcher m = java.util.regex.Pattern.compile("-(.+)-\\d+").matcher(f.name);
					hook = (m.matches() ? m.group(1) : f.name).replaceAll("[^A-Za-z]", "");
				}
				int k = count + added;
				while (names.contains(("-" + hook + "-" + k).toLowerCase(Locale.ROOT))) k++;
				String name = "-" + hook + "-" + k;
				names.add(name.toLowerCase(Locale.ROOT));
				List<Tslv.Record> fg = Records.copy(rs.group(f.rec.src));
				Layered fl = new Layered(fg.get(0));
				int l113 = fl.level(113);
				if (l113 < 0) continue;
				fl.setOwn(l113, Bytes.setStr(fl.own(l113), 0, name));
				// the runtime compiles the copy: option byte [7] (the last 20 bytes of 118's own) says it gives the type
				// its slot needs (a designer-written formula may have 0 there; SalesOpportunity Text copy)
				ConditionHandlers.Slot sl = slot(r.tag(), i);
				int l118 = fl.level(118);
				if (sl != null && sl.type >= 0 && l118 >= 0) {
					byte[] o118 = Bytes.copy(fl.own(l118));
					if (o118.length >= 20) {
						boolean ok = ConditionHandlers.check(scope, f.text, f.basic, sl.type).typeOk;
						o118[o118.length - 20 + 7] = (byte) (ok ? 1 : 0);
						fl.setOwn(l118, o118);
					}
				}
				fl.commit();
				int pos = rs.end(last) + 1;
				rs.insert(pos, fg);
				last = fg.get(0);
				int newIndex = count + added;
				added++;
				own = Bytes.splice(own, q, n + 3, Bytes.cat(Bytes.str("@" + name), new byte[] {1, (byte) (newIndex >> 8), (byte) newIndex}));
				changed = true;
			}
			if (changed) {
				l.setOwn(0, own);
				l.commit();
			}
		}
		if (added > 0) {
			Layered fb = new Layered(block.src);
			int lv = fb.level(110);
			if (lv >= 0) {
				byte[] b = Bytes.copy(fb.own(lv));
				Bytes.put16(b, 4, Bytes.u16(b, 4) + added);
				fb.setOwn(lv, b);
				fb.commit();
			}
		}
	}

	/**
	 * The runtime's name for the formula of a slot (record tag, slot index): the hook names of {@link ConditionHandlers}'
	 * tables (a designer file may name them otherwise, "-Object_Visibility-3"; the runtime's copy is "-suppressObject-n").
	 */
	static String hook(int tag, int slot) {
		ConditionHandlers.Slot s = slot(tag, slot);
		return s == null ? null : s.hook;
	}

	/** The condition formula slot at a record's place, from {@link ConditionHandlers}' tables, or null. */
	static ConditionHandlers.Slot slot(int tag, int slot) {
		for (java.util.Map<String, ConditionHandlers.Slot> t : java.util.Arrays.asList(ConditionHandlers.OBJECT, ConditionHandlers.BORDER,
				ConditionHandlers.FONT, ConditionHandlers.COMMON, ConditionHandlers.SECTION))
			for (ConditionHandlers.Slot s : t.values()) if (s.record == tag && s.index == slot && s.hook != null) return s;
		return null;
	}

	/**
	 * The offsets of the condition formula slots when a record's own bytes are wholly slots (str, u8 0 or 1, u16), else
	 * null.
	 */
	static List<Integer> slots(byte[] own) {
		List<Integer> out = new ArrayList<>();
		int q = 0;
		while (q < own.length) {
			if (q + 4 > own.length) return null;
			int n = Bytes.s32(own, q);
			if (n < 1 || q + 4 + n + 3 > own.length || own[q + 4 + n - 1] != 0) return null;
			int flag = own[q + 4 + n] & 0xff;
			if (flag > 1) return null;
			out.add(q);
			q += 4 + n + 3;
		}
		return out.isEmpty() ? null : out;
	}

	// ------------------------------------------------------------------------------------------- removing objects

	/**
	 * Removes objects of a scope (any sections): per section from its last object to its first, so the places the
	 * guideline attachments name stay right while they go (an attachment names its object's place in its section's
	 * list, oracle saves rmf and the iPayment heading case); the section's count goes down; a picture's embedded image
	 * (the "Embedding <n>" storage its 189 record numbers) goes with it (oracle probe pp1).
	 */
	static void removeObjects(Edit e, List<Report.Obj> objs) throws IOException {
		Records rs = e.doc.contents(e.scope());
		java.util.Map<Report.Section, List<Report.Obj>> by = new java.util.LinkedHashMap<>();
		for (Report.Obj o : objs) by.computeIfAbsent(o.section, k -> new ArrayList<>()).add(o);
		List<Tslv.Record> gone = new ArrayList<>();
		for (java.util.Map.Entry<Report.Section, List<Report.Obj>> x : by.entrySet()) {
			Report.Section sec = x.getKey();
			List<Report.Obj> l = new ArrayList<>(x.getValue());
			l.sort((a, b) -> sec.objects.indexOf(b) - sec.objects.indexOf(a));
			for (Report.Obj o : l) {
				objectsGone(e, sec.globalIndex, java.util.Collections.singletonList(sec.objects.indexOf(o)));
				gone.addAll(rs.group(o.rec.src));
				rs.removeGroup(o.rec.src);
				int[] hc = heightCount(sec.rec.src);
				setHeightCount(sec.rec.src, null, Math.max(0, hc[1] - 1));
				removeEmbedding(e, o);
				SubreportParts.drop(e, o);
			}
		}
		dropFormulas(e, e.scope(), gone);
	}

	/**
	 * The condition formulas that removed records named and nothing else names any more go too, as the runtime's do
	 * (oracle probe r1: removing CEC Text10 takes its "Object_Visibility" 119 out of the field block, the count in 110
	 * own [4..5] goes down, and the later formulas' indexes move down one wherever they are named). User formulas stay.
	 */
	static void dropFormulas(Edit e, Report scope, List<Tslv.Record> removed) throws IOException {
		java.util.Set<Tslv.Record> cands = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
		for (Tslv.Record r : removed) {
			for (byte[] own : Refs.levels(r)) {
				for (int[] at : Refs.names(own)) {
					String n = Refs.text(own, at[0], at[1]);
					if (!n.startsWith("@")) continue;
					int q = at[0] + 4 + at[1];
					if (q + 3 > own.length || (own[q] & 0xff) != 1) continue;
					int idx = Bytes.u16(own, q + 1);
					if (idx >= scope.formulas.size()) continue;
					Report.Formula f = scope.formulas.get(idx);
					if (f.kind != 0 && f.rec != null && ("@" + f.name).equals(n)) cands.add(f.rec.src);
				}
			}
		}
		if (cands.isEmpty()) return;
		Records rs = e.doc.contents(scope);
		try {
			e.doc.reload();
		} catch (IOException x) {
			throw new IOException("the edited report no longer reads (" + x.getMessage() + ")");
		}
		boolean any = false;
		while (true) {
			Report sc = e.doc.scope(scope == null || scope.storage.isEmpty() ? null : scope.name);
			if (sc == null) return;
			if (any && cands.isEmpty()) { userFirst(e, sc); return; }
			Report.Formula drop = null;
			for (int i = sc.formulas.size() - 1; i >= 0 && drop == null; i--) {
				Report.Formula f = sc.formulas.get(i);
				if (f.rec == null || !cands.contains(f.rec.src)) continue;
				cands.remove(f.rec.src);
				if (!named(e, sc, f, i)) drop = f;
			}
			if (drop == null) {
				if (any) userFirst(e, sc);
				return;
			}
			any = true;
			int idx = sc.formulas.indexOf(drop);
			java.util.Map<String, int[]> moves = new java.util.HashMap<>();
			for (int i = idx + 1; i < sc.formulas.size(); i++) moves.put("@" + sc.formulas.get(i).name + "\0" + i, new int[] {i, i - 1});
			rs.removeGroup(drop.rec.src);
			Refs.each(Refs.streams(e.doc, sc), (tag, own) -> Refs.renumber(own, moves, 1, tag));
			Layered fb = new Layered(sc.fieldBlock.src);
			int lv = fb.level(110);
			if (lv >= 0) {
				byte[] b = Bytes.copy(fb.own(lv));
				Bytes.put16(b, 4, Math.max(0, Bytes.u16(b, 4) - 1));
				fb.setOwn(lv, b);
				fb.commit();
			}
			e.doc.reload();
		}
	}

	/**
	 * The runtime's save writes the user formulas first and the condition formulas (kind 6) after them, each in their
	 * order (seen in every no-op save of a designer file: CEC "...06000...666" becomes "...0000...6666"). When a removal
	 * renumbers the formulas anyway, the engine writes that order too, so the indexes are the runtime's. Not done when
	 * the list has other hidden kinds (B1Budget_M: the runtime's order of those is not known).
	 */
	static void userFirst(Edit e, Report sc) throws IOException {
		List<Report.Formula> fs = sc.formulas;
		List<Report.Formula> order = new ArrayList<>();
		for (Report.Formula f : fs) if (f.kind == 0) order.add(f);
		for (Report.Formula f : fs) {
			if (f.kind == 0) continue;
			if (f.kind != 6 || f.rec == null) return;
			order.add(f);
		}
		if (order.equals(fs)) return;
		Records rs = e.doc.contents(sc);
		java.util.Map<String, int[]> moves = new java.util.HashMap<>();
		for (int i = 0; i < fs.size(); i++) {
			int to = order.indexOf(fs.get(i));
			if (to != i) moves.put("@" + fs.get(i).name + "\0" + i, new int[] {i, to});
		}
		// the hidden formulas' groups go after the last user formula's
		Tslv.Record lastUser = null;
		for (Report.Formula f : fs) if (f.kind == 0) lastUser = f.rec.src;
		if (lastUser == null) return;
		List<Tslv.Record> moved = new ArrayList<>();
		for (Report.Formula f : fs) {
			if (f.kind == 0) continue;
			moved.addAll(rs.group(f.rec.src));
			rs.removeGroup(f.rec.src);
		}
		rs.insert(rs.end(lastUser) + 1, moved);
		Refs.each(Refs.streams(e.doc, sc), (tag, own) -> Refs.renumber(own, moves, 1, tag));
		e.doc.reload();
	}

	/** True when a record of the scope other than the formula's own names it (its name, kind 1 and its index). */
	static boolean named(Edit e, Report sc, Report.Formula f, int idx) throws IOException {
		Records rs = e.doc.contents(sc);
		java.util.Set<Tslv.Record> own = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
		own.addAll(rs.group(f.rec.src));
		for (Tslv.Stream st : Refs.streams(e.doc, sc))
			for (Tslv.Record r : st.records) if (!own.contains(r) && r.length() > 0 && Refs.refers(r, "@" + f.name, 1, idx)) return true;
		return false;
	}

	/** A picture's embedded image: the storage "Embedding <n>" beside its Contents. */
	static void removeEmbedding(Edit e, Report.Obj o) {
		if (o.tag == 175 || o.tag == 386) EmbeddingOrder.changed(e);
		if (o.tag == 177) { BlobParts.drop(e, e.scope(), o); return; }
		if (o.tag == 386) { FlashParts.drop(e, e.scope(), o); return; }
		if (o.tag != 175 || o.embedding < 0) return;
		String st = e.scope().storage;
		String path = (st.isEmpty() ? "" : st + "/") + "Embedding " + o.embedding;
		rptkit.core.Report codec = e.doc.src.codec;
		if (codec.cfb.find(path) == null) return;
		codec.cfb.remove(path);
		codec.parts.removeIf(p -> p.path().startsWith(path + "/"));
	}

	/** True when a picture can be removed here: one with an embedded image, in a scope without per-record pictures. */
	static boolean removablePicture(Edit e, Report.Obj o) {
		if (o.tag != 175 || o.embedding < 0) return false;
		String st = e.scope().storage;
		for (rptkit.core.Report.Part p : e.doc.src.codec.parts)
			if (p.storage().equals(st) && (p.base().equals("DynamicGraphicIndexStream") || p.base().equals("DynamicGraphicValueStream"))) return false;
		return true;
	}

	// ------------------------------------------------------------------------------------------- sections

	/** The 140 base of a section record: [0] s32 height, [4] s32 object count, [8] str name. */
	static int[] heightCount(Tslv.Record sec) {
		byte[] b = new Layered(sec).ownOf(140);
		return new int[] {Bytes.s32(b, 0), Bytes.s32(b, 4)};
	}

	static void setHeightCount(Tslv.Record sec, Integer height, Integer count) {
		Layered l = new Layered(sec);
		byte[] b = l.ownOf(140);
		if (height != null) Bytes.put32(b, 0, height);
		if (count != null) Bytes.put32(b, 4, count);
		l.setOwnOf(140, b);
		l.commit();
	}

	/**
	 * Where a section's next object goes: after its last object, before what designer files keep after the objects
	 * (a 266 guideline group; the runtime's reader refuses an object after it: "Unexpected report object type found").
	 */
	static int objectsEnd(Records rs, Tslv.Record section) {
		int end = rs.end(section);
		int i = rs.indexOf(section) + 1;
		while (i < end) {
			Tslv.Record r = rs.list().get(i);
			if (r.tag() == 264 || r.tag() == 266) return i;
			i = rs.end(r) + 1;
		}
		return end;
	}

	/** Puts an object group last in a section and counts it. */
	static void insertObject(Edit e, Report.Section s, List<Tslv.Record> g) throws IOException {
		Records rs = e.doc.contents(e.scope());
		rs.insert(objectsEnd(rs, s.rec.src), g);
		int[] hc = heightCount(s.rec.src);
		setHeightCount(s.rec.src, null, hc[1] + 1);
	}

	/** Grows a section to hold an object (the runtime's add does; probes e2, ftypes). */
	static void fit(Edit e, String objectName) throws EditError {
		reload(e);
		Report.Obj o = Parts.object(e.scope(), objectName);
		if (o == null) return;
		int need = o.top + Math.max(0, o.height) + borderMargin(o, o.bottomLine, o.dropShadow);
		if (o.tag == 170 || o.tag == 172) need = Math.max(o.top, sameSection(o) ? o.bottom : o.top);
		// a horizontal line's thickness lies below it (oracle probes hd, hi: Top = Bottom 30 grows the section to 30 + thickness)
		if (o.tag == 170 && sameSection(o) && o.top == o.bottom) need = o.bottom + Math.max(0, o.lineThickness);
		int[] hc = heightCount(o.section.rec.src);
		if (need > hc[0]) setHeightCount(o.section.rec.src, need, null);
		// a line or box that ends in another section: that section grows to hold its bottom (probes pe2, s5)
		if ((o.tag == 170 || o.tag == 172) && !sameSection(o)) {
			for (Report.Section t : e.scope().sections()) {
				if (!t.name.equals(o.endSectionName)) continue;
				int[] th = heightCount(t.rec.src);
				if (o.bottom > th[0]) setHeightCount(t.rec.src, o.bottom, null);
			}
		}
		reload(e);
	}

	/**
	 * The room a border side takes outside a text or field object: 40 twips for a single, dashed or dotted line, 80 for
	 * a double one; a drop shadow adds 60 to the bottom's room, or takes 80 with no line there (oracle probes ha..ld and
	 * the held-out border cases: a single bottom line with a shadow takes 100).
	 */
	static int borderMargin(int style, boolean shadow) {
		int m = style == 0 ? 0 : style == 2 ? 80 : 40;
		return shadow ? 60 + Math.max(20, m) : m;
	}

	/**
	 * As above for an object of any kind: a picture or BLOB field takes 20 twips for a line and 60 for a double one, and
	 * a drop shadow adds 60 (FORMAT.txt, BorderMargins; oracle border cases: a picture at its section's bottom given a
	 * double bottom line moves up 60, a dotted line and a shadow 80, a shadow alone 60).
	 */
	static int borderMargin(Report.Obj o, int style, boolean shadow) {
		if (o.tag != 175 && o.tag != 177) return borderMargin(style, shadow);
		int m = style == 0 ? 0 : style == 2 ? 60 : 20;
		return shadow ? m + 60 : m;
	}

	static boolean sameSection(Report.Obj o) {
		return o.endSectionName == null || o.section == null || o.endSectionName.equals(o.section.name);
	}

	static void reload(Edit e) throws EditError {
		try {
			e.doc.reload();
		} catch (IOException x) {
			throw new EditError(e.label() + ": the edited report no longer reads (" + x.getMessage() + ")");
		}
	}

	/**
	 * Shifts the print-order section indexes of a scope by delta for every index >= from: a line's or box's end
	 * section (169 own [0..1]) and a guideline's section (273 own [0..1], in 274 records under 264/271).
	 */
	static void shiftSectionIndexes(Edit e, int from, int delta) throws IOException {
		SectionAddHandlers.remapGrids(e, g -> g >= from ? g + delta : g);
		Records rs = e.doc.contents(e.scope());
		for (Tslv.Record r : rs.list()) {
			int t = r.tag();
			if (t != 170 && t != 172 && t != 274) continue;
			Layered l = new Layered(r);
			int lv = l.level(t == 274 ? 273 : 169);
			if (lv < 0) continue;
			byte[] b = l.own(lv);
			if (b.length < 2) continue;
			int v = Bytes.u16(b, 0);
			if (v >= from) {
				Bytes.put16(b, 0, v + delta);
				l.setOwn(lv, b);
				l.commit();
			}
		}
	}

	// ------------------------------------------------------------------------------------------- fields

	/** A field reference as a field object stores it. */
	static final class FieldRef {
		String ref, heading; // stored reference; a heading's text
		int kind, index, valueType, specialCode = -1, group = -1; // group: a group name field's group, from 0
		boolean needsRecord; // a special field whose 120 record the block lacks
		Report.DbField newDbField; // a database field the field block lacks (table field)

		byte[] own() {
			return Bytes.cat(Bytes.str(ref), new byte[] {(byte) kind, (byte) (index >> 8), (byte) index, 0, 0, 0, 0, 0, 0,
					(byte) (index >> 8), (byte) index, (byte) kind});
		}
	}

	/** Display names of special fields, by code (oracle probe "spec"); FileName (14) cannot be added. */
	static final String[] SPECIAL_DISPLAY = {"Print Date", "Print Time", "Modification Date", "Modification Time", "Data Date",
			"Data Time", "Record Number", "Page Number", "Group Number", "Total Page Count", "Report Title", "Report Comments",
			"Record Selection Formula", "Group Selection Formula", null, "File Author", "File Creation Date", "Page N of M"};

	/** The value types of the special fields 0..17 (the blank report's 120 records). */
	static final int[] SPECIAL_TYPES = {9, 10, 9, 10, 9, 10, 5, 5, 5, 5, 11, 11, 11, 11, 11, 11, 9, 11};

	static final String[] SPECIAL_NAMES = {"PrintDate", "PrintTime", "ModificationDate", "ModificationTime", "DataDate", "DataTime",
			"RecordNumber", "PageNumber", "GroupNumber", "TotalPageCount", "ReportTitle", "ReportComments", "RecordSelection",
			"GroupSelection", "FileName", "FileAuthor", "FileCreationDate", "PageNofM"};

	/** Resolves a field in formula form against a scope; null when there is none. Errors for what is not possible yet. */
	/** Set while a feature that can add a database field the report does not use yet resolves its field. */
	static final ThreadLocal<Boolean> ALLOW_NEW = ThreadLocal.withInitial(() -> false);

	/** As {@link #field}, where a database field of the report's tables that the field block lacks is taken (newDbField). */
	static FieldRef fieldOrNew(Edit e, Report r, String f) throws EditError {
		ALLOW_NEW.set(true);
		try {
			return field(e, r, f);
		} finally {
			ALLOW_NEW.set(false);
		}
	}

	/**
	 * Adds a database field to the field block, as the runtime does when a summary or running total first uses it (oracle
	 * nosort1: a 115 after the last one, 113 own str name, u8 type, u16 length in characters (a string's bytes / 2, at most
	 * 255; else its bytes), str "", s32 bytes; 114 own empty; 115 own s32 the table field's id; 110 own [2..3] counts the
	 * 115s). Its index is the count of 115s before it. dropSaved: a summary's save works its totals out again, which needs
	 * the database: the saved data goes ("Database connectivity is unsupported.", oracle newdb nd04, nd07); a running
	 * total's does not (the runtime keeps the saved data: nd05, nd08).
	 */
	static void addDbField(Edit e, Report r, FieldRef x, boolean dropSaved) throws EditError {
		if (x == null || x.newDbField == null) return;
		Report.DbField d = x.newDbField;
		try {
			Records rs = e.doc.contents(r);
			Rec fb = r.fieldBlock;
			if (fb == null) throw new EditError("the report has no field block");
			// a table's decimal field (type 16, 16 bytes) is listed as a number (type 6, 8 bytes; newfield case 0007)
			int vt = d.valueType == 16 ? 6 : d.valueType;
			// the field list keeps a date's, time's and date-time's own size, not the table's (oracle: a date-time field is 8 and 8)
			int bytes = d.valueType == 16 ? 8 : vt == 9 || vt == 10 || vt == 15 ? SummaryHandlers.lengthOf(vt)[1] : d.length;
			int chars = vt == 11 || vt == 13 ? Math.min(255, bytes / 2) : bytes;
			if (d.valueType == 16) x.valueType = 6;
			byte[] own113 = Bytes.cat(Bytes.str(d.name), new byte[] {(byte) vt, (byte) (chars >> 8), (byte) chars}, Bytes.str(""),
					new byte[] {(byte) (bytes >> 24), (byte) (bytes >> 16), (byte) (bytes >> 8), (byte) bytes});
			byte[] own115 = new byte[] {(byte) (d.id >> 24), (byte) (d.id >> 16), (byte) (d.id >> 8), (byte) d.id};
			int at = -1;
			for (Rec k : fb.kids) {
				if (k.tag != 115) continue;
				at = rs.end(k.src);
				// the runtime that saved the others writes the id with 6 zero bytes after it
				if (k.body.length - k.own > own115.length) own115 = Arrays.copyOf(own115, k.body.length - k.own);
			}
			Tslv.Record r115 = rec(115, rec(114, rec(113, own113), new byte[0]), own115);
			if (at < 0) at = rs.indexOf(fb.src);
			rs.insert(at + 1, java.util.Collections.singletonList(r115));
			Layered l = new Layered(fb.src);
			byte[] own = l.ownOf(110);
			Bytes.put16(own, 2, Bytes.u16(own, 2) + 1);
			l.setOwnOf(110, own);
			l.commit();
			x.index = r.dbFields.size();
			x.newDbField = null;
			if (dropSaved && e.doc.hasSavedData()) e.doc.dropSavedData("Database connectivity is unsupported.");
			FormulaHandlers.reload(e);
		} catch (java.io.IOException err) {
			throw new EditError(err.getMessage());
		}
	}

	static FieldRef field(Edit e, Report r, String f) throws EditError {
		String t = f.trim();
		FieldRef x = new FieldRef();
		for (int c = 0; c < SPECIAL_NAMES.length; c++) {
			if (!t.equalsIgnoreCase(SPECIAL_NAMES[c])) continue;
			if (c == 14) throw new EditError("The name of special field must be one of the pre-determined values.");
			x.kind = 3;
			x.specialCode = c;
			x.ref = SPECIAL_DISPLAY[c];
			x.heading = SPECIAL_DISPLAY[c];
			x.valueType = SPECIAL_TYPES[c];
			x.index = -1;
			for (int i = 0; i < r.specials.size(); i++) if (r.specials.get(i).code == c) { x.index = i; x.valueType = r.specials.get(i).valueType; break; }
			if (x.index < 0) { x.index = r.specials.size(); x.needsRecord = true; }
			return x;
		}
		if (t.startsWith("{") && t.endsWith("}") && t.length() > 2) {
			String in = t.substring(1, t.length() - 1);
			char p = in.charAt(0);
			String n = in.substring(1);
			if (p == '@') {
				for (Report.Formula fo : r.formulas) {
					if (fo.kind == 0 && fo.name.equalsIgnoreCase(n)) {
						x.kind = 1; x.index = fo.index; x.ref = "@" + fo.name; x.heading = fo.name; x.valueType = fo.valueType;
						return x;
					}
				}
				return null;
			}
			if (p == '?') {
				for (int i = 0; i < r.parameters.size(); i++) {
					Report.Parameter pa = r.parameters.get(i);
					if (pa.name.equalsIgnoreCase(n)) {
						x.kind = 5; x.index = i; x.ref = "?" + pa.name; x.heading = pa.name; x.valueType = pa.valueType;
						return x;
					}
				}
				return null;
			}
			if (p == '#') {
				for (int i = 0; i < r.runningTotals.size(); i++) {
					Report.RunningTotal rt = r.runningTotals.get(i);
					if (rt.name.equalsIgnoreCase(n)) {
						x.kind = 9; x.index = i; x.ref = "#" + rt.name; x.heading = rt.name; x.valueType = rt.valueType;
						return x;
					}
				}
				return null;
			}
			if (p == '%') {
				// a SQL Expression: kind 10, its place among the 129s (oracle sq03)
				for (int i = 0; i < r.sqlExpressions.size(); i++) {
					Report.SqlExpression q = r.sqlExpressions.get(i);
					if (q.name.equalsIgnoreCase(n)) {
						x.kind = 10; x.index = i; x.ref = "%" + q.name; x.heading = q.name; x.valueType = q.valueType;
						return x;
					}
				}
				return null;
			}
			int dot = in.lastIndexOf('.');
			if (dot > 0) {
				String tb = in.substring(0, dot), fn = in.substring(dot + 1);
				// the field block's 115 names only the field; its id is the table field's (QESession)
				for (int i = 0; i < r.dbFields.size(); i++) {
					Report.DbField d = r.dbFields.get(i);
					if (!d.name.equalsIgnoreCase(fn)) continue;
					for (Report.Table tab : r.tables) {
						if (!tb.equalsIgnoreCase(tab.alias)) continue;
						for (Report.DbField tf : tab.fields) {
							if (tf.id != d.id) continue;
							x.kind = 0; x.index = i; x.ref = tab.alias + "." + d.name; x.heading = d.name; x.valueType = d.valueType;
							return x;
						}
					}
				}
				for (Report.Table tab : r.tables) {
					if (!tb.equalsIgnoreCase(tab.alias)) continue;
					for (Report.DbField d : tab.fields) {
						if (!d.name.equalsIgnoreCase(fn)) continue;
						// a feature that can add a database field (fieldOrNew), or a BLOB field object (BlobParts adds its 115)
						if (!ALLOW_NEW.get() && d.valueType != 14)
							throw new EditError("a database field the report does not use yet ({" + tab.alias + "." + d.name + "}) is not possible in RptKit (use the Crystal Reports designer)");
						// the caller adds it to the field block (addDbField, or BlobParts for a BLOB field object) before it writes the reference
						x.kind = 0; x.index = r.dbFields.size(); x.ref = tab.alias + "." + d.name; x.heading = d.name; x.valueType = d.valueType;
						x.newDbField = d;
						return x;
					}
				}
			}
			return null;
		}
		// a summary, as the outline lists it
		String norm = squash(t);
		for (int i = 0; i < r.summaries.size(); i++) {
			Report.Summary s = r.summaries.get(i);
			if (squash(rptkit.core.LogicInspect.summaryText(r, s)).equalsIgnoreCase(norm)) {
				// the runtime names the field "<operation> of <field>" (probe sumf: "Sum of @Line_Debit"); the 113 name is empty
				String nm = SummaryHandlers.labelOf(s);
				x.kind = 2; x.index = i; x.ref = nm; x.heading = nm; x.valueType = s.valueType;
				return x;
			}
		}
		if (t.matches("(?i)(sum|average|maximum|minimum|count|distinctcount|median|mode|nthlargest|nthsmallest|nthmostfrequent|pthpercentile|standarddeviation|popstandarddeviation|variance|popvariance|correlation|covariance|weightedaverage)\\s*\\(.*"))
			throw new EditError("a field for a summary the report does not have is not possible in RptKit (use the Crystal Reports designer)");
		if (t.regionMatches(true, 0, "GroupName", 0, 9)) return groupName(e, r, t);
		return null;
	}

	/**
	 * A group name field goes in its group's header or footer, with the runtime's errors elsewhere (probes b1..b7 and the
	 * newfield cases: a detail section gives the runtime's own "Index n out of bounds for length n", n the count of
	 * groups; any other section the message below).
	 */
	static void groupNamePlace(Edit e, Report r, Report.Section s, int group) throws EditError {
		Report.Area a = s == null ? null : s.area;
		if (a != null && (a.kind.equals("GroupHeader") || a.kind.equals("GroupFooter")) && a.groupNumber == group + 1) return;
		if (a != null && a.kind.equals("Detail"))
			throw new EditError(e.label() + ": Index " + r.groups.size() + " out of bounds for length " + r.groups.size());
		throw new EditError(e.label() + ": GroupName field object can only be added or moved to sections in the associated group header or group footer.");
	}

	static final String[] DATE_CONDITIONS = {"daily", "weekly", "biweekly", "semimonthly", "monthly", "quarterly",
			"semiannually", "annually", "by second", "by minute", "by hour", "by AMPM"};

	/**
	 * A group name field, "GroupName ({field})" (or "GroupName ({field}, \"monthly\")" for a date group), as the outline
	 * names it: a reference of kind 4 to the group's name record (121) in the field block, named as that record is
	 * ("Group #1 Name"), its index the record's place among the 121s (oracle g1: 2_cities, a table field; g2: a formula
	 * in a subreport). Its type is the group field's. A group with no name record needs the runtime.
	 */
	static FieldRef groupName(Edit e, Report r, String t) throws EditError {
		// "GroupName" as written (oracle gn4: "groupname (...)" is no field); the rest without regard to case or spaces
		// (gn3, gn5, gn6, gn8)
		if (!t.trim().startsWith("GroupName")) return null;
		String want = squash(t);
		// the form without a condition names the first group on the field, whatever its condition (gn9, gn7)
		for (int pass = 0; pass < 2; pass++) {
			for (int gi = 0; gi < r.groups.size(); gi++) {
				Report.Group grp = r.groups.get(gi);
				if (grp.field == null) continue;
				String f = grp.field.startsWith("{") ? grp.field : "{" + grp.field + "}";
				FieldRef of = field(e, r, f);
				int vt = of == null ? 11 : of.valueType;
				// a date or date-time group always names its condition: "daily" is condition 0 (gdR, gn1)
				boolean dated = grp.conditionKind != 0 || vt == 9 || vt == 15;
				String cond = pass == 0 && dated && grp.dateCondition >= 0 && grp.dateCondition < DATE_CONDITIONS.length
						? ", \"" + DATE_CONDITIONS[grp.dateCondition] + "\"" : "";
				String ds = "GroupName (" + f + cond + ")";
				if (!squash(ds).equals(want)) continue;
				for (int i = 0; i < r.groupNames.size(); i++) {
					Report.GroupNameField g = r.groupNames.get(i);
					if (g.group != gi || g.name == null || g.name.isEmpty()) continue;
					return groupNameRef(g.name, i, vt, gi);
				}
				// a name record the runtime wrote has no name of its own: the group's 229 names it (oracle: a group name
				// field on a group added by the runtime)
				GroupRecord.Slot named = grp.record == null ? null : grp.record.groupNameField;
				if (named != null && !named.empty() && named.index >= 0 && named.index < r.groupNames.size() && r.groupNames.get(named.index).group == gi)
					return groupNameRef(named.name, named.index, vt, gi);
				throw new EditError("a group name field for a group that has no group name record (" + ds + ") is not possible in RptKit (use the Crystal Reports designer)");
			}
		}
		return null;
	}

	static FieldRef groupNameRef(String name, int index, int valueType, int group) {
		FieldRef x = new FieldRef();
		x.kind = 4; x.index = index; x.ref = name; x.heading = name; x.valueType = valueType;
		x.group = group;
		return x;
	}

	static final String[] SUMMARY_OPS = {"Sum", "Average", "Sample Variance", "Sample Standard Deviation", "Maximum", "Minimum",
			"Count", "Population Variance", "Population Standard Deviation", "Distinct Count"};

	static String summaryOp(int op) { return op >= 0 && op < SUMMARY_OPS.length ? SUMMARY_OPS[op] : "Summary"; }

	static String squash(String s) { return s.replaceAll("\\s+", "").toLowerCase(Locale.ROOT); }

	/** The field template for a value type (113 numbering). */
	static String fieldTemplate(int vt) {
		switch (vt) {
		case 0: case 1: case 2: case 3: case 4: case 5: return Templates.FIELD_INT;
		case 6: case 16: return Templates.FIELD_NUMBER;
		case 7: return Templates.FIELD_CURRENCY;
		case 8: return Templates.FIELD_BOOLEAN;
		case 9: return Templates.FIELD_DATE;
		case 10: return Templates.FIELD_TIME;
		case 15: return Templates.FIELD_DATETIME;
		default: return Templates.FIELD_STRING;
		}
	}

	/**
	 * Adds the 120 record of a special field code to the field block (after the last 120) and counts it in the 110 own
	 * [6..7]. The 113 base: str "", u8 value type, u16 length in characters, str "", s32 length in bytes (the blank
	 * report's).
	 */
	static void addSpecialRecord(Edit e, int code) throws IOException {
		Report r = e.scope();
		Rec fb = r.fieldBlock;
		Records rs = e.doc.contents(r);
		int vt = SPECIAL_TYPES[code];
		byte[] b113 = vt == 11 ? hex("00000001000b00ff00000001000001fffe") : hex(vt == 5 ? "0000000100050004000000010000000004"
				: vt == 9 ? "0000000100090004000000010000000004" : "00000001000a0004000000010000000004");
		Tslv.Record r120 = rec(120, rec(113, b113), new byte[] {(byte) code});
		int at = -1;
		for (Rec k : fb.kids) if (k.tag == 120) at = rs.indexOf(k.src);
		if (at < 0) {
			for (Rec k : fb.kids) if (k.tag == 119 || k.tag == 115) at = rs.end(k.src);
		}
		if (at < 0) at = rs.indexOf(fb.src);
		rs.insert(at + 1, java.util.Collections.singletonList(r120));
		Layered l = new Layered(fb.src);
		byte[] own = l.ownOf(110);
		Bytes.put16(own, 6, Bytes.u16(own, 6) + 1);
		l.setOwnOf(110, own);
		l.commit();
	}
}
