package rptkit.core.edit;

import java.util.List;
import rptkit.core.Compact;
import rptkit.core.CrossTabInspect;
import rptkit.core.Tslv;
import rptkit.core.model.Rec;
import rptkit.core.model.Report;

/**
 * "set object:<cross-tab>" for the cross-tab's own settings, and the objects inside it ("object:<cross-tab>/<name>").
 *
 * Records (see CrossTabInspect): 184 own flags (Customize Style), 185 own grand totals; per level 206 (columns) / 210
 * (rows) over 204/205 over 203 ([0..3] background colour, the alias string at [27]); the level's 223 > 229 group
 * (field, 6 bytes: [3] date condition, [4] and [5] the order; after the hidden formula names u16 flags: suppress
 * subtotal, suppress label).
 *
 * What changes the cross-tab's layout (cell margins, summary labels and their direction, indents, a group's field, a
 * summary) needs the runtime, which works the layout out again; the edit is refused. So is a cell's size.
 *
 * Learned from oracle saves (probes ct/probe*, notes ct/NOTES.txt):
 * - a style flag other than the grid lines also sets the four u16 at 185 own [12..19] to 1;
 * - a level's SuppressSubtotalEnabled or SuppressLabelEnabled that changes resets the font name of its group value and
 *   total label to Verdana and their size to 10 pt (the runtime makes them again);
 * - a group's order or date condition that is set gives its total label a Left alignment if it had none;
 * - any set on a summary cell sets its numeric format's flat byte 13;
 * - a cell's Left and Top are taken and change nothing.
 */
public final class CrossTabHandlers {
	private CrossTabHandlers() {}

	public static void register(Registry r) {
		r.objectProp(new Settings());
		r.objectProp(new PartGeometry());
		r.objectProp(new Move());
		r.objectProp(new Rename());
	}

	/**
	 * Moving or renaming a cross-tab makes the runtime lay it out again, and that turns a suppressed subtotal back on
	 * (oracle: B1Budget_Q, any Left, Top or Name: Columns[0].SuppressSubtotalEnabled true -> false). A cross-tab with a
	 * suppressed subtotal is left to the runtime then.
	 */
	static void relayout(Edit e, Report.Obj o, Path p) throws EditError {
		for (boolean rows : new boolean[] {true, false}) {
			for (Rec lv : levels(o, rows)) {
				if (grandTotal(lv)) continue;
				Rec g = lv.find(229);
				byte[] b = new Layered(g.src).own(0);
				int at = flagsAt(b);
				if (at >= 0 && Bytes.u8(b, at + 2) != 0)
					throw runtime(e, p.text, "Crystal Reports lays the cross-tab out again and turns its suppressed subtotals back on");
			}
		}
	}

	/** A cross-tab's Name: see relayout; the shared handler renames it. */
	static final class Rename implements Registry.ObjectProp {
		@Override public boolean claims(Report.Obj o, Path p) {
			return o.tag == 185 && p.size() == 1 && p.key(0) == null && p.is("Name");
		}

		@Override public void set(Edit e, Report.Obj o, Path p, Object v) throws EditError {
			if (!o.name.equals(Val.text(p, v))) relayout(e, o, p);
			for (Registry.ObjectProp h : Registry.get().objectProps) {
				if (h != this && h.claims(o, p)) {
					h.set(e, o, p, v);
					return;
				}
			}
		}
	}

	static EditError runtime(Edit e, String key, String why) {
		return new EditError(e.label() + ": " + key + ": not possible in RptKit (use the Crystal Reports designer; " + why + ")");
	}

	static final String[] SIMPLE = {"ShowGridlines", "KeepColumnsTogetherEnabled", "RepeatRowLabelsEnabled",
			"SuppressEmptyColumnsEnabled", "SuppressEmptyRowsEnabled", "SuppressColumnGrandTotalsEnabled",
			"SuppressRowGrandTotalsEnabled", "RowLabelIndentWidth"};
	static final String[] LAYOUT = {"ShowCellMarginsEnabled", "ShowSummaryLabels", "SummarizedFieldDirection",
			"IndentRowLabelsEnabled", "IndentColumnLabelsEnabled", "ColumnLabelIndentHeight", "GridLineFormattingInfo",
			"ColumnTotalsOnTopEnabled", "RowTotalsOnLeftEnabled"};

	static boolean in(String[] names, String n) {
		for (String x : names) if (x.equals(n)) return true;
		return false;
	}

	/** The cross-tab's settings: CrossTabFormat.CrossTabStyle.*, Rows[i].*, Columns[i].*, CrossTabDefinition.*Groups[i].* */
	static final class Settings implements Registry.ObjectProp {
		@Override public boolean claims(Report.Obj o, Path p) {
			if (o.tag != 185 || p.size() < 2) return false;
			String n0 = p.name(0);
			if (n0.equals("CrossTabFormat")) return p.size() == 3 && p.name(1).equals("CrossTabStyle") && (in(SIMPLE, p.name(2)) || in(LAYOUT, p.name(2)));
			if (n0.equals("Rows") || n0.equals("Columns")) {
				return p.size() == 2 && p.index(0) >= 0 && (p.is(n0, "BackgroundColor") || p.is(n0, "AliasForFormulas")
						|| p.is(n0, "SuppressSubtotalEnabled") || p.is(n0, "SuppressLabelEnabled"));
			}
			if (n0.equals("CrossTabDefinition")) {
				if (p.size() < 3 || p.index(1) < 0) return false;
				String n1 = p.name(1);
				if (n1.equals("RowGroups") || n1.equals("ColumnGroups"))
					return p.is(n0, n1, "Sort", "Direction") || p.is(n0, n1, "Options", "DateCondition") || p.is(n0, n1, "ConditionField");
				if (n1.equals("SummaryFields")) return p.starts(n0, n1, "SummaryField");
			}
			return false;
		}

		@Override public void set(Edit e, Report.Obj o, Path p, Object v) throws EditError {
			String n0 = p.name(0);
			if (n0.equals("CrossTabFormat")) style(e, o, p, v);
			else if (n0.equals("Rows") || n0.equals("Columns")) level(e, o, p, v);
			else if (p.name(1).equals("SummaryFields")) throw runtime(e, p.text, "Crystal Reports makes the cross-tab's summaries again");
			else group(e, o, p, v);
		}
	}

	// ------------------------------------------------------------------------------------------------ style

	static void style(Edit e, Report.Obj o, Path p, Object v) throws EditError {
		String n = p.name(2);
		if (in(LAYOUT, n)) {
			// check the value as the runtime does, then refuse
			if (n.equals("SummarizedFieldDirection")) Val.enumeration(p, v, DIRECTIONS);
			else if (!n.equals("GridLineFormattingInfo") && !n.equals("ColumnLabelIndentHeight")) Val.bool(p, v);
			throw runtime(e, p.text, "Crystal Reports lays the cross-tab out again");
		}
		Layered l = new Layered(o.rec.src);
		byte[] a = Bytes.copy(l.ownOf(184));
		byte[] b = Bytes.copy(l.ownOf(185));
		// the flags follow the cross-tab's corner, whose two values take 4 bytes each from 0x8000 on
		int x0 = Compact.extra(a, 16, 2);
		if (n.equals("RowLabelIndentWidth")) {
			int w = Val.integer(p, v);
			if (Bytes.u8(a, 40 + x0) != 0) throw runtime(e, p.text, "with row labels indented, Crystal Reports lays the cross-tab out again");
			Bytes.put32(a, 41 + x0, w);
		} else {
			boolean x = Val.bool(p, v);
			switch (n) {
			case "ShowGridlines": Bytes.put16(a, 0, x ? 1 : 0); Bytes.put16(a, 2, x ? 1 : 0); break;
			case "KeepColumnsTogetherEnabled": Bytes.put16(a, 21 + x0, x ? 1 : 0); break;
			case "RepeatRowLabelsEnabled": Bytes.put16(a, 23 + x0, x ? 1 : 0); break;
			case "SuppressEmptyColumnsEnabled": Bytes.put16(a, 25 + x0, x ? 1 : 0); break;
			case "SuppressEmptyRowsEnabled": Bytes.put16(a, 27 + x0, x ? 1 : 0); break;
			case "ColumnTotalsOnTopEnabled": Bytes.put16(a, 35 + x0, x ? 1 : 0); break;
			case "RowTotalsOnLeftEnabled": Bytes.put16(a, 37 + x0, x ? 1 : 0); break;
			case "SuppressColumnGrandTotalsEnabled": Bytes.put16(b, 0, x ? 1 : 0); break;
			case "SuppressRowGrandTotalsEnabled": Bytes.put16(b, 2, x ? 1 : 0); break;
			default: throw new EditError(e.label() + ": " + p.text + " cannot be set");
			}
		}
		// four u16 the runtime sets from ShowGridlines on a style edit (B1Budget_Q, grid lines shown: 1; the balance
		// sheet, not shown: 0, and the runtime reads the grid lines as shown when they are 1)
		int grid = Bytes.u8(a, 1) != 0 ? 1 : 0;
		if (b.length >= 20) for (int i = 12; i < 20; i += 2) Bytes.put16(b, i, grid);
		l.setOwnOf(184, a);
		l.setOwnOf(185, b);
		l.commit();
	}

	static final String[] DIRECTIONS = Val.type(new String[] {"Vertical", "Horizontal"}, "SummarizedFieldDirection");

	// ------------------------------------------------------------------------------------------------ rows and columns

	/** The levels of an axis in the order Rows and Columns list them: the groups outermost first, the grand total last. */
	static List<Rec> levels(Report.Obj o, boolean rows) {
		List<Rec> all = new java.util.ArrayList<>(), out = new java.util.ArrayList<>();
		for (Rec k : o.rec.kids) if (k.tag == (rows ? 210 : 206)) all.add(k);
		for (int i = 1; i < all.size(); i++) out.add(all.get(i));
		if (!all.isEmpty()) out.add(all.get(0));
		return out;
	}

	static Rec level(Edit e, Report.Obj o, String axis, int i) throws EditError {
		List<Rec> ls = levels(o, axis.equals("Rows"));
		if (i >= ls.size()) throw new EditError(e.label() + ": Index " + i + " out of bounds for length " + ls.size());
		return ls.get(i);
	}

	static boolean grandTotal(Rec level) {
		Rec g = level.find(229);
		return g == null || g.cur().s().isEmpty();
	}

	static void level(Edit e, Report.Obj o, Path p, Object v) throws EditError {
		String axis = p.name(0), n = p.name(1);
		Rec lv = level(e, o, axis, p.index(0));
		boolean total = grandTotal(lv);
		switch (n) {
		case "BackgroundColor": {
			int c = Val.color(p, v);
			Layered l = new Layered(lv.src);
			byte[] b = Bytes.copy(l.ownOf(203));
			Bytes.put32(b, 0, c);
			l.setOwnOf(203, b);
			l.commit();
			return;
		}
		case "AliasForFormulas": {
			String s = Val.text(p, v);
			if (total) return; // the runtime takes it and keeps none
			Layered l = new Layered(lv.src);
			byte[] b = l.ownOf(203);
			// after the level's size and box, compact values (rptkit.core.Compact)
			int at = 27 + Compact.extra(b, 4, 4);
			if (b.length < at + 4) throw new EditError(e.label() + ": " + p.text + " cannot be set");
			l.setOwnOf(203, Bytes.setStr(b, at, s == null ? "" : s));
			l.commit();
			return;
		}
		default: {
			boolean x = Val.bool(p, v);
			if (total) return; // as the runtime: taken, nothing changes
			Rec g = lv.find(229);
			Layered l = new Layered(g.src);
			byte[] b = Bytes.copy(l.own(0));
			int at = flagsAt(b);
			if (at < 0) throw new EditError(e.label() + ": " + p.text + " cannot be set");
			int off = at + (n.equals("SuppressSubtotalEnabled") ? 2 : 6);
			byte[] old = Bytes.copy(g.src.body());
			boolean was = Bytes.u16(b, off) != 0;
			// a changed flag makes the runtime make the level's labels again with default formats; a group label
			// with a field format of its own would get the default one (date and time formats too): left to the
			// runtime (harness ct_held 71, B1Budget_M)
			if (was != x && customFormat(lv)) throw runtime(e, p.text, "Crystal Reports makes the level's labels again with the default field format");
			// the flag is the first byte of the pair (the runtime writes 01 00; the oracle reads 00 01 as off and a
			// report with 00 01 there does not open: harness case ct_set 13)
			b[off] = (byte) (x ? 1 : 0);
			b[off + 1] = 0;
			l.setOwn(0, b);
			l.commit();
			mirror(e, old, g.src.body());
			if (was != x) resetLabelFonts(lv);
			return;
		}
		}
	}

	/**
	 * A report with saved data keeps a copy of each cross-tab group (229) in its DataSourceManager, and the runtime
	 * reads the group from there: a group changed in Contents is changed in the copies that were the same (oracle:
	 * balance sheet base_2, a descending column group; without this the runtime reads the old order).
	 */
	static void mirror(Edit e, byte[] old, byte[] now) {
		if (java.util.Arrays.equals(old, now)) return;
		String st = e.scope().storage;
		boolean hit = false;
		for (rptkit.core.Tslv.Record r : SectionAddHandlers.gridRecords(e, st, "DataSourceManager", 229)) {
			if (!java.util.Arrays.equals(r.body(), old)) continue;
			r.setBody(Bytes.copy(now));
			hit = true;
		}
		if (!hit) return;
		for (rptkit.core.Report.Part p : e.doc.src.codec.parts)
			if (p.storage().equals(st) && p.base().equals("DataSourceManager"))
				for (rptkit.core.Report.Segment g : p.segments) if (g.records != null) g.edited = true;
	}

	/** Where the u16 flags after the group's hidden formula names start (after three more u16), or -1. */
	static int flagsAt(byte[] b) {
		rptkit.core.model.Cur c = new rptkit.core.model.Cur(b, 0);
		c.s();
		c.skip(6);
		c.s();
		c.skip(4);
		c.s();
		c.s();
		c.skip(3);
		c.s();
		c.skip(6);
		return c.p + 2 <= b.length ? c.p : -1;
	}

	/**
	 * The runtime makes a level's group value and total label again: their font becomes Verdana, 10 pt; the group value
	 * loses its alignment and its condition formulas (a Display String).
	 */
	static void resetLabelFonts(Rec level) {
		Rec text = null, field = null;
		for (Rec k : level.kids) {
			if (k.tag == 161 && field == null) field = k;
			if (k.tag == 167 && text == null) text = k;
		}
		for (Rec r : new Rec[] {field, text}) {
			if (r == null) continue;
			List<Rec> fonts = new java.util.ArrayList<>();
			r.findAll(8, fonts);
			for (Rec f : fonts) setFont(f.src, "Verdana", 10);
		}
		// and black text (harness ct_set 118: a red group label comes back black)
		for (Rec r : new Rec[] {field, text}) {
			if (r == null) continue;
			List<Rec> cols = new java.util.ArrayList<>();
			r.findAll(257, cols);
			for (Rec c : cols) {
				Layered cl = new Layered(c.src);
				byte[] cb = Bytes.copy(cl.ownOf(256));
				if (cb.length >= 4 && Bytes.s32(cb, 0) != 0) {
					Bytes.put32(cb, 0, 0);
					cl.setOwnOf(256, cb);
					cl.commit();
				}
			}
		}
		Rec fmt = field == null ? null : field.kid(253);
		if (fmt != null) {
			Layered l = new Layered(fmt.src);
			byte[] a = Bytes.copy(l.ownOf(252));
			Bytes.put8(a, 2, 0);
			l.setOwnOf(252, a);
			l.setOwnOf(253, emptySlots(l.ownOf(253)));
			l.commit();
		}
	}

	/** True when the level's group label (its first 161) has a field format of its own (234/241: system default off). */
	static boolean customFormat(Rec level) {
		for (Rec k : level.kids) {
			if (k.tag != 161) continue;
			Rec ff = k.kid(234);
			Rec sd = ff == null ? null : ff.kid(241);
			if (sd == null) return false;
			byte[] o = new Layered(sd.src).ownOf(240);
			return o.length >= 4 && Bytes.s32(o, 0) == 0;
		}
		return false;
	}

	/** Condition formula slots (str, u8 flag, s16 index) all made empty ("", 0, -1). */
	static byte[] emptySlots(byte[] b) {
		java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
		int p = 0;
		while (p + 4 <= b.length) {
			int n = Bytes.strSize(b, p);
			if (p + n + 3 > b.length) return b;
			p += n + 3;
			o.write(new byte[] {0, 0, 0, 1, 0, 0, (byte) 0xff, (byte) 0xff}, 0, 8);
		}
		return p == b.length ? o.toByteArray() : b;
	}

	/** Record 8: str name, u8 family, u8 pitch, u8 charset, u16 points, ..., s32 size in twips at the end. */
	static void setFont(Tslv.Record r, String name, int points) {
		byte[] b = r.body();
		int n = Bytes.strSize(b, 0);
		byte[] x = Bytes.setStr(b, 0, name);
		int at = Bytes.strSize(x, 0);
		Bytes.put16(x, at + 3, points);
		Bytes.put32(x, x.length - 4, points * 20);
		if (n >= 0) r.setBody(x);
	}

	// ------------------------------------------------------------------------------------------------ groups

	static final String[] DATE_CONDITIONS = {"Daily", "Weekly", "Biweekly", "Semimonthly", "Monthly", "Quarterly",
			"Semiannually", "Annually", "by Second", "by Minute", "by Hour", "by AmPm"};

	static void group(Edit e, Report.Obj o, Path p, Object v) throws EditError {
		String which = p.name(1);
		List<Rec> ls = levels(o, which.equals("RowGroups"));
		int groups = Math.max(0, ls.size() - 1);
		int i = p.index(1);
		if (i >= groups) throw new EditError(e.label() + ": Index " + i + " out of bounds for length " + groups);
		if (p.is("CrossTabDefinition", which, "ConditionField")) throw runtime(e, p.text, "Crystal Reports makes the cross-tab's grouping again");
		Rec lv = ls.get(i);
		Rec g = lv.find(229);
		Layered l = new Layered(g.src);
		byte[] old = Bytes.copy(g.src.body());
		byte[] b = Bytes.copy(l.own(0));
		int f = Bytes.strSize(b, 0);
		boolean changed;
		if (p.last().equals("Direction")) {
			int d = sortDirection(e, p, v);
			changed = Bytes.u8(b, f + 4) != d || Bytes.u8(b, f + 5) != d;
			Bytes.put8(b, f + 4, d);
			Bytes.put8(b, f + 5, d);
			// a descending group: the runtime also clears the u32 after the first "Others" (B1Budget_Q 1 -> 0; already
			// 0 in the balance sheet's groups)
			int at = f + 6 + Bytes.strSize(b, f + 6);
			if (d == 1 && at + 4 <= b.length) Bytes.put32(b, at, 0);
			// and the group's last byte is the order the runtime reads back (oracle: K and R differed only there)
			b[b.length - 1] = (byte) d;
		} else {
			// only a group on a date, date-time or time field has a date condition (the oracle's message)
			if (!CrossTabInspect.dateField(e.scope(), g.cur().s()))
				throw new EditError(e.label() + ": GroupOptions has no property DateCondition that can be set (it has ConditionFormulas, HierarchicalOptions, SortedHierarchically)");
			int dc = dateCondition(p, v);
			changed = Bytes.u8(b, f + 3) != dc;
			Bytes.put8(b, f + 3, dc);
		}
		// the cross-tab's totals in the saved data (TotallerStream, sealed) are worked out in the old order or by the old
		// dates, and the runtime works them out again on its save (oracle pdf: a descending quarter column draws Qtr4
		// first; with the old totals Qtr1 stays first)
		if (changed && e.doc.hasSavedData())
			throw runtime(e, p.text, "Crystal Reports works the cross-tab's totals in the saved data out again");
		l.setOwn(0, b);
		l.commit();
		mirror(e, old, g.src.body());
		// the runtime gives the level's total label a Left alignment when it has none
		for (Rec k : lv.kids) {
			if (k.tag != 167) continue;
			Rec fmt = k.kid(253);
			if (fmt != null) {
				Layered fl = new Layered(fmt.src);
				byte[] fb = Bytes.copy(fl.ownOf(252));
				if (Bytes.u8(fb, 2) == 0) {
					Bytes.put8(fb, 2, 1);
					fl.setOwnOf(252, fb);
					fl.commit();
				}
			}
			break;
		}
	}

	/** 0 ascending, 1 descending; the runtime's other directions are refused as it refuses them. */
	static int sortDirection(Edit e, Path p, Object v) throws EditError {
		int d = Val.enumeration(p, v, SortHandlers.DIRECTIONS);
		if (d == 1 || d == 2) return d - 1;
		// the oracle takes NoSort on a cross-tab group (left to it) and refuses the top and bottom N orders
		if (d == 0) throw runtime(e, p.text, "Crystal Reports decides the order of a group with no sort");
		throw new EditError(e.label() + ": The sort direction is not valid.");
	}

	static int dateCondition(Path p, Object v) throws EditError {
		if (v instanceof String) {
			String s = ((String) v).trim();
			for (int i = 0; i < DATE_CONDITIONS.length; i++) if (DATE_CONDITIONS[i].equalsIgnoreCase(s)) return i;
		}
		if (v == null) throw new EditError(Val.pre(p) + ": a value is needed");
		throw new EditError(Val.pre(p) + ": " + Val.show(v) + " is not a DateCondition (" + String.join(", ", DATE_CONDITIONS) + ")");
	}

	// ------------------------------------------------------------------------------------------------ objects inside

	/** A cell's or label's Left and Top: taken, nothing changes; its size and name need the runtime. */
	static final class PartGeometry implements Registry.ObjectProp {
		@Override public boolean claims(Report.Obj o, Path p) {
			return o.owner != null && p.size() == 1 && p.key(0) == null
					&& (p.is("Left") || p.is("Top") || p.is("Width") || p.is("Height") || p.is("Name"));
		}

		@Override public void set(Edit e, Report.Obj o, Path p, Object v) throws EditError {
			if (p.is("Name")) {
				// the runtime fails on it with an internal error (a null object); RptKit's own words here
				throw new EditError(e.label() + ": Name: a cross-tab's cells and labels cannot be renamed");
			}
			int t = Val.integer(p, v);
			if (p.is("Width") || p.is("Height")) throw runtime(e, p.text, "Crystal Reports sizes the cross-tab's row or column again");
			if (t < 0) throw new EditError("The negative value is not valid.");
		}
	}

	/**
	 * A cross-tab's Left and Top: its cells and labels are placed in the section, so they move with it, as do the
	 * levels' (203 [8..11]) and cells' (214 [8..11]) boxes and the cross-tab's own corner (184 [16..19]).
	 */
	static final class Move implements Registry.ObjectProp {
		@Override public boolean claims(Report.Obj o, Path p) {
			return o.tag == 185 && p.size() == 1 && p.key(0) == null && (p.is("Left") || p.is("Top"));
		}

		@Override public void set(Edit e, Report.Obj o, Path p, Object v) throws EditError {
			int to = ObjectHandlers.twips(p, v);
			boolean left = p.is("Left");
			int d = to - (left ? o.left : o.top);
			if (d != 0) relayout(e, o, p);
			ObjectHandlers.setPlacement(o, left ? to : null, left ? null : to);
			if (d == 0) return;
			shift(o.rec, left ? d : 0, left ? 0 : d, true);
			// the cross-tab's corner: compact values (Compact), as the oracle writes them past 32767 twips
			Layered l = new Layered(o.rec.src);
			byte[] a = l.ownOf(184);
			int i = left ? 0 : 1;
			l.setOwnOf(184, Compact.set(a, 16, i, Compact.get(a, Compact.at(a, 16, i)) + d));
			l.commit();
		}

		/** The levels' boxes (203: size, then left and top, from [4]) and the cells' (214: left and top, from [8]). */
		static void shift(Rec r, int dx, int dy, boolean top) {
			for (Rec k : r.kids) {
				if (k.tag == 190 && !top) {
					int[] at = Placement.read(k.src.body());
					Placement.set(k.src, dx != 0 ? at[0] + dx : null, dy != 0 ? at[1] + dy : null);
				} else if (k.tag == 206 || k.tag == 210 || k.tag == 215) {
					Layered l = new Layered(k.src);
					int tag = k.tag == 215 ? 214 : 203;
					int from = k.tag == 215 ? 8 : 4, first = k.tag == 215 ? 0 : 2;
					byte[] b = l.ownOf(tag);
					if (dx != 0) b = Compact.set(b, from, first, Compact.get(b, Compact.at(b, from, first)) + dx);
					if (dy != 0) b = Compact.set(b, from, first + 1, Compact.get(b, Compact.at(b, from, first + 1)) + dy);
					l.setOwnOf(tag, b);
					l.commit();
					shift(k, dx, dy, false);
				} else if (k.tag != 190) {
					shift(k, dx, dy, false);
				}
			}
		}
	}

	/** After any set on a summary cell, the runtime marks its numeric format (flat byte 13 of the first 249). */
	static void touchCell(Report.Obj o) {
		if (o.owner == null || o.tag != 161 || o.refKind != 2) return;
		Rec ff = o.rec.kid(234);
		Rec nf = ff == null ? null : ff.kid(249);
		if (nf == null) return;
		Layered l = new Layered(nf.src);
		byte[] x = l.flat(249);
		if (x.length > 13 && x[13] == 0) {
			x[13] = 1;
			l.setFlat(249, x);
			l.commit();
		}
	}

	/** Parts.object's lookup of "<cross-tab>/<name>". */
	public static Report.Obj part(Report scope, String name) {
		return CrossTabInspect.part(scope, name);
	}
}
