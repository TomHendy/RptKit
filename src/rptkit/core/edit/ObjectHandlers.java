package rptkit.core.edit;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import rptkit.core.Tslv;
import rptkit.core.model.Rec;
import rptkit.core.model.Report;

/**
 * "set object:<name>": the properties every report object has (position and size, name, Format, Border), lines and
 * boxes, fonts and colours, field formats. Text paragraphs are in TextHandlers, condition formulas in
 * ConditionHandlers.
 *
 * Record layout (FORMAT.txt section 6): 158 object base (s32 width, s32 height, s32, s32, str name); kid 190 placement
 * (u16 left, u16 top); kid 253 over 252 object format; kid 237 over 236 border; kid 257 over 256 font colour with kid
 * 8 font; 169 line/box (u16 end section, u16 right, u16 bottom, u8, u8 extend to bottom); 172 own u16 close border.
 */
public final class ObjectHandlers {
	private ObjectHandlers() {}

	public static void register(Registry r) {
		r.verb("set", "object", ObjectHandlers::set);
		r.objectProp(new Geometry());
		r.objectProp(new Format());
		r.objectProp(new Border());
		r.objectProp(new FontColor());
		r.objectProp(new TextFlags());
		r.objectProp(new FieldFormat());
	}

	static void set(Edit e) throws EditError {
		Report.Obj o = Parts.object(e.scope, e.name);
		int slash = e.name.indexOf('/');
		if (o == null && slash > 0 && Parts.object(e.scope, e.name.substring(0, slash)) != null)
			throw new EditError(e.label() + ": the cross-tab " + Parts.object(e.scope, e.name.substring(0, slash)).name + " has no object " + e.name.substring(slash + 1));
		if (o == null) throw new EditError(e.label() + ": no object " + e.name);
		Map<String, Object> values = e.values();
		List<String> keys = Edit.hashOrder(values.keySet());
		// Name first, so the other values are set on the renamed object
		for (int i = 0; i < keys.size(); i++) if (keys.get(i).equals("Name")) keys.add(0, keys.remove(i));
		String current = o.name;
		int[] was = {o.left, o.width, o.height};
		byte[] before = bodies(o.rec);
		Registry reg = Registry.get();
		for (String k : keys) {
			Path p = new Path(k);
			o = Parts.object(e.scope(), current);
			Registry.ObjectProp h = reg.objectProp(o, p);
			if (h == null && p.is("Kind")) throw new EditError(e.label() + ": Unable to change report object type");
			if (h == null) throw Parts.noProperty(e, "object:" + current, p);
			h.set(e, o, p, values.get(k));
			try {
				e.doc.reload();
			} catch (java.io.IOException x) {
				throw new EditError(e.label() + ": " + k + ": the edited report no longer reads (" + x.getMessage() + ")");
			}
			if (p.is("Name")) current = Val.text(p, values.get(k));
		}
		CrossTabHandlers.touchCell(Parts.object(e.scope(), current));
		// an object moved to another section: that section grows to hold it where the other values put it (oracle mv3)
		if (values.containsKey("Section")) NewObjects.fit(e, current);
		Report.Obj z = Parts.object(e.scope(), current);
		if (z != null && ((z.width == 0 && was[1] != 0) || (z.height == 0 && was[2] != 0))) zeroSize(e, z);
		if (lineBox(o)) {
			// the save sizes a line or box from its start (190) and end (169): Left, Top, Right and Bottom move it,
			// Width and Height do not stay (oracle saves of Width, Height, Left, Top, Right on lines and boxes)
			o = Parts.object(e.scope(), current);
			// one that runs into another section too: the .NET runtime writes its sides (the Java runtime wrote 0, 0,
			// probes s8, s9, pe2; the .NET engine draws a box 0 wide as its left side only)
			setBase(o, Math.abs(o.right - o.left), Math.abs(o.bottom - o.top), null);
		}
		if (o.tag == 170) {
			o = Parts.object(e.scope(), current);
			// a line has one style: the runtime's save writes it to both the left and the top side (oracle: any set
			// on a horizontal line gives LeftLineStyle the TopLineStyle)
			Layered bl = new Layered(Parts.kid(o.rec, 237));
			byte[] bf = bl.flat(236);
			boolean vert = o.left == o.right && o.top != o.bottom;
			if (SdkDefaults.on(e)) bf[vert ? 2 : 0] = 0;
			else if (vert) bf[2] = bf[0];
			else bf[0] = bf[2];
			bl.setFlat(236, bf);
			bl.commit();
			// only vertical and horizontal lines (a line into another section runs down)
			boolean vertical = o.left == o.right, horizontal = o.top == o.bottom && Geometry.sameSection(o);
			if (!vertical && !horizontal)
				throw new EditError(e.label() + ": The line object's coordinates are not valid. Only vertical or horizontal lines are supported.");
		}
		if (o.tag == 159 || o.tag == 177) headingsFollow(e, Parts.object(e.scope(), current), was);
		if (!lineBox(o)) borderFit(e, current);
		// any set on a text object that changes it writes its alignment (oracle probes h1..h5: Height, Width,
		// Format.EnableSuppress); a set that changes nothing leaves it (oracle: rt_tree Payments Text3, EnableSuppress
		// false or HorizontalAlignment Left, as they were)
		Report.Obj after = Parts.object(e.scope(), current);
		if (after != null && !java.util.Arrays.equals(before, bodies(after.rec))) Geometry.moved(after);
		if (after != null && "Chart".equals(after.kind)) e.doc.state.put(SdkSave.MODIFIED + e.scope().storage + "\n" + after.name, Boolean.TRUE);
		if (SdkDefaults.on(e)) ConditionHandlers.sdkOrder(e, ConditionHandlers.holders(Parts.object(e.scope(), current)));
		e.change(e.label() + ": set " + String.join(", ", Edit.hashOrder(values.keySet())));
	}

	/**
	 * A picture or Flash object of width or height 0: the runtime scales its image by it and refuses the edit
	 * (oracle: zp, zf, zf3, z_w0: "/ by zero"; a negative size is refused before, with its own message).
	 */
	static void zeroSize(Edit e, Report.Obj o) throws EditError {
		if (o == null || (o.tag != 175 && o.tag != 386)) return;
		if (o.width == 0 || o.height == 0) throw new EditError(e.label() + ": / by zero");
	}

	/** The bodies of a record and the records under it, one after the other: to tell whether a set changed it. */
	static byte[] bodies(rptkit.core.model.Rec r) {
		java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
		java.util.ArrayDeque<rptkit.core.model.Rec> todo = new java.util.ArrayDeque<>();
		if (r != null) todo.push(r);
		while (!todo.isEmpty()) {
			rptkit.core.model.Rec x = todo.pop();
			out.write(x.tag >>> 8); out.write(x.tag);
			out.write(x.body, 0, x.body.length);
			for (rptkit.core.model.Rec b = x.base; b != null; b = b.base) out.write(b.body, 0, b.body.length);
			for (int i = x.kids.size() - 1; i >= 0; i--) todo.push(x.kids.get(i));
		}
		return out.toByteArray();
	}

	/**
	 * A field object's headings follow it, as the runtime's do: when its Left changes, each heading that had the same
	 * Left takes the new one (its width stays); otherwise, when its Width changes, each heading with the same Left, Width
	 * and Height takes the new Width. Top and Height move none (oracle probes g9..g21 in the layout work directory).
	 */
	static void headingsFollow(Edit e, Report.Obj o, int[] was) throws EditError {
		if (o == null) return;
		boolean moved = o.left != was[0], wider = !moved && o.width != was[1];
		if (!moved && !wider) return;
		for (Report.Section s : e.scope().sections()) {
			for (Report.Obj x : s.objects) {
				if (x == o || x.rec.kid(358) == null || !o.name.equals(x.fieldObjectName)) continue;
				if (moved && x.left == was[0]) { setPlacement(x, o.left, null); Geometry.moved(x); }
				else if (wider && x.left == o.left && x.width == was[1] && x.height == was[2]) setBase(x, o.width, null, null);
			}
		}
		try {
			e.doc.reload();
		} catch (java.io.IOException x) {
			throw new EditError(e.label() + ": the edited report no longer reads (" + x.getMessage() + ")");
		}
	}

	/**
	 * After a set, an object (not a line or box) is placed so that its border fits in its section, and the section
	 * grows to hold it, as the runtime's set does (oracle probes b1..b17 in the layout work directory: a chart, a
	 * subreport and a text set to reach their section's bottom with a bottom line of 40 or 80 twips' room, or a
	 * shadow, move up by that room, by at most their Top; one at Top 0 stays and its section grows to Top + Height +
	 * that room; a top or left line moves the object to its room from the section's top or left; a Height past the
	 * section's bottom grows the section). The rule is the one a new text or field object follows (see
	 * ObjectAddHandlers.borderPlace).
	 */
	static void borderFit(Edit e, String name) throws EditError {
		Report.Obj o = Parts.object(e.scope(), name);
		if (o == null || o.section == null || lineBox(o) || Parts.kid(o.rec, 190) == null) return;
		int below = NewObjects.borderMargin(o, o.bottomLine, o.dropShadow);
		int over = o.top + Math.max(0, o.height) + below - NewObjects.heightCount(o.section.rec.src)[0];
		int up = Math.max(0, Math.min(over, Math.min(below, o.top)));
		int top = Math.max(NewObjects.borderMargin(o, o.topLine, false), o.top - up);
		int left = Math.max(NewObjects.borderMargin(o, o.leftLine, false), o.left);
		if (top != o.top || left != o.left) {
			setPlacement(o, left != o.left ? left : null, top != o.top ? top : null);
			Geometry.moved(o);
			NewObjects.reload(e);
		}
		NewObjects.fit(e, name);
	}

	// ------------------------------------------------------------------------------------------------ helpers

	static boolean lineBox(Report.Obj o) { return o.tag == 170 || o.tag == 172; }

	static boolean texty(Report.Obj o) { return o.tag == 165 || o.tag == 167 || o.tag == 159; }

	/** 158: s32 width, s32 height, s32, s32, str name (flat over the object's chain). */
	static void setBase(Report.Obj o, Integer width, Integer height, String name) {
		Layered l = new Layered(o.rec.src);
		byte[] b = Bytes.copy(l.ownOf(158));
		if (width != null) Bytes.put32(b, 0, width);
		if (height != null) Bytes.put32(b, 4, height);
		if (name != null) b = Bytes.setStr(b, 16, name);
		l.setOwnOf(158, b);
		l.commit();
	}

	static void setPlacement(Report.Obj o, Integer left, Integer top) throws EditError {
		Tslv.Record r = Parts.kid(o.rec, 190);
		if (r == null) throw new EditError("the object has no placement record");
		Placement.set(r, left, top);
	}

	/**
	 * 169 own: u16 end section, right, bottom (each in the placement form, {@link Placement}), u8, u8 extend to bottom of
	 * section.
	 */
	static void setLineEnd(Report.Obj o, Integer right, Integer bottom, Integer extend) {
		Layered l = new Layered(o.rec.src);
		l.setOwnOf(169, Placement.lineEnd(l.ownOf(169), null, right, bottom, extend));
		l.commit();
	}

	static int twips(Path p, Object v) throws EditError {
		int t = Val.integer(p, v);
		if (t < 0) throw new EditError("The negative value is not valid.");
		if (t > Placement.MAX) throw new EditError(Val.pre(p) + ": " + t + " is out of range (0 to " + Placement.MAX + " twips)");
		return t;
	}

	// ------------------------------------------------------------------------------------------------ geometry and name

	static final class Geometry implements Registry.ObjectProp {
		@Override public boolean claims(Report.Obj o, Path p) {
			if (p.size() != 1 || p.key(0) != null) return false;
			switch (p.name(0)) {
			case "Left": case "Top": case "Width": case "Height": case "Name": return true;
			case "Right": case "Bottom": case "EnableExtendToBottomOfSection": case "LineThickness": case "LineColor": case "LineStyle": return lineBox(o);
			case "FillColor": case "CornerEllipseWidth": case "CornerEllipseHeight": case "AlwaysCloseBorder": return o.tag == 172;
			default: return false;
			}
		}

		@Override public void set(Edit e, Report.Obj o, Path p, Object v) throws EditError {
			boolean lb = lineBox(o);
			if (o.tag == 185 && (p.is("Width") || p.is("Height"))) throw new EditError("The size of the crosstab object cannot be changed.");
			// a chart resized in a report with saved records is drawn again from them, and the runtime's save keeps
			// the new layout in the chart's template (boxes, fonts, line widths): the chart engine's work
			if (o.tag == 180 && (p.is("Width") || p.is("Height")) && e.doc.hasSavedRecords()
					&& twips(p, v) != (p.is("Width") ? o.width : o.height))
				throw new EditError(e.label() + ": " + p.name(0) + ": not possible in RptKit (use the Crystal Reports designer; the chart engine lays the chart out again from the saved data)");
			switch (p.name(0)) {
			case "Name": {
				String n = Val.text(p, v);
				if (n == null || n.isEmpty()) throw new EditError(e.label() + ": Name: an object needs a name");
				Report.Obj other = Parts.object(e.scope(), n);
				if (other != null && other != o && other.name.equalsIgnoreCase(n))
					throw new EditError(e.label() + ": A report object with this name \"" + n + "\" already exists in the report. Report object name must be unique in the report.");
				String old = o.name;
				setBase(o, null, null, n);
				// a field heading names the field object it heads (kid 358)
				for (Report.Section s : e.scope().sections()) {
					for (Report.Obj x : s.objects) {
						Rec h = x.rec.kid(358);
						if (h != null && old.equals(x.fieldObjectName)) h.src.setBody(Bytes.setStr(h.src.body(), 0, n));
					}
				}
				break;
			}
			// a line or box keeps its other end: Left and Top move only the start (190), Width and Height set only
			// the size (158), Right and Bottom set the end (169) and the size from the start (oracle probes)
			case "Left": setPlacement(o, twips(p, v), null); moved(o); break;
			case "Top": setPlacement(o, null, twips(p, v)); moved(o); break;
			// a line or box keeps its size: the save sets it from its start and end again (see set; oracle saves)
			case "Width": { int w = twips(p, v); if (!lb) setBase(o, w, null, null); if (o.tag == 175 || o.tag == 177) scale(o, w, null); break; }
			case "Height": { int h = twips(p, v); if (!lb) setBase(o, null, h, null); if (o.tag == 175 || o.tag == 177) scale(o, null, h); break; }
			case "Right": {
				int x = twips(p, v);
				setLineEnd(o, x, null, null);
				setBase(o, Math.abs(x - o.left), null, null);
				break;
			}
			case "Bottom": {
				int y = twips(p, v);
				setLineEnd(o, null, y, null);
				setBase(o, null, Math.abs(y - o.top), null);
				break;
			}
			case "EnableExtendToBottomOfSection":
				setLineEnd(o, null, null, Val.bool(p, v) ? 1 : 0);
				break;
			case "AlwaysCloseBorder": {
				Layered l = new Layered(o.rec.src);
				byte[] b = Bytes.copy(l.own(0));
				Bytes.put16(b, 0, Val.bool(p, v) ? 1 : 0);
				l.setOwn(0, b);
				l.commit();
				break;
			}
			case "LineThickness":
				Border.setFlat(o, 18, 4, Val.integer(p, v));
				break;
			case "LineColor":
				Border.setFlat(o, 10, 4, Val.color(p, v));
				break;
			case "FillColor":
				Border.setFlat(o, 14, 4, Val.color(p, v));
				break;
			case "CornerEllipseWidth":
				Border.setFlat(o, 26, 2, Val.integer(p, v));
				break;
			case "CornerEllipseHeight":
				Border.setFlat(o, 28, 2, Val.integer(p, v));
				break;
			case "LineStyle": {
				int s = lineStyle(p, v);
				// a line keeps its style in its left and top sides, a box in all four; a dashed or dotted line is
				// drawn at the thinnest width, which the runtime stores as thickness 0 (oracle: Line and Box LineStyle)
				for (int i = 0; i < 4; i++) if (o.tag == 172 || i == 0 || i == 2) Border.setFlat(o, i, 1, s);
				if (s == 3 || s == 4) Border.setFlat(o, 18, 4, 0);
				break;
			}
			default:
				throw new EditError(e.label() + ": " + p + " cannot be set");
			}
		}

		/**
		 * A picture keeps its picture's size and scales to the new size: record 9 (u16 crop left, top, right, bottom,
		 * s32 x and y scale in thousandths of the cropped size) gets the scale of the new size against the cropped
		 * size (oracle: Picture Width/Height reads back the same OriginalWidth and a new Xscaling).
		 */
		static void scale(Report.Obj o, Integer w, Integer h) {
			Tslv.Record r = Parts.kid(o.rec, 9);
			if (r == null) return;
			byte[] b = r.body();
			if (b.length < 16) return;
			// the scale as the file has it (a BLOB field object's too, which the model does not read: probe bl2)
			int at = PictureParts.scaleAt(b);
			if (at + 8 > b.length) return;
			int sx = o.scaleX > 0 ? o.scaleX : Bytes.s32(b, at), sy = o.scaleY > 0 ? o.scaleY : Bytes.s32(b, at + 4);
			if (w != null && sx > 0) {
				long cw = Math.round(o.width * 1000.0 / sx);
				if (cw > 0) Bytes.put32(b, at, (int) Math.round(w * 1000.0 / cw));
			}
			if (h != null && sy > 0) {
				long ch = Math.round(o.height * 1000.0 / sy);
				if (ch > 0) Bytes.put32(b, at + 4, (int) Math.round(h * 1000.0 / ch));
			}
			r.setBody(b);
		}

		static boolean sameSection(Report.Obj o) { return o.endSectionName == null || o.endSectionName.equals(o.sectionName); }

		/**
		 * A text object the runtime sets anything on gets its object format's byte [2] (252 own, the alignment) set from 0
		 * (Default) to the alignment its paragraphs show, left at 0 when they differ (oracle probes g1, g2, g4, h1..h5 on
		 * SampleReport Text2: Left, Top, Height, Width, Format.EnableSuppress, 1; b16, h2 on CEC Text10, centred, 2). The
		 * runtime reads both the same.
		 */
		static void moved(Report.Obj o) {
			if (o.tag != 165) return;
			Tslv.Record f = Parts.kid(o.rec, 253);
			if (f == null) return;
			Layered l = new Layered(f);
			int lv = l.level(252);
			if (lv < 0) return;
			byte[] b = Bytes.copy(l.own(lv));
			if (b.length < 3 || b[2] != 0) return;
			// the alignment its paragraphs show (oracle probe b16: CEC Text10, centred paragraphs, reads 2)
			int a = o.paragraphs.isEmpty() ? 0 : o.paragraphs.get(0).alignment;
			// paragraphs that differ leave it at 0 (oracle: pa2, mx1: paragraphs 2, 2, 3 keep 0 through Paragraphs and Left)
			for (rptkit.core.model.Report.Paragraph x : o.paragraphs) if (x.alignment != a) return;
			b[2] = (byte) (a > 0 ? a : 1);
			l.setOwn(lv, b);
			l.commit();
		}
	}

	static final String[] LINE = Val.type(new String[] {"NoLine", "Single", "Double", "Dashed", "Dotted"}, "LineStyle", "Invalid", "Blank");

	/** A LineStyle: its name, or the name with "Line" after it, as the oracle takes them (SingleLine, DottedLine). */
	static int lineStyle(Path p, Object v) throws EditError {
		if (v instanceof String) {
			String s = ((String) v).trim();
			if (s.length() > 4 && s.regionMatches(true, s.length() - 4, "Line", 0, 4)) {
				String b = s.substring(0, s.length() - 4);
				for (int i = 1; i < LINE.length; i++) if (LINE[i].equalsIgnoreCase(b)) return i;
			}
		}
		return Val.enumeration(p, v, LINE);
	}
	static final String[] ALIGN = Val.type(new String[] {"Default", "Left", "HorizontalCenter", "Right", "Justified", "Decimal"}, "Alignment");
	static final String[] HYPERLINK = Val.type(new String[] {"Website", "Email", "Html", "CrystalReport", "WebsiteFieldValue", "EmailFieldValue",
			"Undefined", "Drilldown", "ReportObjectDisabled", "ReportObjectAbsolute", "ReportObjectRelative", "ReportObject"}, "HyperlinkType");
	static final String[] ROTATION = Val.type(new String[] {"Rotate0", "Rotate90", "Rotate270"}, "TextRotationAngle");

	// ------------------------------------------------------------------------------------------------ Format (253 over 252)

	/**
	 * 252 own: [1] visible [2] alignment [5] keep together [7] 1 = not close at page break [9] can grow; at [15]: str
	 * hyperlink text, u16 rotation, str CSS class, s32, str tool tip, u8 hyperlink type; last byte repeat on
	 * horizontal pages.
	 */
	static final class Format implements Registry.ObjectProp {
		@Override public boolean claims(Report.Obj o, Path p) {
			if (p.size() != 2 || !p.name(0).equals("Format") || p.key(1) != null) return false;
			switch (p.name(1)) {
			case "EnableSuppress": case "HorizontalAlignment": case "EnableKeepTogether": case "EnableCloseAtPageBreak": case "EnableCanGrow":
			case "HyperlinkText": case "TextRotationAngle": case "CssClass": case "ToolTipText": case "HyperlinkType":
			case "EnableRepeatOnHorizontalPages":
				return o.rec.kid(253) != null;
			default: return false;
			}
		}

		@Override public void set(Edit e, Report.Obj o, Path p, Object v) throws EditError {
			Layered l = new Layered(Parts.kid(o.rec, 253));
			byte[] b = Bytes.copy(l.ownOf(252));
			int s1 = 15, s2 = s1 + Bytes.strSize(b, s1) + 2, s3 = s2 + Bytes.strSize(b, s2) + 4, ht = s3 + Bytes.strSize(b, s3);
			switch (p.name(1)) {
			case "EnableSuppress": b[1] = (byte) (Val.bool(p, v) ? 0 : 1); break;
			case "HorizontalAlignment": {
				int a = Val.enumeration(p, v, ALIGN);
				// a text shows its paragraphs' alignment: when they all have it already, nothing changes (oracle)
				if ((o.tag == 165 || o.tag == 167) && TextHandlers.allAligned(o, a)) break;
				b[2] = (byte) a;
				if (o.tag == 165 || o.tag == 167) TextHandlers.setAllAlignment(o, a);
				break;
			}
			case "EnableKeepTogether": b[5] = (byte) (Val.bool(p, v) ? 1 : 0); break;
			case "EnableCloseAtPageBreak": b[7] = (byte) (Val.bool(p, v) ? 0 : 1); break;
			case "EnableCanGrow": if (!lineBox(o)) b[9] = (byte) (Val.bool(p, v) ? 1 : 0); else Val.bool(p, v); break; // lines and boxes do not grow (oracle)
			case "HyperlinkText": b = Bytes.setStr(b, s1, nz(Val.text(p, v))); break;
			case "TextRotationAngle": {
				int r = Val.enumeration(p, v, ROTATION);
				Bytes.put16(b, s1 + Bytes.strSize(b, s1), r == 0 ? 0 : r == 1 ? 90 : 270);
				break;
			}
			case "CssClass": b = Bytes.setStr(b, s2, nz(Val.text(p, v))); break;
			case "ToolTipText": b = Bytes.setStr(b, s3, nz(Val.text(p, v))); break;
			case "HyperlinkType": b[ht] = (byte) Val.enumeration(p, v, HYPERLINK); break;
			case "EnableRepeatOnHorizontalPages": b[b.length - 1] = (byte) (Val.bool(p, v) ? 1 : 0); break;
			default: throw new EditError(e.label() + ": " + p + " cannot be set");
			}
			l.setOwnOf(252, b);
			l.commit();
		}
	}

	static String nz(String s) { return s == null ? "" : s; }

	// ------------------------------------------------------------------------------------------------ Border (237 over 236)

	/** 236 flat: [0..3] left, right, top, bottom line style, [5] tight horizontal, [9] drop shadow, [10] s32 border colour,
	 *  [14] s32 background colour, [18] s32 line thickness, [26] u16 corner width, [28] u16 corner height. */
	static final class Border implements Registry.ObjectProp {
		@Override public boolean claims(Report.Obj o, Path p) {
			if (p.size() != 2 || !p.name(0).equals("Border") || p.key(1) != null || o.rec.kid(237) == null) return false;
			switch (p.name(1)) {
			case "LeftLineStyle": case "RightLineStyle": case "TopLineStyle": case "BottomLineStyle": case "EnableTightHorizontal":
			case "HasDropShadow": case "BorderColor": case "BackgroundColor":
				return true;
			default: return false;
			}
		}

		static void setFlat(Report.Obj o, int at, int size, int value) {
			Layered l = new Layered(Parts.kid(o.rec, 237));
			byte[] f = l.flat(236);
			if (size == 1) Bytes.put8(f, at, value);
			else if (size == 2) Bytes.put16(f, at, value);
			else Bytes.put32(f, at, value);
			l.setFlat(236, f);
			l.commit();
		}

		@Override public void set(Edit e, Report.Obj o, Path p, Object v) throws EditError {
			// a line has one style (left and top, see set): its other sides are not kept (oracle)
			if (o.tag == 170 && (p.is("Border", "RightLineStyle") || p.is("Border", "BottomLineStyle"))) { lineStyle(p, v); return; }
			switch (p.name(1)) {
			case "LeftLineStyle": setFlat(o, 0, 1, lineStyle(p, v)); break;
			case "RightLineStyle": setFlat(o, 1, 1, lineStyle(p, v)); break;
			case "TopLineStyle": setFlat(o, 2, 1, lineStyle(p, v)); break;
			case "BottomLineStyle": setFlat(o, 3, 1, lineStyle(p, v)); break;
			case "EnableTightHorizontal": setFlat(o, 5, 1, Val.bool(p, v) ? 1 : 0); break;
			case "HasDropShadow": setFlat(o, 9, 1, Val.bool(p, v) ? 1 : 0); break;
			case "BorderColor": setFlat(o, 10, 4, Val.color(p, v)); break;
			case "BackgroundColor": setFlat(o, 14, 4, Val.color(p, v)); break;
			default: throw new EditError(e.label() + ": " + p + " cannot be set");
			}
		}
	}

	// ------------------------------------------------------------------------------------------------ FontColor (257 over 256, kid 8)

	/** The font colour records an object's FontColor sets: its own 257, or for a text object every element's. */
	static List<Tslv.Record> fontColors(Report.Obj o) {
		List<Tslv.Record> out = new ArrayList<>();
		Tslv.Record own = Parts.kid(o.rec, 257);
		if (own != null) out.add(own);
		else {
			// every element, as the designer formats a whole text object (the SDK's own FontColor changes only the first)
			for (Rec p : o.rec.kids(192)) for (Rec el : p.kids) {
				Tslv.Record f = Parts.kid(el, 257);
				if (f != null) out.add(f);
			}
		}
		return out;
	}

	/** The 8 font record under a 257 record, found through the model's tree. */
	static Tslv.Record fontOf(Report.Obj o, Tslv.Record fc) {
		List<Rec> all = new ArrayList<>();
		collect(o.rec, all);
		for (Rec r : all) if (r.src == fc) { Rec f = r.kid(8); return f == null ? null : f.src; }
		return null;
	}

	static void collect(Rec r, List<Rec> out) { out.add(r); for (Rec k : r.kids) collect(k, out); }

	static final class FontColor implements Registry.ObjectProp {
		@Override public boolean claims(Report.Obj o, Path p) {
			if (!p.name(0).equals("FontColor") || p.key(0) != null || fontColors(o).isEmpty()) return false;
			if (p.size() == 2 && p.key(1) == null) return p.name(1).equals("Color");
			if (p.size() == 3 && p.name(1).equals("Font") && p.key(2) == null) {
				switch (p.name(2)) {
				case "Name": case "Size": case "Bold": case "Italic": case "Underline": case "Strikethrough": return true;
				default: return false;
				}
			}
			return false;
		}

		@Override public void set(Edit e, Report.Obj o, Path p, Object v) throws EditError {
			for (Tslv.Record fc : fontColors(o)) {
				if (p.size() == 2) {
					int c = Val.color(p, v);
					Layered l = new Layered(fc);
					byte[] b = Bytes.copy(l.ownOf(256));
					Bytes.put32(b, 0, c);
					l.setOwnOf(256, b);
					l.commit();
				} else {
					Tslv.Record f = fontOf(o, fc);
					if (f == null) throw new EditError(e.label() + ": " + p + ": the object has no font record");
					setFont(f, p, v, o.tag == 163, SdkDefaults.on(e));
				}
			}
		}
	}

	/** 8: str name, u8 family, u8 pitch, u8 charset, u16 points, u8, u8 italic, u8, u8 underline, u8, u8 strikeout,
	 *  u16 weight, s32 size in twentieths of a point. */
	static void setFont(Tslv.Record f, Path p, Object v, boolean designer) throws EditError { setFont(f, p, v, false, designer); }

	/** designer: the SDK keeps a size of 12. */
	static void setFont(Tslv.Record f, Path p, Object v, boolean sub, boolean designer) throws EditError {
		byte[] b = f.body();
		int n = Bytes.strSize(b, 0);
		switch (p.last()) {
		case "Name": {
			String s = Val.text(p, v);
			b = Bytes.setStr(b, 0, s == null ? "" : s);
			break;
		}
		case "Size": {
			double s = Val.number(p, v);
			if (s <= 0 || s > 1638) throw new EditError("The font size " + s + " is not valid.");
			// the runtime stores a size of 12 as 10 (oracle: FontColor.Font.Size 12 reads back 10 on text and field
			// objects and text elements; 12.5, 11, 14 are kept)
			if (s == 12 && !designer) s = 10;
			// a subreport object's font size is whole points (oracle: 12.5 reads back 12)
			if (sub) s = Math.floor(s);
			Bytes.put16(b, n + 3, (int) Math.round(s));
			Bytes.put32(b, n + 13, (int) Math.round(s * 20));
			break;
		}
		case "Bold": Bytes.put16(b, n + 11, Val.bool(p, v) ? 700 : 400); break;
		case "Italic": b[n + 6] = (byte) (Val.bool(p, v) ? 1 : 0); break;
		case "Underline": b[n + 8] = (byte) (Val.bool(p, v) ? 1 : 0); break;
		case "Strikethrough": b[n + 10] = (byte) (Val.bool(p, v) ? 1 : 0); break;
		default: throw new EditError(Val.pre(p) + " cannot be set");
		}
		f.setBody(b);
	}

	// ------------------------------------------------------------------------------------------------ text object flags (165 own)

	/** 165 own: [3] suppress if duplicated, [5] suppress embedded field blank lines, [6..7] u16 maximum lines. */
	static final class TextFlags implements Registry.ObjectProp {
		@Override public boolean claims(Report.Obj o, Path p) {
			if (p.size() != 1 || p.key(0) != null || (o.tag != 165 && o.tag != 167)) return false;
			return p.is("EnableSuppressIfDuplicated") || p.is("SuppressEmbeddedFieldBlankLines") || p.is("MaxNumberOfLines");
		}

		@Override public void set(Edit e, Report.Obj o, Path p, Object v) throws EditError {
			Layered l = new Layered(o.rec.src);
			byte[] b = Bytes.copy(l.own(0));
			switch (p.name(0)) {
			case "EnableSuppressIfDuplicated": b[3] = (byte) (Val.bool(p, v) ? 1 : 0); break;
			case "SuppressEmbeddedFieldBlankLines": b[5] = (byte) (Val.bool(p, v) ? 1 : 0); break;
			default: Bytes.put16(b, 6, Val.integer(p, v)); break;
			}
			l.setOwn(0, b);
			l.commit();
		}
	}

	// ------------------------------------------------------------------------------------------------ FieldFormat (234)

	static final String[] NEGATIVE = {"NotNegative", "LeadingMinus", "TrailingMinus", "Bracketed"};
	static final String[] ROUNDING = {"NoRounding", "TenBillionth", "Billionth", "HundredMillionth", "TenMillionth", "Millionth",
			"HundredThousandth", "TenThousandth", "Thousandth", "Hundredth", "Tenth", "Unit", "Ten", "Hundred", "Thousand",
			"TenThousand", "HundredThousand", "Million"};
	static final String[] CURRENCY = {"NoSymbol", "FixedSymbol", "FloatingSymbol"};
	static final String[] CURRENCY_POSITION = {"LeadingCurrencyOutsideNegative", "LeadingCurrencyInsideNegative",
			"TrailingCurrencyOutsideNegative", "TrailingCurrencyInsideNegative"};
	static final String[] DATE_ORDER = {"YearMonthDay", "DayMonthYear", "MonthDayYear"};
	static final String[] YEAR = {"ShortYear", "LongYear", "NoYear"};
	static final String[] MONTH = {"NumericMonth", "LeadingZeroNumericMonth", "ShortMonth", "LongMonth", "NoMonth"};
	static final String[] DAY = {"NumericDay", "LeadingZeroNumericDay", "NoDay"};
	static final String[] DATE_SYSTEM = {"LongDate", "ShortDate", "NotUsingDefaults"};
	static final String[] TIME_BASE = {"12Hour", "24Hour"};
	static final String[] AMPM = {"Before", "After"};
	static final String[] HOUR = {"NumericHour", "NoLeadingZeroNumericHour", "NoHour"};
	static final String[] MINUTE = {"NumericMinute", "NoLeadingZeroNumericMinute", "NoMinute"};
	static final String[] SECOND = {"NumericSecond", "NoLeadingZeroNumericSecond", "NoSecond"};
	static final String[] DATE_TIME = {"DateThenTime", "TimeThenDate", "DateOnly", "TimeOnly"};
	static final String[] TEXT_FORMAT = Val.type(new String[] {"StandardText", "RTFText", "HTMLText"}, "TextFormat");
	static final String[] BOOLEAN_OUTPUT = {"TrueOrFalse", "TOrF", "YesOrNo", "YOrN", "OneOrZero"};
	static final String[] READING_ORDER = Val.type(new String[] {"LeftToRight", "RightToLeft"}, "ReadingOrder");
	static final String[] CALENDAR = {null, "GregorianCalendar", "GregorianUSCalendar", "JapaneseCalendar", "TaiwaneseCalendar",
			"KoreanCalendar", "HijriCalendar", "ThaiCalendar", "HebrewCalendar", "GregorianMEFrenchCalendar",
			"GregorianArabicCalendar", "GregorianXlitEnglishCalendar", "GregorianXlitFrenchCalendar"};
	static final String[] ENCLOSURE = {"none", "inParentheses", "inFWParentheses", "inSquareBrackets", "inFWSquareBrackets"};
	static final String[] DOW_TYPE = {"ShortType", "LongType", "NoType"};
	static final String[] ERA = {"ShortEra", "LongEra", "NoEra"};

	/** A field format's part: the record tag in 234, its base tag (where the flat fields start). */
	static int[] part(String name) {
		switch (name) {
		case "CommonFormat": return new int[] {241, 240};
		case "NumericFormat": return new int[] {249, 248};
		case "BooleanFormat": return new int[] {239, 238};
		case "DateFormat": return new int[] {243, 242};
		case "TimeFormat": return new int[] {247, 246};
		case "DateTimeFormat": return new int[] {245, 244};
		case "StringFormat": return new int[] {251, 250};
		default: return null;
		}
	}

	static final class FieldFormat implements Registry.ObjectProp {
		@Override public boolean claims(Report.Obj o, Path p) {
			if (p.size() != 3 || !p.name(0).equals("FieldFormat") || p.key(2) != null || o.rec.kid(234) == null) return false;
			int[] pt = part(p.name(1));
			if (pt == null) return false;
			// inspect shows only the parts of the field's value type
			Map<?, ?> ff = null;
			return pt != null && setter(p.name(1), p.name(2)) != null;
		}

		@Override public void set(Edit e, Report.Obj o, Path p, Object v) throws EditError {
			Rec ff = o.rec.kid(234);
			int[] pt = part(p.name(1));
			// inspect shows only the formats of the field's value type: the rest is not there to set
			Object shown = null;
			rptkit.core.Json.Obj j = Parts.inspect(e, "object:" + o.name);
			if (j != null && j.get("FieldFormat") instanceof Map) shown = ((Map<?, ?>) j.get("FieldFormat")).get(p.name(1));
			if (shown == null) throw new EditError(e.label() + ": " + p + ": the field's format has no " + p.name(1) + " (its value type is " + j.get("FieldValueType") + ")");
			List<Rec> recs = ff.kids(pt[0]);
			if (recs.isEmpty()) throw new EditError(e.label() + ": " + p + ": the field format has no record for it");
			// two 249s: the currency format, then the number format; both follow
			for (Rec r : recs) {
				Layered l = new Layered(r.src);
				byte[] f = l.flat(pt[1]);
				f = setter(p.name(1), p.name(2)).apply(f, p, v);
				l.setFlat(pt[1], f);
				l.commit();
			}
		}
	}

	interface FlatSetter { byte[] apply(byte[] f, Path p, Object v) throws EditError; }

	static FlatSetter u8(int at, String[] names) { return (f, p, v) -> { f[at] = (byte) Val.enumeration(p, v, names); return f; }; }

	static FlatSetter flag(int at, boolean inverted) { return (f, p, v) -> { f[at] = (byte) (Val.bool(p, v) ^ inverted ? 1 : 0); return f; }; }

	/** The n-th str from a start offset (0 = the one at start). */
	static int strAt(byte[] f, int start, int n) { int o = start; for (int i = 0; i < n; i++) o += Bytes.strSize(f, o); return o; }

	static FlatSetter str(int start, int n) { return (f, p, v) -> Bytes.setStr(f, strAt(f, start, n), nz(Val.text(p, v))); }

	static FlatSetter setter(String part, String name) {
		switch (part) {
		case "CommonFormat":
			switch (name) {
			case "EnableSuppressIfDuplicated": return flag(1, false);
			case "EnableSystemDefault": return flag(3, false);
			default: return null;
			}
		case "NumericFormat":
			switch (name) {
			case "EnableSuppressIfZero": return flag(1, false);
			case "NegativeFormat": return u8(2, NEGATIVE);
			case "ThousandsSeparator": return flag(4, false);
			case "EnableUseLeadZero": return flag(6, false);
			case "NDecimalPlaces": return (f, p, v) -> { int d = Val.integer(p, v); if (d < 0 || d > 10) throw new EditError(Val.pre(p) + ": " + d + " is out of range"); f[8] = (byte) d; return f; };
			case "RoundingFormat": return u8(9, ROUNDING);
			case "CurrencySymbolFormat": return u8(10, CURRENCY);
			case "OneCurrencySymbolPerPage": return flag(12, false);
			case "CurrencyPosition": return u8(13, CURRENCY_POSITION);
			case "ThousandSymbol": return str(14, 0);
			case "DecimalSymbol": return str(14, 1);
			case "CurrencySymbol": return str(14, 2);
			case "AllowFieldClipping": return (f, p, v) -> { f[strAt(f, 14, 3) + 1] = (byte) (Val.bool(p, v) ? 1 : 0); return f; };
			case "UseAccountingFormat": return (f, p, v) -> { f[strAt(f, 14, 3) + 3] = (byte) (Val.bool(p, v) ? 1 : 0); return f; };
			case "DisplayReverseSign": return (f, p, v) -> { f[strAt(f, 14, 3) + 5] = (byte) (Val.bool(p, v) ? 1 : 0); return f; };
			case "ZeroValueString": return (f, p, v) -> { String s = Val.text(p, v); return Bytes.setStr(f, strAt(f, 14, 3) + 6, s == null ? "<Default Format>" : s); };
			default: return null;
			}
		case "BooleanFormat":
			return name.equals("OutputFormat") ? u8(0, BOOLEAN_OUTPUT) : null;
		case "DateFormat":
			switch (name) {
			case "DateOrder": return u8(0, DATE_ORDER);
			case "YearFormat": return u8(1, YEAR);
			case "MonthFormat": return u8(2, MONTH);
			case "DayFormat": return u8(3, DAY);
			case "DayOfWeekType": return u8(4, DOW_TYPE);
			case "SystemDefaultType": return u8(5, DATE_SYSTEM);
			case "EraType": return u8(6, ERA);
			case "CalendarType": return u8(7, CALENDAR);
			case "DatePrefixSeparator": return str(8, 0);
			case "DateFirstSeparator": return str(8, 1);
			case "DateSecondSeparator": return str(8, 2);
			case "DateSuffixSeparator": return str(8, 3);
			case "DayOfWeekSeparator": return str(8, 4);
			case "DayOfWeekPosition": return (f, p, v) -> { f[strAt(f, 8, 5)] = (byte) Val.enumeration(p, v, new String[] {"LeadingPosition", "TrailingPosition"}); return f; };
			case "DayOfWeekEnclosure": return (f, p, v) -> { f[strAt(f, 8, 5) + 1] = (byte) Val.enumeration(p, v, ENCLOSURE); return f; };
			default: return null;
			}
		case "TimeFormat":
			switch (name) {
			case "TimeBase": return u8(0, TIME_BASE);
			case "AMPMFormat": return u8(1, AMPM);
			case "HourFormat": return u8(2, HOUR);
			case "MinuteFormat": return u8(3, MINUTE);
			case "SecondFormat": return u8(4, SECOND);
			case "AMString": return str(5, 0);
			case "PMString": return str(5, 1);
			case "HourMinuteSeparator": return str(5, 2);
			case "MinuteSecondSeparator": return str(5, 3);
			default: return null;
			}
		case "DateTimeFormat":
			switch (name) {
			case "DateTimeOrder": return u8(0, DATE_TIME);
			case "DateTimeSeparator": return str(1, 0);
			default: return null;
			}
		case "StringFormat":
			switch (name) {
			case "MaxNumberOfLines": return (f, p, v) -> { Bytes.put16(f, 13, Val.integer(p, v)); return f; };
			case "TextFormat": return u8(15, TEXT_FORMAT);
			case "CharacterSpacing": return (f, p, v) -> { Bytes.put32(f, 21, Val.integer(p, v)); return f; };
			case "ReadingOrder": return u8(25, READING_ORDER);
			default: return null;
			}
		default: return null;
		}
	}

	static String lower(String s) { return s.toLowerCase(Locale.ROOT); }
}
