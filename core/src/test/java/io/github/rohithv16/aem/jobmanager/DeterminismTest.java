package io.github.rohithv16.aem.jobmanager;

import org.junit.jupiter.api.Test;

import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.TimeZone;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * F8.7: the suite must give the same answer on a UTC CI box and an IST workstation. Surefire pins
 * {@code user.timezone=UTC} and {@code user.language=en}/{@code user.country=US}; this test fails
 * loudly if that contract is removed.
 *
 * <p>There is no seeded random in production code (checked: no {@code java.util.Random},
 * {@code Math.random} or {@code ThreadLocalRandom} under {@code core/src/main}). When one is
 * introduced it must be constructed with a constant seed and the seed named in the test.</p>
 */
class DeterminismTest {

    @Test
    void theTestJvmRunsInUtc() {
        assertEquals("UTC", TimeZone.getDefault().getID());
        assertEquals("UTC", ZoneId.systemDefault().getId());
    }

    @Test
    void dateFormattingIsLocaleStable() {
        assertEquals(Locale.US, Locale.getDefault());
        assertEquals("2026-12-11", DateTimeFormatter.ISO_LOCAL_DATE
                .format(java.time.LocalDate.of(2026, 12, 11)));
    }
}
