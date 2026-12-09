package rptkit.core.formula;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * The names a custom function cannot take: the formula languages' keywords, functions and special fields, compared
 * without case (probe w4/logic f/cfn.json: every name the checker knows, as the runtime answers it).
 */
public final class ReservedNames {
	private ReservedNames() {}

	/** Names the runtime also refuses that the checker has no table for (Basic's own words, its type names). */
	static final Set<String> MORE = new HashSet<>(Arrays.asList("option", "rem", "formula", "boolean", "number", "currency", "string", "call", "let", "double"));
	/** Names the checker knows that the runtime takes all the same. */
	static final Set<String> FREE = new HashSet<>(Arrays.asList("each", "horizontalpagenumber"));

	public static boolean reserved(String name) {
		String n = name.toLowerCase(Locale.ROOT);
		if (FREE.contains(n)) return false;
		return MORE.contains(n) || Builtins.get(n) != null || Builtins.SPECIAL.contains(n) || Builtins.SUMMARIES.contains(n) || Builtins.EVALUATION_TIME.contains(n)
				|| Builtins.SPECIAL_FIELDS.contains(n) || CrystalParser.RESERVED.contains(n) || BasicParser.RESERVED.contains(n);
	}
}
