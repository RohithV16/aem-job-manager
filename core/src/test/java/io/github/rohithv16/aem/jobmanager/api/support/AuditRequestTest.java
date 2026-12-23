package io.github.rohithv16.aem.jobmanager.api.support;

import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import org.apache.sling.api.SlingHttpServletResponse;
import org.junit.jupiter.api.Test;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** H4: the audit export file name is charset-limited, never a path, never a raw placeholder. */
class AuditRequestTest {

    @Test
    void aLiteralPlaceholderIsNeverPrintedAsAnEnvironmentName() {
        assertEquals("unresolved", AuditRequest.fileStamp("$[env:AJM_ENVIRONMENT_ID]"));
        assertEquals("unresolved", AuditRequest.fileStamp("prod-$[env:AJM_ENVIRONMENT_ID]"));
    }

    @Test
    void anEnvironmentLabelIsCharsetLimitedAndCanNeverBeAPath() {
        assertEquals("Prod_EU", AuditRequest.fileStamp("Prod EU"));
        assertEquals("a_b_c", AuditRequest.fileStamp("a/b\\c"));
        String traversal = AuditRequest.fileStamp("../../etc/passwd");
        assertFalse(traversal.contains("/"), traversal);
        assertFalse(traversal.contains("\\"), traversal);
        assertFalse(traversal.startsWith(".."), traversal);
    }

    @Test
    void anUnconfiguredEnvironmentIsNamedExplicitly() {
        assertEquals("unconfigured", AuditRequest.fileStamp(null));
        assertEquals("unconfigured", AuditRequest.fileStamp(""));
        assertEquals("unconfigured", AuditRequest.fileStamp("..."));
    }

    @Test
    void theStampIsBounded() {
        String stamp = AuditRequest.fileStamp("a".repeat(200));
        assertEquals(60, stamp.length());
    }

    @Test
    void aTabOrCarriageReturnPrefixedCellIsNeutralisedLikeTheSharedCsvWriter() throws Exception {
        SlingHttpServletResponse response = mock(SlingHttpServletResponse.class);
        StringWriter body = new StringWriter();
        when(response.getWriter()).thenReturn(new PrintWriter(body));
        JobDtos.AuditRecord tab = new JobDtos.AuditRecord("r1", 1000L, "STOP", "admin", "admin",
                "job-1", "com/acme/x", "OK", "\t=cmd", "127.0.0.1", "junit", 5L, Map.of(), "admin", "admin");
        JobDtos.AuditRecord cr = new JobDtos.AuditRecord("r2", 1001L, "STOP", "admin", "admin",
                "job-2", "com/acme/x", "OK", "\r=1+1", "127.0.0.1", "junit", 5L, Map.of(), "admin", "admin");

        AuditRequest.writeCsv(response, new JobDtos.AuditPage(List.of(tab, cr), 2, false), "prod");

        String csv = body.toString();
        assertTrue(csv.contains("'\t=cmd"), csv);
        assertTrue(csv.contains("\"'\r=1+1\""), csv);
    }

    @Test
    void theFileNameAndEachRowCarryTheStamp() throws Exception {
        SlingHttpServletResponse response = mock(SlingHttpServletResponse.class);
        StringWriter body = new StringWriter();
        when(response.getWriter()).thenReturn(new PrintWriter(body));
        JobDtos.AuditRecord record = new JobDtos.AuditRecord("r1", 1000L, "STOP", "admin", "admin",
                "job-1", "com/acme/x", "OK", "stopped", "127.0.0.1", "junit", 5L, Map.of(), "admin", "admin");
        JobDtos.AuditPage page = new JobDtos.AuditPage(List.of(record), 1, false);

        AuditRequest.writeCsv(response, page, "Prod EU");

        verify(response).setHeader(org.mockito.ArgumentMatchers.eq("Content-Disposition"),
                org.mockito.ArgumentMatchers.contains("aem-job-manager-audit-Prod_EU-"));
        assertTrue(body.toString().contains(",Prod EU"), body.toString());
        assertFalse(body.toString().contains("$["), body.toString());
        verify(response).setContentType("text/csv");
        verify(response, org.mockito.Mockito.atLeastOnce()).setCharacterEncoding(anyString());
    }

    @Test
    void theCsvCarriesAuthenticatedAsAndEffectiveUserForOrdinaryAndImpersonatedRows() throws Exception {
        SlingHttpServletResponse response = mock(SlingHttpServletResponse.class);
        StringWriter body = new StringWriter();
        when(response.getWriter()).thenReturn(new PrintWriter(body));
        JobDtos.AuditRecord ordinary = new JobDtos.AuditRecord("r1", 1000L, "STOP", "admin", "admin",
                "job-1", "com/acme/x", "OK", "stopped", "127.0.0.1", "junit", 5L, Map.of(), "admin", "admin");
        JobDtos.AuditRecord impersonated = new JobDtos.AuditRecord("r2", 1001L, "STOP",
                "alice (as content-author)", "operator", "job-2", "com/acme/x", "OK", "stopped",
                "127.0.0.1", "junit", 6L, Map.of(), "alice", "content-author");

        AuditRequest.writeCsv(response, new JobDtos.AuditPage(List.of(ordinary, impersonated), 2, false),
                "Prod EU");

        String[] lines = body.toString().split("\n");
        assertEquals("created,action,actor,role,jobId,topic,outcome,message,remoteIp,durationMs,"
                + "environment,authenticatedAs,effectiveUser", lines[0]);
        assertTrue(lines[1].endsWith(",Prod EU,admin,admin"), lines[1]);
        assertTrue(lines[2].endsWith(",Prod EU,alice,content-author"), lines[2]);
    }

    @Test
    void theNewIdentityColumnsAreNeutralisedLikeEveryOtherCsvCell() throws Exception {
        SlingHttpServletResponse response = mock(SlingHttpServletResponse.class);
        StringWriter body = new StringWriter();
        when(response.getWriter()).thenReturn(new PrintWriter(body));
        JobDtos.AuditRecord record = new JobDtos.AuditRecord("r1", 1000L, "STOP", "actor", "admin",
                "job-1", "com/acme/x", "OK", "stopped", "127.0.0.1", "junit", 5L, Map.of(),
                "=alice", "\rcontent-author");

        AuditRequest.writeCsv(response, new JobDtos.AuditPage(List.of(record), 1, false), "Prod EU");

        String line = body.toString().split("\n")[1];
        assertTrue(line.contains(",'=alice,\"'\rcontent-author\""), line);
    }
}
