package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.service.impl.JobTriggerServiceImpl;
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
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The trigger service owns the safety core of: template resolution strips platform keys and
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
                new JobDtos.Pagination(1, 0, false, false, "2026-12-11T00:00:00Z", null, false, 1),
                List.of(), false, List.of(), unrestricted(), "2026-12-11T00:00:00Z", List.of(), null, null, JobDtos.Summary.empty()));

        JobDtos.Capabilities capabilities = unrestricted();
        ApiException error = assertThrows(ApiException.class,
                () -> service.templateByTopic("com/acme/import", capabilities));

        assertEquals(404, error.status());
        assertEquals("NO_SUCCESSFUL_JOB", error.code());
    }

    @Test
    void aTemplateForAnOutOfScopeTopicIs403() {
        JobDtos.Capabilities scoped = new JobDtos.Capabilities("operator", true, true, true, false,
                true, false, false, true, List.of("com/other/"));

        ApiException error = assertThrows(ApiException.class,
                () -> service.templateByTopic("com/acme/import", scoped));

        assertEquals(403, error.status());
        assertEquals("TOPIC_NOT_PERMITTED", error.code());
        verify(queryService, never()).list(any(), any());
    }

    // --- trigger: validation --------------------------------------------------------------------

    @Test
    void anUnknownTopicIsRefusedBeforeAnythingIsCreated() {
        JobTriggerService.TriggerCommand trigger = command("com/acme/not-in-catalog",
                Map.of("path", "/content/x"), List.of(), null, "incident", "req-1", unrestricted());
        ApiException error = assertThrows(ApiException.class, () -> service.trigger(trigger));

        assertEquals(400, error.status());
        assertEquals("UNKNOWN_TOPIC", error.code());
        verify(jobManager, never()).createJob(anyString());
    }

    @Test
    void platformKeysAndNonScalarValuesAreRejected() {
        JobTriggerService.TriggerCommand keyTrigger = command("com/acme/import",
                Map.of("jcr:uuid", "x"), List.of(), null, "incident", null, unrestricted());
        ApiException keyError = assertThrows(ApiException.class, () -> service.trigger(keyTrigger));
        assertEquals(400, keyError.status());

        JobTriggerService.TriggerCommand typeTrigger = command("com/acme/import",
                Map.of("path", List.of("a", "b")), List.of(), null, "incident", null, unrestricted());
        ApiException typeError = assertThrows(ApiException.class, () -> service.trigger(typeTrigger));
        assertEquals(400, typeError.status());
        verify(jobManager, never()).createJob(anyString());
    }

    @Test
    void slingPrefixedKeysAndRedactionSentinelValuesAreRejected() {
        JobTriggerService.TriggerCommand slingTrigger = command("com/acme/import",
                Map.of("sling:jobTopic", "com/acme/import"), List.of(), null,
                "incident", null, unrestricted());
        ApiException sling = assertThrows(ApiException.class, () -> service.trigger(slingTrigger));
        assertEquals(400, sling.status());

        for (String sentinel : List.of("[REDACTED]", "[redacted]")) {
            JobTriggerService.TriggerCommand sentinelTrigger = command(
                    "com/acme/import", Map.of("apiToken", sentinel), List.of(), null,
                    "incident", null, unrestricted());
            ApiException error = assertThrows(ApiException.class,
                    () -> service.trigger(sentinelTrigger));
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

        JobTriggerService.TriggerCommand trigger = command("com/acme/import",
                Map.of("path", "/x"), List.of(), "other-job", "incident", null, unrestricted());
        ApiException error = assertThrows(ApiException.class, () -> service.trigger(trigger));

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
                                "exists", "job-once", true, true, "OK", null, null, false)),
                        true, "ok", new JobDtos.ActionSummary(1, 0, 0), false)));

        JobTriggerService.TriggerResult replay = service.trigger(command("com/acme/import",
                Map.of("path", "/x"), List.of(), null, "manual", requestId, unrestricted()));
        assertEquals("job-once", replay.jobId());
        assertTrue(replay.replayed());
        verify(jobManager, times(1)).createJob("com/acme/import");

        // A different payload under the same request id is a bug, not a retry: refused.
        JobTriggerService.TriggerCommand trigger = command("com/acme/import",
                Map.of("path", "/different"), List.of(), null, "manual", requestId, unrestricted());
        ApiException refused = assertThrows(ApiException.class, () -> service.trigger(trigger));
        assertEquals(409, refused.status());
        assertEquals("REQUEST_ID_REUSED", refused.code());
        verify(jobManager, times(1)).createJob("com/acme/import");
    }

    @Test
    void aCreationTheJobManagerRefusesIs503AndReleasesTheClaim() {
        when(jobManager.createJob("com/acme/import")).thenThrow(new IllegalStateException("suspended"));
        String requestId = "00000000-0000-4000-8000-000000000002";

        JobTriggerService.TriggerCommand trigger = command("com/acme/import",
                Map.of("path", "/x"), List.of(), null, "manual", requestId, unrestricted());
        ApiException error = assertThrows(ApiException.class, () -> service.trigger(trigger));

        assertEquals(503, error.status());
        assertEquals("JOB_CREATE_FAILED", error.code());
        verify(requestStore).abandon(requestId);
    }

    @Test
    void anAuditlessOrScopedCallNeverReachesTheJobManager() {
        JobDtos.Capabilities scoped = new JobDtos.Capabilities("operator", true, true, true, false,
                true, false, false, true, List.of("com/other/"));

        JobTriggerService.TriggerCommand trigger = command("com/acme/import",
                Map.of("path", "/x"), List.of(), null, "manual", null, scoped);
        ApiException error = assertThrows(ApiException.class, () -> service.trigger(trigger));

        assertEquals(403, error.status());
        assertEquals("TOPIC_NOT_PERMITTED", error.code());
        verify(jobManager, never()).createJob(anyString());
    }

    // --- coverage hardening: validation, replay and recovery branches ---------------------------

    private void stubCreate(String jobId) {
        JobBuilder builder = mock(JobBuilder.class);
        Job created = mock(Job.class);
        when(created.getId()).thenReturn(jobId);
        when(jobManager.createJob(anyString())).thenReturn(builder);
        when(builder.properties(anyMap())).thenReturn(builder);
        when(builder.add()).thenReturn(created);
    }

    @Test
    void templateReadersRefuseABlankTopicAndAMissingJob() {
        JobDtos.Capabilities capabilities = unrestricted();
        ApiException blank = assertThrows(ApiException.class,
                () -> service.templateByTopic("   ", capabilities));
        assertEquals(400, blank.status());
        ApiException nullTopic = assertThrows(ApiException.class,
                () -> service.templateByTopic(null, capabilities));
        assertEquals(400, nullTopic.status());
        ApiException blankJob = assertThrows(ApiException.class,
                () -> service.template(" ", capabilities));
        assertEquals(400, blankJob.status());

        when(jobManager.getJobById("missing")).thenReturn(null);
        ApiException missing = assertThrows(ApiException.class,
                () -> service.template("missing", capabilities));
        assertEquals(404, missing.status());
        assertEquals("JOB_NOT_FOUND", missing.code());
    }

    @Test
    void templateByTopicTreatsNullJobsAsNoSuccessfulJob() {
        when(queryService.list(any(), any())).thenReturn(new JobDtos.ListResponse(null,
                new JobDtos.Summary(0, 0, 0, 0, 0, 0), Map.of(), List.of(), List.of(),
                new JobDtos.Pagination(1, 0, false, false, "2026-12-11T00:00:00Z", null, false, 1),
                List.of(), false, List.of(), unrestricted(), "2026-12-11T00:00:00Z", List.of(), null, null, JobDtos.Summary.empty()));

        JobDtos.Capabilities capabilities = unrestricted();
        ApiException error = assertThrows(ApiException.class,
                () -> service.templateByTopic("com/acme/import", capabilities));
        assertEquals(404, error.status());
        assertEquals("NO_SUCCESSFUL_JOB", error.code());
    }

    @Test
    void aTemplateWithoutConfiguredSettingsStillShowsTheSanitizedDisplayForm() throws Exception {
        set("settings", null);
        Job source = job("job-1", "com/acme/import", Map.of("path", "/content/demo", "apiToken", "s"));
        when(jobManager.getJobById("job-1")).thenReturn(source);

        JobTriggerService.Template template = service.template("job-1", unrestricted());

        assertEquals("job-1", template.jobId());
        assertTrue(template.entries().stream().anyMatch(e -> e.key().equals("path")
                && e.value().equals("/content/demo")));
    }

    @Test
    void aTemplateShowsBooleanDateCalendarOtherAndTruncatedValueTypes() {
        Map<String, Object> props = new java.util.LinkedHashMap<>();
        props.put("flag", true);
        props.put("when", new java.util.Date(1_700_000_000_000L));
        props.put("cal", java.util.Calendar.getInstance());
        props.put("obj", new Object() {
            @Override
            public String toString() {
                return "custom";
            }
        });
        props.put("long", "x".repeat(4001));
        props.put("event.job.topic", "com/acme/import");
        props.put("slingevent:topic", "x");
        props.put("sling:resourceType", "x");
        props.put("jcr:uuid", "x");
        props.put("rep:principalName", "x");
        props.put("ajm:requeuedFrom", "x");
        props.put("ajm:rootJobId", "x");
        Job source = mock(Job.class);
        when(source.getId()).thenReturn("job-1");
        when(source.getTopic()).thenReturn("com/acme/import");
        when(source.getPropertyNames()).thenReturn(props.keySet());
        when(source.getProperty(anyString())).thenAnswer(i -> {
            if ("nullProp".equals(i.getArgument(0))) return null;
            return props.get(i.getArgument(0));
        });
        when(jobManager.getJobById("job-1")).thenReturn(source);

        JobTriggerService.Template template = service.template("job-1", unrestricted());

        Map<String, JobTriggerService.TemplateEntry> byKey = template.entries().stream()
                .collect(java.util.stream.Collectors.toMap(JobTriggerService.TemplateEntry::key, e -> e));
        assertEquals("boolean", byKey.get("flag").valueType());
        assertEquals("true", byKey.get("flag").value());
        assertEquals("string", byKey.get("when").valueType());
        assertEquals("string", byKey.get("cal").valueType());
        assertEquals("other", byKey.get("obj").valueType());
        assertTrue(byKey.get("long").truncated());
        assertTrue(byKey.get("long").value().endsWith("…"));
        assertFalse(byKey.containsKey("event.job.topic"));
        assertFalse(byKey.containsKey("slingevent:topic"));
        assertFalse(byKey.containsKey("sling:resourceType"));
        assertFalse(byKey.containsKey("jcr:uuid"));
        assertFalse(byKey.containsKey("rep:principalName"));
        assertFalse(byKey.containsKey("ajm:requeuedFrom"));
        assertFalse(byKey.containsKey("ajm:rootJobId"));
    }

    @Test
    void aTemplateAppliesConfiguredRedactionPatterns() {
        when(settings.redactPropertyPatterns()).thenReturn(List.of(
                java.util.regex.Pattern.compile("custom.*")));
        Job source = job("job-1", "com/acme/import", Map.of("customField", "secret-value"));
        when(jobManager.getJobById("job-1")).thenReturn(source);

        JobTriggerService.Template template = service.template("job-1", unrestricted());

        JobTriggerService.TemplateEntry entry = template.entries().get(0);
        assertEquals("customField", entry.key());
        assertEquals(JobMapper.REDACTED, entry.value());
        assertTrue(entry.redacted());
    }

    @Test
    void aBlankOrNullTopicCannotBeTriggered() {
        JobTriggerService.TriggerCommand nullTopic = command(
                null, Map.of(), List.of(), null, "r", null, unrestricted());
        ApiException nullTopicError = assertThrows(ApiException.class,
                () -> service.trigger(nullTopic));
        assertEquals(400, nullTopicError.status());

        JobTriggerService.TriggerCommand blankTopic = command(
                "   ", Map.of(), List.of(), null, "r", null, unrestricted());
        ApiException blankTopicError = assertThrows(ApiException.class,
                () -> service.trigger(blankTopic));
        assertEquals(400, blankTopicError.status());

        JobTriggerService.TriggerCommand noCapabilities = command(
                "com/acme/import", Map.of(), List.of(), null, "r", null, null);
        ApiException noCaps = assertThrows(ApiException.class,
                () -> service.trigger(noCapabilities));
        assertEquals(403, noCaps.status());
        assertEquals("TOPIC_NOT_PERMITTED", noCaps.code());
    }

    @Test
    void aBlankTemplateIdAndNullCollectionsBehaveLikeNoTemplateAndNoParams() {
        stubCreate("job-null");
        JobTriggerService.TriggerResult result = service.trigger(command("com/acme/import", null,
                null, "   ", "r", " ", unrestricted()));
        assertEquals("job-null", result.jobId());
        verify(jobManager).createJob("com/acme/import");
    }

    @Test
    void validateParamsCoversEveryRefusedValueShapeAndLimit() {
        stubCreate("job-x");

        Map<String, Object> many = new java.util.LinkedHashMap<>();
        for (int i = 0; i < JobMapper.MAX_PROPERTIES + 1; i++) {
            many.put("k" + i, "v");
        }
        JobTriggerService.TriggerCommand tooManyTrigger = command(
                "com/acme/import", many, List.of(), null, "r", null, unrestricted());
        ApiException tooMany = assertThrows(ApiException.class,
                () -> service.trigger(tooManyTrigger));
        assertEquals(400, tooMany.status());
        assertTrue(tooMany.getMessage().contains("Too many parameters"));

        Map<String, Object> nullValue = new java.util.HashMap<>();
        nullValue.put("a", null);
        JobTriggerService.TriggerCommand nullValueTrigger = command(
                "com/acme/import", nullValue, List.of(), null, "r", null, unrestricted());
        assertEquals(400, assertThrows(ApiException.class,
                () -> service.trigger(nullValueTrigger)).status());
        JobTriggerService.TriggerCommand nestedTrigger = command(
                "com/acme/import", Map.of("a", Map.of("x", 1)), List.of(), null, "r", null, unrestricted());
        assertEquals(400, assertThrows(ApiException.class,
                () -> service.trigger(nestedTrigger)).status());
        JobTriggerService.TriggerCommand arrayTrigger = command(
                "com/acme/import", Map.of("a", new String[]{"x"}), List.of(), null, "r", null, unrestricted());
        assertEquals(400, assertThrows(ApiException.class,
                () -> service.trigger(arrayTrigger)).status());
        JobTriggerService.TriggerCommand longTrigger = command(
                "com/acme/import", Map.of("a", "x".repeat(4001)), List.of(), null, "r", null, unrestricted());
        assertEquals(400, assertThrows(ApiException.class,
                () -> service.trigger(longTrigger)).status());
        JobTriggerService.TriggerCommand objectTrigger = command(
                "com/acme/import", Map.of("a", new Object()), List.of(), null, "r", null, unrestricted());
        assertEquals(400, assertThrows(ApiException.class,
                () -> service.trigger(objectTrigger)).status());
        JobTriggerService.TriggerCommand nanTrigger = command(
                "com/acme/import", Map.of("a", Double.NaN), List.of(), null, "r", null, unrestricted());
        assertEquals(400, assertThrows(ApiException.class,
                () -> service.trigger(nanTrigger)).status());
        JobTriggerService.TriggerCommand infinityTrigger = command(
                "com/acme/import", Map.of("a", Float.POSITIVE_INFINITY),
                List.of(), null, "r", null, unrestricted());
        assertEquals(400, assertThrows(ApiException.class,
                () -> service.trigger(infinityTrigger)).status());
    }

    @Test
    void finiteFloatIsAcceptedAndConvertedToDouble() {
        Map<String, Object> params = new java.util.LinkedHashMap<>();
        params.put("ratio", 1.5f);
        JobBuilder builder = mock(JobBuilder.class);
        Job created = mock(Job.class);
        when(created.getId()).thenReturn("job-float");
        when(jobManager.createJob("com/acme/import")).thenReturn(builder);
        when(builder.properties(anyMap())).thenReturn(builder);
        when(builder.add()).thenReturn(created);

        service.trigger(command("com/acme/import", params, List.of(), null, "r", null, unrestricted()));

        org.mockito.ArgumentCaptor<Map<String, Object>> captor =
                org.mockito.ArgumentCaptor.forClass(Map.class);
        verify(builder).properties(captor.capture());
        assertEquals(1.5d, captor.getValue().get("ratio"));
    }

    @Test
    void everyPlatformPrefixIsRefusedInParamsAndRemoveKeys() {
        for (String key : List.of("event.job.topic", "slingevent:topic", "sling:jobTopic",
                "jcr:uuid", "rep:principalName", "ajm:requeuedFrom", "ajm:rootJobId")) {
            JobTriggerService.TriggerCommand paramsTrigger = command(
                    "com/acme/import", Map.of(key, "x"), List.of(), null, "r", null, unrestricted());
            ApiException paramsError = assertThrows(ApiException.class,
                    () -> service.trigger(paramsTrigger));
            assertEquals(400, paramsError.status(), key);

            JobTriggerService.TriggerCommand removeTrigger = command(
                    "com/acme/import", Map.of(), List.of(key), null, "r", null, unrestricted());
            ApiException removeError = assertThrows(ApiException.class,
                    () -> service.trigger(removeTrigger));
            assertEquals(400, removeError.status(), "remove " + key);
        }
        JobTriggerService.TriggerCommand nullRemoveTrigger = command(
                "com/acme/import", Map.of(), java.util.Arrays.asList("ok", null),
                null, "r", null, unrestricted());
        ApiException nullRemoveError = assertThrows(ApiException.class,
                () -> service.trigger(nullRemoveTrigger));
        assertEquals(400, nullRemoveError.status());
    }

    @Test
    void aDuplicatedRemoveKeyIsAcceptedOnce() {
        stubCreate("job-remove");
        service.trigger(command("com/acme/import", Map.of(), List.of("keep", "keep"), null,
                "r", null, unrestricted()));
        verify(jobManager).createJob("com/acme/import");
    }

    @Test
    void aPayloadOverTheCombinedTemplateAndParamsCapIsRefused() {
        Map<String, Object> templateProps = new java.util.LinkedHashMap<>();
        for (int i = 0; i < 150; i++) {
            templateProps.put("t" + i, "v");
        }
        Job template = job("tpl-big", "com/acme/import", templateProps);
        when(jobManager.getJobById("tpl-big")).thenReturn(template);
        Map<String, Object> params = new java.util.LinkedHashMap<>();
        for (int i = 0; i < 150; i++) {
            params.put("p" + i, "v");
        }

        JobTriggerService.TriggerCommand trigger = command(
                "com/acme/import", params, List.of(), "tpl-big", "r", null, unrestricted());
        ApiException error = assertThrows(ApiException.class, () -> service.trigger(trigger));

        assertEquals(400, error.status());
        assertTrue(error.getMessage().contains("This trigger carries"));
        verify(jobManager, never()).createJob(anyString());
    }

    @Test
    void anInvalidRequestIdIsRefusedBeforeClaiming() {
        JobTriggerService.TriggerCommand trigger = command(
                "com/acme/import", Map.of(), List.of(), null, "r", "not-a-uuid", unrestricted());
        ApiException invalid = assertThrows(ApiException.class, () -> service.trigger(trigger));
        assertEquals(400, invalid.status());
        assertEquals("The requestId must be a UUID.", invalid.getMessage());
        verify(requestStore, never()).claim(anyString(), anyString(), anyString(), anyString(), anyInt());
    }

    @Test
    void aRequestStoreFailureDuringClaimIs503() {
        stubCreate("job-unused");
        when(requestStore.claim(anyString(), anyString(), anyString(), anyString(), anyInt()))
                .thenThrow(new IllegalStateException("repo down"));

        JobTriggerService.TriggerCommand trigger = command(
                "com/acme/import", Map.of(), List.of(), null, "r",
                "00000000-0000-4000-8000-000000000005", unrestricted());
        ApiException error = assertThrows(ApiException.class, () -> service.trigger(trigger));

        assertEquals(503, error.status());
        assertEquals("REQUEST_STORE_UNAVAILABLE", error.code());
        verify(jobManager, never()).createJob(anyString());
    }

    @Test
    void aFailureReadingAppliedMarkersOnAFreshClaimAbandonsItSoTheRetryIsPossible() {
        stubCreate("job-unused");
        String requestId = "00000000-0000-4000-8000-000000000005";
        when(requestStore.applied(requestId)).thenThrow(new IllegalStateException("read failed"));

        JobTriggerService.TriggerCommand trigger = command(
                "com/acme/import", Map.of(), List.of(), null, "r", requestId, unrestricted());
        ApiException error = assertThrows(ApiException.class, () -> service.trigger(trigger));

        assertEquals(503, error.status());
        assertEquals("REQUEST_STORE_UNAVAILABLE", error.code());
        verify(requestStore).abandon(requestId);
        verify(requestStore, never()).markIncomplete(anyString());
        verify(jobManager, never()).createJob(anyString());
    }

    @Test
    void aFailureReadingAppliedMarkersOnAReclaimedClaimKeepsItIncomplete() {
        stubCreate("job-unused");
        String requestId = "00000000-0000-4000-8000-00000000000c";
        when(requestStore.find(requestId)).thenReturn(new ActionRequestStore.Entry(
                ActionRequestStore.STATUS_IN_PROGRESS, null, 1L, null));
        when(requestStore.applied(requestId)).thenThrow(new IllegalStateException("read failed"));

        JobTriggerService.TriggerCommand trigger = command(
                "com/acme/import", Map.of(), List.of(), null, "r", requestId, unrestricted());
        ApiException error = assertThrows(ApiException.class, () -> service.trigger(trigger));

        assertEquals(503, error.status());
        assertEquals("REQUEST_STORE_UNAVAILABLE", error.code());
        verify(requestStore).markIncomplete(requestId);
        verify(requestStore, never()).abandon(anyString());
    }

    @Test
    void anIncompleteClaimWithoutAppliedMarkersRefusesReplayWithExplicitGuidance() {
        String requestId = "00000000-0000-4000-8000-00000000000d";
        when(requestStore.claim(anyString(), anyString(), anyString(), anyString(), anyInt()))
                .thenReturn(false);
        JobTriggerService.TriggerCommand trigger = command("com/acme/import", Map.of(), List.of(),
                null, "r", requestId, unrestricted());
        // Capture the canonical fingerprint this command actually computes.
        assertThrows(ApiException.class, () -> service.trigger(trigger));
        org.mockito.ArgumentCaptor<String> fp = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(requestStore).claim(org.mockito.ArgumentMatchers.eq(requestId), fp.capture(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyInt());
        when(requestStore.find(requestId)).thenReturn(new ActionRequestStore.Entry(
                ActionRequestStore.STATUS_INCOMPLETE, fp.getValue(), 1L, null));

        ApiException error = assertThrows(ApiException.class, () -> service.trigger(trigger));

        assertEquals(409, error.status());
        assertEquals("REQUEST_APPLIED_UNRECORDED", error.code());
        assertTrue(error.getMessage().contains("new requestId"));
        verify(jobManager, never()).createJob(anyString());
    }

    @Test
    void aReclaimWithAnAlreadyAppliedMarkerReturnsThatJobWithoutCreatingAnother() {
        String requestId = "00000000-0000-4000-8000-000000000006";
        when(requestStore.applied(requestId)).thenReturn(Set.of("recovered-job"));

        JobTriggerService.TriggerResult result = service.trigger(command("com/acme/import",
                Map.of(), List.of(), null, "r", requestId, unrestricted()));

        assertEquals("recovered-job", result.jobId());
        assertTrue(result.replayed());
        verify(jobManager, never()).createJob(anyString());
        verify(requestStore).complete(eq(requestId), any());
    }

    @Test
    void aProgressMarkerThatCannotBeStoredIs503() {
        stubCreate("job-created");
        String requestId = "00000000-0000-4000-8000-000000000007";
        when(requestStore.markApplied(requestId, "job-created")).thenReturn(false);

        JobTriggerService.TriggerCommand trigger = command(
                "com/acme/import", Map.of(), List.of(), null, "r", requestId, unrestricted());
        ApiException error = assertThrows(ApiException.class, () -> service.trigger(trigger));

        assertEquals(503, error.status());
        assertEquals("REQUEST_STORE_UNAVAILABLE", error.code());
        verify(requestStore).markIncomplete(requestId);
    }

    @Test
    void aReclaimedIncompleteRequestRecoversTheCreatedJobByLineage() {
        String requestId = "00000000-0000-4000-8000-00000000000a";
        when(requestStore.find(requestId)).thenReturn(new ActionRequestStore.Entry(
                ActionRequestStore.STATUS_INCOMPLETE, null, 1L, null));
        // Capture the exact fingerprint passed to claim and expose it through the recovered job.
        java.util.concurrent.atomic.AtomicReference<String> fingerprint =
                new java.util.concurrent.atomic.AtomicReference<>();
        when(requestStore.claim(eq(requestId), anyString(), anyString(), anyString(), anyInt()))
                .thenAnswer(invocation -> {
                    fingerprint.set(invocation.getArgument(1));
                    return true;
                });
        Job recovered = mock(Job.class);
        when(recovered.getId()).thenReturn("recovered-job");
        when(recovered.getProperty("ajm:triggerRequestId")).thenReturn(requestId);
        when(recovered.getProperty("ajm:triggerFingerprint"))
                .thenAnswer(invocation -> fingerprint.get());
        when(jobManager.getJob(eq("com/acme/import"), any())).thenReturn(recovered);

        JobTriggerService.TriggerResult result = service.trigger(command("com/acme/import",
                Map.of(), List.of(), null, "r", requestId, unrestricted()));

        assertEquals("recovered-job", result.jobId());
        assertTrue(result.replayed());
        verify(jobManager, never()).createJob(anyString());
        verify(requestStore).complete(eq(requestId), any());
    }

    @Test
    void aStaleReclaimFallsBackToScanningWhenTheTemplateLookupFails() {
        String requestId = "00000000-0000-4000-8000-00000000000b";
        when(requestStore.find(requestId)).thenReturn(new ActionRequestStore.Entry(
                ActionRequestStore.STATUS_IN_PROGRESS, null, 1L, null));
        java.util.concurrent.atomic.AtomicReference<String> fingerprint =
                new java.util.concurrent.atomic.AtomicReference<>();
        when(requestStore.claim(eq(requestId), anyString(), anyString(), anyString(), anyInt()))
                .thenAnswer(invocation -> {
                    fingerprint.set(invocation.getArgument(1));
                    return true;
                });
        Job recovered = mock(Job.class);
        when(recovered.getId()).thenReturn("recovered-job");
        when(recovered.getProperty("ajm:triggerRequestId")).thenReturn(requestId);
        when(recovered.getProperty("ajm:triggerFingerprint"))
                .thenAnswer(invocation -> fingerprint.get());
        when(jobManager.getJob(anyString(), any())).thenThrow(new IllegalStateException("no filter"));
        when(jobManager.findJobs(eq(JobManager.QueryType.ALL), anyString(), anyLong(), any()))
                .thenReturn(List.of());
        when(jobManager.findJobs(eq(JobManager.QueryType.HISTORY), anyString(), anyLong(), any()))
                .thenReturn(List.of(recovered));

        JobTriggerService.TriggerResult result = service.trigger(command("com/acme/import",
                Map.of(), List.of(), null, "r", requestId, unrestricted()));

        assertEquals("recovered-job", result.jobId());
        assertTrue(result.replayed());
        verify(jobManager).findJobs(eq(JobManager.QueryType.ALL), eq("com/acme/import"), anyLong(), any());
        verify(jobManager).findJobs(eq(JobManager.QueryType.HISTORY), eq("com/acme/import"), anyLong(), any());
        verify(jobManager, never()).findJobs(eq(JobManager.QueryType.ERROR), anyString(), anyLong(), any());
        verify(jobManager, never()).createJob(anyString());
    }

    @Test
    void aResultThatCannotBeCompletedIs503() {
        stubCreate("job-created");
        String requestId = "00000000-0000-4000-8000-000000000008";
        when(requestStore.complete(eq(requestId), any())).thenReturn(false);

        JobTriggerService.TriggerCommand trigger = command(
                "com/acme/import", Map.of(), List.of(), null, "r", requestId, unrestricted());
        ApiException error = assertThrows(ApiException.class, () -> service.trigger(trigger));

        assertEquals(503, error.status());
        assertEquals("REQUEST_STORE_UNAVAILABLE", error.code());
        verify(requestStore).markIncomplete(requestId);
    }

    @Test
    void aCreationFailureWithoutARequestIdStill503s() {
        when(jobManager.createJob("com/acme/import")).thenThrow(new IllegalStateException("down"));

        JobTriggerService.TriggerCommand trigger = command(
                "com/acme/import", Map.of(), List.of(), null, "r", null, unrestricted());
        ApiException error = assertThrows(ApiException.class, () -> service.trigger(trigger));

        assertEquals(503, error.status());
        assertEquals("JOB_CREATE_FAILED", error.code());
        verify(requestStore, never()).abandon(anyString());
    }

    @Test
    void aReplayWithNoStoredRecordIs503AndAnInProgressRecordIs409() {
        String requestId = "00000000-0000-4000-8000-000000000009";
        stubCreate("job-replayed");
        JobTriggerService.TriggerCommand command = command("com/acme/import", Map.of(), List.of(),
                null, "r", requestId, unrestricted());
        service.trigger(command);
        org.mockito.ArgumentCaptor<String> fp = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(requestStore).claim(eq(requestId), fp.capture(), eq("JOB_TRIGGER"), eq("admin"), eq(1));
        String fingerprint = fp.getValue();

        when(requestStore.claim(anyString(), anyString(), anyString(), anyString(), anyInt()))
                .thenReturn(false);
        when(requestStore.find(requestId)).thenReturn(null);
        ApiException missing = assertThrows(ApiException.class, () -> service.trigger(command));
        assertEquals(503, missing.status());
        assertEquals("REQUEST_STORE_UNAVAILABLE", missing.code());

        when(requestStore.find(requestId)).thenReturn(new ActionRequestStore.Entry(
                ActionRequestStore.STATUS_IN_PROGRESS, fingerprint, 1L, null));
        ApiException inProgress = assertThrows(ApiException.class, () -> service.trigger(command));
        assertEquals(409, inProgress.status());
        assertEquals("REQUEST_IN_PROGRESS", inProgress.code());

        // A completed record carrying no newJobId is not ghosted as a replay.
        when(requestStore.find(requestId)).thenReturn(new ActionRequestStore.Entry(
                ActionRequestStore.STATUS_COMPLETED, fingerprint, 1L,
                new JobDtos.ActionResponse(List.of(), true, "ok", new JobDtos.ActionSummary(0, 0, 0), false)));
        assertEquals("REQUEST_IN_PROGRESS",
                assertThrows(ApiException.class, () -> service.trigger(command)).code());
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
        return new JobDtos.Capabilities("operator", true, true, true, false, true, false,
                false, true, null);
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
                true, List.of(), List.of(), Map.of(), List.of(),
                Map.of(), null, null, null, null, null, null, null, null, null, null, false);
        return new JobDtos.ListResponse(List.of(job), new JobDtos.Summary(1, 0, 0, 1, 0, 0),
                Map.of(), List.of(), List.of(),
                new JobDtos.Pagination(1, 1, false, false, "2026-12-11T00:00:00Z", null, false, 1),
                List.of(), false, List.of("SUCCEEDED"), unrestricted(), "2026-12-11T00:00:00Z",
                List.of(), null, null, JobDtos.Summary.empty());
    }

    @Test
    void invalidJobIdIsRejectedBeforeCallingGetJobById() {
        ApiException error = assertThrows(ApiException.class,
                () -> service.template("job' or '1'='1", unrestricted()));

        assertEquals(404, error.status());
        assertEquals("JOB_NOT_FOUND", error.code());
        verify(jobManager, never()).getJobById(anyString());
    }

    private void set(String field, Object value) throws Exception {
        Field declared = JobTriggerServiceImpl.class.getDeclaredField(field);
        declared.setAccessible(true);
        declared.set(service, value);
    }
}
