package io.github.rohithv16.aem.jobmanager.audit;

import java.time.LocalDate;
import java.time.ZoneId;

/**
 * The calendar the audit trail is bucketed by.
 *
 * <p>Every row is written into a day bucket derived from its creation instant in the author
 * instance's own time zone (the row writer in {@link AuditServiceImpl} does exactly that). Every
 * reader has to agree with it: retention, seals, holds and the default range the UI asks for. When
 * they disagree, a row written at 23:40 local time lands in one day's bucket while the seal covers
 * the day before it, and the chain verification reports a break that is really a calendar
 * mismatch.</p>
 *
 * <p>The zone is therefore named once, here, instead of being left implicit in
 * {@code LocalDate.now()} at a dozen call sites. That does not change today's behaviour — the JVM
 * default is still the calendar — it makes the dependency reviewable and gives a single place to
 * change if buckets ever move to UTC.</p>
 */
public final class AuditDates {

    private AuditDates() {
    }

    /** The zone the day buckets are keyed by: UTC, independent of the pod's local time zone. */
    public static ZoneId zone() {
        return ZoneId.of("UTC");
    }

    /** Today in {@link #zone()}. */
    public static LocalDate today() {
        return LocalDate.now(zone());
    }
}
