package rptkit.core.edit;

/**
 * remove group:&lt;n&gt;: the core checks the number as the runtime does ("there are 0 groups, numbered from 1"), then
 * leaves the removal to the runtime.
 */
public final class GroupRemoveHandlers {
	private GroupRemoveHandlers() {}

	public static void register(Registry r) {
		r.verb("remove", "group", GroupRemoveHandlers::remove);
	}

	static void remove(Edit e) throws EditError {
		SortHandlers.number(e, e.scope().groups.size(), "group");
		throw new EditError(e.label() + ": remove is not possible on group in RptKit (use the Crystal Reports designer)");
	}
}
