package io.github.rohithv16.aem.jobmanager.audit;

import io.github.rohithv16.aem.jobmanager.api.support.AuditRequest;
import io.github.rohithv16.aem.jobmanager.audit.impl.AuditServiceImpl;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.service.EnvironmentIdentity;
import io.github.rohithv16.aem.jobmanager.util.Json;
import io.wcm.testing.mock.aem.junit5.AemContext;
import io.wcm.testing.mock.aem.junit5.AemContextExtension;
import org.apache.sling.api.resource.Resource;
import org.apache.sling.api.resource.ResourceResolver;
import org.apache.sling.api.resource.ResourceResolverFactory;
import org.apache.sling.api.SlingHttpServletResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.Field;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;


/**
 * / / / /: central audit redaction, durable gap
 * markers, normalized timestamps, bounded top-k queries and capped metadata JSON.
 */
@ExtendWith(AemContextExtension.class)
class AuditRedactionAndGapTest {

    private final AemContext context = new AemContext();
    private AuditServiceImpl service;
    private ResourceResolver resolver;
    private AuditSinkService sinks;
    private final AtomicReference<SinkRecord> delivered = new AtomicReference<>();
    private boolean failSideSink;

    @BeforeEach
    void setUp() throws Exception {
        context.create().resource("/var", "jcr:primaryType", "sling:Folder");
        context.create().resource("/var/aem-job-manager", "jcr:primaryType", "sling:Folder");
        resolver = context.resourceResolver();
                // A wrapper that survives AuditServiceImpl's finally { resolver.close; }.
        ResourceResolver serviceResolver = mock(ResourceResolver.class,
                org.mockito.AdditionalAnswers.delegatesTo(resolver));
        org.mockito.Mockito.doNothing().when(serviceResolver).close();

        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.auditSubservice()).thenReturn("audit");
        when(settings.retentionSubservice()).thenReturn("retention");
        when(settings.auditRetentionDays()).thenReturn(30);
        when(settings.maxExportRows()).thenReturn(5000);
        when(settings.auditSinks()).thenReturn(Set.of("jcr", "syslog"));
        when(settings.auditSinkTimeoutMs()).thenReturn(2000);

        ResourceResolverFactory factory = mock(ResourceResolverFactory.class);
        when(factory.getServiceResourceResolver(any(Map.class))).thenReturn(serviceResolver);

        EnvironmentIdentity environment = mock(EnvironmentIdentity.class);
        when(environment.current()).thenReturn(EnvironmentIdentity.of("Production"));

        AuditSink failing = new AuditSink() {
            @Override public String id() { return "syslog"; }
            @Override public boolean enabled() { return true; }
            @Override public boolean accept(SinkRecord record) {
                delivered.set(record);
                return !failSideSink;
            }
            @Override public Map<String, Object> health() { return Map.of(); }
        };
        sinks = new AuditSinkService();
        field(sinks, "sinks", java.util.List.of(failing));
        field(sinks, "settings", settings);

        service = new AuditServiceImpl();
        field(service, "resolverFactory", factory);
        field(service, "settings", settings);
        field(service, "environment", environment);
        field(service, "sinks", sinks);
        field(service, "writeHealth", new AuditWriteHealth());
    }

    @Test
    void inlineCredentialsInMessageAndFreeTextMetadataAreRedactedEverywhere() throws Exception {
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("reason", "incident-42 password=hunter2 Bearer abcdef123");
        metadata.put("viewName", "token=supersecret");
        metadata.put("requestId", "server-uuid");
        metadata.put("environment", "Production");
        AuditEvent event = new AuditEvent("STOP", "admin", "admin", "job-1", "com/acme/x",
                "OK", "password=hunter2 Bearer xyz789", "127.0.0.1", "junit", 0L,
                metadata, System.currentTimeMillis());

        assertTrue(service.append(event));
        SinkRecord record = delivered.get();
        assertNotNull(record);
        assertFalse(record.message().contains("hunter2"));
        assertFalse(record.message().contains("xyz789"));
        assertFalse(record.json().contains("hunter2"), "NDJSON must be redacted: " + record.json());
        assertFalse(record.json().contains("supersecret"));
        assertEquals("server-uuid", record.metadata().get("requestId"),
                "structured keys stay verbatim");
        assertEquals("Production", record.metadata().get("environment"));

        Resource stored = firstRecord(LocalDate.now());
        assertNotNull(stored);
        String jcrMetadata = stored.getValueMap().get("metadata", String.class);
        assertFalse(jcrMetadata.contains("hunter2"), "JCR metadata must be redacted: " + jcrMetadata);
        assertFalse(jcrMetadata.contains("supersecret"));
        assertFalse(String.valueOf(stored.getValueMap().get("message", "")).contains("hunter2"));

        SlingHttpServletResponse response = mock(SlingHttpServletResponse.class);
        StringWriter body = new StringWriter();
        when(response.getWriter()).thenReturn(new PrintWriter(body));
        JobDtos.AuditPage page = service.query(AuditQuery.defaults());
        AuditRequest.writeCsv(response, page, "Production");
        assertFalse(body.toString().contains("hunter2"), "CSV must be redacted");
        assertFalse(body.toString().contains("supersecret"));
    }

    @Test
    void aZeroCreatedTimestampIsNormalisedForBothJcrAndNdjson() {
        long before = System.currentTimeMillis();
        assertTrue(service.append(new AuditEvent("STOP", "admin", "admin", "job-1", "com/acme/x",
                "OK", "done", null, null, 0L, Map.of(), 0L)));
        long after = System.currentTimeMillis();

        SinkRecord record = delivered.get();
        assertNotNull(record);
        assertTrue(record.created() >= before && record.created() <= after,
                "NDJSON must carry a real epoch millis timestamp, not 1970");
        Resource stored = firstRecord(LocalDate.now());
        assertNotNull(stored);
        assertEquals(record.created(), stored.getValueMap().get("created", java.util.Date.class).getTime(),
                "JCR and NDJSON timestamps must match");
    }

    @Test
    void aSideSinkRejectionPersistsADurableGapMarkerWithoutRecursing() {
        failSideSink = true;

        assertTrue(service.append(AuditEvent.of("STOP", "admin", "admin", "job-1", "com/acme/x",
                "OK", "Stopped.")), "the durable commit still gates the write");

        assertEquals(2L, service.count(), "the original row plus one durable gap marker");
        String actions = service.query(AuditQuery.defaults()).records().stream()
                .map(JobDtos.AuditRecord::action).toList().toString();
        assertTrue(actions.contains("AUDIT_SINK_DROPPED"), actions);
        JobDtos.AuditRecord gap = service.query(AuditQuery.defaults()).records().stream()
                .filter(row -> "AUDIT_SINK_DROPPED".equals(row.action())).findFirst().orElseThrow();
        assertEquals("ERROR", gap.outcome());
        assertTrue(gap.message().contains("syslog"), gap.message());
        assertEquals("syslog", gap.metadata().get("failedSinks"));
        assertEquals("STOP", gap.metadata().get("originalAction"));
    }

    @Test
    void oversizedMetadataIsCappedWithATruncationMarker() {
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("requestId", "server-uuid");
        for (int i = 0; i < 100; i++) {
            metadata.put("extra-" + i, "x".repeat(300));
        }
        assertTrue(service.append(new AuditEvent("STOP", "admin", "admin", null, null, "OK", "done",
                null, null, 0L, metadata, System.currentTimeMillis())));

        Resource stored = firstRecord(LocalDate.now());
        String json = stored.getValueMap().get("metadata", String.class);
        assertNotNull(json);
        assertTrue(json.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 4000,
                "metadata JSON must stay near 4000 UTF-8 bytes: " + json.length());
        assertTrue(json.contains("\"metadataTruncated\":\"true\""), json);
        assertTrue(json.contains("\"requestId\":\"server-uuid\""),
                "structured facts are kept first");
    }

    @Test
    void metadataTruncationNeverSplitsASurrogatePair() throws Exception {
        Map<String, String> metadata = new LinkedHashMap<>();
        // 1000 chars total: a surrogate pair straddles the halving boundary at index 500.
        metadata.put("environment", "a".repeat(499) + "😀" + "b".repeat(499));
        metadata.put("requestId", "x".repeat(1000));
        assertTrue(service.append(new AuditEvent("STOP", "admin", "admin", null, null, "OK", "done",
                null, null, 0L, metadata, System.currentTimeMillis())));

        Resource stored = firstRecord(LocalDate.now());
        String json = stored.getValueMap().get("metadata", String.class);
        assertNotNull(json);
        assertTrue(json.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 4000);
        @SuppressWarnings("unchecked")
        Map<String, Object> parsed = Json.MAPPER.readValue(json, Map.class);
        for (Object value : parsed.values()) {
            if (value instanceof String text) {
                for (int index = 0; index < text.length(); index++) {
                    char ch = text.charAt(index);
                    if (Character.isHighSurrogate(ch)) {
                        assertTrue(index + 1 < text.length()
                                && Character.isLowSurrogate(text.charAt(index + 1)),
                                "truncated metadata must not carry a lone high surrogate");
                        index++;
                    } else {
                        assertFalse(Character.isLowSurrogate(ch),
                                "truncated metadata must not carry a lone low surrogate");
                    }
                }
            }
        }
    }

    @Test
    void requestIdTruncationNeverSplitsASurrogatePair() throws Exception {
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("requestId", "a".repeat(999) + "😀" + "b");
        assertTrue(service.append(new AuditEvent("STOP", "admin", "admin", null, null, "OK", "done",
                null, null, 0L, metadata, System.currentTimeMillis())));

        Resource stored = firstRecord(LocalDate.now());
        String storedRequestId = stored.getValueMap().get("requestId", String.class);
        assertNotNull(storedRequestId);
        assertEquals(999, storedRequestId.length());
        assertFalse(Character.isHighSurrogate(storedRequestId.charAt(storedRequestId.length() - 1)));
    }

    @Test
    void recordFieldsTruncateAtSurrogateBoundaries() throws Exception {
        String valid = "a".repeat(999) + "😀" + "tail";
        String malformed = "a".repeat(999) + "\uD83D" + "tail";
        AuditEvent event = new AuditEvent("STOP", malformed, "admin", null, null, "OK", valid,
                null, null, 0L, Map.of(), System.currentTimeMillis());
        assertTrue(service.append(event));

        Resource stored = firstRecord(LocalDate.now());
        for (String key : List.of("message", "user")) {
            String value = stored.getValueMap().get(key, String.class);
            assertNotNull(value, key);
            assertTrue(value.length() <= 1000, key);
            for (int index = 0; index < value.length(); index++) {
                char ch = value.charAt(index);
                if (Character.isHighSurrogate(ch)) {
                    assertTrue(index + 1 < value.length()
                            && Character.isLowSurrogate(value.charAt(index + 1)), key);
                    index++;
                } else {
                    assertFalse(Character.isLowSurrogate(ch), key);
                }
            }
        }
    }

    @Test
    void malformedSurrogateTruncationNeverLeavesALoneSurrogate() throws Exception {
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("requestId", "a".repeat(999) + "\uD83D" + "b");
        assertTrue(service.append(new AuditEvent("STOP", "admin", "admin", null, null, "OK", "done",
                null, null, 0L, metadata, System.currentTimeMillis())));

        Resource stored = firstRecord(LocalDate.now());
        String storedRequestId = stored.getValueMap().get("requestId", String.class);
        assertNotNull(storedRequestId);
        assertEquals(999, storedRequestId.length());
        assertFalse(Character.isHighSurrogate(storedRequestId.charAt(storedRequestId.length() - 1)));
    }

    @Test
    void metadataHalvingDropsMalformedSurrogatesAtTheBoundary() throws Exception {
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("environment", "\u0001".repeat(499) + "\uD83D" + "\u0001".repeat(500));
        assertTrue(service.append(new AuditEvent("STOP", "admin", "admin", null, null, "OK", "done",
                null, null, 0L, metadata, System.currentTimeMillis())));

        Resource stored = firstRecord(LocalDate.now());
        String json = stored.getValueMap().get("metadata", String.class);
        assertNotNull(json);
        assertTrue(json.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 4000);
        @SuppressWarnings("unchecked")
        Map<String, Object> parsed = Json.MAPPER.readValue(json, Map.class);
        Object environment = parsed.get("environment");
        assertNotNull(environment);
        String text = String.valueOf(environment);
        for (int index = 0; index < text.length(); index++) {
            char ch = text.charAt(index);
            if (Character.isHighSurrogate(ch)) {
                assertTrue(index + 1 < text.length()
                        && Character.isLowSurrogate(text.charAt(index + 1)));
                index++;
            } else {
                assertFalse(Character.isLowSurrogate(ch));
            }
        }
    }

    @Test
    void aBoundedTopKQueryKeepsOrderingTotalAndTruncated() {
        long base = Instant.parse("2026-05-01T10:00:00Z").toEpochMilli();
        for (int i = 0; i < 10; i++) {
            service.append(new AuditEvent("STOP", "admin", "admin", "job-" + i, "com/acme/x",
                    "OK", "done", null, null, 0L, Map.of(), base + i * 1000L));
        }

        AuditQuery query = new AuditQuery(LocalDate.of(2026, 5, 1), LocalDate.of(2026, 5, 1),
                null, null, null, null, null, 3);
        JobDtos.AuditPage page = service.query(query);

        assertEquals(10, page.total(), "total counts all matches within the bounded scan");
        assertEquals(3, page.records().size());
        assertTrue(page.truncated());
        assertEquals(base + 9000L, page.records().get(0).created());
        assertEquals(base + 8000L, page.records().get(1).created());
        assertEquals(base + 7000L, page.records().get(2).created());
    }

    private Resource firstRecord(LocalDate day) {
        String path = AuditService.BASE_PATH + "/" + day.getYear()
                + "/" + String.format("%02d", day.getMonthValue())
                + "/" + String.format("%02d", day.getDayOfMonth());
        Resource bucket = resolver.getResource(path);
        if (bucket == null) {
            return null;
        }
        java.util.Iterator<Resource> children = bucket.getChildren().iterator();
        return children.hasNext() ? children.next() : null;
    }

    private static void field(Object target, String name, Object value) throws Exception {
        Field handle = target.getClass().getDeclaredField(name);
        handle.setAccessible(true);
        handle.set(target, value);
    }
}
