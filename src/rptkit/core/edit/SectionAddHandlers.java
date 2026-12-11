package rptkit.core.edit;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import rptkit.core.Tslv;
import rptkit.core.model.Rec;
import rptkit.core.model.Report;

/**
 * add and remove on sections.
 *
 * A section is a wrapper record (141 RH, 143 RF, 145 PH, 147 PF, 149 D, 151 GH, 153 GF) over 140 (s32 height, s32
 * object count, str name, then ffffffff 1151 0000 as the runtime writes it), holding 157>156>155 (155 the area pair's
 * kind and group, 156 header 1 / footer 0, 157 the section's place in its area) and its Section Expert 255>254 (254
 * own [0] the area kind, [2] the header byte). The area (138 own: u16, s32 section count, str name) counts it; the
 * later sections of the area move one place; lines and boxes (169 own [0..1]) and guidelines (273 own [0..1]) name
 * sections by print order over the report, so those indexes move too. Learned from the oracle's saves (probes sec,
 * secs, secb, rms in the work directory).
 */
public final class SectionAddHandlers {
	private SectionAddHandlers() {}

	public static void register(Registry r) {
		r.verb("add", "section", SectionAddHandlers::add);
		r.verb("remove", "section", SectionAddHandlers::remove);
	}

	/** The Section Expert of a new section (detail area); [0] and [2] are set per area. */
	static final String EXPERT = "d0ff000000abd0fe000000350400010001000100010000000000010000000000000000ffffffff0000000000000000000000010000000000000000000000000000000000010000ffff000000010000ffff000000010000ffff000000010000ffff000000010000ffff000000010000ffff000000010000ffff000000010000ffff000000010000ffff000000010000ffff000000010000ffff000000010000ffff000000010000ffff000000010000ffff";

	static final List<String> KINDS = Arrays.asList("ReportHeader", "ReportFooter", "PageHeader", "PageFooter", "Detail", "GroupHeader", "GroupFooter");

	static void add(Edit e) throws EditError {
		Report r = e.scope();
		Object areaO = e.json.get("area");
		if (areaO == null) throw new EditError(e.label() + ": give the area to add the section to (\"area\": <name>)");
		Report.Area a = Parts.area(r, String.valueOf(areaO));
		if (a == null) throw new EditError(e.label() + ": no area " + areaO);
		// a section added without a name is named after its area: "<area>Section<n>", the first n free (oracle: se1
		// ReportHeaderArea1Section1, se2 in a subreport GroupFooterArea1Section1)
		String name = e.name;
		if (name.isEmpty())
			for (int k = 1; name.isEmpty(); k++) {
				String c = a.name + "Section" + k;
				if (Parts.section(r, c) == null && Parts.object(r, c) == null && Parts.area(r, c) == null) name = c;
			}
		if (Parts.section(r, name) != null || Parts.object(r, name) != null || Parts.area(r, name) != null)
			throw new EditError(e.label() + ": A report object, section or area with this name already exists in the report.");
		Map<String, Object> values = new LinkedHashMap<>(e.values());
		int height = 288;
		if (values.containsKey("Height")) {
			height = Val.integer(new Path("Height"), values.remove("Height"));
			if (height < 0) throw new EditError(e.label() + ": The section height is not valid.");
		}
		values.remove("Name");
		int n = a.sections.size();
		int idx = n;
		Object io = e.json.get("index");
		if (io != null) {
			idx = Val.integer(new Path("index"), io);
			if (idx < 0) idx = 0;
			if (idx > n) idx = n;
		}
		Report.Section model = a.sections.get(0);
		int tag = 141 + 2 * KINDS.indexOf(model.kind);
		try {
			Records rs = e.doc.contents(r);
			// the area pair's 155 and the area's 156, from a section of the area
			Tslv.Record code = null;
			for (rptkit.core.model.Rec k : model.rec.kids) if (k.tag == 157) code = k.src;
			Layered cl = new Layered(code);
			byte[] own155 = cl.ownOf(155), own156 = cl.ownOf(156);
			Tslv.Record r157 = NewObjects.rec(157, NewObjects.rec(156, NewObjects.rec(155, own155), own156), new byte[] {(byte) (idx >> 8), (byte) idx});
			byte[] own140 = Bytes.cat(new byte[8], Bytes.str(name), NewObjects.hex("ffffffff11510000"));
			Bytes.put32(own140, 0, height);
			Tslv.Record wrap = NewObjects.rec(tag, NewObjects.rec(140, own140), new byte[0]);
			Tslv.Record expert = NewObjects.group(EXPERT).get(0);
			Layered el = new Layered(expert);
			byte[] own254 = el.ownOf(254);
			own254[0] = own155[0];
			own254[2] = own156.length >= 2 ? own156[1] : 0;
			if (SdkDefaults.on(e) && own254.length > 28) own254[28] = 1;
			el.setOwnOf(254, own254);
			el.commit();
			List<Tslv.Record> g = new ArrayList<>(Arrays.asList(wrap, r157, expert, NewObjects.close(tag)));
			int global = model.globalIndex + idx;
			NewObjects.shiftSectionIndexes(e, global, 1);
			for (int i = idx; i < n; i++) setPlace(a.sections.get(i), i + 1);
			int at = idx < n ? rs.indexOf(a.sections.get(idx).rec.src) : rs.end(a.sections.get(n - 1).rec.src) + 1;
			rs.insert(at, g);
			setAreaCount(a, n + 1);
		} catch (IOException x) {
			throw new EditError(e.label() + ": " + x.getMessage());
		}
		NewObjects.reload(e);
		if (!values.isEmpty()) {
			Map<String, Object> json = new LinkedHashMap<>();
			json.put("set", e.scopePrefix + "section:" + name);
			json.put("values", values);
			Edit se = new Edit(e.doc, e.number, json, "set", e.scopePrefix + "section:" + name, e.scope(), e.scopePrefix, "section", name);
			SectionHandlers.set(se, "section");
			e.changes.addAll(se.changes);
			e.warnings.addAll(se.warnings);
		}
		e.change(e.label() + ": added");
	}

	/**
	 * A chart keeps its section's print-order index over the whole scope in its grid's records: DataSourceManager 80
	 * (own u16 at [5..6]) and AnalysisGridsStream 99 (own u16 at [0..1]). Learned from the oracle's saves (probes rms,
	 * mv1, mv3: a chart in a subreport's first group header section reads 1, the report header's one section being 0,
	 * and 2 once the section moves after the other; r6, f: a report footer chart reads 7, its section's index). When
	 * sections move, are added or removed, these follow, all at once (map: old index to new). A report saved without
	 * its grids has none.
	 */
	static void remapGrids(Edit e, java.util.function.IntUnaryOperator map) {
		String st = e.scope().storage;
		boolean any = false;
		for (Tslv.Record r : gridRecords(e, st, "DataSourceManager", 80)) {
			byte[] b = r.body();
			if (b.length < 7) continue;
			int g = Bytes.u16(b, 5), ng = map.applyAsInt(g);
			if (ng == g) continue;
			Bytes.put16(b, 5, ng);
			r.setBody(b);
			any = true;
		}
		for (Tslv.Record r : gridRecords(e, st, "AnalysisGridsStream", 99)) {
			byte[] b = r.body();
			if (b.length < 2) continue;
			int g = Bytes.u16(b, 0), ng = map.applyAsInt(g);
			if (ng == g) continue;
			Bytes.put16(b, 0, ng);
			r.setBody(b);
			any = true;
		}
		if (!any) return;
		for (rptkit.core.Report.Part p : e.doc.src.codec.parts)
			if (p.storage().equals(st) && (p.base().equals("DataSourceManager") || p.base().equals("AnalysisGridsStream")))
				for (rptkit.core.Report.Segment g : p.segments) if (g.records != null) g.edited = true;
	}

	/**
	 * A section's area pair as record 80 names it: 0 for the report's areas, the group number from 1 for a group's
	 * (155 own: u8 area kind, 3 for a group, u16 the group from 0); 156 own u16 1 header, 0 footer.
	 */
	static int[] pairOf(Report.Section s) {
		for (rptkit.core.model.Rec k : s.rec.kids) {
			if (k.tag != 157) continue;
			Layered l = new Layered(k.src);
			byte[] a = l.ownOf(155), h = l.ownOf(156);
			return new int[] {Bytes.u8(a, 0) == 3 ? Bytes.u16(a, 1) + 1 : 0, Bytes.u16(h, 0)};
		}
		return new int[] {-1, -1};
	}

	/** The records of a tag, in order, in a scope's stream of this name. */
	static List<Tslv.Record> gridRecords(Edit e, String storage, String base, int tag) {
		List<Tslv.Record> out = new ArrayList<>();
		for (rptkit.core.Report.Part p : e.doc.src.codec.parts) {
			if (!p.storage().equals(storage) || !p.base().equals(base)) continue;
			for (rptkit.core.Report.Segment g : p.segments)
				if (g.records != null) for (Tslv.Record r : g.records.records) if (r.tag() == tag) out.add(r);
		}
		return out;
	}

	/** 157 own: the section's place in its area. */
	static void setPlace(Report.Section s, int place) {
		for (rptkit.core.model.Rec k : s.rec.kids) {
			if (k.tag != 157) continue;
			Layered l = new Layered(k.src);
			l.setOwnOf(157, new byte[] {(byte) (place >> 8), (byte) place});
			l.commit();
		}
	}

	/** 138 own: u16, s32 section count, str name. */
	static void setAreaCount(Report.Area a, int count) {
		Tslv.Record ar = a.rec.src;
		byte[] b = ar.body();
		Bytes.put32(b, 2, count);
		ar.setBody(b);
	}

	static void remove(Edit e) throws EditError {
		Report r = e.scope();
		Report.Section s = Parts.section(r, e.name);
		if (s == null) throw new EditError(e.label() + ": no section " + e.name);
		Report.Area a = s.area;
		if (a.sections.size() < 2) throw new EditError(e.label() + ": Cannot remove the last section from area");
		for (Report.Obj o : s.objects)
			if (!ObjectAddHandlers.removable(e, o) && !ChartParts.handles(o))
				throw new EditError(e.label() + ": removing a section that holds a " + o.kind + " object is not possible in RptKit (use the Crystal Reports designer)");
		for (Report.Obj o : s.objects) SubreportParts.checkRemovable(e, o);
		// the headings elsewhere of the fields that go, go too; the warning names all, in print order (sections in
		// print order, objects in their section's order; oracle: iPayment, cities_basetree, ProductionOrder cases)
		List<String> names = new ArrayList<>();
		for (Report.Obj o : goneWith(r, s)) names.add("object " + o.name);
		// its charts and cross-tabs go first, as removing them does (with their hidden formulas and templates), without
		// a change line of their own: the warning names them with the rest (verifier case F_err 0023)
		List<String> charts = new ArrayList<>();
		for (Report.Obj o : s.objects) if (ChartParts.handles(o)) charts.add(o.name);
		if (!charts.isEmpty()) {
			for (String c : charts) ChartParts.remove(e, Parts.object(e.scope(), c), false);
			r = e.scope();
			s = Parts.section(r, e.name);
			a = s.area;
		}
		List<Report.Obj> elsewhere = new ArrayList<>(goneWith(r, s));
		elsewhere.removeAll(s.objects);
		int n = a.sections.size();
		try {
			Records rs = e.doc.contents(r);
			NewObjects.removeObjects(e, elsewhere);
			for (Report.Obj o : s.objects) NewObjects.removeEmbedding(e, o);
			for (Report.Obj o : s.objects) SubreportParts.drop(e, o);
			NewObjects.objectsGone(e, s.globalIndex, null);
			endsBefore(e, r, s);
			for (int i = s.index + 1; i < n; i++) setPlace(a.sections.get(i), i - 1);
			List<Tslv.Record> gone = rs.group(s.rec.src);
			rs.removeGroup(s.rec.src);
			NewObjects.shiftSectionIndexes(e, s.globalIndex + 1, -1);
			setAreaCount(a, n - 1);
			if (n - 1 == 1) oneLeft(a, a.sections.get(s.index == 0 ? 1 : 0));
			// the condition formulas of its objects (and its own) go with it (oracle probe r2: CEC PageHeaderSection1)
			NewObjects.dropFormulas(e, r, gone);
		} catch (IOException x) {
			throw new EditError(e.label() + ": " + x.getMessage());
		}
		// a database field this edit list added for one of its objects leaves the field block again (verification v3 0001)
		NewObjects.reload(e);
		NewDbFields.removed(e);
		if (!names.isEmpty()) e.warn(e.label() + ": removing it also removed " + String.join(", ", names));
		e.change(e.label() + ": removed");
	}

	/** The section's objects and the headings elsewhere of its fields, in print order. */
	static List<Report.Obj> goneWith(Report r, Report.Section s) {
		List<Report.Obj> elsewhere = new ArrayList<>();
		for (Report.Obj o : s.objects) {
			if (o.tag != 159 && o.tag != 177) continue;
			for (Report.Section t : r.sections()) {
				if (t == s) continue;
				for (Report.Obj x : t.objects) if (o.name.equals(x.fieldObjectName) && !elsewhere.contains(x)) elsewhere.add(x);
			}
		}
		List<Report.Obj> all = new ArrayList<>(s.objects);
		all.addAll(elsewhere);
		all.sort((x, y) -> x.section != y.section ? x.section.globalIndex - y.section.globalIndex : x.section.objects.indexOf(x) - y.section.objects.indexOf(y));
		return all;
	}

	/**
	 * A line or box from another section that ends in the section that goes now ends at the bottom of the section
	 * before it in print order: its Bottom one twip above that section's bottom, its height that section's (oracle probe
	 * pb3: a box from PageHeaderSection1 to ReportFooterSection1, the section before it NRF 288 high, reads
	 * EndSectionName NRF, Bottom 287, Height 288).
	 */
	static void endsBefore(Edit e, Report r, Report.Section gone) {
		Report.Section prev = null;
		for (Report.Section t : r.sections()) if (t.globalIndex == gone.globalIndex - 1) prev = t;
		if (prev == null) return;
		int h = NewObjects.heightCount(prev.rec.src)[0];
		for (Report.Section t : r.sections()) {
			if (t == gone) continue;
			for (Report.Obj o : t.objects) {
				if (o.tag != 170 && o.tag != 172) continue;
				Layered l = new Layered(o.rec.src);
				byte[] own = l.ownOf(169);
				if (own.length < 2 || Bytes.u16(own, 0) != gone.globalIndex) continue;
				int bottom = Math.max(0, h - 1);
				l.setOwnOf(169, Placement.lineEnd(own, prev.globalIndex, null, bottom, null));
				l.commit();
				NewObjects.base158(o.rec.src, null, prev == t ? Math.abs(bottom - o.top) : h, null);
			}
		}
	}

	/** The Section Expert bytes that move from an area's only section to the area: new page before and after, reset page number after, print at bottom of page. */
	static final int[] AREA_ONLY = {10, 12, 18, 20};

	/**
	 * When an area is left with one section, the runtime moves the section's new page before, new page after, reset page
	 * number after and print at bottom of page to the area, and clears them on the section (oracle probes q1..q13,
	 * r1..r5: with two sections, removing either does it; with three, removing one changes nothing; keep together, suppress
	 * if blank and underlay stay on the section).
	 */
	static void oneLeft(Report.Area a, Report.Section left) {
		Rec ax = SectionHandlers.expertOf(a), sx = SectionHandlers.expertOf(left);
		if (ax == null || sx == null) return;
		Layered al = new Layered(ax.src), sl = new Layered(sx.src);
		byte[] ab = Bytes.copy(al.ownOf(254)), sb = Bytes.copy(sl.ownOf(254));
		boolean ac = false, sc = false;
		for (int i : AREA_ONLY) {
			if (i >= ab.length || i >= sb.length) continue;
			if (ab[i] != sb[i]) { ab[i] = sb[i]; ac = true; }
			if (sb[i] != 0) { sb[i] = 0; sc = true; }
		}
		if (ac) { al.setOwnOf(254, ab); al.commit(); }
		if (sc) { sl.setOwnOf(254, sb); sl.commit(); }
	}
}
