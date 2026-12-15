package io.github.rohithv16.aem.jobmanager.api.support;

import org.apache.sling.api.SlingHttpServletRequest;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * F1.1: GIVEN_UP / DROPPED are raw-state filters, not aliases for the FAILED bucket.
 */
class ApiParamsTest {

    private static SlingHttpServletRequest request(String... states) {
        SlingHttpServletRequest request = mock(SlingHttpServletRequest.class);
        when(request.getParameterValues("state")).thenReturn(states.length == 0 ? null : states);
        return request;
    }

    @Test
    void givenUpIsARawFilterAndNotTheFailedBucket() {
        SlingHttpServletRequest request = request("GIVEN_UP");

        assertTrue(ApiParams.states(request).isEmpty(), "GIVEN_UP must not widen to the FAILED bucket");
        assertEquals(Set.of("GIVEN_UP"), ApiParams.rawStates(request));
    }

    @Test
    void droppedIsARawFilter() {
        assertEquals(Set.of("DROPPED"), ApiParams.rawStates(request("DROPPED")));
    }

    @Test
    void failedStillCoversTheWholeBucket() {
        assertEquals(Set.of("FAILED"), ApiParams.states(request("FAILED")));
        assertTrue(ApiParams.rawStates(request("FAILED")).isEmpty());
    }

    @Test
    void explicitFailedPlusGivenUpNarrowsTheBucket() {
        SlingHttpServletRequest request = request("FAILED", "GIVEN_UP");

        assertEquals(Set.of("FAILED"), ApiParams.states(request));
        assertEquals(Set.of("GIVEN_UP"), ApiParams.rawStates(request));
    }

    @Test
    void pluralStatesParameterIsAccepted() {
        SlingHttpServletRequest request = mock(SlingHttpServletRequest.class);
        when(request.getParameterValues("states")).thenReturn(new String[] { "GIVEN_UP" });

        assertEquals(Set.of("GIVEN_UP"), ApiParams.rawStates(request));
    }

    @Test
    void allIsNotSilentlyDroppedAndIsRejectedAsAnUnknownState() {
        SlingHttpServletRequest request = request("ALL");
        assertEquals(Set.of("ALL"), ApiParams.values(request, "state"));
        ApiException refused = org.junit.jupiter.api.Assertions.assertThrows(ApiException.class,
                () -> ApiParams.requireKnownStates(request));
        assertEquals(400, refused.status());
        assertTrue(refused.getMessage().contains("ALL"), refused.getMessage());
    }

    @Test
    void undocumentedAliasesAreRejectedToo() {
        for (String alias : new String[] { "ERROR", "SUCCESS", "COMPLETED", "RUNNING" }) {
            SlingHttpServletRequest request = request(alias);
            ApiException refused = org.junit.jupiter.api.Assertions.assertThrows(ApiException.class,
                    () -> ApiParams.requireKnownStates(request));
            assertEquals(400, refused.status(), alias);
        }
        assertEquals(Set.of("ACTIVE"), ApiParams.states(request("ACTIVE")));
    }
}
