package io.github.rohithv16.aem.jobmanager.api.support;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.service.TopicCatalog;
import io.github.rohithv16.aem.jobmanager.util.JobMapper;
import org.apache.sling.event.jobs.Job;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * F1.2: every reason code is produced by one matrix, and the read-only refusal is never reported as
 * a role problem.
 */
class JobActionPolicyTest {

    private static final String TOPIC = "com/mandg/import";
    private static final String PLATFORM_TOPIC = "com/day/cq/replication";

    // --- fixtures -------------------------------------------------------------------------------

    private static JobDtos.Capabilities caps(String role, boolean readOnly) {
        return new JobDtos.Capabilities(role, true, true, true, true, true, true, true, readOnly, !readOnly);
    }

    private static JobManagerSettings settings() {
        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.allowStop()).thenReturn(true);
        when(settings.allowRetry()).thenReturn(true);
        when(settings.allowRemove()).thenReturn(true);
        when(settings.allowRequeue()).thenReturn(true);
        when(settings.allowSchedule()).thenReturn(true);
        when(settings.allowOotbOperations()).thenReturn(true);
        return settings;
    }

    private static TopicCatalog catalog(boolean custom) {
        TopicCatalog catalog = mock(TopicCatalog.class);
        when(catalog.isCustom(org.mockito.ArgumentMatchers.anyString())).thenReturn(custom);
        return catalog;
    }

    private static Job job(Job.JobState state, String topic, int retryCount, int numberOfRetries) {
        Job job = mock(Job.class);
        when(job.getId()).thenReturn("job-1");
        when(job.getTopic()).thenReturn(topic);
        when(job.getJobState()).thenReturn(state);
        when(job.getRetryCount()).thenReturn(retryCount);
        when(job.getNumberOfRetries()).thenReturn(numberOfRetries);
        return job;
    }

    private static Job job(Job.JobState state) {
        return job(state, TOPIC, 0, 10);
    }

    private static String reason(Job job, JobActionPolicy.Action action, JobDtos.Capabilities capabilities,
                                 TopicCatalog catalog, JobManagerSettings settings) {
        return JobActionPolicy.decide(action, job, capabilities, catalog, settings).reason();
    }

    // --- reason codes ---------------------------------------------------------------------------

    @Test
    void okWhenEveryRequestLevelAndStateRulePasses() {
        Job active = job(Job.JobState.ACTIVE);
        Map<JobActionPolicy.Action, JobActionPolicy.Decision> decisions =
                JobActionPolicy.decide(active, caps("admin", false), catalog(true), settings());

        assertEquals(5, decisions.size(), "the matrix answers for every action, including SCHEDULE");
        assertEquals(JobActionPolicy.OK, decisions.get(JobActionPolicy.Action.STOP).reason());
        assertTrue(decisions.get(JobActionPolicy.Action.STOP).allowed());
    }

    @Test
    void readOnlyWinsOverRoleSoTheReasonIsAccurate() {
        // A viewer in a frozen console must hear "read-only", not "your role is too low".
        JobDtos.Capabilities frozenViewer = caps("viewer", true);
        Job active = job(Job.JobState.ACTIVE);

        for (JobActionPolicy.Action action : JobActionPolicy.Action.values()) {
            JobActionPolicy.Decision decision = JobActionPolicy.decide(action, active, frozenViewer,
                    catalog(true), settings());
            assertFalse(decision.allowed(), action + " must be refused in read-only mode");
            assertEquals(JobActionPolicy.READ_ONLY, decision.reason(), action + " must report READ_ONLY");
        }
    }

    @Test
    void readOnlyIsReportedEvenForAnAdmin() {
        Job stopped = job(Job.JobState.STOPPED);
        assertEquals(JobActionPolicy.READ_ONLY, reason(stopped, JobActionPolicy.Action.REMOVE,
                caps("admin", true), catalog(true), settings()));
    }

    @Test
    void roleTooLowSeparatesOperatorFromAdministrator() {
        Job finished = job(Job.JobState.STOPPED);
        JobDtos.Capabilities viewer = caps("viewer", false);
        JobDtos.Capabilities operator = caps("operator", false);

        assertEquals(JobActionPolicy.ROLE_TOO_LOW,
                reason(finished, JobActionPolicy.Action.STOP, viewer, catalog(true), settings()));
        assertEquals(JobActionPolicy.ROLE_TOO_LOW,
                reason(finished, JobActionPolicy.Action.RETRY, viewer, catalog(true), settings()));
        // Remove edits history: operators may not, administrators may.
        assertEquals(JobActionPolicy.ROLE_TOO_LOW,
                reason(finished, JobActionPolicy.Action.REMOVE, operator, catalog(true), settings()));
        assertEquals(JobActionPolicy.OK,
                reason(finished, JobActionPolicy.Action.REMOVE, caps("admin", false), catalog(true), settings()));
        assertEquals(JobActionPolicy.OK,
                reason(finished, JobActionPolicy.Action.REQUEUE, operator, catalog(true), settings()));
    }

    @Test
    void actionDisabledByThePerActionSwitch() {
        JobManagerSettings settings = settings();
        when(settings.allowStop()).thenReturn(false);
        Job active = job(Job.JobState.ACTIVE);

        assertEquals(JobActionPolicy.ACTION_DISABLED,
                reason(active, JobActionPolicy.Action.STOP, caps("admin", false), catalog(true), settings));
    }

    @Test
    void ootbProtectedWhenOotbOperationsAreOff() {
        JobManagerSettings settings = settings();
        when(settings.allowOotbOperations()).thenReturn(false);
        Job platform = job(Job.JobState.STOPPED, PLATFORM_TOPIC, 0, 10);
        Job custom = job(Job.JobState.STOPPED, TOPIC, 0, 10);

        assertEquals(JobActionPolicy.OOTB_PROTECTED,
                reason(platform, JobActionPolicy.Action.REMOVE, caps("admin", false), catalog(false), settings));
        assertEquals(JobActionPolicy.OOTB_PROTECTED,
                reason(platform, JobActionPolicy.Action.RETRY, caps("admin", false), catalog(false), settings));
        assertEquals(JobActionPolicy.OK,
                reason(custom, JobActionPolicy.Action.REMOVE, caps("admin", false), catalog(true), settings));
    }

    @Test
    void unknownStateBlocksEveryAction() {
        Job unreadable = job(null);

        for (JobActionPolicy.Action action : JobActionPolicy.Action.values()) {
            assertEquals(JobActionPolicy.UNKNOWN_STATE,
                    reason(unreadable, action, caps("admin", false), catalog(true), settings()),
                    action + " must not be offered on an unreadable state");
        }
    }

    @Test
    void retriesExhaustedWhenTheBudgetIsSpent() {
        Job failedAtLimit = job(Job.JobState.ERROR, TOPIC, 3, 3);
        Job givenUp = job(Job.JobState.GIVEN_UP, TOPIC, 0, 10);
        Job stillHasRetries = job(Job.JobState.ERROR, TOPIC, 1, 3);

        assertEquals(JobActionPolicy.RETRIES_EXHAUSTED,
                reason(failedAtLimit, JobActionPolicy.Action.RETRY, caps("admin", false), catalog(true), settings()));
        assertEquals(JobActionPolicy.RETRIES_EXHAUSTED,
                reason(givenUp, JobActionPolicy.Action.RETRY, caps("admin", false), catalog(true), settings()),
                "GIVEN_UP means Sling already gave up");
        assertEquals(JobActionPolicy.OK,
                reason(stillHasRetries, JobActionPolicy.Action.RETRY, caps("admin", false), catalog(true), settings()));
    }

    @Test
    void terminalIsRequiredForRemoveAndRequeue() {
        Job active = job(Job.JobState.ACTIVE);
        Job queued = job(Job.JobState.QUEUED);

        assertEquals(JobActionPolicy.TERMINAL,
                reason(active, JobActionPolicy.Action.REMOVE, caps("admin", false), catalog(true), settings()));
        assertEquals(JobActionPolicy.TERMINAL,
                reason(queued, JobActionPolicy.Action.REQUEUE, caps("admin", false), catalog(true), settings()));
    }

    @Test
    void stateNotStoppableCoversStopAndRetry() {
        Job stopped = job(Job.JobState.STOPPED);
        Job active = job(Job.JobState.ACTIVE);

        assertEquals(JobActionPolicy.STATE_NOT_STOPPABLE,
                reason(stopped, JobActionPolicy.Action.STOP, caps("admin", false), catalog(true), settings()));
        assertEquals(JobActionPolicy.STATE_NOT_STOPPABLE,
                reason(active, JobActionPolicy.Action.RETRY, caps("admin", false), catalog(true), settings()));
    }

    // --- DTO derivation -------------------------------------------------------------------------

    @Test
    void dtoDerivesTheLegacyBooleansFromTheMatrix() {
        Job active = job(Job.JobState.ACTIVE);
        JobDtos.Job dto = JobMapper.toDto(active, catalog(true), false, caps("admin", false), settings());

        assertTrue(dto.stoppable(), "stoppable mirrors the STOP decision");
        assertFalse(dto.retryable());
        assertFalse(dto.removable());
        assertFalse(dto.requeueable());
        assertEquals(java.util.List.of("STOP"), dto.allowedActions());
        assertEquals(JobActionPolicy.STATE_NOT_STOPPABLE, dto.blockedReasons().get("RETRY"));
        assertEquals(JobActionPolicy.TERMINAL, dto.blockedReasons().get("REMOVE"));
        assertEquals(JobActionPolicy.TERMINAL, dto.blockedReasons().get("REQUEUE"));
        assertEquals(4, dto.blockedReasons().size(), "only blocked actions get a reason");
    }

    @Test
    void dtoInReadOnlyModeOffersNothing() {
        Job stopped = job(Job.JobState.STOPPED);
        JobDtos.Job dto = JobMapper.toDto(stopped, catalog(true), false, caps("admin", true), settings());

        assertTrue(dto.allowedActions().isEmpty());
        assertEquals(5, dto.blockedReasons().size());
        assertTrue(dto.blockedReasons().values().stream()
                .allMatch(JobActionPolicy.READ_ONLY::equals), "every write action reads READ_ONLY");
        assertFalse(dto.stoppable() || dto.retryable() || dto.removable() || dto.requeueable(),
                "the legacy booleans must agree with the blocked matrix");
    }

    @Test
    void gateFailsClosedWhenCapabilitiesAreMissing() {
        for (JobActionPolicy.Action action : JobActionPolicy.Action.values()) {
            JobActionPolicy.Decision decision = JobActionPolicy.gate(action, null, settings());
            assertFalse(decision.allowed(), action + " must not be allowed without capabilities");
            assertEquals(JobActionPolicy.ROLE_TOO_LOW, decision.reason());
        }
    }

    @Test
    void decisionMessageExplainsTheReasonCode() {
        Job stopped = job(Job.JobState.STOPPED);
        JobActionPolicy.Decision decision = JobActionPolicy.decide(JobActionPolicy.Action.STOP, stopped,
                caps("admin", false), catalog(true), settings());

        assertTrue(JobActionPolicy.message(decision).contains("active or queued"));
    }

    // --- topic scope (Phase 7) -------------------------------------------------------------------

    private static JobDtos.Capabilities scoped(String role, List<String> topicPrefixes) {
        return new JobDtos.Capabilities(role, true, true, true, true, true, true, true, false, true,
                topicPrefixes);
    }

    @Test
    void aJobOutsideTheCallersTopicScopeIsRefusedByTheMatrix() {
        JobDtos.Capabilities scopedToOther = scoped("admin", List.of("com/other"));
        Job stopped = job(Job.JobState.STOPPED);

        for (JobActionPolicy.Action action : JobActionPolicy.Action.values()) {
            JobActionPolicy.Decision decision = JobActionPolicy.decide(action, stopped, scopedToOther,
                    catalog(true), settings());
            assertFalse(decision.allowed(), action + " must be refused outside the topic scope");
            assertEquals(JobActionPolicy.TOPIC_NOT_PERMITTED, decision.reason(),
                    action + " must report the scope, not the role or the state");
        }
    }

    @Test
    void aJobInsideTheCallersTopicScopeIsJudgedNormally() {
        JobDtos.Capabilities scopedToAcme = scoped("admin", List.of("com/mandg"));
        Job stopped = job(Job.JobState.STOPPED);

        assertEquals(JobActionPolicy.OK, reason(stopped, JobActionPolicy.Action.REMOVE,
                scopedToAcme, catalog(true), settings()));
        assertEquals(JobActionPolicy.OK, reason(stopped, JobActionPolicy.Action.RETRY,
                scopedToAcme, catalog(true), settings()));
    }

    @Test
    void anUnrestrictedCallerSeesNoTopicReason() {
        Job active = job(Job.JobState.ACTIVE);

        assertEquals(JobActionPolicy.OK, reason(active, JobActionPolicy.Action.STOP,
                scoped("admin", null), catalog(true), settings()),
                "null capabilities mean unrestricted: every topic passes the scope check");
    }

    @Test
    void anUnreadableStateIsReportedBeforeTheTopicScope() {
        Job unreadable = job(null);

        assertEquals(JobActionPolicy.UNKNOWN_STATE, reason(unreadable,
                JobActionPolicy.Action.STOP, scoped("admin", List.of("com/other")), catalog(true),
                settings()), "the job's own facts are read before the scope is blamed");
    }

    @Test
    void theTopicRefusalIsExplainedInTheOperatorsWords() {
        Job stopped = job(Job.JobState.STOPPED);
        JobActionPolicy.Decision decision = JobActionPolicy.decide(JobActionPolicy.Action.REMOVE,
                stopped, scoped("admin", List.of("com/other")), catalog(true), settings());

        String message = JobActionPolicy.message(decision);
        assertTrue(message.contains("not scoped to the topic"),
                "the message must name the scope: " + message);
        assertTrue(message.contains("remove"), "and the action: " + message);
    }

    @Test
    void dtoBlockedReasonsCarryTheTopicReasonForTheConsole() {
        Job stopped = job(Job.JobState.STOPPED);
        JobDtos.Job dto = JobMapper.toDto(stopped, catalog(true), false,
                scoped("admin", List.of("com/other")), settings());

        assertTrue(dto.allowedActions().isEmpty());
        assertEquals(JobActionPolicy.TOPIC_NOT_PERMITTED, dto.blockedReasons().get("STOP"));
        assertEquals(5, dto.blockedReasons().size());
    }
}
