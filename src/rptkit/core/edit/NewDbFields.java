package rptkit.core.edit;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import rptkit.core.model.Report;

/**
 * Field objects for database fields the report did not use (newfield cases, probes n1..n3): the field joins the field
 * block when the object is added (NewObjects.addDbField). At the save, a field still shown makes the saved data go
 * ("Database connectivity is unsupported."), when its report or subreport has saved records or totals of its own (one
 * without, as Payments' Checks and CreditCards, keeps the report's). One whose objects were removed again in the
 * same edit list leaves the field block as it was, and the saved data stays (cases 0018, 0028).
 */
final class NewDbFields {
	private NewDbFields() {}

	@SuppressWarnings("unchecked")
	static Set<String> added(Doc doc) {
		return (Set<String>) doc.state.computeIfAbsent("newdb.fields", k -> new HashSet<String>());
	}

	/** Notes a field ("Table.Field") added to the field block of the edit's scope. */
	static void added(Edit e, String ref) {
		added(e.doc).add(e.scope().storage + "\u0000" + ref.toLowerCase(Locale.ROOT));
		e.doc.saveHooks.put("newdb.fields", NewDbFields::save);
	}

	/** After objects were removed: the fields this edit list added that nothing reads any more leave the field block. */
	static void removed(Edit e) throws EditError {
		Set<String> mine = new HashSet<>();
		String st = e.scope().storage + "\u0000";
		for (String k : added(e.doc)) if (k.startsWith(st)) mine.add(k.substring(st.length()));
		if (mine.isEmpty()) return;
		TableHandlers.pruneUnread(e, mine);
		Report scope = e.scope();
		for (String ref : mine) if (TableHandlers.indexOf(scope, ref) < 0) added(e.doc).remove(st + ref);
	}

	static void save(Doc doc, List<String> changes, List<String> warnings, List<String> errors) {
		for (String k : added(doc)) {
			int z = k.indexOf('\u0000');
			String storage = k.substring(0, z), ref = k.substring(z + 1);
			Report scope = null;
			if (storage.equals(doc.model.storage)) scope = doc.model;
			else for (Report s : doc.model.subreports) if (s.storage.equals(storage)) scope = s;
			if (scope == null || TableHandlers.indexOf(scope, ref) < 0) continue;
			if (!savedRecords(doc, storage)) continue;
			doc.dropSavedData("Database connectivity is unsupported.");
			return;
		}
	}

	/**
	 * Whether the report or subreport has saved records or totals of its own, beside its Contents (Picklist: totals only,
	 * dropped, case 0022; m1b.rpt, whose main report has none but whose subreports have, keeps them for a main report
	 * field, case 0067).
	 */
	static boolean savedRecords(Doc doc, String storage) {
		String prefix = storage.isEmpty() ? "" : storage + "/";
		for (rptkit.core.Report.Part p : doc.src.codec.parts) {
			if (!p.base().equals("SavedRecordsStream") && !p.base().equals("TotallerStream")) continue;
			String path = p.path();
			String dir = path.contains("/") ? path.substring(0, path.lastIndexOf('/') + 1) : "";
			if (dir.equals(prefix)) return true;
		}
		return false;
	}
}
