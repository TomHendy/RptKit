package rptkit.core.edit;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import rptkit.core.Tslv;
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
 * Lines and boxes (both ends move), charts, cross-tabs and their parts need the runtime.
 */
final class ObjectMoveHandlers {
	private ObjectMoveHandlers() {}

	static final List<Integer> MOVABLE = Arrays.asList(159, 163, 165, 175, 177, 386);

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
		try {
			Records rs = e.doc.contents(r);
			NewObjects.objectsGone(e, from.globalIndex, Collections.singletonList(idx));
			List<Tslv.Record> g = new ArrayList<>(rs.group(o.rec.src));
			rs.removeGroup(o.rec.src);
			// written as the runtime writes the object anew, as a copy is (its placement and format; field formats stay)
			ObjectAddHandlers.runtimeForm(g, false);
			int[] hc = NewObjects.heightCount(from.rec.src);
			NewObjects.setHeightCount(from.rec.src, null, Math.max(0, hc[1] - 1));
			NewObjects.insertObject(e, to, g);
		} catch (IOException x) {
			throw new EditError(e.label() + ": " + x.getMessage());
		}
		if (o.tag == 175 || o.tag == 386) EmbeddingOrder.changed(e);
	}
}
