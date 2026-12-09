package rptkit.core.formula;

import java.util.ArrayList;
import java.util.List;

/**
 * The field names a formula's text refers to ({@code {?param}}, {@code {@formula}}, {@code {Table.Field}}, ...), as the
 * lexer reads them: a name inside a comment or a string is not a reference (oracle, round 4: a selection of
 * {@code true // {?p}} or {@code "{?p}" = "{?p}"} does not use the parameter).
 */
public final class FieldRefs {
	private FieldRefs() {}

	/** Each field token's text, braces included, in order; lexing stops at the first token it cannot read. */
	public static List<String> of(String text, boolean basic) {
		List<String> out = new ArrayList<>();
		if (text == null || text.isEmpty()) return out;
		for (Lexer.Token t : basic ? Lexer.basic(text) : Lexer.crystal(text)) {
			if (t.kind == Lexer.Kind.FIELD) out.add(t.text);
			if (t.kind == Lexer.Kind.BAD || t.kind == Lexer.Kind.EOF) break;
		}
		return out;
	}
}
