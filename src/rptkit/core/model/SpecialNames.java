package rptkit.core.model;

/**
 * Special-field codes (the code u16 of a 159 field object, and the byte of a record 120) and
 * their names in formula form. Codes 0-17 from the corpus; 19-24 from probe e6 (fields the
 * runtime added, read back through the oracle). Code 18 was not seen.
 */
public final class SpecialNames {
	private SpecialNames() {}

	static final String[] NAMES = {"PrintDate", "PrintTime", "ModificationDate", "ModificationTime", "DataDate", "DataTime",
			"RecordNumber", "PageNumber", "GroupNumber", "TotalPageCount", "ReportTitle", "ReportComments", "RecordSelection",
			"GroupSelection", "FileName", "FileAuthor", "FileCreationDate", "PageNofM", null, "CurrentCEUserName",
			"CurrentCEUserID", "CurrentCEUserTimeZone", "PrintTimeZone", "DataTimeZone", "ContentLocale"};

	/** Value types (as record 113 numbers them) of the codes past 17, which have no 120 record to give one. */
	static final int[] TYPES = {9, 10, 9, 10, 9, 10, 5, 5, 5, 5, 11, 11, 11, 11, 11, 11, 9, 11, -1, 11, 5, 11, 11, 11, 11};

	public static String name(int code) {
		return code >= 0 && code < NAMES.length && NAMES[code] != null ? NAMES[code] : "Special" + code;
	}

	/** The value type for a code past 17, or -1 to take the one its 120 record gives. */
	public static int type(int code) {
		return code >= 18 && code < TYPES.length ? TYPES[code] : -1;
	}
}
