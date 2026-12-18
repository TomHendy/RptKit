package rptkit.core.edit;

import java.util.Locale;
import java.util.Map;
import rptkit.core.model.GroupRecord;
import rptkit.core.model.Rec;
import rptkit.core.model.Report;

/**
 * A group's Options.DateCondition, as the runtime's GroupController.Modify saves it: the one byte after the group
 * field's index in its 229, from 0 (daily) to 11 (by AM/PM) on a date-time field, 0 to 7 on a date field, and on a
 * time field counted from by second (0 by second to 3 by AM/PM). The group's summaries, name field and text elements
 * name the group by number and follow; formulas keep their text, so one naming the old condition no longer compiles.
 */
final class GroupDates {
	private GroupDates() {}

	static final String KEY = "Options.DateCondition";

	static final String REGROUP = "save: the report's saved data was not kept: a group's date condition changed, and its saved records are not "
			+ "grouped again by RptKit. The report shows data again once it is refreshed in the designer or on the server";

	/** The stored code of a condition for a field of this value type, or an error naming the conditions it takes. */
	static int code(Edit e, int valueType, Object v) throws EditError {
		if (valueType != 9 && valueType != 10 && valueType != 15)
			throw new EditError(e.label() + ": " + KEY + ": the group is not on a date, time or date-time field, so it has no date condition");
		int c = condition(e, v);
		if (valueType == 9 && c > 7) throw new EditError(e.label() + ": " + KEY + ": a group on a date field takes Daily to Annually, not " + v);
		if (valueType == 10 && c < 8) throw new EditError(e.label() + ": " + KEY + ": a group on a time field takes by Second, by Minute, by Hour or by AmPm, not " + v);
		return valueType == 10 ? c - 8 : c;
	}

	/** A condition as inspect names it ("Monthly", "by Hour"), or as a formula does ("monthly", "by AMPM"). */
	static int condition(Edit e, Object v) throws EditError {
		if (v instanceof String) {
			String s = squash((String) v);
			if (s.startsWith("crdatecondition")) s = s.substring(15);
			for (int i = 0; i < Report.Group.CONDITIONS.length; i++) {
				String c = squash(Report.Group.CONDITIONS[i]);
				if (s.equals(c) || i >= 8 && s.equals(c.substring(2))) return i;
			}
		}
		throw new EditError(e.label() + ": " + KEY + ": " + Val.show(v) + " is not a date condition (Daily, Weekly, Biweekly, Semimonthly, Monthly, "
				+ "Quarterly, Semiannually, Annually, by Second, by Minute, by Hour, by AmPm)");
	}

	static String squash(String s) { return s.replaceAll("[\\s_-]+", "").toLowerCase(Locale.ROOT); }

	static void set(Edit e, int n, Object v) throws EditError {
		Report scope = e.scope();
		Rec rec = SortHandlers.group229(scope, n);
		GroupRecord gr = SortHandlers.groupRecord(e, scope, n);
		Report.Group g = null;
		for (Report.Group x : scope.groups) if (x.rec == rec) g = x;
		if (g == null) throw new EditError(e.label() + ": the group's record was not found");
		if (gr.direction == 3)
			throw new EditError(e.label() + ": " + KEY + ": a group in specified order has no date condition; its named groups say what goes in each");
		int vt = g.valueType;
		if (vt < 0) {
			NewObjects.FieldRef f = NewObjects.field(e, scope, "{" + g.field + "}");
			if (f != null) vt = f.valueType;
		}
		int code = code(e, vt, v);
		if (code == gr.dateCondition) return;
		Map<String, String> before = SortHandlers.compiles(e);
		gr.dateCondition = code;
		rec.src.setBody(gr.encode());
		if (e.doc.hasSavedData()) e.doc.dropSavedDataAs(REGROUP);
		FormulaHandlers.reload(e);
		for (Map.Entry<String, String> x : SortHandlers.compiles(e).entrySet())
			if (!x.getValue().isEmpty() && "".equals(before.get(x.getKey())))
				e.warn(e.label() + ": " + x.getKey() + " no longer compiles: " + x.getValue());
	}
}
