package rptkit.core.formula;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The text of a date-time literal (between # and #), or a date-time string given to CDate,
 * DateValue and the like: a date, a time, or both. The runtime reads every literal as a
 * date-time, a time alone as one on no particular day.
 *
 * Measured on the runtime: dates as yyyy-mm-dd, m/d/yyyy or d/m/yyyy (with - / or . between),
 * m/d, month names (Jan 1, 2020; 1 Jan 2020; Jan 2020; Jan 1); times as h, h:mm or h:mm:ss with
 * an optional am or pm; a date then a time. Not read: a year alone, a weekday name, a 'T'
 * between date and time, a day the month does not have, an hour past 23.
 */
final class DateLiteral {

    private static final String MONTHS = "jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|june?|july?|"
            + "aug(?:ust)?|sep(?:t(?:ember)?)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?";
    private static final Pattern YMD = Pattern.compile("(\\d{4})[-/.](\\d{1,2})[-/.](\\d{1,2})");
    private static final Pattern MDY = Pattern.compile("(\\d{1,2})[-/.](\\d{1,2})(?:[-/.](\\d{4}|\\d{2}))?");
    private static final Pattern NAMED = Pattern.compile(
            "(?:(?:" + MONTHS + ")\\.?(?:\\s+\\d{1,2}(?:,?\\s+\\d{2,4})?|,?\\s+\\d{4})"
            + "|\\d{1,2}\\s+(?:" + MONTHS + ")\\.?(?:,?\\s+\\d{2,4})?)(?![a-z])",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern TIME = Pattern.compile(
            "(\\d{1,2})(?::(\\d{1,2})(?::(\\d{1,2})(?:\\.\\d+)?)?)?\\s*(am|pm|a\\.m\\.|p\\.m\\.)?");

    private DateLiteral() {
    }

    /** The literal's type (always date-time), or null when the runtime does not read it. */
    static Type type(String text) {
        String s = text.trim().replaceAll("\\s+", " ");
        if (s.isEmpty()) return null;
        Matcher m;
        String rest = null;
        if ((m = YMD.matcher(s)).lookingAt()) {
            int y = Integer.parseInt(m.group(1)), mo = Integer.parseInt(m.group(2)), d = Integer.parseInt(m.group(3));
            if (!validDate(y, mo, d)) return null;
            rest = s.substring(m.end());
        } else if ((m = MDY.matcher(s)).lookingAt() && (m.group(3) != null || !s.substring(m.end()).startsWith(":"))) {
            int a = Integer.parseInt(m.group(1)), b = Integer.parseInt(m.group(2));
            int y = m.group(3) == null ? 2000 : Integer.parseInt(m.group(3));
            if (!validDate(y, a, b) && !validDate(y, b, a)) return null;
            rest = s.substring(m.end());
        } else if ((m = NAMED.matcher(s)).lookingAt()) {
            rest = s.substring(m.end());
        }
        if (rest != null) {
            rest = rest.trim();
            if (rest.isEmpty()) return Type.DATETIME;
            return time(rest) ? Type.DATETIME : null;
        }
        return time(s) ? Type.DATETIME : null;
    }

    private static boolean time(String s) {
        Matcher m = TIME.matcher(s.toLowerCase(Locale.ROOT));
        if (!m.matches()) return false;
        int h = Integer.parseInt(m.group(1));
        int mi = m.group(2) == null ? 0 : Integer.parseInt(m.group(2));
        int se = m.group(3) == null ? 0 : Integer.parseInt(m.group(3));
        return h <= 23 && mi < 60 && se < 60;
    }

    private static boolean validDate(int y, int mo, int d) {
        if (mo < 1 || mo > 12 || d < 1) return false;
        int[] days = {31, 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31};
        int max = days[mo - 1];
        if (mo == 2 && (y % 4 == 0 && (y % 100 != 0 || y % 400 == 0))) max = 29;
        return d <= max;
    }
}
