package io.github.rohithv16.aem.jobmanager.api.model;

import io.github.rohithv16.aem.jobmanager.api.support.JobActionPolicy;
import io.github.rohithv16.aem.jobmanager.service.JobControlService;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/**
 * F7.4: the explainer's mapping from the policy's own reason code to the fact that produced it.
 *
 * <p>The verdict itself comes from {@link JobControlService#plan} at runtime (the same gate the
 * action uses), so what is assertable here is the mapping: a reason must name the failing input, not
 * restate the verdict.</p>
 */
class ExplainMappingTest {

    private final JobManagerSettings settings = mock(JobManagerSettings.class);

    @Test
    void readOnlyNamesTheWriteSwitchAndNotTheRole() {
        String check = ExplainModel.failingCheck(JobActionPolicy.READ_ONLY,
                capabilities("viewer"), settings);
        assertTrue(check.contains("readOnlyMode"));
    }

    @Test
    void roleTooLowNamesTheActualRole() {
        String check = ExplainModel.failingCheck(JobActionPolicy.ROLE_TOO_LOW,
                capabilities("viewer"), settings);
        assertTrue(check.contains("viewer"));
        assertTrue(check.contains("below"));
    }

    @Test
    void actionDisabledNamesThePerActionSwitch() {
        assertTrue(ExplainModel.failingCheck(JobActionPolicy.ACTION_DISABLED,
                capabilities("operator"), settings).contains("switch"));
    }

    @Test
    void ootbNamesTheConfigurationKey() {
        assertTrue(ExplainModel.failingCheck(JobActionPolicy.OOTB_PROTECTED,
                capabilities("admin"), settings).contains("allowOotbOperations"));
    }

    @Test
    void jobStateReasonsNameTheJobNotTheUser() {
        String check = ExplainModel.failingCheck(JobActionPolicy.STATE_NOT_STOPPABLE,
                capabilities("operator"), settings);
        assertTrue(check.contains("job"));
    }

    @Test
    void notFoundNamesTheResolutionFailure() {
        assertTrue(ExplainModel.failingCheck(JobActionPolicy.NOT_FOUND,
                capabilities("admin"), settings).contains("does not resolve"));
    }

    @Test
    void anUnknownReasonIsPassedThroughNeverInvented() {
        assertEquals("the action policy returned SOMETHING_NEW",
                ExplainModel.failingCheck("SOMETHING_NEW", capabilities("admin"), settings));
        assertNull(ExplainModel.failingCheck(null, capabilities("admin"), settings));
    }

    @Test
    void theMessageUsesTheActionThatWasAskedAbout() {
        String retry = ExplainModel.message(JobActionPolicy.ROLE_TOO_LOW, "RETRY");
        assertTrue(retry.contains("retry"), retry);
        String stop = ExplainModel.message(JobActionPolicy.ROLE_TOO_LOW, "STOP");
        assertTrue(stop.contains("stop"), stop);
    }

    private static JobDtos.Capabilities capabilities(String role) {
        return new JobDtos.Capabilities(role, true, false, false, false, false, false, false,
                true, false);
    }
}
