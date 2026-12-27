package io.github.rohithv16.aem.jobmanager.audit;

import java.time.LocalDate;
import java.time.ZoneId;

/**
 * The calendar the audit trail is bucketed by.
 *
 * <p>Every row is written into a day bucket derived from its creation instant in UTC (the row
 * writer in {@link io.github.rohithv16.aem.jobmanager.audit.impl.AuditServiceImpl} does exactly
 * that). Every reader has to agree with it:
 * retention, holds and the default range the UI asks for. When they disagree, a row written at
 * 23:40 UTC lands in one day's bucket while a reader using the pod's local zone looks at the day
 * before it and reports a mismatch that is really a calendar disagreement.</p>
 *
 * <p>The zone is named once, here, instead of being left implicit in {@code LocalDate.now()} at a
 * dozen call sites. It is UTC regardless of the JVM or pod time zone, so the writer and every
 * reader share one calendar everywhere.</p>
 */
public final class AuditDates {

    private AuditDates() {
    }

    private static final ZoneId UTC = ZoneId.of("UTC");

    /** The zone the day buckets are keyed by: UTC, independent of the pod's local time zone. */
    public static ZoneId zone() {
        return UTC;
    }

    /** Today in {@link #zone()}. */
    public static LocalDate today() {
        return LocalDate.now(zone());
    }
}
