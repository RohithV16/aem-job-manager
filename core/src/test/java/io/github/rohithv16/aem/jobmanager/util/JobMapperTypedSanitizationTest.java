package io.github.rohithv16.aem.jobmanager.util;

import io.github.rohithv16.aem.jobmanager.util.Json;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link JobMapper#sanitizeTyped} keeps primitive types, dates and arrays across the JSON
 * round-trip while applying the same redaction rules as the plain sanitiser.
 */
class JobMapperTypedSanitizationTest {

    private static Pattern glob(String value) {
        return Pattern.compile(value.replace("*", ".*"), Pattern.CASE_INSENSITIVE);
    }

    @Test
    void nullSourceYieldsEmptyResult() {
        JobMapper.TypedSanitized sanitized = JobMapper.sanitizeTyped(null, 1024, List.of());

        assertTrue(sanitized.properties().isEmpty());
        assertTrue(sanitized.types().isEmpty());
        assertFalse(sanitized.omitted());
    }

    @Test
    void platformKeysAndNullValuesAreSkipped() {
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("event.job.id", "job-1");
        source.put("sling:resourceType", "x");
        source.put("jcr:path", "/x");
        source.put("rep:user", "alice");
        source.put("nullable", null);
        source.put("orderId", "42");

        JobMapper.TypedSanitized sanitized = JobMapper.sanitizeTyped(source, 1024, List.of());

        assertEquals(Map.of("orderId", "42"), sanitized.properties());
        assertTrue(sanitized.types().isEmpty());
    }

    @Test
    void primitivesKeepTheirTypes() {
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("anInt", 42);
        source.put("aLong", 42L);
        source.put("aDouble", 1.5d);
        source.put("aBoolean", true);
        source.put("aChar", 'x');

        JobMapper.TypedSanitized sanitized = JobMapper.sanitizeTyped(source, 1024, List.of());

        assertEquals(42, sanitized.properties().get("anInt"));
        assertEquals("number:java.lang.Integer", sanitized.types().get("anInt"));
        assertEquals(42L, sanitized.properties().get("aLong"));
        assertEquals("number:java.lang.Long", sanitized.types().get("aLong"));
        assertEquals(1.5d, sanitized.properties().get("aDouble"));
        assertEquals("x", sanitized.properties().get("aChar"));
        assertNull(sanitized.types().get("aChar"));
        assertEquals(true, sanitized.properties().get("aBoolean"));
        assertNull(sanitized.types().get("aBoolean"));
    }

    @Test
    void datesAndCalendarsAreStoredAsIsoStringsWithTheirTags() {
        Instant instant = Instant.parse("2026-01-02T03:04:05Z");
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("created", Date.from(instant));
        Calendar calendar = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
        calendar.setTime(Date.from(instant));
        source.put("scheduled", calendar);

        JobMapper.TypedSanitized sanitized = JobMapper.sanitizeTyped(source, 1024, List.of());

        assertEquals("2026-01-02T03:04:05.000Z", sanitized.properties().get("created"));
        assertEquals("date", sanitized.types().get("created"));
        assertEquals("2026-01-02T03:04:05.000Z", sanitized.properties().get("scheduled"));
        assertEquals("calendar", sanitized.types().get("scheduled"));
    }

    @Test
    void arraysAndCollectionsKeepItemsAndTypeTags() {
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("strings", new String[] {"safe", "password=hunter2", null});
        source.put("chars", new Character[] {'a', 'b'});
        source.put("ints", new int[] {1, 2});
        source.put("list", Arrays.asList(null, "token=abc", 'c', 7));

        JobMapper.TypedSanitized sanitized = JobMapper.sanitizeTyped(source, 4096, List.of());

        List<?> strings = (List<?>) sanitized.properties().get("strings");
        assertEquals(3, strings.size());
        assertEquals("safe", strings.get(0));
        assertFalse(String.valueOf(strings.get(1)).contains("hunter2"));
        assertNull(strings.get(2));
        assertEquals("array:java.lang.String", sanitized.types().get("strings"));

        assertEquals(List.of("a", "b"), sanitized.properties().get("chars"));
        assertEquals("array:java.lang.Character", sanitized.types().get("chars"));
        assertEquals(List.of(1, 2), sanitized.properties().get("ints"));
        assertEquals("array:int", sanitized.types().get("ints"));

        List<?> list = (List<?>) sanitized.properties().get("list");
        assertNull(list.get(0));
        assertFalse(String.valueOf(list.get(1)).contains("abc"));
        assertEquals("c", list.get(2));
        assertEquals(7, list.get(3));
        assertEquals("list", sanitized.types().get("list"));
    }

    @Test
    void nestedNonStringLeavesAndKeysAreScrubbedBeforeSerialization() throws Exception {
        Object custom = new Object() {
            @Override
            public String toString() {
                return "token=topsecret";
            }
        };
        Number customNumber = new Number() {
            @Override
            public int intValue() {
                return 0;
            }

            @Override
            public long longValue() {
                return 0L;
            }

            @Override
            public float floatValue() {
                return 0F;
            }

            @Override
            public double doubleValue() {
                return 0D;
            }

            @Override
            public String toString() {
                return "password=numsecret";
            }
        };
        Map<Object, Object> weird = new LinkedHashMap<>();
        weird.put(new StringBuilder("password=keysecret"), "value");
        Map<Object, Object> bareKey = new LinkedHashMap<>();
        bareKey.put(new StringBuilder("password"), "barekeysecret");
        Map<Object, Object> collision = new LinkedHashMap<>();
        collision.put("password", "duplicate-secret");
        collision.put(new StringBuilder("password"), "other-secret");
        Map<String, Object> stringKeys = new LinkedHashMap<>();
        stringKeys.put("password=string-key-secret", "v");
        stringKeys.put("Bearer bearer-key-secret", "v");
        Map<String, Object> nested = new LinkedHashMap<>();
        nested.put("builder", new StringBuilder("password=hunter2"));
        nested.put("custom", custom);
        nested.put("customNumber", customNumber);
        nested.put("weird", weird);
        nested.put("bareKey", bareKey);
        nested.put("collision", collision);
        nested.put("stringKeys", stringKeys);
        nested.put("items", List.of(new StringBuilder("password=hunter2"), custom,
                new Object[] {new StringBuilder("token=topsecret")}));
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("payload", nested);

        JobMapper.TypedSanitized sanitized = JobMapper.sanitizeTyped(source, 32_768, List.of());
        String json = Json.MAPPER.writeValueAsString(sanitized.properties());

        assertFalse(json.contains("hunter2"));
        assertFalse(json.contains("topsecret"));
        assertFalse(json.contains("numsecret"));
        assertFalse(json.contains("keysecret"));
        assertFalse(json.contains("barekeysecret"));
        assertFalse(json.contains("duplicate-secret"));
        assertFalse(json.contains("other-secret"));
        assertFalse(json.contains("string-key-secret"));
        assertFalse(json.contains("bearer-key-secret"));
        assertTrue(json.contains("password=[redacted]"));
        assertTrue(json.contains("token=[redacted]"));
        assertTrue(json.contains("Bearer [redacted]"));
    }

    @Test
    void nestedMapsCollectionsAndArraysAreScrubbed() {
        Map<String, Object> nested = new LinkedHashMap<>();
        nested.put("password", "hunter2");
        nested.put("note", "password=hunter2");
        nested.put("inner", Map.of("token", "abc"));
        nested.put("items", List.of("safe", Map.of("secret", "s")));
        nested.put("array", new String[] {"a", "secret=1"});
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("payload", nested);

        JobMapper.TypedSanitized sanitized = JobMapper.sanitizeTyped(source, 4096, List.of());

        @SuppressWarnings("unchecked")
        Map<String, Object> scrubbed = (Map<String, Object>) sanitized.properties().get("payload");
        assertEquals(JobMapper.REDACTED, scrubbed.get("password"));
        assertFalse(String.valueOf(scrubbed.get("note")).contains("hunter2"));
        assertEquals(JobMapper.REDACTED, ((Map<?, ?>) scrubbed.get("inner")).get("token"));
        List<?> items = (List<?>) scrubbed.get("items");
        assertEquals("safe", items.get(0));
        assertEquals(JobMapper.REDACTED, ((Map<?, ?>) items.get(1)).get("secret"));
        assertEquals(List.of("a", "secret=[redacted]"), ((List<?>) scrubbed.get("array")).stream()
                .map(String::valueOf).toList());
        assertNull(sanitized.types().get("payload"));
    }

    @Test
    void sensitiveNamesAndCustomPatternsAreRedacted() {
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("apiToken", "abc");
        source.put("customField", "value");
        source.put("author", "alice");
        source.put("ordinary", "keep");

        JobMapper.TypedSanitized sanitized = JobMapper.sanitizeTyped(source, 1024,
                Arrays.asList(null, glob("*custom*")));

        assertEquals(JobMapper.REDACTED, sanitized.properties().get("apiToken"));
        assertEquals(JobMapper.REDACTED, sanitized.properties().get("customField"));
        assertEquals("alice", sanitized.properties().get("author"));
        assertEquals("keep", sanitized.properties().get("ordinary"));
    }

    @Test
    void longStringsAreTruncatedAndMarkTheResultOmitted() {
        String huge = "x".repeat(4097);
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("payload", huge);

        JobMapper.TypedSanitized sanitized = JobMapper.sanitizeTyped(source, 8192, List.of());

        String stored = (String) sanitized.properties().get("payload");
        assertEquals(4001, stored.length());
        assertTrue(stored.endsWith("…"));
        assertTrue(sanitized.omitted());
    }

    @Test
    void aByteBudgetOverflowDropsEntriesAndMarksOmitted() {
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("first", "value");
        source.put("second", "value");

        JobMapper.TypedSanitized sanitized = JobMapper.sanitizeTyped(source, 17, List.of());

        assertEquals(Map.of("first", "value"), sanitized.properties());
        assertTrue(sanitized.omitted());
    }

    @Test
    void nestedMapAndCollectionValuesCannotBypassTheByteBudget() {
        Map<String, Object> nested = new LinkedHashMap<>();
        for (int index = 0; index < 1000; index++) {
            nested.put("key" + index, "value-" + index);
        }
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("list", List.of("x".repeat(15_000)));
        source.put("nested", nested);
        source.put("small", "ok");

        JobMapper.TypedSanitized sanitized = JobMapper.sanitizeTyped(source, 10_000, List.of());

        assertEquals(Map.of("small", "ok"), sanitized.properties());
        assertTrue(sanitized.omitted(), "oversized nested values must be dropped, not kept whole");
    }

    @Test
    void valuesBeyondThePropertyLimitAreDropped() {
        Map<String, Object> source = new LinkedHashMap<>();
        for (int i = 0; i < 205; i++) {
            source.put(String.format("k%03d", i), "v");
        }

        JobMapper.TypedSanitized sanitized = JobMapper.sanitizeTyped(source, 100_000, List.of());

        assertEquals(200, sanitized.properties().size());
        assertTrue(sanitized.omitted());
    }

    @Test
    void unknownObjectsAreRenderedWithInlineSecretsScrubbed() {
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("object", new Object() {
            @Override
            public String toString() {
                return "token=abc";
            }
        });
        source.put("renderer", new Object() {
            @Override
            public String toString() {
                return "plain";
            }
        });

        JobMapper.TypedSanitized sanitized = JobMapper.sanitizeTyped(source, 1024, List.of());

        assertFalse(String.valueOf(sanitized.properties().get("object")).contains("abc"));
        assertEquals("plain", sanitized.properties().get("renderer"));
    }

    @Test
    void theBudgetCountsUtf8BytesSoMultibyteValuesAreCapped() throws Exception {
        // Each CJK character is 3 UTF-8 bytes; a UTF-16 char budget would allow ~3x overflow.
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("first", "中".repeat(100));
        source.put("second", "中".repeat(100));

        JobMapper.TypedSanitized sanitized = JobMapper.sanitizeTyped(source, 400, List.of());

        assertTrue(sanitized.omitted());
        assertTrue(Json.MAPPER.writeValueAsString(sanitized.properties())
                .getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 400);
}

    @Test
    void aStringOneCharacterOverTheLimitIsMarkedOmitted() {
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("value", "x".repeat(4_000) + "y");

        JobMapper.TypedSanitized sanitized = JobMapper.sanitizeTyped(source, 10_000, List.of());

        assertTrue(sanitized.omitted());
        assertEquals(4_001, ((String) sanitized.properties().get("value")).length());
    }

    @Test
    void topLevelEscapedStringsCountTheirJsonEscapingAgainstTheBudget() throws Exception {
        Map<String, Object> source = new LinkedHashMap<>();
        for (int index = 0; index < 8; index++) {
            source.put("p" + index, "\u0001".repeat(4_000));
        }

        JobMapper.TypedSanitized sanitized = JobMapper.sanitizeTyped(source, 32_768, List.of());

        assertTrue(sanitized.omitted());
        assertTrue(Json.MAPPER.writeValueAsString(sanitized.properties())
                .getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 32_768);
    }

    @Test
    void nonFiniteNumbersUseTheirJsonQuotedSize() throws Exception {
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("a", Double.NaN);
        source.put("b", Double.NaN);

        JobMapper.TypedSanitized sanitized = JobMapper.sanitizeTyped(source, 11, List.of());

        assertTrue(sanitized.omitted());
        assertTrue(Json.MAPPER.writeValueAsString(sanitized.properties())
                .getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 11);
    }

    @Test
    void customObjectsAndCharactersUseEscapedContentSizing() throws Exception {
        Object controlHeavy = new Object() {
            @Override
            public String toString() {
                return "\u0001".repeat(4_000);
            }
        };
        Map<String, Object> source = new LinkedHashMap<>();
        for (int index = 0; index < 8; index++) {
            source.put("p" + index, controlHeavy);
        }

        JobMapper.TypedSanitized sanitized = JobMapper.sanitizeTyped(source, 32_768, List.of());
        assertTrue(sanitized.omitted());
        assertTrue(Json.MAPPER.writeValueAsString(sanitized.properties())
                .getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 32_768);

        Map<String, Object> characters = new LinkedHashMap<>();
        for (int index = 0; index < 20; index++) {
            characters.put("c" + index, '\u0001');
        }
        JobMapper.TypedSanitized charSanitized =
                JobMapper.sanitizeTyped(characters, 100, List.of());
        assertTrue(charSanitized.omitted());
        assertTrue(charSanitized.properties().size() < 20);
    }

    @Test
    void aTruncatedCustomObjectMarksOmitted() {
        Object custom = new Object() {
            @Override
            public String toString() {
                return "x".repeat(5_000);
            }
        };
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("value", custom);

        JobMapper.TypedSanitized sanitized = JobMapper.sanitizeTyped(source, 10_000, List.of());

        assertTrue(sanitized.omitted());
        assertEquals(4_001, ((String) sanitized.properties().get("value")).length());
    }

    @Test
    void theBudgetCountsJsonEscapingSoQuotedStringsCannotBypassIt() throws Exception {
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("items", List.of("\"".repeat(4000), "\"".repeat(4000)));

        JobMapper.TypedSanitized sanitized = JobMapper.sanitizeTyped(source, 10_000, List.of());

        assertTrue(sanitized.omitted());
        assertTrue(Json.MAPPER.writeValueAsString(sanitized.properties())
                .getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 10_000);
    }

    @Test
    void aHugeArrayIsCappedBeforeAllocationAndMarkedOmitted() {
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("bytes", new byte[1_000_000]);
        source.put("small", "ok");

        JobMapper.TypedSanitized sanitized = JobMapper.sanitizeTyped(source, 20_000, List.of());

        assertTrue(sanitized.omitted(), "an oversized array must be omitted, not materialised");
        assertEquals("ok", sanitized.properties().get("small"));
        Object stored = sanitized.properties().get("bytes");
        assertTrue(stored == null || ((List<?>) stored).size() <= 1024,
                "array length is capped before boxing");
    }
}
