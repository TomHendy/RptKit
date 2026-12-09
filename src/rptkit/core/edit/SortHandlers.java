package rptkit.core.edit;

import java.util.List;
import java.util.Map;
import rptkit.core.Tslv;
import rptkit.core.model.Rec;
import rptkit.core.model.Report;

/**
 * Record sorts and groups: "set sort:<n>" (Direction) and "set group:<n>" (Sort.Direction ascending or descending).
 *
 * A record sort is a 41 in the report body: str field, 3 bytes, u8 direction (0 ascending, 1 descending). A group is a
 * 229 in its group header/footer pair (136): str field, 6 bytes, [4] and [5] the direction (also the record's last byte;
 * 3 is specified order, whose 231/233 children and order formula the engine does not rewrite yet). Learned from the oracle (a sort's
 * Direction changes only that byte; its SortField cannot be changed: "Unable to change the sorting field of a sort
 * object").
 */
public final class SortHandlers {
	private SortHandlers() {}

	public static void register(Registry r) {
		r.verb("set", "sort", SortHandlers::sort);
		r.verb("set", "group", SortHandlers::group);
	}

	/** The runtime's SortDirection names, in its message's order; the records hold 0 ascending, 1 descending. */
	static final String[] DIRECTIONS = Val.type(new String[] {"NoSort", "AscendingOrder", "DescendingOrder", "TopNOrder", "BottomNOrder", "TopNPercentage", "BottomNPercentage"}, "SortDirection");

	/** The record's direction byte for a SortDirection, or -1 when the engine does not set that one. */
	static int code(int d) { return d == 1 ? 0 : d == 2 ? 1 : -1; }

	static int number(Edit e, int count, String what) throws EditError {
		int n;
		try {
			n = Integer.parseInt(e.name.trim());
		} catch (NumberFormatException x) {
			throw new EditError(e.label() + ": " + what + " is a number, from 1");
		}
		if (n < 1 || n > count) throw new EditError(e.label() + (count == 1 ? ": there is 1 " + what : ": there are " + count + " " + what + "s") + ", numbered from 1");
		return n;
	}

	static void sort(Edit e) throws EditError {
		Report scope = e.scope();
		// the record sorts (a 41 on a summary sorts a group's groups: groupsort:<n>)
		List<Rec> recs = new java.util.ArrayList<>();
		for (Report.Sort x : scope.sorts) recs.add(x.rec);
		int n = number(e, recs.size(), "sort");
		Map<String, Object> values = e.values();
		List<String> keys = Edit.hashOrder(values.keySet());
		for (String k : keys) {
			if (k.equals("SortField")) throw new EditError(e.label() + ": Unable to change the sorting field of a sort object");
			if (!k.equals("Direction")) throw new EditError(e.label() + ": Sort has no property " + k + " that can be set (it has Direction, SortField)");
		}
		if (values.containsKey("Direction")) {
			int d = code(Val.enumeration(new Path("Direction"), values.get("Direction"), DIRECTIONS));
			// the runtime takes only ascending and descending on a record sort (oracle: NoSort, TopNOrder)
			if (d < 0) throw new EditError(e.label() + ": The sort direction is not valid.");
			Tslv.Record r = recs.get(n - 1).src;
			byte[] b = Bytes.copy(r.body());
			int at = Bytes.strSize(b, 0) + 3;
			if (b[at] != (byte) d) staleChart(e);
			b[at] = (byte) d;
			r.setBody(b);
		}
		e.change(e.label() + ": set " + String.join(", ", keys));
	}

	/**
	 * A chart keeps its values, in the records' order, in the saved data: the runtime works them out again on save, the
	 * engine cannot, so after a change of order the saved data would show the old chart (pdf). It goes, with the warning.
	 */
	static void staleChart(Edit e) {
		for (Report.Section sec : e.scope().sections())
			for (Report.Obj o : sec.objects)
				if ("Chart".equals(o.kind)) {
					e.doc.dropSavedData("a chart shows the records in their old order, and saved values are not worked out again by RptKit");
					return;
				}
	}

	static void group(Edit e) throws EditError {
		Report scope = e.scope();
		List<Rec> recs = new java.util.ArrayList<>();
		for (Rec k : scope.body.kids) if (k.tag == 136) for (Rec g : k.kids) if (g.tag == 229) recs.add(g);
		int n = number(e, recs.size(), "group");
		Map<String, Object> values = e.values();
		List<String> keys = Edit.hashOrder(values.keySet());
		{
			byte[] b0 = recs.get(n - 1).body;
			int dir0 = b0[Bytes.strSize(b0, 0) + 4] & 0xff;
			int gi = scope.groups.indexOf(null);
			for (int i = 0; i < scope.groups.size(); i++) if (scope.groups.get(i).rec == recs.get(n - 1)) gi = i;
			if (gi >= 0 && GroupOptions.handles(values, dir0)) {
				GroupOptions.set(e, scope, gi, recs.get(n - 1));
				return;
			}
		}
		for (String k : keys) {
			if (!k.equals("Sort.Direction"))
				throw new EditError(e.label() + ": set " + k + " on a group is not possible in RptKit (use the Crystal Reports designer)");
		}
		int d = code(Val.enumeration(new Path("Sort.Direction"), values.get("Sort.Direction"), DIRECTIONS));
		if (d < 0) throw new EditError(e.label() + ": set Sort.Direction " + values.get("Sort.Direction") + " is not possible on group in RptKit (use the Crystal Reports designer)");
		Tslv.Record r = recs.get(n - 1).src;
		byte[] b = Bytes.copy(r.body());
		int at = Bytes.strSize(b, 0) + 4;
		if ((b[at] & 0xff) > 2) throw new EditError(e.label() + ": the group is in specified order; setting its Sort.Direction is not possible in RptKit (use the Crystal Reports designer)");
		// the direction is kept three times: [4], [5] and the record's last byte
		if (b[at] != (byte) d) staleChart(e);
		b[at] = (byte) d;
		b[at + 1] = (byte) d;
		b[b.length - 1] = (byte) d;
		r.setBody(b);
		e.change(e.label() + ": set " + String.join(", ", keys));
	}
}
