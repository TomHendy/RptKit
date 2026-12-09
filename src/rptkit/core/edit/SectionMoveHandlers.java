package rptkit.core.edit;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import rptkit.core.Tslv;
import rptkit.core.model.Report;

/**
 * "set section:&lt;name&gt;" Index: moves a section within its area (0 is first).
 *
 * Records (oracle probes mv1..mv12 in the layout work directory, notes.txt): the area's section groups (141..153 with
 * their 157 place, Section Expert and, in designer files, their own 266 guidelines) are written in the new order and
 * each 157 own takes the section's new place; whatever names a section by its print-order index follows the move (a
 * line's or box's end section, 169 own [0..1]; a guideline attachment's section, 273 own [0..1]); a chart or cross-tab
 * keeps its section's print-order index in its grid's records (DataSourceManager 80, AnalysisGridsStream 99: see
 * SectionAddHandlers.remapGrids), which follow too.
 */
public final class SectionMoveHandlers {
	private SectionMoveHandlers() {}

	public static void register(Registry r) {
		r.partProp(new Registry.PartProp() {
			@Override public boolean claims(String kind, Path p) {
				return kind.equals("section") && p.size() == 1 && p.key(0) == null && p.is("Index");
			}

			@Override public void set(Edit e, Object part, Path p, Object v) throws EditError {
				move(e, (Report.Section) part, p, v);
			}
		});
	}

	static void move(Edit e, Report.Section s, Path p, Object v) throws EditError {
		int to = Val.integer(p, v);
		Report.Area a = s.area;
		int n = a.sections.size();
		// an index past the end or below 0 puts the section last (oracle probes mv5, mv7: 5 and -1 in an area of 3)
		if (to < 0 || to >= n) to = n - 1;
		int from = s.index;
		if (to == from) return;
		EmbeddingOrder.changed(e);
		List<Report.Section> order = new ArrayList<>(a.sections);
		order.remove(from);
		order.add(to, s);
		int g0 = a.sections.get(0).globalIndex;
		int[] map = new int[n]; // old place -> new place
		for (int i = 0; i < n; i++) map[order.get(i).index] = i;
		try {
			Records rs = e.doc.contents(e.scope());
			// grids first, from the model as it was
			SectionAddHandlers.remapGrids(e, g -> g >= g0 && g < g0 + n ? g0 + map[g - g0] : g);
			remapSections(e, g0, map);
			for (Report.Section x : a.sections) SectionAddHandlers.setPlace(x, map[x.index]);
			int at = rs.indexOf(a.sections.get(0).rec.src);
			List<Tslv.Record> all = new ArrayList<>();
			for (Report.Section x : order) all.addAll(rs.group(x.rec.src));
			for (Report.Section x : a.sections) rs.removeGroup(x.rec.src);
			rs.insert(at, all);
		} catch (IOException x) {
			throw new EditError(e.label() + ": " + x.getMessage());
		}
		NewObjects.reload(e);
	}

	/** Remaps the print-order section indexes g0 .. g0 + map.length - 1 of a scope (169 and 273 own [0..1]). */
	static void remapSections(Edit e, int g0, int[] map) throws IOException {
		Records rs = e.doc.contents(e.scope());
		for (Tslv.Record r : rs.list()) {
			int t = r.tag();
			if (t != 170 && t != 172 && t != 274) continue;
			Layered l = new Layered(r);
			int lv = l.level(t == 274 ? 273 : 169);
			if (lv < 0) continue;
			byte[] b = l.own(lv);
			if (b.length < 2) continue;
			int g = Bytes.u16(b, 0);
			if (g < g0 || g >= g0 + map.length) continue;
			int ng = g0 + map[g - g0];
			if (ng == g) continue;
			b = Bytes.copy(b);
			Bytes.put16(b, 0, ng);
			l.setOwn(lv, b);
			l.commit();
		}
	}
}
