package io.github.rohithv16.aem.jobmanager.audit;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * F7.3: hold precedence. A hold must beat every purge path for the days it covers and must not
 * block anything else once it has lapsed.
 */
class LegalHoldTest {

    private static final LocalDate DAY = LocalDate.of(2026, 12, 11);

    @Test
    void anEnvironmentHoldBlocksEveryDay() {
        LegalHold hold = hold(LegalHold.SCOPE_ENVIRONMENT, null, null, null);
        assertTrue(hold.blocks(DAY));
        assertTrue(hold.blocks(DAY.minusYears(2)));
        assertTrue(hold.active());
        assertTrue(hold.indefinite());
    }

    @Test
    void aDayHoldBlocksOnlyItsRange() {
        LegalHold hold = hold(LegalHold.SCOPE_DAY, DAY.minusDays(2), DAY, null);
        assertTrue(hold.blocks(DAY.minusDays(2)));
        assertTrue(hold.blocks(DAY.minusDays(1)));
        assertTrue(hold.blocks(DAY));
        assertFalse(hold.blocks(DAY.plusDays(1)));
        assertFalse(hold.blocks(DAY.minusDays(3)));
    }

    @Test
    void anExpiredHoldBlocksNothing() {
        LegalHold hold = hold(LegalHold.SCOPE_ENVIRONMENT, null, null,
                Instant.now().minusSeconds(60));
        assertFalse(hold.active());
        assertFalse(hold.blocks(DAY), "a lapsed hold must not stop retention forever");
    }

    @Test
    void aFutureExpiryIsStillActive() {
        LegalHold hold = hold(LegalHold.SCOPE_DAY, DAY, DAY, Instant.now().plusSeconds(3600));
        assertTrue(hold.active());
        assertTrue(hold.blocks(DAY));
        assertFalse(hold.indefinite());
    }

    @Test
    void aNullDayIsNeverBlocked() {
        assertFalse(hold(LegalHold.SCOPE_ENVIRONMENT, null, null, null).blocks(null));
    }

    private static LegalHold hold(String scope, LocalDate from, LocalDate to, Instant until) {
        return new LegalHold("hold-1", scope, from, to, "regulator request", "admin",
                Instant.now().minusSeconds(120), until);
    }
}
