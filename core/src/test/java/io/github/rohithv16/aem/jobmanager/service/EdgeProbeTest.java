package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.service.impl.EdgeProbeImpl;

import com.sun.net.httpserver.HttpServer;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.net.InetSocketAddress;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The edge probe exists to catch the one mistake that matters: an API served through the CDN. So
 * every HTTP answer it can receive is asserted, including the ones that prove nothing - unreachable
 * is reported as WARN, never as OK.
 */
class EdgeProbeTest {

    private EdgeProbe probe;
    private JobManagerSettings settings;
    private HttpServer server;
    private String baseUrl;
    private final java.util.concurrent.atomic.AtomicInteger requests =
            new java.util.concurrent.atomic.AtomicInteger();

    @BeforeEach
    void setUp() throws Exception {
        settings = mock(JobManagerSettings.class);
        probe = new EdgeProbeImpl();
        set("settings", settings);
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void anUnconfiguredProbeIsSkippedNotPassed() {
        when(settings.edgeProbeUrl()).thenReturn("  ");

        EdgeProbe.Result result = probe.check();

        assertEquals("SKIPPED", result.status());
        assertNull(result.url());
        assertTrue(result.detail().contains("No edgeProbeUrl"), result.detail());
    }

    @Test
    void aTwoHundredMeansTheApiIsBeingServedAndIsAFailure() throws Exception {
        serve(200, null);

        EdgeProbe.Result result = probe.check();

        assertEquals("FAIL", result.status());
        assertTrue(result.detail().contains("being served"), result.detail());
        assertTrue(result.detail().contains("dispatcher"), result.detail());
    }

    @Test
    void aRedirectToAGraniteLoginPageIsEvidenceOfProtection() throws Exception {
        serve(302, "/libs/granite/core/content/login.html?resource=%2Fcontent");

        EdgeProbe.Result result = probe.check();

        assertEquals("OK", result.status());
        assertTrue(result.detail().contains("redirected to a login page"), result.detail());
    }

    @Test
    void aRedirectSomewhereElseProvesNothing() throws Exception {
        serve(302, "/marketing/landing");

        EdgeProbe.Result result = probe.check();

        assertEquals("WARN", result.status());
        assertTrue(result.detail().contains("/marketing/landing"), result.detail());
    }

    @Test
    void aRedirectWithoutALocationIsAWarnThatSaysSo() throws Exception {
        serve(302, null);

        EdgeProbe.Result result = probe.check();

        assertEquals("WARN", result.status());
        assertTrue(result.detail().contains("an unknown target"), result.detail());
    }

    @Test
    void aRefusalIsEvidenceOfProtection() throws Exception {
        serve(403, null);
        assertEquals("OK", probe.check().status());

        reset();
        serve(401, null);
        assertEquals("OK", probe.check().status());
    }

    @Test
    void aServerErrorProvesNeitherProtectionNorExposure() throws Exception {
        serve(500, null);

        EdgeProbe.Result result = probe.check();

        assertEquals("WARN", result.status());
        assertTrue(result.detail().contains("got 500"), result.detail());
    }

    @Test
    void anUnreachableUrlIsAWarnAndSaysUnreachableIsNotProtected() {
        when(settings.edgeProbeUrl()).thenReturn("http://127.0.0.1:1/api/list");

        EdgeProbe.Result result = probe.check();

        assertEquals("WARN", result.status());
        assertTrue(result.detail().contains("Unreachable is not the same as protected"),
                result.detail());
    }

    @Test
    void aUrlThatIsNotAUrlIsAWarnRatherThanAThrow() {
        when(settings.edgeProbeUrl()).thenReturn("not a url at all");

        assertEquals("WARN", probe.check().status());
    }

    @Test
    void theAnswerIsCachedForAMinuteSoTheProbeIsNotALoadSource() throws Exception {
        serve(200, null);
        EdgeProbe.Result first = probe.check();
        EdgeProbe.Result second = probe.check();

        assertEquals("FAIL", first.status());
        assertEquals("FAIL", second.status(), "the second check is served from the cache");
        assertEquals(first.checkedAt(), second.checkedAt());
        assertEquals(1, requests.get(), "one HTTP request for two checks");
    }

    // --- fixtures -------------------------------------------------------------------------------

    private void serve(int status, String location) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/list", exchange -> {
            requests.incrementAndGet();
            if (location != null) {
                exchange.getResponseHeaders().add("Location", location);
            }
            exchange.sendResponseHeaders(status, -1);
            exchange.close();
        });
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/api/list";
        when(settings.edgeProbeUrl()).thenReturn(baseUrl);
    }

    private void reset() {
        server.stop(0);
        server = null;
        probe = new EdgeProbeImpl();
        try {
            set("settings", settings);
        } catch (Exception exception) {
            throw new AssertionError(exception);
        }
    }

    private void set(String field, Object value) throws Exception {
        Field declared = EdgeProbeImpl.class.getDeclaredField(field);
        declared.setAccessible(true);
        declared.set(probe, value);
    }
}
