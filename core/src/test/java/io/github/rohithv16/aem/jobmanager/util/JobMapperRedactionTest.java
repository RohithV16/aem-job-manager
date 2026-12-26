package io.github.rohithv16.aem.jobmanager.util;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import org.apache.sling.event.jobs.Job;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * a sensitive property value is replaced, its name is kept.
 *
 * <p>Dropping the name hid which payload keys a job carried, so support could not tell "the token
 * was wrong" from "there was no token". The map that reaches the DTO is redacted, and every export
 * (JSON, CSV, the job popup) reads that map, so no export path can bypass it.</p>
 */
class JobMapperRedactionTest {

    private static final List<Pattern> DEFAULT_PATTERNS = List.of(
            glob("*token*"), glob("*secret*"), glob("*password*"), glob("*passwd*"), glob("*auth*"),
            glob("*credential*"), glob("*apikey*"), glob("*api_key*"), glob("*private*"));

    @Test
    void redactTextHandlesMixedCaseAndBoundsLongLinesBeforeRegex() {
        assertEquals("PASSWORD=[redacted] Bearer [redacted]",
                JobMapper.redactText("PASSWORD=hunter2 Bearer abcdef123"));
        String huge = "prefix " + "x".repeat(20_000) + " password=hunter2";
        String redacted = JobMapper.redactText(huge);
        assertTrue(redacted.length() < 10_000, "free-text lines are bounded before regex");
        assertTrue(redacted.endsWith("…[truncated]"), redacted.substring(redacted.length() - 40));
        assertFalse(redacted.contains("hunter2"));
    }

    private static Pattern glob(String value) {
        return Pattern.compile(value.replace(".", "\\.").replace("*", ".*"),
                Pattern.CASE_INSENSITIVE);
    }

    private static JobManagerSettings settings(List<Pattern> patterns) {
        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.redactPropertyPatterns()).thenReturn(patterns);
        return settings;
    }

    private static JobDtos.Capabilities admin() {
        return new JobDtos.Capabilities("admin", true, true, true, true, true, true, false, true, null);
    }

    private static Job job(Map<String, Object> properties) {
        Job job = mock(Job.class);
        when(job.getId()).thenReturn("job-1");
        when(job.getTopic()).thenReturn("com/acme/import");
        when(job.getJobState()).thenReturn(Job.JobState.ERROR);
        when(job.getPropertyNames()).thenReturn(new LinkedHashSet<>(properties.keySet()));
        properties.forEach((name, value) -> when(job.getProperty(name)).thenReturn(value));
        return job;
    }

    private static Map<String, Object> properties(Map<String, Object> source, List<Pattern> patterns) {
        return JobMapper.toDto(job(source), null, true, admin(), settings(patterns)).properties();
    }

    // --- the detail map -------------------------------------------------------------------------

    @Test
    void aTokenValueIsReplacedAndTheNameSurvives() {
        Map<String, Object> properties = properties(Map.of(
                "apiToken", "abc123", "topic", "com/acme/x", "orderId", "42"), DEFAULT_PATTERNS);

        assertEquals("[REDACTED]", properties.get("apiToken"),
                "the value is replaced, not the name");
        assertEquals("com/acme/x", properties.get("topic"), "an ordinary value is untouched");
        assertEquals("42", properties.get("orderId"));
        assertEquals(Set.of("apiToken", "topic", "orderId"), properties.keySet());
    }

    @Test
    void platformSlingPropertiesAreDroppedFromTheDetailMap() {
        Map<String, Object> properties = properties(Map.of(
                "sling:resourceType", "x", "sling:jobTopic", "com/acme/import", "path", "/content/x"),
                DEFAULT_PATTERNS);

        assertEquals(Set.of("path"), properties.keySet());
        assertEquals("/content/x", properties.get("path"));
    }

    @Test
    void matchIsCaseInsensitiveAndCoversEveryShippedDefault() {
        Map<String, Object> properties = properties(Map.of(
                "API_TOKEN", "a", "clientSecret", "b", "dbPassword", "c", "passwd", "d",
                "authorization", "e", "credentialRef", "f", "apiKey", "g", "api_key", "h",
                "privateKey", "i", "ordinary", "keep"), DEFAULT_PATTERNS);

        for (String name : List.of("API_TOKEN", "clientSecret", "dbPassword", "passwd",
                "authorization", "credentialRef", "apiKey", "api_key", "privateKey")) {
            assertEquals("[REDACTED]", properties.get(name), name + " must be redacted");
        }
        assertEquals("keep", properties.get("ordinary"));
    }

    @Test
    void aCustomPatternIsHonoured() {
        Map<String, Object> properties = properties(Map.of(
                "customerPayload", "{\"card\":\"4111\"}", "customerName", "alice"),
                List.of(glob("*payload*")));

        assertEquals("[REDACTED]", properties.get("customerPayload"));
        assertEquals("alice", properties.get("customerName"),
                "a pattern applies to the names it matches and nothing else");
    }

    @Test
    void aBearerTokenInTheProgressLogIsRedactedInTheLogAndInThePhases() {
        Job job = job(Map.of());
        when(job.getProgressLog()).thenReturn(new String[] {
                "Phase 1: authenticate",
                "Phase 2: POST https://api.acme.example Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.x.y" });
        when(job.getProgressStepCount()).thenReturn(2);

        JobDtos.Job dto = JobMapper.toDto(job, null, true, admin(), settings(DEFAULT_PATTERNS));

        for (String line : dto.progressLog()) {
            assertFalse(line.contains("eyJhbGciOiJIUzI1NiJ9"), "the token must not survive in the log");
        }
        for (JobDtos.Phase phase : dto.phases()) {
            assertFalse(phase.message().contains("eyJhbGciOiJIUzI1NiJ9"),
                    "the phase rows carry the same text, so they must be redacted too");
            assertFalse(phase.detail().contains("eyJhbGciOiJIUzI1NiJ9"));
        }
    }

    @Test
    void aCredentialShapedNameIsRedactedEvenWithNoConfiguredPatterns() {
        // The built-in allowlist is the floor: an operator who configures patterns adds to it,
        // and an empty pattern list must not switch redaction off.
        Map<String, Object> properties = properties(Map.of("token", "abc", "orderId", "42"), List.of());

        assertEquals("[REDACTED]", properties.get("token"), "the built-in rule still applies");
        assertEquals("42", properties.get("orderId"));
    }

    @Test
    void anOperatorCanAddAPatternForANameTheBuiltInRuleDoesNotCover() {
        Map<String, Object> properties = properties(Map.of("cardNumber", "4111"), List.of(glob("*card*")));

        assertEquals("[REDACTED]", properties.get("cardNumber"));
    }

    @Test
    void theListPathStaysFreeOfProperties() {
        JobDtos.Job dto = JobMapper.toDto(job(Map.of("apiToken", "abc")), null, false, admin(),
                settings(DEFAULT_PATTERNS));

        assertNull(dto.properties(), "the payload stays behind includeDetails");
    }

    @Test
    void platformKeysAreStillDroppedRatherThanRedacted() {
        Map<String, Object> properties = properties(Map.of(
                "event.job.id", "job-1", "slingevent:created", "now", "jcr:path", "/x",
                "rep:user", "alice", "orderId", "42"), DEFAULT_PATTERNS);

        assertEquals(Map.of("orderId", "42"), properties,
                "platform bookkeeping is not payload and does not earn a row");
    }

    // --- the helper itself ----------------------------------------------------------------------

    @Test
    void redactPropertiesReturnsTheInputWhenThereIsNothingToDo() {
        assertNull(JobMapper.redactProperties(null, DEFAULT_PATTERNS));
        assertEquals(Map.of(), JobMapper.redactProperties(Map.of(), DEFAULT_PATTERNS));

        Map<String, Object> plain = new LinkedHashMap<>(Map.of("orderId", "42"));
        assertEquals(plain, JobMapper.redactProperties(plain, null),
                "no configured patterns still leaves the built-in rule in charge");
    }

    @Test
    void redactTextHandlesJsonSnakeCaseCamelCaseAuthSchemesShortBearerAndQuotedValues() {
        assertEquals("{\"password\":\"[redacted]\"}",
                JobMapper.redactText("{\"password\":\"hunter2\"}"));
        assertEquals("{\"password\":\"[redacted]\",\"user\":\"alice\"}",
                JobMapper.redactText("{\"password\":\"foo bar\",\"user\":\"alice\"}"));
        assertEquals("access_token=[redacted] client_secret=[redacted]",
                JobMapper.redactText("access_token=abc123 client_secret=xyz"));
        assertEquals("clientSecret=[redacted]",
                JobMapper.redactText("clientSecret=abc"));
        assertFalse(JobMapper.redactText("Authorization: Basic dXNlcjpwYXNz")
                .contains("dXNlcjpwYXNz"));
        assertFalse(JobMapper.redactText("Authorization: Bearer abc").contains("abc"));
        assertFalse(JobMapper.redactText("Bearer abc").contains("abc"));
        assertEquals("password=\"[redacted]\"",
                JobMapper.redactText("password=\"foo bar\""));
        assertEquals("passphrase=[redacted]",
                JobMapper.redactText("passphrase=hello"));
        assertFalse(JobMapper.redactText("signingKey=secret-value").contains("secret-value"));
        assertEquals("author=alice", JobMapper.redactText("author=alice"));
    }

    @Test
    void inlineCredentialsInPropertyValuesAreScrubbed() {
        Map<String, Object> properties = properties(Map.of(
                "note", "call with password=hunter2", "token", "abc", "orderId", "42"),
                DEFAULT_PATTERNS);

        assertFalse(String.valueOf(properties.get("note")).contains("hunter2"));
        assertTrue(String.valueOf(properties.get("note")).contains("[redacted]"));
        assertEquals("[REDACTED]", properties.get("token"));
        assertEquals("42", properties.get("orderId"));
    }

    @Test
    void passphraseAndCamelCaseKeySuffixesAreSensitiveNames() {
        Map<String, Object> properties = properties(Map.of(
                "passphrase", "a", "dbPassphrase", "b", "signingKey", "c",
                "monkey", "keep", "author", "alice"), List.of());

        assertEquals("[REDACTED]", properties.get("passphrase"));
        assertEquals("[REDACTED]", properties.get("dbPassphrase"));
        assertEquals("[REDACTED]", properties.get("signingKey"));
        assertEquals("keep", properties.get("monkey"));
        assertEquals("alice", properties.get("author"));
    }

    @Test
    void theToDtoOverloadsCarryTheSameCapabilities() {
        Job job = job(Map.of("orderId", "42"));
        JobDtos.QueueState queueState = new JobDtos.QueueState("queue", false,
                List.of("com/acme/import"), 0, 1, false, null, null, 1, 0, 0, "running");
        JobDtos.Job plain = JobMapper.toDto(job, null, false, admin(), settings(List.of()));
        JobDtos.Job withQueue = JobMapper.toDto(job, null, false, admin(), settings(List.of()),
                queueState);
        JobDtos.Job withSuspension = JobMapper.toDto(job, null, false, admin(), settings(List.of()),
                queueState, true);

        assertEquals("job-1", plain.id());
        assertEquals("job-1", withQueue.id());
        assertEquals("job-1", withSuspension.id());
    }

    @Test
    void toDtoWithDetailsAcceptsNullDetailsAndNullAnnotations() {
        Job job = job(Map.of("orderId", "42"));
        assertTrue(JobMapper.toDtoWithDetails(job, null, false, admin(), settings(List.of()), null)
                .id().equals("job-1"));
        JobMapper.Details details = new JobMapper.Details(null, false, null, null);
        assertTrue(JobMapper.toDtoWithDetails(job, null, false, admin(), settings(List.of()), details)
                .id().equals("job-1"));
    }

    @Test
    void thePropertyMapCapsAtTwoHundredEntries() {
        Job job = job(Map.of("path", "/x"));
        java.util.LinkedHashSet<String> names = new java.util.LinkedHashSet<>();
        for (int index = 0; index < 205; index++) {
            names.add(String.format("p%03d", index));
        }
        when(job.getPropertyNames()).thenReturn(names);
        when(job.getProperty(org.mockito.ArgumentMatchers.anyString())).thenReturn("value");

        JobDtos.Job dto = JobMapper.toDto(job, null, true, admin(), settings(List.of()));

        assertEquals(200, dto.properties().size());
    }

    @Test
    void aNullNameIsNotSensitiveAndItsValueIsStillScrubbed() {
        Map<String, Object> source = new LinkedHashMap<>();
        source.put(null, "password=hunter2");
        source.put("plain", null);

        Map<String, Object> redacted = JobMapper.redactProperties(source, null);

        assertFalse(String.valueOf(redacted.get(null)).contains("hunter2"));
        assertTrue(redacted.containsKey("plain"));
        assertNull(redacted.get("plain"));
    }

    @Test
    void everySensitiveKeywordFamilyIsRecognised() {
        Map<String, Object> properties = properties(Map.ofEntries(
                Map.entry("authToken", "a"), Map.entry("author", "b"),
                Map.entry("authorEmail", "c"), Map.entry("dbPass", "d"),
                Map.entry("key", "e"), Map.entry("signing_key", "f"),
                Map.entry("signing-key", "g"), Map.entry("key_name", "h"),
                Map.entry("clientKey", "i"), Map.entry("dsn", "j"),
                Map.entry("connectionString", "k"), Map.entry("passcode", "l"),
                Map.entry("cookie", "m"), Map.entry("sessionId", "n"),
                Map.entry("private_key", "o"), Map.entry("privatekey", "p"),
                Map.entry("credentialRef", "q"), Map.entry("api-key", "r"),
                Map.entry("pwd", "s"), Map.entry("monkey", "keep")), List.of());

        for (String name : List.of("authToken", "dbPass", "key", "signing_key", "signing-key",
                "key_name", "clientKey", "dsn", "connectionString", "passcode", "cookie",
                "sessionId", "private_key", "privatekey", "credentialRef", "api-key", "pwd")) {
            assertEquals("[REDACTED]", properties.get(name), name + " must be redacted");
        }
        assertEquals("b", properties.get("author"));
        assertEquals("c", properties.get("authorEmail"));
        assertEquals("keep", properties.get("monkey"));
    }

    @Test
    void quotedAndAlreadyRedactedValuesAreNotDoubleReplaced() {
        assertEquals("password=[redacted]", JobMapper.redactText("password=[redacted]"));
        assertEquals("{\"password\":\"[redacted]\"}",
                JobMapper.redactText("{\"password\":\"[redacted]\"}"));
        assertEquals("password='[redacted]'", JobMapper.redactText("password='hunter2'"));
        assertEquals("password='[redacted]'", JobMapper.redactText("password='[redacted]'"));
        assertEquals("password=[redacted]", JobMapper.redactText("password=hunter2"));
    }

    @Test
    void redactPropertiesKeepsEveryNameAndOnlyReplacesValues() {
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("apiKey", "abc");
        source.put("orderId", 42);
        source.put("payload", Map.of("nested", "value"));

        Map<String, Object> redacted = JobMapper.redactProperties(source,
                List.of(glob("*payload*")));

        assertEquals(List.of("apiKey", "orderId", "payload"), List.copyOf(redacted.keySet()));
        assertEquals("[REDACTED]", redacted.get("apiKey"));
        assertEquals("[REDACTED]", redacted.get("payload"));
        assertEquals(42, redacted.get("orderId"), "a non-string value is left as it is");
        assertFalse(redacted.containsKey("nope"));
        assertTrue(source.containsKey("payload"), "the input map is not mutated");
    }
}
