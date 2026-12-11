package rptkit.core.edit;

import java.io.IOException;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import rptkit.core.Tslv;
import rptkit.core.model.Report;

/**
 * Guidelines: an object an edit moves or resizes off the guideline it is attached to is detached from it at the save,
 * with the change line RptKit prints ("object Text2: detached from the guideline at x 4365, which the edits moved it
 * off").
 *
 * Learned from the oracle (probes g1..g23, notes.txt):
 * - Guidelines at an x position are 271 (over 268: s32 position, u16 attachment count) in the report's 264 group (over
 *   263: u16 guideline count); those at a y position are 269 (over 268, the same) in a section's own 266 group (designer
 *   files). Each attachment follows its guideline: 274 over 273: u16 section in print order, u16 the object's place in
 *   its section's list, s32 0, s32 0, u8 horizontal side (0 left, 1 right, 2 centre; 2 on a y guideline), u8 vertical
 *   side (0 top, 1 bottom, 2 centre, 3 baseline; 2 on an x guideline), s32 -1, s32 -1.
 * - At the save, an attachment whose side is no longer where it was when the report was opened goes (its 274), the
 *   guideline's count goes down, and the guideline stays where it is. A baseline moves with Top only (a new Height
 *   keeps it).
 * - The change lines come x guidelines first (the 264 group's order, then each guideline's attachments in order), then
 *   y guidelines in section order. In a report with subreports every line starts "subreport &lt;first subreport&gt;: ",
 *   whichever scope the object is in, as rptkit prints them.
 */
public final class GuidelineHandlers {
	private GuidelineHandlers() {}

	static final String STATE = "guidelines.original";

	public static void register(Registry r) {
		r.onOpen(GuidelineHandlers::opened);
	}

	/** Takes each object's place as the report is opened, and registers the save's detaching. */
	static void opened(Doc doc) {
		Map<Tslv.Record, int[]> was = new IdentityHashMap<>();
		List<Report> scopes = new ArrayList<>();
		scopes.add(doc.model);
		scopes.addAll(doc.model.subreports);
		for (Report r : scopes) for (Report.Section s : r.sections()) for (Report.Obj o : s.objects) if (o.rec != null && o.rec.src != null) was.put(o.rec.src, bounds(o));
		doc.state.put(STATE, was);
		doc.saveHooks.put("guidelines", GuidelineHandlers::save);
	}

	/**
	 * A subreport copied by an edit (storage to) takes the places its original's objects (storage from) had when the
	 * report was opened, so moving one of the copy's objects off a guideline detaches it too (layout verification case
	 * 0068).
	 */
	@SuppressWarnings("unchecked")
	static void copied(Doc doc, String from, String to) {
		Map<Tslv.Record, int[]> was = (Map<Tslv.Record, int[]>) doc.state.get(STATE);
		if (was == null) return;
		Report a = null, b = null;
		for (Report r : doc.model.subreports) {
			if (r.storage.equals(from)) a = r;
			if (r.storage.equals(to)) b = r;
		}
		if (a == null || b == null) return;
		List<Report.Section> sa = a.sections(), sb = b.sections();
		for (int i = 0; i < Math.min(sa.size(), sb.size()); i++) {
			List<Report.Obj> oa = sa.get(i).objects, ob = sb.get(i).objects;
			for (int j = 0; j < Math.min(oa.size(), ob.size()); j++) {
				Report.Obj x = oa.get(j), y = ob.get(j);
				if (x.rec == null || y.rec == null || y.rec.src == null) continue;
				int[] w = was.get(x.rec.src);
				was.put(y.rec.src, w != null ? w : bounds(x));
			}
		}
	}

	/** left, top, right, bottom of an object (a line's or box's own end). */
	static int[] bounds(Report.Obj o) {
		boolean lb = o.tag == 170 || o.tag == 172;
		return new int[] {o.left, o.top, lb ? o.right : o.left + o.width, lb ? o.bottom : o.top + o.height};
	}

	/** The coordinate of an attached side, doubled (a centre stays whole). */
	static int side(int[] b, boolean x, int side) {
		if (x) return side == 1 ? 2 * b[2] : side == 2 ? b[0] + b[2] : 2 * b[0];
		// a baseline lies a font's ascent under the top: it moves with the top
		return side == 1 ? 2 * b[3] : side == 2 ? b[1] + b[3] : 2 * b[1];
	}

	@SuppressWarnings("unchecked")
	static void save(Doc doc, List<String> changes, List<String> warnings, List<String> errors) {
		Map<Tslv.Record, int[]> was = (Map<Tslv.Record, int[]>) doc.state.get(STATE);
		// the SDK keeps an object on its guidelines wherever an edit puts it (oracle: exact/mv, Text9 moved)
		if (was == null || SdkSave.applies(doc)) return;
		List<Report> scopes = new ArrayList<>();
		scopes.add(doc.model);
		scopes.addAll(doc.model.subreports);
		try {
			for (Report r : scopes) detach(doc, r, was, changes);
			doc.reload();
		} catch (IOException x) {
			errors.add("save: the report cannot be saved: " + x.getMessage());
		}
	}

	static void detach(Doc doc, Report scope, Map<Tslv.Record, int[]> was, List<String> changes) throws IOException {
		Records rs = doc.contents(scope);
		List<Tslv.Record> l = rs.list();
		List<Report.Section> secs = scope.sections();
		// rptkit names the report's first subreport in every such line when the report has subreports, whichever scope
		// the object is in (oracle: 74 of 74 cases in reports with subreports, main report and subreport objects alike)
		String pre = doc.model.subreports.isEmpty() ? "" : "subreport " + doc.model.subreports.get(0).name + ": ";
		boolean changed = false;
		// x guidelines (271) first, then y guidelines (269)
		for (int pass = 0; pass < 2; pass++) {
			int guideTag = pass == 0 ? 271 : 269;
			Tslv.Record guide = null;
			for (int i = 0; i < l.size(); i++) {
				Tslv.Record r = l.get(i);
				int t = r.tag();
				if (t == 271 || t == 269) { guide = t == guideTag ? r : null; continue; }
				if (t == 272 || t == 270 || t == 265 || t == 267) { guide = null; continue; }
				if (t != 274 || guide == null) continue;
				Layered a = new Layered(r);
				int lv = a.level(273);
				if (lv < 0) continue;
				byte[] b = a.own(lv);
				if (b.length < 14) continue;
				int sec = Bytes.u16(b, 0), place = Bytes.u16(b, 2);
				if (sec >= secs.size()) continue;
				Report.Section s = null;
				for (Report.Section x : secs) if (x.globalIndex == sec) s = x;
				if (s == null || place >= s.objects.size()) continue;
				Report.Obj o = s.objects.get(place);
				int[] before = was.get(o.rec.src);
				if (before == null) continue;
				boolean x = guideTag == 271;
				int sd = x ? b[12] & 0xff : b[13] & 0xff;
				int[] now = bounds(o);
				if (side(before, x, sd) == side(now, x, sd)) continue;
				Layered gl = new Layered(guide);
				int g = gl.level(268);
				int pos = 0;
				if (g >= 0) {
					byte[] gb = Bytes.copy(gl.own(g));
					pos = Bytes.s32(gb, 0);
					if (gb.length >= 6) {
						Bytes.put16(gb, 4, Math.max(0, Bytes.u16(gb, 4) - 1));
						gl.setOwn(g, gb);
						gl.commit();
					}
				}
				l.remove(i--);
				changed = true;
				changes.add(pre + "object " + o.name + ": detached from the guideline at " + (x ? "x " : "y ") + pos + ", which the edits moved it off");
			}
		}
		if (changed) rs.changed();
	}
}
