package io.github.rohithv16.aem.jobmanager.api.servlet;
import io.github.rohithv16.aem.jobmanager.api.ServletHarness;

import io.github.rohithv16.aem.jobmanager.api.ApiResources;

import io.github.rohithv16.aem.jobmanager.api.service.ConsoleContext;

import io.github.rohithv16.aem.jobmanager.audit.AuditEvent;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.service.EnvironmentIdentity;
import io.github.rohithv16.aem.jobmanager.service.QueueHealthService;
import io.github.rohithv16.aem.jobmanager.service.TopicCatalog;
import io.wcm.testing.mock.aem.junit5.AemContext;
import io.wcm.testing.mock.aem.junit5.AemContextExtension;
import org.apache.sling.api.resource.Resource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import org.skyscreamer.jsonassert.JSONAssert;
import org.skyscreamer.jsonassert.JSONCompareMode;

/**
 * F8.2: a servlet-level test that goes through the resource-type binding, not a direct method call.
 *
 * <p>The harvested facts: (1) {@link QueueCsvServlet} is resolvable from the OSGi registry by
 * {@code sling.servlet.resourceTypes}, not by a path; (2) a resource of a different type does not
 * resolve it; (3) the success body is a checked-in golden CSV; (4) a refused request produces the
 * checked-in error envelope, compared with {@code NON_EXTENSIBLE} so an added field is a deliberate
 * contract change.</p>
 */
@ExtendWith(AemContextExtension.class)
class QueueCsvServletHarnessTest {

    private final AemContext context = new AemContext();

    private ConsoleContext console;
    private JobManagerSettings settings;
    private QueueHealthService queues;
    private TopicCatalog catalog;

    @BeforeEach
    void setUp() {
        settings = mock(JobManagerSettings.class);
        console = mock(ConsoleContext.class);
        when(console.settings()).thenReturn(settings);
        when(console.capabilities(any())).thenReturn(new JobDtos.Capabilities("viewer", true,
                false, false, false, false, false, true, false, null));
        when(console.audit(any())).thenReturn(true);
        when(console.environment()).thenReturn(EnvironmentIdentity.of("Production"));
        when(console.tierName()).thenReturn("author");
        context.registerService(ConsoleContext.class, console);

        queues = mock(QueueHealthService.class);
        when(queues.board()).thenReturn(board());
        context.registerService(QueueHealthService.class, queues);

        catalog = mock(TopicCatalog.class);
        context.registerService(TopicCatalog.class, catalog);

        context.registerInjectActivateService(new QueueCsvServlet());
    }

    @Test
    void theCsvBoardOmitsHiddenAndOutOfScopeQueuesForAScopedCaller() throws Exception {
        when(console.capabilities(any())).thenReturn(new JobDtos.Capabilities("viewer", true,
                false, false, false, false, false, true, false, List.of("com/payments/")));
        when(catalog.isHidden("com/secret/hidden")).thenReturn(true);
        QueueHealthService.Board board = new QueueHealthService.Board("2026-12-11T00:00:00Z",
                "PASS", 300_000L, 50, false, List.of(
                        row("payments-queue", List.of("com/payments/import", "com/hr/import",
                                "com/secret/hidden")),
                        row("hr-queue", List.of("com/hr/import")),
                        row("default", List.of("*"))),
                List.of(), false, 0L, 180_000L, 4L);
        when(queues.board()).thenReturn(board);

        Resource resource = context.create().resource(
                "/apps/aem-job-manager/content/dashboard/jcr:content/api/queue-scoped",
                "sling:resourceType", ApiResources.QUEUE);

        var response = ServletHarness.invoke(context, resource, "GET", "csv");

        assertEquals(200, response.getStatus());
        String output = response.getOutputAsString();
        assertTrue(output.contains("payments-queue"), output);
        assertFalse(output.contains("hr-queue"), output);
        assertFalse(output.contains("default"), output);
    }

    @Test
    void theCsvServletResolvesByResourceTypeAndWritesTheGoldenBody() throws Exception {
        Resource resource = context.create().resource(
                "/apps/aem-job-manager/content/dashboard/jcr:content/api/queue",
                "sling:resourceType", ApiResources.QUEUE);

        var response = ServletHarness.invoke(context, resource, "GET", "csv");

        assertEquals(200, response.getStatus());
        assertTrue(response.getContentType().startsWith("text/csv"), response.getContentType());
        assertEquals(golden("golden/queue.csv"), response.getOutputAsString());
        assertEquals("false", response.getHeader("X-Queue-Board-Truncated"));
        assertNull(response.getHeader("X-Queue-Board-Notes"),
                "a complete board with no notes omits the notes header");
    }

    @Test
    void aTruncatedBoardSaysSoInTheTruncationHeader() throws Exception {
        when(queues.board()).thenReturn(new QueueHealthService.Board(
                "2026-12-11T00:00:00Z", "PASS", 300_000L, 50, true,
                List.of(row("acme/ingest", List.of("com/acme/ingest"))), List.of(),
                false, 0L, 180_000L, 4L));
        Resource resource = context.create().resource(
                "/apps/aem-job-manager/content/dashboard/jcr:content/api/queue-truncated",
                "sling:resourceType", ApiResources.QUEUE);

        var response = ServletHarness.invoke(context, resource, "GET", "csv");

        assertEquals(200, response.getStatus());
        assertEquals("true", response.getHeader("X-Queue-Board-Truncated"));
    }

    @Test
    void aFailedBoardExposesSanitizedNotesInTheHeader() throws Exception {
        when(queues.board()).thenReturn(new QueueHealthService.Board(
                "2026-12-11T00:00:00Z", "UNKNOWN", 300_000L, 50, false, List.of(),
                List.of("The JobManager could not enumerate queues: timeout\r\nX-Injected: 1"),
                true, -1L, 180_000L, 4L));
        Resource resource = context.create().resource(
                "/apps/aem-job-manager/content/dashboard/jcr:content/api/queue-failed",
                "sling:resourceType", ApiResources.QUEUE);

        var response = ServletHarness.invoke(context, resource, "GET", "csv");

        assertEquals(200, response.getStatus());
        assertEquals("false", response.getHeader("X-Queue-Board-Truncated"));
        assertEquals("true", response.getHeader("X-Queue-Board-Stale"));
        assertEquals("UNKNOWN", response.getHeader("X-Queue-Slo-State"));
        assertEquals("-1", response.getHeader("X-Queue-Board-Age-Ms"));
        String notes = response.getHeader("X-Queue-Board-Notes");
        assertNotNull(notes);
        assertTrue(notes.contains("timeout X-Injected: 1"), notes);
        assertFalse(notes.contains("\r"), notes);
        assertFalse(notes.contains("\n"), notes);
        assertNull(response.getHeader("X-Injected"), "a note cannot inject a response header");
        assertEquals(1, response.getOutputAsString().split("\n", -1).length - 1,
                "the failed board still writes only the CSV header row");
    }

    @Test
    void aSuccessfulExportAppendsAnAuditEvent() throws Exception {
        when(settings.auditExports()).thenReturn(true);
        Resource resource = context.create().resource(
                "/apps/aem-job-manager/content/dashboard/jcr:content/api/queue-audited",
                "sling:resourceType", ApiResources.QUEUE);

        var response = ServletHarness.invoke(context, resource, "GET", "csv");

        assertEquals(200, response.getStatus());
        assertEquals(golden("golden/queue.csv"), response.getOutputAsString());
        ArgumentCaptor<AuditEvent> captor = ArgumentCaptor.captor();
        verify(console).audit(captor.capture());
        AuditEvent event = captor.getValue();
        assertEquals("EXPORT", event.action());
        assertEquals("OK", event.outcome());
        assertEquals("1", event.metadata().get("queues"));
        assertEquals("PASS", event.metadata().get("sloState"));
        assertEquals("false", event.metadata().get("stale"));
        assertEquals("Production", event.metadata().get("environment"));
    }

    @Test
    void aRefusedCsvRequestIsNotAuditedAsAnExport() throws Exception {
        when(settings.auditExports()).thenReturn(true);
        when(console.capabilities(any())).thenReturn(JobDtos.Capabilities.none());
        Resource resource = context.create().resource(
                "/apps/aem-job-manager/content/dashboard/jcr:content/api/queue-denied-export",
                "sling:resourceType", ApiResources.QUEUE);

        var response = ServletHarness.invoke(context, resource, "GET", "csv");

        assertEquals(403, response.getStatus());
        verify(console, never()).audit(any());
    }

    @Test
    void aDifferentResourceTypeDoesNotResolveTheServlets() {
        Resource wrongType = context.create().resource("/content/elsewhere",
                "sling:resourceType", "aem-job-manager/components/api/meta");
        assertNull(ServletHarness.resolve(context, wrongType, "GET", "csv"));
    }

    @Test
    void aRefusedReadProducesTheGoldenErrorEnvelope() throws Exception {
        when(console.capabilities(any())).thenReturn(JobDtos.Capabilities.none());
        Resource resource = context.create().resource(
                "/apps/aem-job-manager/content/dashboard/jcr:content/api/queue-denied",
                "sling:resourceType", ApiResources.QUEUE);

        var response = ServletHarness.invoke(context, resource, "GET", "csv");

        assertEquals(403, response.getStatus());
        // NON_EXTENSIBLE: a new field in the error envelope is a contract decision, not a silent
        // additive change to the UI's error shape.
        JSONAssert.assertEquals(golden("golden/queue-error-403.json"),
                response.getOutputAsString(), JSONCompareMode.NON_EXTENSIBLE);
    }

    private static String golden(String path) throws IOException {
        try (InputStream stream = QueueCsvServletHarnessTest.class.getClassLoader()
                .getResourceAsStream(path)) {
            assertNotNull(stream, "missing test resource " + path);
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static QueueHealthService.Board board() {
        return new QueueHealthService.Board("2026-12-11T00:00:00Z", "PASS", 300_000L, 50, false,
                List.of(row("acme/ingest", List.of("com/acme/ingest"))), List.of(), false, 0L,
                180_000L, 4L);
    }

    private static QueueHealthService.QueueRow row(String name, List<String> topics) {
        QueueHealthService.Slo slo = new QueueHealthService.Slo(300_000L, "PASS", 3, 0,
                0.0, 0.0, 3, 3);
        return new QueueHealthService.QueueRow(name, 2, 1, topics, false, 12.0, 30.0, 1_000L,
                4_000L, 9_000L, 2_500L, null, false, false, null, 4, slo, true);
    }
}
