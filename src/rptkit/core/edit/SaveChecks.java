package rptkit.core.edit;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import rptkit.core.formula.FieldRefs;
import rptkit.core.formula.FormulaChecker;
import rptkit.core.model.Report;

/**
 * What the runtime's save finds about the edited report as a whole, before it is written.
 *
 * A text object that shows a formula with an error: the runtime cannot open the report ("Load report failed."), while a
 * field object that shows it, or a formula that uses it, opens. {@link #textFormulas} refuses the save.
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

	/** An error for each formula a text object shows that does not compile in the saved report and did when it was opened. */
	static void textFormulas(Report opened, Report saved, List<String> errors) {
		List<Report> scopes = new ArrayList<>();
		scopes.add(saved);
		scopes.addAll(saved.subreports);
		for (Report r : scopes) {
			Map<String, String> shownBy = new LinkedHashMap<>();
			for (Report.Area a : r.areas) for (Report.Section s : a.sections) for (Report.Obj o : s.objects)
				for (Report.Paragraph p : o.paragraphs) for (Report.Element el : p.elements) {
					if (el.field == null) continue;
					for (String f : FieldRefs.of(el.field.startsWith("{") ? el.field : "{" + el.field + "}", false))
						if (f.startsWith("{@")) shownBy.putIfAbsent(f.substring(2, f.length() - 1).toLowerCase(Locale.ROOT), o.name);
				}
			Report was = r == saved ? opened : null;
			if (r != saved && opened != null) for (Report s : opened.subreports) if (s.name.equalsIgnoreCase(r.name)) was = s;
			for (Map.Entry<String, String> x : shownBy.entrySet()) {
				Report.Formula f = r.formula(x.getKey());
				if (f == null || f.text == null || f.text.trim().isEmpty()) continue;
				FormulaChecker.Result now = Fx.check(r, f.text, f.basic, FormulaChecker.Context.FORMULA);
				if (now.ok()) continue;
				Report.Formula before = was == null ? null : was.formula(f.name);
				if (before != null && before.text != null && !before.text.trim().isEmpty() && !Fx.check(was, before.text, before.basic, FormulaChecker.Context.FORMULA).ok()) continue;
				errors.add("save: " + (r == saved ? "" : "subreport " + r.name + ": ") + "text " + x.getValue() + " shows formula " + f.name
						+ ", which does not compile (" + Fx.message(now.errors().isEmpty() ? now.warnings().get(0) : now.errors().get(0)) + "); Crystal Reports cannot open a report whose text shows such a formula");
			}
		}
	}
}
