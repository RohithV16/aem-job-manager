package io.github.rohithv16.aem.jobmanager;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * F8.7: the quarantine mechanism itself, and the template for a flaky test.
 *
 * <p>Owner: build maintainers. Expiry: 10 days from the tag date. Promotion rule: a quarantined
 * test that stays green under {@code mvn -Pquarantine test} for 10 consecutive days loses the tag.
 * The default PR run excludes this group; {@code -Pquarantine} runs only it with one rerun.
 * {@code scripts/quarantine-list.sh} prints the current list for the build summary.</p>
 */
@Tag("quarantine")
class QuarantineMechanismTest {

    @Test
    void theQuarantineProfileCanRunAnExcludedTest() {
        assertTrue(true, "reaching this assertion proves the profile selected the group");
    }
}
