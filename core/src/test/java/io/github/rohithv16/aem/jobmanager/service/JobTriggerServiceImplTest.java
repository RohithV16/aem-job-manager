package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.api.support.ApiException;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.util.JobMapper;
import org.apache.sling.event.jobs.Job;
import org.apache.sling.event.jobs.JobBuilder;
import org.apache.sling.event.jobs.JobManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The trigger service owns the safety core of #13: template resolution strips platform keys and
 * never shows raw redacted values to the browser, the merge keeps untouched template values
 * server-side, operator params are type-checked, and a repeated requestId replays the created
 * job instead of creating a second one.
 */
@SuppressWarnings("unchecked")
class JobTriggerServiceImplTest {

    private JobTriggerServiceImpl service;
    private JobManager jobManager;
    private TopicCatalog catalog;
    private ActionRequestStore requestStore;
    private JobQueryService queryService;
    private JobManagerSettings settings;

    @BeforeEach
    void setUp() throws Exception {
        service = new JobTriggerServiceImpl();
        jobManager = mock(JobManager.class);
        catalog = mock(TopicCatalog.class);
        requestStore = mock(ActionRequestStore.class);
        queryService = mock(JobQueryService.class);
        settings = mock(JobManagerSettings.class);
        when(settings.redactPropertyPatterns()).thenReturn(List.of());
        when(catalog.topics()).thenReturn(List.of(new JobDtos.Topic("com/acme/import", "Import")));
        when(requestStore.claim(anyString(), anyString(), anyString(), anyString(), anyInt()))
                .thenReturn(true);
        when(requestStore.applied(anyString())).thenReturn(Set.of());
        when(requestStore.markApplied(anyString(), anyString())).thenReturn(true);
        when(requestStore.complete(anyString(), any())).thenReturn(true);
        set("jobManager", jobManager);
        set("catalog", catalog);
        set("requestStore", requestStore);
        set("queryService", queryService);
        set("settings", settings);
    }

    // --- template -------------------------------------------------------------------------------

    @Test
    void aTemplateShowsTypedParamsAndRedactsSecretValues() {
        Job source = job("job-1", "com/acme/import", Map.of(
                "path", "/content/demo", "apiToken", "s3cr3t", "sleep", 250,
                "event.job.topic", "com/acme/import"));
        when(jobManager.getJobById("job-1")).thenReturn(source);

        JobTriggerService.Template template = service.template("job-1", unrestricted());

        assertEquals("job-1", template.jobId());
        assertEquals("com/acme/import", template.topic());
        assertFalse(template.omitted());
        Map<String, JobTriggerService.TemplateEntry> byKey = template.entries().stream()
                .collect(java.util.stream.Collectors.toMap(JobTriggerService.TemplateEntry::key, e -> e));
        assertEquals("/content/demo", byKey.get("path").value());
        assertEquals("string", byKey.get("path").valueType());
        assertEquals("250", byKey.get("sleep").value());
        assertEquals("number", byKey.get("sleep").valueType());
        assertEquals(JobMapper.REDACTED, byKey.get("apiToken").value());
        assertTrue(byKey.get("apiToken").redacted());
        assertFalse(byKey.containsKey("event.job.topic"), "platform keys never reach the display form");
    }

    @Test
    void aTemplateForATopicUsesTheLastSuccessfulJobThroughTheScopedQuery() {
        Job last = job("job-ok", "com/acme/import", Map.of("path", "/content/x"));
        when(jobManager.getJobById("job-ok")).thenReturn(last);
        when(queryService.list(any(), any())).thenReturn(page("job-ok"));

        JobTriggerService.Template template = service.templateByTopic("com/acme/import", unrestricted());

        assertEquals("job-ok", template.jobId());
        assertEquals("com/acme/import", template.topic());
        verify(queryService).list(
                org.mockito.ArgumentMatchers.argThat(q -> "com/acme/import".equals(q.topics().iterator().next())
                        && q.states().equals(Set.of("SUCCEEDED")) && q.limit() == 1
                        && "created".equals(q.sort()) && "desc".equals(q.order())),
                any());
    }

    @Test
    void aTopicWithNoSuccessfulJobAnswers404() {
        when(queryService.list(any(), any())).thenReturn(new JobDtos.ListResponse(List.of(),
                new JobDtos.Summary(0, 0, 0, 0, 0, 0), Map.of(), List.of(), List.of(),
                new JobDtos.Pagination(1, 0, false, null, false, "2026-12-11T00:00:00Z", null, false, 1),
                List.of(), false, List.of(), unrestricted(), "2026-12-11T00:00:00Z", List.of(), null));

        ApiException error = assertThrows(ApiException.class,
                () -> service.templateByTopic("com/acme/import", unrestricted()));

        assertEquals(404, error.status());
        assertEquals("NO_SUCCESSFUL_JOB", error.code());
    }

    @Test
    void aTemplateForAnOutOfScopeTopicIs403() {
        JobDtos.Capabilities scoped = new JobDtos.Capabilities("operator", true, true, true, false,
                true, false, false, false, true, List.of("com/other/"));

        ApiException error = assertThrows(ApiException.class,
                () -> service.templateByTopic("com/acme/import", scoped));

        assertEquals(403, error.status());
        assertEquals("TOPIC_NOT_PERMITTED", error.code());
        verify(queryService, never()).list(any(), any());
    }

    // --- trigger: validation --------------------------------------------------------------------

    @Test
    void anUnknownTopicIsRefusedBeforeAnythingIsCreated() {
        ApiException error = assertThrows(ApiException.class, () -> service.trigger(
                command("com/acme/not-in-catalog", Map.of("path", "/content/x"), List.of(), null,
                        "incident", "req-1", unrestricted())));

        assertEquals(400, error.status());
        assertEquals("UNKNOWN_TOPIC", error.code());
        verify(jobManager, never()).createJob(anyString());
    }

    @Test
    void platformKeysAndNonScalarValuesAreRejected() {
        ApiException keyError = assertThrows(ApiException.class, () -> service.trigger(
                command("com/acme/import", Map.of("jcr:uuid", "x"), List.of(), null,
                        "incident", null, unrestricted())));
        assertEquals(400, keyError.status());

        ApiException typeError = assertThrows(ApiException.class, () -> service.trigger(
                command("com/acme/import", Map.of("path", List.of("a", "b")), List.of(), null,
                        "incident", null, unrestricted())));
        assertEquals(400, typeError.status());
        verify(jobManager, never()).createJob(anyString());
    }

    @Test
    void slingPrefixedKeysAndRedactionSentinelValuesAreRejected() {
        ApiException sling = assertThrows(ApiException.class, () -> service.trigger(command(
                "com/acme/import", Map.of("sling:jobTopic", "com/acme/import"), List.of(), null,
                "incident", null, unrestricted())));
        assertEquals(400, sling.status());

        for (String sentinel : List.of("[REDACTED]", "[redacted]")) {
            ApiException error = assertThrows(ApiException.class, () -> service.trigger(command(
                    "com/acme/import", Map.of("apiToken", sentinel), List.of(), null,
                    "incident", null, unrestricted())));
            assertEquals(400, error.status());
            assertEquals("BAD_REQUEST", error.code());
            assertTrue(error.getMessage().toLowerCase().contains("redaction"));
        }
        verify(jobManager, never()).createJob(anyString());
    }

    @Test
    void delimiterAmbiguousPayloadsGetDifferentRequestFingerprints() {
        JobBuilder builder = mock(JobBuilder.class);
        Job created = mock(Job.class);
        when(created.getId()).thenReturn("job-1");
        when(jobManager.createJob("com/acme/import")).thenReturn(builder);
        when(builder.properties(anyMap())).thenReturn(builder);
        when(builder.add()).thenReturn(created);

        String firstId = "00000000-0000-4000-8000-000000000003";
        String secondId = "00000000-0000-4000-8000-000000000004";
        service.trigger(command("com/acme/import", Map.of("a", "1;b=2"), List.of(), null,
                "incident", firstId, unrestricted()));
        service.trigger(command("com/acme/import", Map.of("a", "1", "b", "2"), List.of(), null,
                "incident", secondId, unrestricted()));

        org.mockito.ArgumentCaptor<String> first = org.mockito.ArgumentCaptor.forClass(String.class);
        org.mockito.ArgumentCaptor<String> second = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(requestStore).claim(eq(firstId), first.capture(), eq("JOB_TRIGGER"), eq("admin"), eq(1));
        verify(requestStore).claim(eq(secondId), second.capture(), eq("JOB_TRIGGER"), eq("admin"), eq(1));
        org.junit.jupiter.api.Assertions.assertNotEquals(first.getValue(), second.getValue(),
                "a value containing the old delimiter must not hash like two separate params");
    }

    @Test
    void aTemplateForAnotherTopicIsRefused() {
        Job other = job("other-job", "com/acme/export", Map.of());
        when(jobManager.getJobById("other-job")).thenReturn(other);

        ApiException error = assertThrows(ApiException.class, () -> service.trigger(
                command("com/acme/import", Map.of("path", "/x"), List.of(), "other-job",
                        "incident", null, unrestricted())));

        assertEquals(400, error.status());
        assertEquals("TEMPLATE_TOPIC_MISMATCH", error.code());
    }

    // --- trigger: merge + create ----------------------------------------------------------------

    @Test
    void aTriggerMergesOverTheTemplateRawPayloadAndKeepsUntouchedRedactedValuesRaw() {
        Job template = job("tpl", "com/acme/import", Map.of(
                "apiToken", "raw-secret", "path", "/old", "keep", "kept"));
        when(jobManager.getJobById("tpl")).thenReturn(template);
        JobBuilder builder = mock(JobBuilder.class);
        Job created = mock(Job.class);
        when(created.getId()).thenReturn("new-job");
        when(jobManager.createJob("com/acme/import")).thenReturn(builder);
        when(builder.properties(anyMap())).thenReturn(builder);
        when(builder.add()).thenReturn(created);

        JobTriggerService.TriggerResult result = service.trigger(command("com/acme/import",
                Map.of("path", "/new", "extra", 7, "flag", true), List.of("keep"), "tpl",
                "re-run", null, unrestricted()));

        assertEquals("new-job", result.jobId());
        assertFalse(result.replayed());
        org.mockito.ArgumentCaptor<Map<String, Object>> captor =
                org.mockito.ArgumentCaptor.forClass(Map.class);
        verify(builder).properties(captor.capture());
        Map<String, Object> payload = captor.getValue();
        assertEquals("/new", payload.get("path"), "the submitted param overrides the template");
        assertEquals(7, payload.get("extra"));
        assertEquals(Boolean.TRUE, payload.get("flag"));
        assertEquals("raw-secret", payload.get("apiToken"),
                "an untouched template key keeps its raw value, never the display sentinel");
        assertFalse(payload.containsKey("keep"), "removeKeys drops a template key");
        verify(jobManager).createJob("com/acme/import");
        // Nothing in a trigger schedules: the builder path is create + add only.
        verify(builder, never()).schedule();
    }

    @Test
    void aTriggerWithoutATemplateSendsTheTypedParamsImmediately() {
        JobBuilder builder = mock(JobBuilder.class);
        Job created = mock(Job.class);
        when(created.getId()).thenReturn("job-plain");
        when(jobManager.createJob("com/acme/import")).thenReturn(builder);
        when(builder.properties(anyMap())).thenReturn(builder);
        when(builder.add()).thenReturn(created);

        JobTriggerService.TriggerResult result = service.trigger(command("com/acme/import",
                Map.of("path", "/content/x", "sleep", 42), List.of(), null, "manual", null, unrestricted()));

        assertEquals("job-plain", result.jobId());
        assertEquals("com/acme/import", result.topic());
        verify(builder).properties(Map.of("path", "/content/x", "sleep", 42));
    }

    @Test
    void aRepeatedRequestIdReplaysTheCreatedJobInsteadOfCreatingASecondOne() {
        JobBuilder builder = mock(JobBuilder.class);
        Job created = mock(Job.class);
        when(created.getId()).thenReturn("job-once");
        when(jobManager.createJob("com/acme/import")).thenReturn(builder);
        when(builder.properties(anyMap())).thenReturn(builder);
        when(builder.add()).thenReturn(created);

        String requestId = "00000000-0000-4000-8000-000000000001";
        JobTriggerService.TriggerResult first = service.trigger(command("com/acme/import",
                Map.of("path", "/x"), List.of(), null, "manual", requestId, unrestricted()));
        assertEquals("job-once", first.jobId());
        assertFalse(first.replayed());
        org.mockito.ArgumentCaptor<String> fingerprintCaptor =
                org.mockito.ArgumentCaptor.forClass(String.class);
        verify(requestStore).claim(eq(requestId), fingerprintCaptor.capture(), eq("JOB_TRIGGER"),
                eq("admin"), eq(1));
        String fingerprint = fingerprintCaptor.getValue();

        // The same id now exists as a completed record; the same submission replays it.
        when(requestStore.claim(eq(requestId), anyString(), anyString(), anyString(), anyInt())).thenReturn(false);
        when(requestStore.find(requestId)).thenReturn(new ActionRequestStore.Entry(
                ActionRequestStore.STATUS_COMPLETED, fingerprint, 1L,
                new JobDtos.ActionResponse(
                        List.of(new JobDtos.ActionOutcome(null, "JOB_TRIGGER", "CREATED",
                                "exists", "job-once", true, true, "OK")),
                        true, "ok", new JobDtos.ActionSummary(1, 0, 0), false)));

        JobTriggerService.TriggerResult replay = service.trigger(command("com/acme/import",
                Map.of("path", "/x"), List.of(), null, "manual", requestId, unrestricted()));
        assertEquals("job-once", replay.jobId());
        assertTrue(replay.replayed());
        verify(jobManager, org.mockito.Mockito.times(1)).createJob("com/acme/import");

        // A different payload under the same request id is a bug, not a retry: refused.
        ApiException refused = assertThrows(ApiException.class, () -> service.trigger(command("com/acme/import",
                Map.of("path", "/different"), List.of(), null, "manual", requestId, unrestricted())));
        assertEquals(409, refused.status());
        assertEquals("REQUEST_ID_REUSED", refused.code());
        verify(jobManager, org.mockito.Mockito.times(1)).createJob("com/acme/import");
    }

    @Test
    void aCreationTheJobManagerRefusesIs503AndReleasesTheClaim() {
        when(jobManager.createJob("com/acme/import")).thenThrow(new IllegalStateException("suspended"));
        String requestId = "00000000-0000-4000-8000-000000000002";

        ApiException error = assertThrows(ApiException.class, () -> service.trigger(command(
                "com/acme/import", Map.of("path", "/x"), List.of(), null, "manual", requestId,
                unrestricted())));

        assertEquals(503, error.status());
        assertEquals("JOB_CREATE_FAILED", error.code());
        verify(requestStore).abandon(requestId);
    }

    @Test
    void anAuditlessOrScopedCallNeverReachesTheJobManager() {
        JobDtos.Capabilities scoped = new JobDtos.Capabilities("operator", true, true, true, false,
                true, false, false, false, true, List.of("com/other/"));

        ApiException error = assertThrows(ApiException.class, () -> service.trigger(command(
                "com/acme/import", Map.of("path", "/x"), List.of(), null, "manual", null, scoped)));

        assertEquals(403, error.status());
        assertEquals("TOPIC_NOT_PERMITTED", error.code());
        verify(jobManager, never()).createJob(anyString());
    }

    // --- harness ---------------------------------------------------------------------------------

    private static JobTriggerService.TriggerCommand command(String topic, Map<String, Object> params,
                                                             List<String> removeKeys, String templateJobId,
                                                             String reason, String requestId,
                                                             JobDtos.Capabilities capabilities) {
        return new JobTriggerService.TriggerCommand(topic, params, removeKeys, templateJobId,
                reason, requestId, "admin", capabilities);
    }

    private static JobDtos.Capabilities unrestricted() {
        return new JobDtos.Capabilities("operator", true, true, true, false, true, false, false,
                false, true);
    }

    private static Job job(String id, String topic, Map<String, Object> properties) {
        Job job = mock(Job.class);
        when(job.getId()).thenReturn(id);
        when(job.getTopic()).thenReturn(topic);
        when(job.getPropertyNames()).thenReturn(properties.keySet());
        when(job.getProperty(anyString())).thenAnswer(invocation ->
                properties.get(invocation.getArgument(0)));
        return job;
    }

    private static JobDtos.ListResponse page(String jobId) {
        JobDtos.Job job = new JobDtos.Job(jobId, "com/acme/import", "Import", "SUCCEEDED",
                "SUCCEEDED", "2026-12-11T00:00:00Z", "2026-12-11T00:00:01Z",
                "2026-12-11T00:01:00Z", 12L, "12 ms", 0, 0, null, null, "default", null, 0, 0,
                true, false, false, true, false, List.of(), List.of(), Map.of(), List.of(),
                Map.of(), null, null, null, null, null, null, null, null, null, null, false, false);
        return new JobDtos.ListResponse(List.of(job), new JobDtos.Summary(1, 0, 0, 1, 0, 0),
                Map.of(), List.of(), List.of(),
                new JobDtos.Pagination(1, 1, false, null, false, "2026-12-11T00:00:00Z", null, false, 1),
                List.of(), false, List.of("SUCCEEDED"), unrestricted(), "2026-12-11T00:00:00Z",
                List.of(), null);
    }

    private void set(String field, Object value) throws Exception {
        Field declared = JobTriggerServiceImpl.class.getDeclaredField(field);
        declared.setAccessible(true);
        declared.set(service, value);
    }
}
