package rptkit.core.edit;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.TreeSet;
import rptkit.core.Tslv;
import rptkit.core.model.Rec;
import rptkit.core.model.Report;

/**
 * "Section" on an object: moves it to another section of its report or subreport (oracle probes mv2..mv16).
 * - The object's group leaves its section and goes last in the new one; both sections' object counts (140 own [4..7])
 *   follow. Its records are kept as they are: Left and Top stay, and place it in the new section.
 * - The new section grows to hold the object once the set's other values are made (mv3: Section with Top 0 grows it to
 *   the object's height; mv3b: Section alone to its Top plus height), as an added object's does.
 * - The same section changes nothing (mv5). A section the scope lacks is "no section X" (mv6, mv13); a value that is
 *   not text is the runtime's JSON message (mv15).
 * - A group name field goes only to its group's header or footer, and a summary field only where its summary is
 *   evaluated, with the runtime's errors (mv4; as for an added one).
 * - It leaves the guidelines it was attached to, with no change line (gm1, gm2: each guideline's count goes down), and
 *   the attachments of the objects after it in its old section move up one place.
 * - In a report the designer wrote, its placement and format are written in the runtime's form, as a copy's are (ms2,
 *   gm1); its field formats keep the designer's form (the runtime writes them anew).
 * - A picture or Flash object's embedding is numbered again at the save (EmbeddingOrder).
 * - A line or box moves with both ends, as the designer drags it: one that ends in its own section ends in the new one;
 *   one that runs into another keeps its end section, or takes the set's EndSectionName (169 own [0..1]). The SDK's
 *   move (remove and add again) keeps the end section even before the new start; that is refused here, with the
 *   runtime's message for EndSectionName.
 * - A chart goes to a report or group header or footer only (the SDK's message). Its data source (284 u16) takes the
 *   group of its new section (0 in a report header or footer; oracle: the SDK's move of a chart to CountryHeader, 0 ->
 *   1); a Group-layout chart only to a section above its group. Its group name records (121) move to where a chart's
 *   go in the runtime's numbering (before those of the charts and cross-tabs after it), with every reference to them.
 *   With saved data, a chart that draws other records, or whose names moved, drops the saved data.
 * Cross-tabs and their parts need the runtime.
 */
final class ObjectMoveHandlers {
	private ObjectMoveHandlers() {}

	static final List<Integer> MOVABLE = Arrays.asList(159, 163, 165, 170, 172, 175, 177, 180, 386);

	static final String DROPPED = "save: the report's saved data was not kept: a chart moved to a section that draws other records, "
			+ "which is not done by RptKit. The report shows data again once it is refreshed in the designer or on the server";

	public static void register(Registry r) {
		r.objectProp(new Registry.ObjectProp() {
			@Override public boolean claims(Report.Obj o, Path p) { return p.is("Section") && p.key(0) == null; }

			@Override public void set(Edit e, Report.Obj o, Path p, Object v) throws EditError { move(e, o, v); }
		});
	}

	static void move(Edit e, Report.Obj o, Object v) throws EditError {
		if (!(v instanceof String))
			throw new EditError(e.label() + ": Section is a section's name, as the outline gives it, not " + v);
		Report r = e.scope();
		String name = (String) v;
		Report.Section to = Parts.section(r, name);
		if (to == null) throw new EditError(e.label() + ": no section " + name);
		Report.Section from = o.section;
		if (from == null || to == from) return;
		if (!MOVABLE.contains(o.tag) || o.owner != null)
			throw new EditError(e.label() + ": moving a " + o.kind + " object to another section is not possible in RptKit (use the Crystal Reports designer)");
		int idx = from.objects.indexOf(o);
		// (a detail section too gives this message on a move, mv4; an add there gives "Index n out of bounds")
		if (o.tag == 159 && o.refKind == 4 && o.refIndex >= 0 && o.refIndex < r.groupNames.size()) {
			int g = r.groupNames.get(o.refIndex).group;
			Report.Area a = to.area;
			if (a == null || !(a.kind.equals("GroupHeader") || a.kind.equals("GroupFooter")) || a.groupNumber != g + 1)
				throw new EditError(e.label() + ": GroupName field object can only be added or moved to sections in the associated group header or group footer.");
		}
		// a summary field: not to a page header or footer or a detail section (ms1, ms3; a report header takes a grand
		// total, ms2)
		if (o.tag == 159 && o.refKind == 2 && to.area != null
				&& (to.area.kind.equals("PageHeader") || to.area.kind.equals("PageFooter") || to.area.kind.equals("Detail")))
			throw new EditError(e.label() + ": Summary field object can not be added or moved to page header, page footer, or detail section.");
		int end = o.tag == 170 || o.tag == 172 ? endSection(e, r, o, to) : -1;
		int group = o.tag == 180 ? chartGroup(e, o, to) : -1;
		try {
			Records rs = e.doc.contents(r);
			NewObjects.objectsGone(e, from.globalIndex, Collections.singletonList(idx));
			List<Tslv.Record> g = new ArrayList<>(rs.group(o.rec.src));
			rs.removeGroup(o.rec.src);
			// written as the runtime writes the object anew, as a copy is (its placement and format; field formats stay)
			if (!SdkDefaults.on(e)) ObjectAddHandlers.runtimeForm(g, false);
			int[] hc = NewObjects.heightCount(from.rec.src);
			NewObjects.setHeightCount(from.rec.src, null, Math.max(0, hc[1] - 1));
			if (end >= 0) {
				Layered l = new Layered(g.get(0));
				l.setOwnOf(169, Placement.lineEnd(l.ownOf(169), end, null, null, null));
				l.commit();
			}
			if (group >= 0) {
				Tslv.Record k284 = null;
				for (Tslv.Record x : g) if (x.tag() == 284 && x.length() > 0) { k284 = x; break; }
				if (k284 != null) {
					Layered l = new Layered(k284);
					byte[] b = l.ownOf(284);
					if (b.length >= 2 && Bytes.u16(b, 0) != group) {
						Bytes.put16(b, 0, group);
						l.setOwnOf(284, b);
						l.commit();
						e.doc.dropSavedDataAs(DROPPED);
					}
				}
			}
			NewObjects.insertObject(e, to, g);
		} catch (IOException x) {
			throw new EditError(e.label() + ": " + x.getMessage());
		}
		if (o.tag == 180) groupNamesFollow(e, o.name);
		if (o.tag == 175 || o.tag == 386) EmbeddingOrder.changed(e);
	}

	/** The section a moved line or box ends in: the set's EndSectionName, the new section, or the one it ended in. */
	static int endSection(Edit e, Report r, Report.Obj o, Report.Section to) throws EditError {
		Object ev = e.values().get("EndSectionName");
		Report.Section end;
		if (ev != null) {
			end = ev instanceof String ? Parts.section(r, (String) ev) : null;
			if (end == null) throw new EditError(e.label() + ": Report section not found.");
		} else if (NewObjects.sameSection(o)) end = to;
		else end = Parts.section(r, o.endSectionName);
		if (end == null) end = to;
		if (end.globalIndex < to.globalIndex)
			throw new EditError(e.label() + ": The specified BottomRightSection preceeds the TopLeftSection (" + o.name + " ends in " + end.name
					+ ": give EndSectionName too)");
		return end.globalIndex;
	}

	/** The group a chart draws in its new section (0 for all records), after the SDK's and the Chart Expert's checks. */
	static int chartGroup(Edit e, Report.Obj o, Report.Section to) throws EditError {
		String k = to.area == null ? "" : to.area.kind;
		if (!(k.equals("ReportHeader") || k.equals("ReportFooter") || k.equals("GroupHeader") || k.equals("GroupFooter")))
			throw new EditError(e.label() + ": The section is not valid. Please set the chart section to report header, report footer, group header or group footer.");
		int gn = k.startsWith("Group") ? to.area.groupNumber : 0;
		Rec k284 = o.rec.find(284);
		boolean groupLayout = k284 != null && k284.body.length > k284.own + 2 && k284.body[k284.own + 2] == 1;
		Rec k287 = o.rec.find(287);
		if (groupLayout && k287 != null && k287.body.length >= k287.own + 2) {
			int on = Bytes.u16(k287.body, k287.own) + 1;
			if (gn >= on)
				throw new EditError(e.label() + ": a chart on change of group " + on + " goes in a report header or footer, or the header or footer of a group above "
						+ "it, not in " + to.name);
		}
		return gn;
	}

	/**
	 * The chart's group name records go before those the charts and cross-tabs after it name (at the end when none),
	 * as the runtime numbers them, and every reference follows.
	 */
	static void groupNamesFollow(Edit e, String name) throws EditError {
		NewObjects.reload(e);
		Report r = e.scope();
		Report.Obj c = Parts.object(r, name);
		if (c == null) return;
		TreeSet<Integer> mine = new TreeSet<>(names(c));
		if (mine.isEmpty()) return;
		List<Rec> recs = new ArrayList<>();
		for (Rec k : r.fieldBlock.kids) if (k.tag == 121) recs.add(k);
		int n = recs.size();
		if (mine.last() >= n) return;
		int later = Integer.MAX_VALUE;
		boolean after = false;
		for (Report.Section t : r.sections()) {
			for (Report.Obj x : t.objects) {
				if (x == c) { after = true; continue; }
				if (!after || (x.tag != 180 && x.tag != 185)) continue;
				for (int i : names(x)) if (!mine.contains(i)) later = Math.min(later, i);
			}
		}
		List<Integer> order = new ArrayList<>();
		for (int i = 0; i < n; i++) if (!mine.contains(i)) order.add(i);
		int at = later < n ? order.indexOf(later) : order.size();
		order.addAll(at, mine);
		int[] map = new int[n];
		boolean same = true;
		for (int i = 0; i < n; i++) {
			map[order.get(i)] = i;
			same &= order.get(i) == i;
		}
		if (same) return;
		try {
			Refs.each(Refs.streams(e.doc, r), (tag, own) -> ChartParts.groupNameMap(own, i -> i < n ? map[i] : i, tag));
			Records rs = e.doc.contents(r);
			List<Tslv.Record> l = rs.list();
			List<Integer> slots = new ArrayList<>();
			List<List<Tslv.Record>> groups = new ArrayList<>();
			for (Rec k : recs) {
				slots.add(rs.indexOf(k.src));
				groups.add(new ArrayList<>(rs.group(k.src)));
			}
			for (int i = n - 1; i >= 0; i--) {
				int s = slots.get(i);
				for (int j = 0; j < groups.get(i).size(); j++) l.remove(s);
				l.addAll(s, groups.get(order.get(i)));
			}
			rs.changed();
		} catch (IOException x) {
			throw new EditError(e.label() + ": " + x.getMessage());
		}
		e.doc.dropSavedDataAs(DROPPED);
		NewObjects.reload(e);
	}

	static List<Integer> names(Report.Obj o) {
		List<Integer> out = new ArrayList<>();
		List<Rec> gs = new ArrayList<>();
		o.rec.findAll(229, gs);
		for (Rec x : gs) out.addAll(ChartParts.groupNameRefs(Arrays.copyOfRange(x.body, x.own, x.body.length)));
		return out;
	}
}
