package rptkit.core.edit;

import java.util.ArrayList;
import java.util.List;
import rptkit.core.Tslv;
import rptkit.core.model.Rec;
import rptkit.core.model.Report;

/**
 * A text object's words: "Text" (all of it as plain lines), "Paragraphs[i].ParagraphElements[j].Text", a paragraph's
 * Alignment and IndentAndSpacingFormat, and the FontColor of a paragraph or element.
 *
 * Records (FORMAT.txt section 6): the text object 165 holds one 192 group per paragraph; 192 own (23 bytes): s32 left,
 * right and first-line indent, u8 alignment, s32, u8 line spacing type, s32 line spacing, u8 reading order. In it,
 * 194 text runs (str text, s32 character spacing, u8) and 196 field elements, each with a 257 font colour group
 * holding an 8 font. 165 own [8..9] is the number of paragraphs (probe: a two-line Text made it 2).
 */
public final class TextHandlers {
	private TextHandlers() {}

	static final String[] SPACING = Val.type(new String[] {"Multiple", "Exact"}, "LineSpacingType");

	public static void register(Registry r) {
		r.objectProp(new TextProp());
	}

	static boolean isText(Report.Obj o) { return o.tag == 165 || o.tag == 167; }

	static final class TextProp implements Registry.ObjectProp {
		@Override public boolean claims(Report.Obj o, Path p) {
			if (!isText(o)) return false;
			if (p.is("Text") && p.key(0) == null) return true;
			if (p.is("Paragraphs") && p.key(0) == null) return true;
			if (!p.name(0).equals("Paragraphs") || p.index(0) < 0) return false;
			if (p.size() == 2 && p.key(1) == null) return p.name(1).equals("Alignment") || p.name(1).equals("ReadingOrder");
			if (p.size() == 3 && p.name(1).equals("IndentAndSpacingFormat")) return true;
			if (p.size() >= 3 && p.name(1).equals("FontColor")) return true;
			if (p.size() >= 3 && p.name(1).equals("ParagraphElements") && p.index(1) >= 0) {
				if (p.size() == 3) return p.name(2).equals("Text") || p.name(2).equals("CharacterSpacing") || p.name(2).equals("Field");
				return p.name(2).equals("FontColor");
			}
			return false;
		}

		@Override public void set(Edit e, Report.Obj o, Path p, Object v) throws EditError {
			if (p.is("Text")) { setText(e, o, Val.text(p, v)); return; }
			if (p.is("Paragraphs")) { setParagraphs(e, o, v); return; }
			List<Rec> paras = o.rec.kids(192);
			int pi = p.index(0);
			if (pi >= paras.size()) throw new EditError(e.label() + ": [" + pi + "]: there are " + paras.size() + " items");
			Rec para = paras.get(pi);
			if (p.size() == 2 || p.name(1).equals("IndentAndSpacingFormat")) { setParagraph(e, para, p, v); return; }
			if (p.name(1).equals("FontColor")) {
				for (Rec el : para.kids) if (el.tag == 194 || el.tag == 196) setElementFont(e, el, p, 2, v);
				return;
			}
			List<Rec> els = new ArrayList<>();
			for (Rec el : para.kids) if (el.tag == 194 || el.tag == 196) els.add(el);
			int ei = p.index(1);
			if (p.size() == 3 && p.name(2).equals("Field")) {
				if (!(v instanceof String) || ((String) v).isEmpty())
					throw new EditError(e.label() + ": " + p + ": the field's formula form ({Table.Field}, {@Formula}, ...)");
				if (ei > els.size() || els.isEmpty()) throw new EditError(e.label() + ": [" + ei + "]: there are " + els.size() + " items");
				setField(e, o, pi, ei, (String) v);
				return;
			}
			if (ei == els.size() && !els.isEmpty() && p.size() == 3 && p.name(2).equals("Text")) { appendRun(e, para, els.get(ei - 1), Val.text(p, v)); return; }
			if (ei >= els.size()) throw new EditError(e.label() + ": [" + ei + "]: there are " + els.size() + " items");
			Rec el = els.get(ei);
			if (p.size() == 3) {
				if (el.tag != 194) throw Parts.noProperty(e, "object:" + o.name, p);
				byte[] b = el.src.body();
				if (p.name(2).equals("Text")) {
					String s = Val.text(p, v);
					b = Bytes.setStr(b, 0, s == null ? "" : s);
				} else Bytes.put32(b, Bytes.strSize(b, 0), Val.integer(p, v));
				el.src.setBody(b);
				return;
			}
			setElementFont(e, el, p, 3, v);
		}
	}

	/**
	 * Paragraphs[i].ParagraphElements[n].Text, n the number of elements: a new text run at the end of the paragraph, in
	 * the font of the element before it (a text run's whole group, or a field's font color group), so text can follow
	 * a field without giving the paragraph again. It joins a text run before it that reads the same.
	 */
	static void appendRun(Edit e, Rec para, Rec prev, String text) throws EditError {
		Records rs;
		try {
			rs = e.doc.contents(e.scope());
		} catch (java.io.IOException x) {
			throw new EditError(e.label() + ": " + x.getMessage());
		}
		List<Tslv.Record> run;
		if (prev.tag == 194) run = Records.copy(rs.group(prev.src));
		else {
			Rec fc = prev.kid(257);
			if (fc == null) throw new EditError(e.label() + ": the element before has no font to copy");
			run = new ArrayList<>();
			run.add(NewObjects.rec(194, Bytes.cat(Bytes.str(""), new byte[4])));
			for (Tslv.Record r : rs.group(fc.src)) run.add(Records.copy(r));
			run.add(NewObjects.close(194));
		}
		run.get(0).setBody(Bytes.setStr(run.get(0).body(), 0, text == null ? "" : text));
		rs.insert(rs.end(prev.src) + 1, run);
		byte[] pb = para.src.body();
		if (pb.length >= 17) { Bytes.put32(pb, 13, Bytes.s32(pb, 13) + 1); para.src.setBody(pb); }
		NewObjects.reload(e);
		joinRuns(e, rs);
	}

	/** Paragraphs[i].ParagraphElements[j].Field: element j becomes the field, in its font; j the number of elements adds it at the end. */
	static void setField(Edit e, Report.Obj o, int pi, int ei, String form) throws EditError {
		java.util.Set<String> used0 = FormulaHandlers.usedFormulas(e, e.scope());
		NewObjects.FieldRef fr = fields(e, o, java.util.Collections.singletonList(form)).get(form);
		o = Parts.object(e.scope(), e.name);
		Rec para = o.rec.kids(192).get(pi);
		List<Rec> els = new ArrayList<>();
		for (Rec el : para.kids) if (el.tag == 194 || el.tag == 196) els.add(el);
		Records rs = contents(e);
		Rec like = els.get(ei < els.size() ? ei : ei - 1);
		Rec fc = like.kid(257);
		if (fc == null) throw new EditError(e.label() + ": the element has no font to copy");
		List<Tslv.Record> g = fieldElement(fr, rs.group(fc.src));
		if (SdkDefaults.on(e) && fr.valueType != 14) SdkDefaults.formats(g, fr.valueType);
		if (ei < els.size()) {
			int at = rs.indexOf(like.src);
			rs.removeGroup(like.src);
			rs.insert(at, g);
		} else {
			rs.insert(rs.end(like.src) + 1, g);
			byte[] pb = para.src.body();
			if (pb.length >= 17) { Bytes.put32(pb, 13, Bytes.s32(pb, 13) + 1); para.src.setBody(pb); }
		}
		NewObjects.reload(e);
		letGo(e, used0);
		if (fr.kind == 1) ObjectAddHandlers.staleFormula(e, e.scope(), fr.ref.substring(1));
	}

	/** The fields by formula form; one the field block lacks (a database field not read yet, a special field) joins it first. */
	static java.util.Map<String, NewObjects.FieldRef> fields(Edit e, Report.Obj o, java.util.Collection<String> forms) throws EditError {
		java.util.Map<String, NewObjects.FieldRef> out = new java.util.LinkedHashMap<>();
		Report.Section sec = o.section;
		for (String f : forms) {
			if (out.containsKey(f)) continue;
			Report r = e.scope();
			NewObjects.FieldRef fr;
			try {
				fr = NewObjects.fieldOrNew(e, r, f);
			} catch (EditError x) {
				throw new EditError(e.label() + ": " + x.getMessage());
			}
			if (fr == null) throw new EditError(e.label() + ": no field " + f);
			if (fr.valueType == 14) throw new EditError(e.label() + ": " + f + " is a BLOB field, which shows in a field object, not inside a text");
			if (fr.kind == 2) ObjectAddHandlers.summaryPlace(e, r, fr.index, sec);
			if (fr.kind == 4) NewObjects.groupNamePlace(e, r, sec, fr.group);
			if (fr.needsRecord || fr.newDbField != null) {
				try {
					if (fr.needsRecord) NewObjects.addSpecialRecord(e, fr.specialCode);
				} catch (java.io.IOException x) {
					throw new EditError(e.label() + ": " + x.getMessage());
				}
				if (fr.newDbField != null) {
					NewObjects.addDbField(e, r, fr, false);
					NewDbFields.added(e, fr.ref);
				}
				NewObjects.reload(e);
				fr = NewObjects.field(e, e.scope(), f);
			}
			out.put(f, fr);
		}
		return out;
	}

	// 196 own: str field, u8 kind, u16 index, 10 zero bytes, u16 index, u8 kind
	static List<Tslv.Record> fieldElement(NewObjects.FieldRef fr, List<Tslv.Record> font) {
		List<Tslv.Record> g = new ArrayList<>();
		g.add(NewObjects.rec(196, Bytes.cat(Bytes.str(fr.ref), new byte[] {(byte) fr.kind, (byte) (fr.index >> 8), (byte) fr.index},
				new byte[10], new byte[] {(byte) (fr.index >> 8), (byte) fr.index, (byte) fr.kind})));
		for (Tslv.Record r : font) g.add(Records.copy(r));
		List<Tslv.Record> t = NewObjects.group(NewObjects.fieldTemplate(fr.valueType));
		int a = 0;
		while (t.get(a).tag() != 234) a++;
		int b = a;
		while (t.get(b).tag() != 235) b++;
		g.addAll(t.subList(a, b + 1));
		g.add(NewObjects.close(196));
		return g;
	}

	static List<Tslv.Record> fontGroup(List<Tslv.Record> run) {
		int a = 0;
		while (a < run.size() && run.get(a).tag() != 257) a++;
		int b = a, depth = 0;
		for (; b < run.size(); b++) {
			int t = run.get(b).tag();
			if (t == 257) depth++;
			if (t == 258 && --depth == 0) break;
		}
		return new ArrayList<>(run.subList(a, Math.min(b + 1, run.size())));
	}

	static Records contents(Edit e) throws EditError {
		try {
			return e.doc.contents(e.scope());
		} catch (java.io.IOException x) {
			throw new EditError(e.label() + ": " + x.getMessage());
		}
	}

	static final String[] ALIGN = ObjectHandlers.ALIGN;

	/** 192 own: s32 left, s32 right, s32 first-line indent, u8 alignment, s32, u8 spacing type, s32 spacing, u8 reading order. */
	static void setParagraph(Edit e, Rec para, Path p, Object v) throws EditError {
		byte[] b = para.src.body();
		String n = p.last();
		switch (n) {
		case "Alignment": b[12] = (byte) Val.enumeration(p, v, ALIGN); break;
		case "ReadingOrder": b[22] = (byte) Val.enumeration(p, v, ObjectHandlers.READING_ORDER); break;
		case "LeftIndent": Bytes.put32(b, 0, Val.integer(p, v)); break;
		case "RightIndent": Bytes.put32(b, 4, Val.integer(p, v)); break;
		case "FirstLineIndent": Bytes.put32(b, 8, Val.integer(p, v)); break;
		case "LineSpacingType": {
			int t = Val.enumeration(p, v, SPACING);
			b[17] = (byte) t;
			break;
		}
		case "LineSpacing": {
			double s = Val.number(p, v);
			Bytes.put32(b, 18, b[17] == 1 ? (int) Math.round(s) : (int) Math.round(s * 65536));
			break;
		}
		default: throw new EditError(e.label() + ": " + p + " cannot be set");
		}
		para.src.setBody(b);
	}

	static void setElementFont(Edit e, Rec el, Path p, int from, Object v) throws EditError {
		Rec fc = el.kid(257);
		if (fc == null) throw new EditError(e.label() + ": " + p + ": the element has no font");
		if (p.size() == from + 1 && p.name(from).equals("Color")) {
			Layered l = new Layered(fc.src);
			byte[] b = Bytes.copy(l.ownOf(256));
			Bytes.put32(b, 0, Val.color(p, v));
			l.setOwnOf(256, b);
			l.commit();
			return;
		}
		if (p.size() == from + 2 && p.name(from).equals("Font")) {
			Rec f = fc.kid(8);
			if (f == null) throw new EditError(e.label() + ": " + p + ": the element has no font");
			ObjectHandlers.setFont(f.src, p, v, SdkDefaults.on(e));
			return;
		}
		throw new EditError(e.label() + ": " + p + " cannot be set");
	}

	/** The object's alignment set on every paragraph (the runtime shows a text's alignment as its paragraphs'). */
	static boolean allAligned(Report.Obj o, int a) {
		List<Rec> ps = o.rec.kids(192);
		if (ps.isEmpty()) return false;
		for (Rec para : ps) { byte[] b = para.src.body(); if (b.length <= 12 || b[12] != a) return false; }
		return true;
	}

	static void setAllAlignment(Report.Obj o, int a) {
		for (Rec para : o.rec.kids(192)) {
			byte[] b = para.src.body();
			if (b.length > 12) { b[12] = (byte) a; para.src.setBody(b); }
		}
	}

	/**
	 * Text: every paragraph replaced by one per line, each a copy of the first paragraph with one text run that
	 * keeps the first run's font (a paragraph that starts with a field takes the first text run found, or the field's
	 * font).
	 */
	static void setText(Edit e, Report.Obj o, String text) throws EditError {
		if (text == null) text = "";
		List<Rec> paras = o.rec.kids(192);
		if (paras.isEmpty()) throw new EditError(e.label() + ": Text: the object has no paragraph to copy its settings from");
		Records rs;
		try {
			rs = e.doc.contents(e.scope());
		} catch (java.io.IOException x) {
			throw new EditError(e.label() + ": " + x.getMessage());
		}
		// a text that holds fields: the formulas only its fields used are written again as unused formulas
		boolean hadFields = false;
		for (Report.Paragraph pp : o.paragraphs) for (Report.Element el : pp.elements) if (el.field != null) hadFields = true;
		java.util.Set<String> used0 = hadFields ? FormulaHandlers.usedFormulas(e, e.scope()) : null;
		Rec first = paras.get(0);
		// the run to copy: the first text run, else the first element
		Rec run = null;
		for (Rec p : paras) for (Rec el : p.kids) if (run == null && el.tag == 194) run = el;
		Rec anyEl = null;
		for (Rec p : paras) for (Rec el : p.kids) if (anyEl == null && (el.tag == 196)) anyEl = el;
		List<Tslv.Record> runTemplate = null;
		if (run != null) runTemplate = rs.group(run.src);
		else if (anyEl != null) {
			// only fields: a text run (empty text, character spacing 0) with the first field's font colour group
			// (oracle: to1, to2)
			Rec fc = anyEl.kid(257);
			if (fc == null) throw new EditError(e.label() + ": Text: the object has no text to copy its font from");
			runTemplate = new ArrayList<>();
			runTemplate.add(NewObjects.rec(194, Bytes.cat(Bytes.str(""), new byte[4])));
			for (Tslv.Record r : rs.group(fc.src)) runTemplate.add(Records.copy(r));
			runTemplate.add(NewObjects.close(194));
		}
		if (runTemplate == null) throw new EditError(e.label() + ": Text: the object has no text to copy its font from");
		// the paragraph's own record and its closing record
		List<Tslv.Record> paraGroup = rs.group(first.src);
		Tslv.Record paraOpen = paraGroup.get(0), paraClose = paraGroup.get(paraGroup.size() - 1);
		// paragraphs end at "\n" only: a "\r" before it stays in the paragraph's text (oracle: "after blanks\r\nCRLF" reads
		// paragraphs "after blanks\r" and "CRLF")
		String[] lines = text.split("\n", -1);
		List<Tslv.Record> fresh = new ArrayList<>();
		for (String line : lines) {
			// one element in each paragraph: its 192's element count says so (oracle: t2, 2 -> 1)
			Tslv.Record po = Records.copy(paraOpen);
			byte[] pb = po.body();
			if (pb.length >= 17) { Bytes.put32(pb, 13, 1); po.setBody(pb); }
			fresh.add(po);
			List<Tslv.Record> r = Records.copy(runTemplate);
			byte[] b = r.get(0).body();
			b = Bytes.setStr(b, 0, line);
			r.get(0).setBody(b);
			fresh.addAll(r);
			fresh.add(Records.copy(paraClose));
		}
		int at = rs.indexOf(first.src);
		for (int i = paras.size() - 1; i >= 0; i--) rs.removeGroup(paras.get(i).src);
		rs.insert(at, fresh);
		setParagraphCount(o, lines.length);
		if (hadFields) letGo(e, used0);
	}

	/**
	 * Paragraphs: the whole text from a list of paragraphs, each a line of text or {"Elements": [...], paragraph
	 * properties}, each element text or {"Text": ..., element properties} (oracle: pa2..pa10). A new paragraph is a copy
	 * of the first paragraph's own record (an empty list: one paragraph of the new-text template), a new element a copy
	 * of the first text run (or of the first field's font); a paragraph with no elements gets the template's run (Times
	 * New Roman). The properties are set on the new records as on any paragraph or element, then neighbouring text runs
	 * whose records are the same but for their text are joined, as the runtime does ("a", "b" is one run "ab"). A field
	 * element ({"Field": ...}) takes the run's font and its type's default format.
	 */
	@SuppressWarnings("unchecked")
	static void setParagraphs(Edit e, Report.Obj o, Object v) throws EditError {
		if (!(v instanceof List)) throw new EditError(e.label() + ": Paragraphs: a Paragraphs cannot be given as a value; set its properties instead");
		List<Object> ps = (List<Object>) v;
		// the parts of each paragraph: its properties and its elements (text, properties)
		List<java.util.Map<String, Object>> pprops = new ArrayList<>();
		List<List<String>> ptexts = new ArrayList<>();
		List<List<java.util.Map<String, Object>>> eprops = new ArrayList<>();
		List<List<String>> pfields = new ArrayList<>();
		for (Object para : ps) {
			java.util.Map<String, Object> pp = new java.util.LinkedHashMap<>();
			List<Object> els;
			if (para instanceof java.util.Map) {
				els = new ArrayList<>();
				for (java.util.Map.Entry<String, Object> en : ((java.util.Map<String, Object>) para).entrySet()) {
					if (en.getKey().equals("Elements")) {
						if (en.getValue() instanceof List) els = (List<Object>) en.getValue();
						else if (en.getValue() != null) els = java.util.Collections.singletonList(en.getValue());
					} else pp.put(en.getKey(), en.getValue());
				}
			} else if (para instanceof List) els = (List<Object>) para;
			else els = java.util.Collections.singletonList(para);
			List<String> ts = new ArrayList<>(), fs = new ArrayList<>();
			List<java.util.Map<String, Object>> eps = new ArrayList<>();
			for (Object el : els) {
				java.util.Map<String, Object> ep = new java.util.LinkedHashMap<>();
				String t, f = null;
				if (el instanceof java.util.Map) {
					java.util.Map<String, Object> m = (java.util.Map<String, Object>) el;
					if (m.containsKey("Field")) {
						if (m.containsKey("Text")) throw new EditError(e.label() + ": Paragraphs: an element is Text or a Field, not both");
						if (!(m.get("Field") instanceof String) || ((String) m.get("Field")).isEmpty())
							throw new EditError(e.label() + ": Paragraphs: a Field element needs the field's formula form ({Table.Field}, {@Formula}, ...)");
						f = (String) m.get("Field");
					}
					t = plain(m.get("Text"));
					for (java.util.Map.Entry<String, Object> en : m.entrySet())
						if (!en.getKey().equals("Text") && !en.getKey().equals("Field")) ep.put(en.getKey(), en.getValue());
				} else t = plain(el);
				ts.add(t);
				fs.add(f);
				eps.add(ep);
			}
			pprops.add(pp);
			ptexts.add(ts);
			pfields.add(fs);
			eprops.add(eps);
		}
		List<String> forms = new ArrayList<>();
		for (List<String> fs : pfields) for (String f : fs) if (f != null) forms.add(f);
		java.util.Set<String> used0 = FormulaHandlers.usedFormulas(e, e.scope());
		java.util.Map<String, NewObjects.FieldRef> refs = forms.isEmpty() ? java.util.Collections.emptyMap() : fields(e, o, forms);
		o = Parts.object(e.scope(), e.name);
		List<Rec> paras = o.rec.kids(192);
		if (paras.isEmpty()) throw new EditError(e.label() + ": Paragraphs: the object has no paragraph to copy its settings from");
		Records rs = contents(e);
		// the new-text template's paragraph and run
		List<Tslv.Record> tg = NewObjects.group(Templates.TEXT);
		int tp = 0;
		while (tg.get(tp).tag() != 192) tp++;
		int tpe = tp;
		while (tg.get(tpe).tag() != 193) tpe++;
		Tslv.Record tParaOpen = tg.get(tp);
		List<Tslv.Record> tRun = new ArrayList<>(tg.subList(tp + 1, tpe));
		tRun.get(0).setBody(Bytes.setStr(tRun.get(0).body(), 0, ""));
		// the object's first paragraph and its run
		List<Tslv.Record> paraGroup = rs.group(paras.get(0).src);
		Tslv.Record paraOpen = paraGroup.get(0), paraClose = paraGroup.get(paraGroup.size() - 1);
		List<Tslv.Record> runTemplate = null;
		Rec run = null, anyEl = null;
		for (Rec p : paras) for (Rec el : p.kids) {
			if (run == null && el.tag == 194) run = el;
			if (anyEl == null && el.tag == 196) anyEl = el;
		}
		if (run != null) runTemplate = rs.group(run.src);
		else if (anyEl != null && anyEl.kid(257) != null) {
			runTemplate = new ArrayList<>();
			runTemplate.add(NewObjects.rec(194, Bytes.cat(Bytes.str(""), new byte[4])));
			for (Tslv.Record r : rs.group(anyEl.kid(257).src)) runTemplate.add(Records.copy(r));
			runTemplate.add(NewObjects.close(194));
		} else runTemplate = tRun;
		// a field the text already shows keeps its font and format
		java.util.Map<String, Rec> shown = new java.util.HashMap<>();
		for (int i = 0; i < paras.size() && i < o.paragraphs.size(); i++) {
			List<Rec> els = new ArrayList<>();
			for (Rec el : paras.get(i).kids) if (el.tag == 194 || el.tag == 196) els.add(el);
			List<Report.Element> mel = o.paragraphs.get(i).elements;
			for (int j = 0; j < els.size() && j < mel.size(); j++)
				if (els.get(j).tag == 196 && mel.get(j).field != null) shown.putIfAbsent(mel.get(j).field.toLowerCase(java.util.Locale.ROOT), els.get(j));
		}
		List<Tslv.Record> fresh = new ArrayList<>();
		int n = Math.max(1, ptexts.size());
		for (int i = 0; i < n; i++) {
			// an empty list: one paragraph of the template with its run (oracle pa3, InventoryTransferRequest Text1)
			List<String> ts = i < ptexts.size() ? ptexts.get(i) : java.util.Collections.emptyList();
			Tslv.Record po = Records.copy(ptexts.isEmpty() ? tParaOpen : paraOpen);
			byte[] pb = po.body();
			if (pb.length >= 17) { Bytes.put32(pb, 13, Math.max(1, ts.size())); po.setBody(pb); }
			fresh.add(po);
			if (ts.isEmpty()) fresh.addAll(Records.copy(tRun));
			for (int k = 0; k < ts.size(); k++) {
				String f = pfields.get(i).get(k);
				if (f != null) {
					Rec was = shown.get(f.toLowerCase(java.util.Locale.ROOT));
					List<Tslv.Record> fg = was != null ? Records.copy(rs.group(was.src)) : fieldElement(refs.get(f), fontGroup(runTemplate));
					if (was == null && SdkDefaults.on(e) && refs.get(f).valueType != 14) SdkDefaults.formats(fg, refs.get(f).valueType);
					fresh.addAll(fg);
					continue;
				}
				List<Tslv.Record> r = Records.copy(runTemplate);
				r.get(0).setBody(Bytes.setStr(r.get(0).body(), 0, ts.get(k)));
				fresh.addAll(r);
			}
			fresh.add(Records.copy(paraClose));
		}
		int at = rs.indexOf(paras.get(0).src);
		for (int i = paras.size() - 1; i >= 0; i--) rs.removeGroup(paras.get(i).src);
		rs.insert(at, fresh);
		setParagraphCount(o, n);
		NewObjects.reload(e);
		// the properties, on the new paragraphs and elements
		TextProp tp2 = new TextProp();
		for (int i = 0; i < ptexts.size(); i++) {
			for (java.util.Map.Entry<String, Object> en : pprops.get(i).entrySet())
				setPart(e, tp2, "Paragraphs[" + i + "]." + en.getKey(), en.getValue());
			for (int j = 0; j < eprops.get(i).size(); j++)
				for (java.util.Map.Entry<String, Object> en : eprops.get(i).get(j).entrySet())
					setPart(e, tp2, "Paragraphs[" + i + "].ParagraphElements[" + j + "]." + en.getKey(), en.getValue());
		}
		joinRuns(e, rs);
		letGo(e, used0);
		for (NewObjects.FieldRef fr : refs.values()) if (fr.kind == 1) ObjectAddHandlers.staleFormula(e, e.scope(), fr.ref.substring(1));
	}

	/** A value given as text: a whole number without ".0". */
	static String plain(Object v) {
		if (v == null) return "";
		if (v instanceof Double && (Double) v == Math.rint((Double) v) && !Double.isInfinite((Double) v)) return String.valueOf(((Double) v).longValue());
		return String.valueOf(v);
	}

	/** One paragraph or element property through the text's own handler, or RptKit's error for a path it lacks. */
	static void setPart(Edit e, TextProp tp, String path, Object v) throws EditError {
		Report.Obj o = Parts.object(e.scope(), e.name);
		Path p = new Path(path);
		if (!tp.claims(o, p)) {
			EditError x = Parts.noProperty(e, "object:" + e.name, p);
			// the runtime names the part, not the object's own path
			throw new EditError(x.getMessage().replace(": " + path + ": ", ": "));
		}
		tp.set(e, o, p, v);
	}

	/** Neighbouring text runs in a paragraph whose records are the same but for their text become one run. */
	static void joinRuns(Edit e, Records rs) throws EditError {
		Report.Obj o = Parts.object(e.scope(), e.name);
		boolean any = false;
		for (Rec para : o.rec.kids(192)) {
			List<Rec> els = new ArrayList<>();
			for (Rec el : para.kids) if (el.tag == 194 || el.tag == 196) els.add(el);
			int count = els.size();
			for (int i = els.size() - 1; i > 0; i--) {
				Rec a = els.get(i - 1), b = els.get(i);
				if (a.tag != 194 || b.tag != 194) continue;
				byte[] ab = a.src.body(), bb = b.src.body();
				int as = Bytes.strSize(ab, 0), bs = Bytes.strSize(bb, 0);
				if (!java.util.Arrays.equals(java.util.Arrays.copyOfRange(ab, as, ab.length), java.util.Arrays.copyOfRange(bb, bs, bb.length))) continue;
				List<Tslv.Record> ga = rs.group(a.src), gb = rs.group(b.src);
				if (ga.size() != gb.size()) continue;
				boolean same = true;
				for (int k = 1; k < ga.size() && same; k++) same = java.util.Arrays.equals(ga.get(k).toBytes(), gb.get(k).toBytes());
				if (!same) continue;
				String ta = Bytes.str(ab, 0), tb = Bytes.str(bb, 0);
				a.src.setBody(Bytes.setStr(ab, 0, ta + tb));
				rs.removeGroup(b.src);
				count--;
				any = true;
			}
			if (count != els.size()) {
				byte[] pb = para.src.body();
				if (pb.length >= 17) { Bytes.put32(pb, 13, count); para.src.setBody(pb); }
			}
		}
		if (any) NewObjects.reload(e);
	}

	/**
	 * The formulas a text's fields alone used, written again as formulas nothing uses: no dependencies, no flags, a
	 * string 255 characters long (oracle: t2, t5; Fx.write). The database fields they used stay where they are in the
	 * field list: the runtime's save moves a field nothing uses to the end of the list, as it does when a field object
	 * is removed (a difference rptkit-core keeps everywhere; the report opens the same).
	 */
	static void letGo(Edit e, java.util.Set<String> used0) throws EditError {
		NewObjects.reload(e);
		Report scope = e.scope();
		java.util.Set<String> used1 = FormulaHandlers.usedFormulas(e, scope);
		boolean any = false;
		for (Report.Formula f : scope.userFormulas()) {
			String n = f.name.toLowerCase(java.util.Locale.ROOT);
			if (!used0.contains(n) || used1.contains(n) || f.text == null || f.rec == null) continue;
			Fx.write(scope, f.rec.src, f.text, f.basic, f.defaultForNulls, 0, rptkit.core.formula.FormulaChecker.Context.FORMULA, false);
			any = true;
		}
		if (any) NewObjects.reload(e);
	}

	static void setParagraphCount(Report.Obj o, int n) {
		Layered l = new Layered(o.rec.src);
		byte[] b = Bytes.copy(l.own(0));
		if (b.length >= 10) Bytes.put16(b, 8, n);
		l.setOwn(0, b);
		l.commit();
	}
}
