package io.github.rohithv16.aem.jobmanager.api.support;

/**
 * One CSV cell, escaped once.
 *
 * <p>Two rules, both load-bearing:</p>
 * <ul>
 *   <li><b>Formula neutralisation.</b> A value starting with {@code = + - @}, a tab or a carriage
 *       return is executed as a formula when the export is opened in Excel or Sheets. Prefixing a
 *       single quote keeps it text without changing what a reader sees. Any field that carries
 *       repository or job data (topics, messages, user names) can start with one of them, so the
 *       check belongs in the shared cell writer, not in the export that happened to be reviewed.</li>
 *   <li><b>RFC 4180 quoting.</b> Comma, double quote, CR or LF force a quoted cell, with embedded
 *       quotes doubled.</li>
 * </ul>
 */
public final class Csv {

    private Csv() {
    }

    /** The cell for {@code value}; {@code null} becomes an empty cell. */
    public static String cell(String value) {
        if (value == null) {
            return "";
        }
        String safe = value;
        if (!safe.isEmpty()) {
            char first = safe.charAt(0);
            if (first == '=' || first == '+' || first == '-' || first == '@'
                    || first == '\t' || first == '\r') {
                safe = "'" + safe;
            }
        }
        boolean quote = safe.indexOf(',') >= 0 || safe.indexOf('"') >= 0
                || safe.indexOf('\n') >= 0 || safe.indexOf('\r') >= 0;
        String escaped = safe.replace("\"", "\"\"");
        return quote ? "\"" + escaped + "\"" : escaped;
    }
}
