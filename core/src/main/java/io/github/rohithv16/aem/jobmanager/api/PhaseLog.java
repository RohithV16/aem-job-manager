package io.github.rohithv16.aem.jobmanager.api;

import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The contract between a job that reports stages and the console's Phases view.
 *
 * <p>A job writes lines into its own progress log; the console turns each line it recognises into a
 * phase card. This class is that contract in one place, so a producing bundle does not have to
 * re-implement the format and the console does not have to guess at it: {@link #line(int, String)}
 * writes a conforming line, {@link #parse(String)} reads one back with the same rules the console
 * applies.</p>
 *
 * <h2>The format</h2>
 * <pre>
 * Phase &lt;number&gt;&lt;separator&gt;&lt;text&gt;
 * </pre>
 * <ul>
 *   <li><b>Phase</b> — case-insensitive ({@code phase 3: ...} is accepted).</li>
 *   <li><b>number</b> — 1 to 9 digits, 1-based. It is the card's identity: two lines with the same
 *       number are one card and the later line wins, which is how a stage written twice reads as its
 *       latest state.</li>
 * <li><b>separator</b> — required before any non-empty text: either {@code:}, {@code -},
 * {@code –} or {@code —} with up to 8 spaces or tabs around it (so {@code Phase 5: done}
 *       spaces or tabs before and after it (so {@code Phase 5 : done} is accepted). More than 8
 *       whitespace characters before the separator makes it part of the text instead.</li>
 * directly followed by letters ({@code Phase 1st attempt}) is not a phase line.</li>
 *   <li><b>text</b> — everything after the separator, shown as the card's detail. May be empty.</li>
 * </ul>
 *
 * <p>Accepted, and equivalent:</p>
 * <pre>
 * Phase 1: PREPROCESSING — reading 42 records
 * Phase 2 - loading the delta
 * phase 3: done
 * Phase 4
 * </pre>
 *
 * <h2>Writing one</h2>
 * <pre>
 * context.log(PhaseLog.line(1, "PREPROCESSING — reading 42 records"));
 * </pre>
 * <p>{@code JobExecutionContext.log(String, Object...)} is the only writer: lines written with a
 * logging framework (SLF4J) go to the instance log, not to the job, and never reach the console.
 * The method is part of the Sling Event API provided by AEM as a Cloud Service (the Sling Event
 * bundle 4.x, {@code org.apache.sling.event.jobs.consumer} 1.2+).</p>
 *
 * <h2>Reading the cards</h2>
 * <p>The console orders cards by number, marks each one COMPLETED / IN_PROGRESS / PENDING / FAILED
 * from the job's finished step count and state, and fills uncovered steps up to the clamped step
 * count with synthesised {@code Step N of M} cards (the step count is clamped to 40; log-derived
 * cards are not capped). Line length is not capped here, but a progress entry is a single line:
 * newlines are folded into spaces by {@link #line(int, String)}.</p>
 *
 * @since 1.0.0
 */
public final class PhaseLog {

    /** The word every phase line starts with. */
    public static final String PREFIX = "Phase";

    /** Digits allowed in a phase number: enough for any real stage count, short enough not to backtrack. */
    private static final String NUMBER = "\\d{1,9}";

    /**
     * The console's parser. Bounded separators and bounded whitespace on purpose: an unbounded
     * {@code \s*} between optional groups lets a long non-matching line backtrack.
     */
    private static final Pattern LINE = Pattern.compile(
            "^" + PREFIX + "[ \\t]+(" + NUMBER + ")(?!\\d)"
                    + "(?:[ \\t]{0,8}[:\\-\u2013\u2014][ \\t]{0,8}|[ \\t]{1,8}|(?=$))(.*)$",
            Pattern.CASE_INSENSITIVE);

    private PhaseLog() {
    }

    /**
     * A phase line ready to hand to {@code JobExecutionContext.log(...)}.
     *
     * @param number the 1-based stage number; the card's identity
     * @param text   what the stage is doing; folded onto one line
     * @throws IllegalArgumentException when {@code number} is not at least 1 — a phase is 1-based,
     *                                  and {@code Phase 0} would sort before every real stage
     */
    public static String line(int number, String text) {
        if (number < 1) {
            throw new IllegalArgumentException("A phase number starts at 1, not " + number + ".");
        }
        String detail = oneLine(text);
        return detail.isEmpty() ? PREFIX + " " + number : PREFIX + " " + number + ": " + detail;
    }

    /**
     * Reads a phase line exactly as the console does.
     *
     * @return the parsed number and text, or empty when the line is not a phase line
     */
    public static Optional<Parsed> parse(String line) {
        if (line == null) {
            return Optional.empty();
        }
        Matcher matcher = LINE.matcher(line.trim());
        if (!matcher.matches()) {
            return Optional.empty();
        }
        int number;
        try {
            number = Integer.parseInt(matcher.group(1));
        } catch (NumberFormatException exception) {
            // Defensive: the bounded pattern caps the number at 9 digits, so this is unreachable
            // for a valid match and never surfaces as an error.
            return Optional.empty();
        }
        if (number < 1) {
            return Optional.empty();
        }
        String text = matcher.group(2) == null ? "" : matcher.group(2).trim();
        return Optional.of(new Parsed(number, text, line.trim()));
    }

    /** True when the console would render this line as a phase card. */
    public static boolean isPhaseLine(String line) {
        return parse(line).isPresent();
    }

    /** Folds a value onto one line: progress entries are lines, not paragraphs. */
    private static String oneLine(String text) {
        if (text == null) {
            return "";
        }
        // \r\n first, so a CRLF pair becomes one space rather than two.
        return text.replace("\r\n", " ").replace('\r', ' ').replace('\n', ' ').trim();
    }

    /**
     * One parsed phase line.
     *
     * @param number the 1-based stage number
     * @param text   the detail after the separator, trimmed, possibly empty
     * @param line   the line as trimmed, which is what the card shows as its message
     */
    public record Parsed(int number, String text, String line) {
    }
}
