package rptkit.core.edit;

import java.util.Map;
import rptkit.core.model.Rec;
import rptkit.core.model.Report;

/**
 * "set section:<name>" and "set area:<name>": Height and Name, and the Section Expert (Format.*).
 *
 * Records (FORMAT.txt sections 4 and 5): a section is a 141..153 wrapper over 140 (s32 height, s32, str name); an
 * area is a 138 (u16, s32 section count, str name) inside its 130..136 pair. Both hold a 255 over 254, the Section
 * Expert: [6] visible, [8] show for drill-down, [10] new page before, [12] new page after, [14] keep together,
 * [16] suppress if blank, [18] reset page number after, [20] print at bottom of page, [22] underlay, [23..26] s32
 * background colour (-1 none), [35] str CSS class, then 5 bytes, then u8 relative positions. A group area pair's 136
 * own [1] repeats the group header on each page, [3] keeps the group together.
 */
public final class SectionHandlers {
	private SectionHandlers() {}

	public static void register(Registry r) {
		r.verb("set", "section", e -> set(e, "section"));
		r.verb("set", "area", e -> set(e, "area"));
		r.partProp(new Expert());
		r.partProp(new HeightName());
	}

	static void set(Edit e, String kind) throws EditError {
		Object part = kind.equals("section") ? Parts.section(e.scope, e.name) : Parts.area(e.scope, e.name);
		if (part == null) throw new EditError(e.label() + ": no " + kind + " " + e.name);
		Map<String, Object> values = e.values();
		java.util.List<String> keys = Edit.hashOrder(values.keySet());
		for (int i = 0; i < keys.size(); i++) if (keys.get(i).equals("Name")) keys.add(0, keys.remove(i));
		String current = kind.equals("section") ? ((Report.Section) part).name : ((Report.Area) part).name;
		// a height the section cannot take fails the whole edit before anything changes (oracle: Name and a too small
		// Height in one edit leaves the name as it was)
		if (part instanceof Report.Section && values.get("Height") != null) {
			Object hv = values.get("Height");
			if (hv instanceof Number) new HeightName().checkHeight(e, (Report.Section) part, ((Number) hv).intValue());
		}
		Registry reg = Registry.get();
		for (String k : keys) {
			Path p = new Path(k);
			part = kind.equals("section") ? Parts.section(e.scope(), current) : Parts.area(e.scope(), current);
			Registry.PartProp h = reg.partProp(kind, p);
			if (h == null && p.size() == 1)
				throw new EditError(e.label() + ": " + k + (kind.equals("section") ? ": a section has Height, Name, Index and Format.<property>" : ": an area has Name and Format.<property>"));
			if (h == null) throw Parts.noProperty(e, kind + ":" + current, p);
			h.set(e, part, p, values.get(k));
			try {
				e.doc.reload();
			} catch (java.io.IOException x) {
				throw new EditError(e.label() + ": " + k + ": the edited report no longer reads (" + x.getMessage() + ")");
			}
			if (p.is("Name")) current = Val.text(p, values.get(k));
		}
		if (SdkDefaults.on(e)) {
			Object now = kind.equals("section") ? Parts.section(e.scope(), current) : Parts.area(e.scope(), current);
			if (now != null) ConditionHandlers.sdkOrder(e, java.util.Collections.singletonList(expertOf(now)));
		}
		e.change(e.label() + ": set " + String.join(", ", Edit.hashOrder(values.keySet())));
	}

	/**
	 * The detail area's multiple-column settings: 102 own [0] bit 1 formats the detail area in columns; the 108 page
	 * layout (kid of 102) own: str, str, s32 detail width, s32 height, s32 horizontal gap, s32 vertical gap, u8 down
	 * then across, u8, u8 format groups with multiple columns (as the model reads them).
	 */
	static boolean columns(Edit e, Report.Area a, Path p, Object v) throws EditError {
		String n = p.name(1);
		switch (n) {
		case "EnableFormatGroupWithMultipleColumn": case "EnableMultipleColumnFormatting": case "DetailWidth":
		case "HorizontalGap": case "VerticalGap": case "DetailPrintDirection": break;
		default: return false;
		}
		if (!a.kind.equals("Detail")) throw Parts.noProperty(e, "area:" + a.name, p);
		Report r = e.scope();
		if (n.equals("EnableMultipleColumnFormatting")) {
			Layered l = new Layered(r.body.src);
			byte[] b = Bytes.copy(l.own(0));
			b[0] = (byte) (Val.bool(p, v) ? (b[0] | 2) : (b[0] & ~2));
			l.setOwn(0, b);
			l.commit();
			return true;
		}
		Rec k = r.body.kid(108);
		if (k == null) throw new EditError(e.label() + ": " + p + ": the report has no page layout record");
		Layered l = new Layered(k.src);
		byte[] b = Bytes.copy(l.own(0));
		int o = Bytes.strSize(b, 0);
		o += Bytes.strSize(b, o);
		switch (n) {
		case "DetailWidth": Bytes.put32(b, o, Val.integer(p, v)); break;
		case "HorizontalGap": Bytes.put32(b, o + 8, Val.integer(p, v)); break;
		case "VerticalGap": Bytes.put32(b, o + 12, Val.integer(p, v)); break;
		case "DetailPrintDirection": b[o + 16] = (byte) Val.enumeration(p, v, DIRECTION); break;
		default: {
			// kept only while the detail area is formatted in columns (oracle: AccountBalance, Documents)
			boolean on = Val.bool(p, v);
			if (!a.multipleColumns) return true;
			b[o + 18] = (byte) (on ? 1 : 0);
			break;
		}
		}
		l.setOwn(0, b);
		l.commit();
		return true;
	}

	static final String[] DIRECTION = Val.type(new String[] {"AcrossThenDown", "DownThenAcross"}, "DetailPrintDirection");

	static Rec expertOf(Object part) {
		Rec r = part instanceof Report.Section ? ((Report.Section) part).rec : ((Report.Area) part).rec;
		return r.kid(255);
	}

	static final class HeightName implements Registry.PartProp {
		@Override public boolean claims(String kind, Path p) {
			if (p.size() != 1 || p.key(0) != null) return false;
			return p.is("Name") || (kind.equals("section") && p.is("Height"));
		}

		/** A section's height may not be negative nor lower than its objects reach (oracle: a section whose text runs from 1380 to 1601 refuses 900). */
		void checkHeight(Edit e, Report.Section s, int h) throws EditError {
			if (h < 0) throw new EditError(e.label() + ": The section height is not valid.");
			for (Report.Obj o : s.objects) {
				int reach = o.tag == 170 || o.tag == 172 ? (NewObjects.sameSection(o) ? Math.max(o.top, o.bottom) : o.top) : o.top + Math.max(0, o.height);
				if (h < reach) throw new EditError(e.label() + ": The section height is not valid.");
			}
		}

		@Override public void set(Edit e, Object part, Path p, Object v) throws EditError {
			if (part instanceof Report.Section) {
				Report.Section s = (Report.Section) part;
				Layered l = new Layered(s.rec.src);
				byte[] b = Bytes.copy(l.ownOf(140));
				if (p.is("Height")) {
					int h = Val.integer(p, v);
					checkHeight(e, s, h);
					Bytes.put32(b, 0, h);
				} else {
					String n = Val.text(p, v);
					if (n == null || n.isEmpty()) throw new EditError(e.label() + ": Name: a section needs a name");
					Report.Section other = Parts.section(e.scope(), n);
					if (other != null && other != s && other.name.equals(n)) throw new EditError(e.label() + ": Name: there is already a section " + n);
					b = Bytes.setStr(b, 8, n);
				}
				l.setOwnOf(140, b);
				l.commit();
			} else {
				Report.Area a = (Report.Area) part;
				String n = Val.text(p, v);
				if (n == null || n.isEmpty()) throw new EditError(e.label() + ": Name: an area needs a name");
				Layered l = new Layered(a.rec.src);
				byte[] b = Bytes.copy(l.own(0));
				b = Bytes.setStr(b, 6, n);
				l.setOwn(0, b);
				l.commit();
			}
		}
	}

	static final class Expert implements Registry.PartProp {
		@Override public boolean claims(String kind, Path p) {
			if (p.size() != 2 || !p.name(0).equals("Format") || p.key(1) != null) return false;
			switch (p.name(1)) {
			case "EnableSuppress": case "EnableKeepTogether": case "EnableNewPageBefore": case "EnableNewPageAfter":
			case "EnableResetPageNumberAfter": case "EnablePrintAtBottomOfPage": case "BackgroundColor":
				return true;
			case "EnableSuppressIfBlank": case "EnableUnderlaySection": case "EnableRelativePositions": case "CssClass":
				return kind.equals("section");
			case "EnableHideForDrillDown": case "EnableKeepGroupTogether": case "EnableRepeatGroupHeader":
			case "EnableFormatGroupWithMultipleColumn": case "EnableMultipleColumnFormatting": case "DetailWidth":
			case "HorizontalGap": case "VerticalGap": case "DetailPrintDirection":
				return kind.equals("area");
			default: return false;
			}
		}

		@Override public void set(Edit e, Object part, Path p, Object v) throws EditError {
			if (part instanceof Report.Area && (p.name(1).equals("EnableKeepGroupTogether") || p.name(1).equals("EnableRepeatGroupHeader"))) {
				Report.Area a = (Report.Area) part;
				if (a.pair == null || a.pair.tag != 136) throw new EditError(e.label() + ": " + p + ": only a group's areas have it");
				Layered l = new Layered(a.pair.src);
				byte[] b = Bytes.copy(l.own(0));
				b[p.name(1).equals("EnableRepeatGroupHeader") ? 1 : 3] = (byte) (Val.bool(p, v) ? 1 : 0);
				l.setOwn(0, b);
				l.commit();
				return;
			}
			if (part instanceof Report.Area && columns(e, (Report.Area) part, p, v)) return;
			Rec x = expertOf(part);
			if (x == null) throw new EditError(e.label() + ": " + p + ": no Section Expert record");
			Layered l = new Layered(x.src);
			byte[] b = Bytes.copy(l.ownOf(254));
			switch (p.name(1)) {
			case "EnableSuppress": b[6] = (byte) (Val.bool(p, v) ? 0 : 1); break;
			case "EnableHideForDrillDown": b[8] = (byte) (Val.bool(p, v) ? 0 : 1); break;
			case "EnableNewPageBefore": b[10] = (byte) (Val.bool(p, v) ? 1 : 0); break;
			case "EnableNewPageAfter": b[12] = (byte) (Val.bool(p, v) ? 1 : 0); break;
			case "EnableKeepTogether": b[14] = (byte) (Val.bool(p, v) ? 1 : 0); break;
			case "EnableSuppressIfBlank": b[16] = (byte) (Val.bool(p, v) ? 1 : 0); break;
			case "EnableResetPageNumberAfter": b[18] = (byte) (Val.bool(p, v) ? 1 : 0); break;
			case "EnablePrintAtBottomOfPage": b[20] = (byte) (Val.bool(p, v) ? 1 : 0); break;
			case "EnableUnderlaySection": b[22] = (byte) (Val.bool(p, v) ? 1 : 0); break;
			case "BackgroundColor": Bytes.put32(b, 23, v == null ? -1 : Val.color(p, v)); break;
			case "CssClass": b = Bytes.setStr(b, 35, ObjectHandlers.nz(Val.text(p, v))); break;
			case "EnableRelativePositions": {
				int at = 35 + Bytes.strSize(b, 35) + 5;
				b[at] = (byte) (Val.bool(p, v) ? 1 : 0);
				break;
			}
			default: throw new EditError(e.label() + ": " + p + " cannot be set");
			}
			l.setOwnOf(254, b);
			l.commit();
		}
	}
}
