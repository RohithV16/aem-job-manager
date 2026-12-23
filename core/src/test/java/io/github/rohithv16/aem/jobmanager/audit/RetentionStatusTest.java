package io.github.rohithv16.aem.jobmanager.audit;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class RetentionStatusTest {

    @Test
    void aRunIsPublishedAsRunningThenFinishedWhileKeepingItsStart() throws Exception {
        RetentionStatus status = new RetentionStatus();
        assertNull(status.lastRun());

        status.recordStarted();
        RetentionStatus.Run running = status.lastRun();
        assertEquals("RUNNING", running.outcome());
        assertNotNull(running.startedAt());
        assertNull(running.finishedAt());

        Thread.sleep(2L);
        status.recordFinished("OK", "done");
        RetentionStatus.Run finished = status.lastRun();
        assertEquals("OK", finished.outcome());
        assertEquals("done", finished.message());
        assertEquals(running.startedAt(), finished.startedAt());
        assertNotNull(finished.finishedAt());
    }
}
