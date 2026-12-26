package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.service.impl.AjmProperties;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

    /** one shared registry for every key a derived job must strip or stamp. */
class AjmPropertiesTest {

    @Test
    void everyConsoleInternalStampAndPlatformPrefixIsStripped() {
        for (String key : new String[] {
                "ajm:requeuedFrom", "ajm:requeuedBy", "ajm:requeuedAt", "ajm:rootJobId",
                "ajm:triggerRequestId", "ajm:triggerFingerprint",
                "ajm:redriveRequestId", "ajm:redriveQuarantineId", "ajm:requeueClaim",
                "event.job.id", "slingevent:created", "sling:resourceType",
                "jcr:uuid", "rep:principalName"}) {
            assertTrue(AjmProperties.isPlatformKey(key), key);
        }
        assertFalse(AjmProperties.isPlatformKey("payload"));
        assertFalse(AjmProperties.isPlatformKey(null));
        assertTrue(AjmProperties.isConsoleInternal(AjmProperties.KEY_TRIGGER_REQUEST_ID));
        assertFalse(AjmProperties.isConsoleInternal("jcr:uuid"));
    }

    @Test
    void requeueClaimKeyIsDeterministicPathSafeAndUniquePerSource() {
        String first = AjmProperties.requeueClaimKey("2026/12/25/10/3/instance_1_1");
        assertEquals(first, AjmProperties.requeueClaimKey("2026/12/25/10/3/instance_1_1"));
        assertNotEquals(first, AjmProperties.requeueClaimKey("2026/12/25/10/3/instance_1_2"));
        assertTrue(first.matches("^requeue-[0-9a-f]{64}$"));
        assertTrue(AjmProperties.isPlatformKey(AjmProperties.KEY_REQUEUE_CLAIM),
                "the clone's claim property key is stripped from derived jobs");
    }
}
