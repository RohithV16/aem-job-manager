package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.service.impl.JobIds;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

    /** job ids reach Sling's unescaped XPath lookup and must be allowlisted. */
class JobIdsTest {

    @Test
    void acceptsRealSlingJobIdsAndPlainOperationalIds() {
        for (String valid : new String[] {
                "2026/12/25/10/3/instance_1_12345", "job-1", "clone-1", "a.b_c", "ABC/0123"}) {
            assertTrue(JobIds.isValid(valid), valid);
        }
    }

    @Test
    void rejectsQuotesXPathMetacharactersControlCharsAndTraversal() {
        for (String invalid : new String[] {
                null, "", "  ", "'", "job' or '1'='1", "a\"b", "a[b]", "a(b)", "a|b",
                "a=b", "a<b", "a;b", "a*b", "a b", "a\nb", "a\u0001b", "..", "a/../b",
                "a//b", ".hidden", "/leading/slash", "a".repeat(300)}) {
            assertFalse(JobIds.isValid(invalid), String.valueOf(invalid));
        }
    }
}
