package rptkit.core.edit;

import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import rptkit.core.model.Report;
import rptkit.core.model.SavedDataRules;

/**
 * Saved data the runtime's save leaves out because the report needs parameter values it does not have (oracle, round
 * 4). Main report only; a parameter's uses are {@link SavedDataRules#uses}: S selection, D shown itself, V through a
 * formula that is shown or read, C a hidden formula (condition formulas and the like), A an alert.
 * <p>
 * As the runtime opens a report with saved records, a parameter with no current values that the record or group
 * selection uses, and that the saved data was not made with a value for, is given a null value (the runtime then shows
 * [null] and AllowNullValue true, and writes the null into the file at its save): such a parameter is not missing, and
 * later edits that use it keep the saved data (cities with {?Prov} put in its selection, then printed, in a condition
 * formula, in a formula: kept).
 * <p>
 * The saved data is left out as the report opens, and so on every save, whatever the edits (the runtime-based RptKit
 * then says the save leaves it out "even without edits"), when:
 * <ul>
 * <li>a parameter the saved data was made with a value for has no current value (the usage samples, saved as
 * subreport-link targets with their link parameters' values: the runtime fails to convert the saved data);
 * <li>with saved records, a missing parameter (no current values, not given a null) is used by a formula that is shown
 * or by a hidden formula (V or C; files an older rptkit-core wrote: s3 with a printed formula on {?dt});
 * <li>the report is saved with totals and no records and its selection uses a string parameter
 * ({@link SavedDataRules#totalsLeftOut}: the budget samples).
 * </ul>
 * A parameter only shown by itself (D), or only in the selection, is no cause at open.
 * <p>
 * An edit that gives a missing parameter a use it did not have when the report was opened (S, D, V or C) drops the saved data with "Some parameters are missing
 * values" (a field, a formula or a text field showing it, a condition formula on an object, section or area, a tool
 * tip, a font colour, the selections, the saved data selection; a formula nothing shows or reads does not). An alert
 * that uses one makes the runtime's save fail to convert the saved data: that is left to the runtime.
 * <p>
 * The rules at open are fitted to what the runtime does, not known from inside it, so their warning makes rptkit run
 * the edits on the runtime when it is there (rptkit.core.cli.Main.needsRuntime).
 */
final class MissingValues {
	private MissingValues() {}

	static final String EVEN_WITHOUT_EDITS = "save: the report's saved data was not kept: Crystal Reports' save leaves it out of this report even "
			+ "without edits. The report shows data again once it is refreshed in the designer or on the server";

	/** What the report was like when it was opened. */
	static final class AtOpen {
		/** The runtime's save leaves the saved data out even without edits. */
		boolean leftOut;
		/** Parameters (lower case) the runtime gives a null value as it opens the report. */
		final Set<String> nulls = new HashSet<>();
		/** Each parameter's uses when the report was opened. */
		Map<String, String> uses = new java.util.HashMap<>();
	}

	/** True when the main report (not only a subreport) has saved data. */
	static boolean mainSaved(Doc doc) {
		for (rptkit.core.Report.Part p : doc.src.codec.parts) {
			if (!p.storage().isEmpty()) continue;
			if (p.base().equals("SavedRecordsStream") || p.base().equals("TotallerStream")) return true;
		}
		return false;
	}

	/** Reads the report as it was opened. */
	static AtOpen open(Doc doc) {
		AtOpen a = new AtOpen();
		boolean saved = false, records = false;
		for (rptkit.core.Report.Part p : doc.src.codec.parts) {
			if (!p.storage().isEmpty()) continue;
			if (p.base().equals("SavedRecordsStream")) saved = records = true;
			if (p.base().equals("TotallerStream")) saved = true;
		}
		if (!saved) return a;
		Report r = doc.model;
		if (!records && SavedDataRules.totalsLeftOut(r)) {
			a.leftOut = true;
			return a;
		}
		Map<String, String> uses = SavedDataRules.uses(r);
		a.uses = uses;
		for (Report.Parameter p : r.parameters) {
			if (!p.currentValues.isEmpty()) continue;
			String n = p.name.toLowerCase(Locale.ROOT);
			String u = uses.getOrDefault(n, "");
			if (p.savedValues >= 1) a.leftOut = true;
			else if (records && u.contains("S")) a.nulls.add(n);
		}
		if (records && !a.leftOut) {
			for (Report.Parameter p : r.parameters) {
				String n = p.name.toLowerCase(Locale.ROOT);
				if (!p.currentValues.isEmpty() || a.nulls.contains(n)) continue;
				String u = uses.getOrDefault(n, "");
				if (u.contains("V") || u.contains("C")) a.leftOut = true;
			}
		}
		return a;
	}

	/** At the save: drops the saved data as the runtime's save does, with its words for a report that dropped it before the edits. */
	static void atSave(Doc doc) {
		if (doc.savedDataDropped || !mainSaved(doc)) return; // a subreport's saved data alone is kept (sv1)
		if (doc.atOpen.leftOut) {
			doc.dropSavedDataAs(EVEN_WITHOUT_EDITS);
			return;
		}
		Report r = doc.model;
		Map<String, String> uses = SavedDataRules.uses(r);
		boolean miss = false, alert = false;
		for (Report.Parameter p : r.parameters) {
			String n = p.name.toLowerCase(Locale.ROOT);
			if (!p.currentValues.isEmpty() || doc.atOpen.nulls.contains(n)) continue;
			String u = uses.getOrDefault(n, ""), before = doc.atOpen.uses.getOrDefault(n, "");
			for (char c : u.toCharArray()) {
				if (before.indexOf(c) >= 0) continue; // a use it had when opened (a parameter shown by itself) is no new cause
				if (c == 'A') alert = true;
				else miss = true;
			}
		}
		if (miss) doc.dropSavedData("Some parameters are missing values");
		else if (alert) doc.dropSavedData("an alert uses a parameter without current values: Crystal Reports' save then fails to convert the "
				+ "saved data, which is not worked out by RptKit");
	}
}
