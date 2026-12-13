package io.github.rohithv16.aem.jobmanager.api.write;
import io.github.rohithv16.aem.jobmanager.api.ServletHarness;

import io.github.rohithv16.aem.jobmanager.api.ApiResources;

import io.github.rohithv16.aem.jobmanager.api.service.ConsoleContext;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.service.QueueHealthService;
import io.wcm.testing.mock.aem.junit5.AemContext;
import io.wcm.testing.mock.aem.junit5.AemContextExtension;
import org.apache.sling.api.resource.Resource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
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
    private QueueHealthService queues;

    @BeforeEach
    void setUp() {
        JobManagerSettings settings = mock(JobManagerSettings.class);
        console = mock(ConsoleContext.class);
        when(console.settings()).thenReturn(settings);
        when(console.capabilities(any())).thenReturn(new JobDtos.Capabilities("viewer", true,
                false, false, false, false, false, false, true, false));
        context.registerService(ConsoleContext.class, console);

        queues = mock(QueueHealthService.class);
        when(queues.board()).thenReturn(board());
        context.registerService(QueueHealthService.class, queues);

        context.registerInjectActivateService(new QueueCsvServlet());
    }

    @Test
    void theCsvServletResolvesByResourceTypeAndWritesTheGoldenBody() throws Exception {
        Resource resource = context.create().resource(
                "/content/aem-job-manager/dashboard/jcr:content/api/queue",
                "sling:resourceType", ApiResources.QUEUE);

        var response = ServletHarness.invoke(context, resource, "GET", "csv");

        assertEquals(200, response.getStatus());
        assertTrue(response.getContentType().startsWith("text/csv"), response.getContentType());
        assertEquals(golden("golden/queue.csv"), response.getOutputAsString());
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
                "/content/aem-job-manager/dashboard/jcr:content/api/queue-denied",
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
            assertTrue(stream != null, "missing test resource " + path);
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static QueueHealthService.Board board() {
        QueueHealthService.Slo slo = new QueueHealthService.Slo(300_000L, "PASS", 3, 0,
                0.0, 0.0, 3, 3);
        QueueHealthService.QueueRow row = new QueueHealthService.QueueRow("acme/ingest", 2, 1,
                List.of("com/acme/ingest"), false, 12.0, 30.0, 1_000L, 4_000L, 9_000L, 2_500L,
                null, false, false, null, 4, slo, true);
        return new QueueHealthService.Board("2026-12-11T00:00:00Z", "PASS", 300_000L, 50, false,
                List.of(row), List.of(), false, 0L, 180_000L, 4L);
    }
}
