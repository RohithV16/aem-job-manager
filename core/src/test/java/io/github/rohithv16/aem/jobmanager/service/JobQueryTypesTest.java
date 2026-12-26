package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.service.impl.JobQueryServiceImpl;
import org.apache.sling.event.jobs.JobManager;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The requested states are pushed down to Sling's query types instead of being filtered out
 * of a generic scan, so the per-query limit is spent on jobs the caller asked for.
 */
class JobQueryTypesTest {

    @Test
    void anUnfilteredQueryScansLiveAndHistory() {
        assertEquals(Set.of(JobManager.QueryType.ALL, JobManager.QueryType.HISTORY),
                Set.copyOf(JobQueryServiceImpl.queryTypes(query(Set.of(), Set.of()))));
    }

    @Test
    void aLiveStateOnlyScansThatQueue() {
        assertEquals(Set.of(JobManager.QueryType.ACTIVE),
                Set.copyOf(JobQueryServiceImpl.queryTypes(query(Set.of("ACTIVE"), Set.of()))));
    }

    @Test
    void theFailedBucketExpandsToTheThreeCancelledStates() {
        assertEquals(Set.of(JobManager.QueryType.ERROR, JobManager.QueryType.GIVEN_UP,
                        JobManager.QueryType.DROPPED),
                Set.copyOf(JobQueryServiceImpl.queryTypes(query(Set.of("FAILED"), Set.of()))));
    }

    @Test
    void aRawStateWidensTheBucketExpansionInsteadOfNarrowingIt() {
        assertEquals(Set.of(JobManager.QueryType.ERROR, JobManager.QueryType.GIVEN_UP,
                        JobManager.QueryType.DROPPED),
                Set.copyOf(JobQueryServiceImpl.queryTypes(query(Set.of("FAILED"), Set.of("GIVEN_UP")))),
                "adding a raw state to FAILED must never drop ERROR and DROPPED");
    }

    @Test
    void severalStatesScanSeveralTypes() {
        assertEquals(Set.of(JobManager.QueryType.ACTIVE, JobManager.QueryType.STOPPED),
                Set.copyOf(JobQueryServiceImpl.queryTypes(query(Set.of("ACTIVE", "STOPPED"), Set.of()))));
    }

    @Test
    void everyLiveStateMapsToItsOwnQueryType() {
        assertEquals(Set.of(JobManager.QueryType.QUEUED),
                Set.copyOf(JobQueryServiceImpl.queryTypes(query(Set.of("QUEUED"), Set.of()))));
        assertEquals(Set.of(JobManager.QueryType.SUCCEEDED),
                Set.copyOf(JobQueryServiceImpl.queryTypes(query(Set.of("SUCCEEDED"), Set.of()))));
        assertEquals(Set.of(JobManager.QueryType.STOPPED),
                Set.copyOf(JobQueryServiceImpl.queryTypes(query(Set.of("STOPPED"), Set.of()))));
    }

    @Test
    void everyRawStateOnItsOwnMapsToItsOwnQueryType() {
        for (String raw : new String[] { "ERROR", "GIVEN_UP", "DROPPED", "ACTIVE", "QUEUED",
                "SUCCEEDED", "STOPPED" }) {
            assertEquals(Set.of(JobManager.QueryType.valueOf(raw)),
                    Set.copyOf(JobQueryServiceImpl.queryTypes(query(Set.of(), Set.of(raw)))),
                    raw + " on its own must scan exactly its own type");
        }
    }

    @Test
    void anUnknownRawStateFallsBackToTheWideScanToo() {
        assertEquals(Set.of(JobManager.QueryType.ALL, JobManager.QueryType.HISTORY),
                Set.copyOf(JobQueryServiceImpl.queryTypes(
                        query(Set.of("FAILED"), Set.of("SOMETHING_NEW")))),
                "a raw state the build does not know cannot be pushed down");
    }

    @Test
    void anUnknownStateFallsBackToTheWideScan() {
        assertEquals(Set.of(JobManager.QueryType.ALL, JobManager.QueryType.HISTORY),
                Set.copyOf(JobQueryServiceImpl.queryTypes(query(Set.of("SOMETHING_NEW"), Set.of()))));
    }

    private static JobQuery query(Set<String> states, Set<String> rawStates) {
        return new JobQuery("all", Set.of(), states, rawStates, null, "", null, null, 50, null,
                "created", "desc", false, null, null);
    }
}
