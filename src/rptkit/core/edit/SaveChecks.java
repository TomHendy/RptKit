package rptkit.core.edit;

import rptkit.core.model.Report;

/**
 * What the runtime's save finds about the edited report as a whole, before it is written.
 *
 * Page size overflow: when the page header and page footer sections of the main report together are taller than the
 * page's printable height (paper height less the top and bottom margins), the runtime cannot lay out a page from the
 * saved data and leaves it out ("Page size overflow."). Oracle probes on CustomerEquipmentCard (A4, margins 288,
 * ContentHeight 16265, page headers 4431): a text at Top 14000 in the page footer drops the saved data, at Top 11000
 * it does not; Top 14000 to 32767 in the detail section keeps it.
 */
final class SaveChecks {
	private SaveChecks() {}

	static void run(Doc doc) {
		Report r = doc.model;
		if (r == null || !doc.hasSavedData()) return;
		int room = r.page.height - r.page.marginTop - r.page.marginBottom;
		int used = 0;
		for (Report.Area a : r.areas) {
			if (!a.kind.equals("PageHeader") && !a.kind.equals("PageFooter")) continue;
			// a section is as tall as it is, or as far down as its objects reach (oracle: Top 40000 set on a page
			// header's text overflows the page although the section keeps its height)
			for (Report.Section s : a.sections) {
				int h = Math.max(0, NewObjects.heightCount(s.rec.src)[0]);
				for (Report.Obj o : s.objects) {
					int reach = o.tag == 170 || o.tag == 172 ? (NewObjects.sameSection(o) ? Math.max(o.top, o.bottom) : o.top) : o.top + Math.max(0, o.height);
					h = Math.max(h, reach);
				}
				used += h;
			}
		}
		if (System.getenv("RPT_DEBUG") != null) System.err.println("page: height " + r.page.height + ", room " + room + ", page header and footer " + used);
		if (room > 0 && used > room) doc.dropSavedData("Page size overflow.");
	}
}
