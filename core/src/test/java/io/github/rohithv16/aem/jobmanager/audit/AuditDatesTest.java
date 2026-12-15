package io.github.rohithv16.aem.jobmanager.audit;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.TimeZone;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * SEC-12: the audit day buckets are UTC, so the day a record lands in does not depend on the
 * author pod's local time zone.
 */
class AuditDatesTest {

    @Test
    void dayBucketsAreUtcRegardlessOfTheJvmTimeZone() {
        TimeZone original = TimeZone.getDefault();
        try {
            for (String tz : List.of("Asia/Kolkata", "America/Los_Angeles", "Pacific/Kiritimati")) {
                TimeZone.setDefault(TimeZone.getTimeZone(tz));
                assertEquals(ZoneId.of("UTC"), AuditDates.zone(), tz);
                LocalDate day = Instant.parse("2026-12-14T23:30:00Z").atZone(AuditDates.zone())
                        .toLocalDate();
                assertEquals(LocalDate.of(2026, 12, 14), day,
                        "an instant late on 14 Dec UTC must not move into 15 Dec because the pod is in " + tz);
            }
        } finally {
            TimeZone.setDefault(original);
        }
    }
}
