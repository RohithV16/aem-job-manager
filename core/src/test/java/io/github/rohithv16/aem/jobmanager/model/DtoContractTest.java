package io.github.rohithv16.aem.jobmanager.model;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * F8.3: the DTO ↔ TypeScript contract.
 *
 * <p>{@code contract/dto-contract.json} (on this module's test classpath) is the one checked-in
 * fixture both sides read. This test reflects the Java records and fails when a component is
 * added, removed or renamed without the fixture changing - so a field rename breaks the Java
 * build <em>before</em> the SPA build. The Vitest side
 * ({@code ui.frontend/src/test/dtoContract.test.ts}) parses {@code types.ts} against the same
 * fixture, so a rename on the TypeScript side fails too.</p>
 *
 * <p>Every public record in {@link JobDtos} must be mapped or explicitly excluded with a reason.
 * Silent coverage holes are therefore impossible: adding a record fails this test until it is
 * classified.</p>
 */
class DtoContractTest {

    private static final String FIXTURE_RESOURCE = "/contract/dto-contract.json";

    @Test
    void everyDtoFieldExistsInTheCheckedInContract() throws Exception {
        JsonNode fixture = fixture();
        for (JsonNode entry : fixture.get("dtos")) {
            String dto = entry.get("dto").asText();
            Class<?> type = recordClass(dto);
            List<String> actual = Arrays.stream(type.getRecordComponents())
                    .map(component -> component.getName())
                    .toList();
            List<String> expected = textList(entry.get("fields"));
            assertEquals(expected, actual, "DTO " + dto + " changed but dto-contract.json "
                    + "did not; rename it in both or update the fixture deliberately");
        }
    }

    @Test
    void everyPublicRecordIsClassified() throws Exception {
        JsonNode fixture = fixture();
        Set<String> classified = new LinkedHashSet<>();
        fixture.get("dtos").forEach(entry -> classified.add(entry.get("dto").asText()));
        fixture.get("excluded").forEach(entry -> classified.add(entry.get("dto").asText()));

        for (Class<?> nested : JobDtos.class.getDeclaredClasses()) {
            if (!nested.isRecord() || !java.lang.reflect.Modifier.isPublic(nested.getModifiers())) {
                continue;
            }
            assertTrue(classified.contains(nested.getSimpleName()),
                    nested.getSimpleName() + " is a public DTO record but is neither mapped nor "
                            + "excluded in dto-contract.json");
        }
    }

    @Test
    void exporterComposedFieldsAreRecordedInTheContract() throws Exception {
        JsonNode fixture = fixture();
        assertTrue(tsExtras(fixture, "Health").contains("monitor"),
                "HealthModel emits monitor; the contract/TS must record it");
        assertTrue(tsExtras(fixture, "ScheduledPage").contains("capabilities"),
                "ScheduledModel emits capabilities; the contract/TS must record it");
    }

    @Test
    void theFixtureNamesTheJavaSourceItDescribes() throws Exception {
        JsonNode fixture = fixture();
        assertEquals("core/src/main/java/io/github/rohithv16/aem/jobmanager/model/JobDtos.java",
                fixture.get("generatedFrom").asText());
        assertNotNull(fixture.get("measuredOn"));
    }

    private static JsonNode fixture() throws IOException {
        try (InputStream in = DtoContractTest.class.getResourceAsStream(FIXTURE_RESOURCE)) {
            assertNotNull(in, "missing test resource " + FIXTURE_RESOURCE);
            return new ObjectMapper().readTree(in);
        }
    }

    private static Class<?> recordClass(String simpleName) throws ClassNotFoundException {
        Class<?> type = Class.forName(JobDtos.class.getName() + "$" + simpleName);
        assertTrue(type.isRecord(), simpleName + " is not a record");
        return type;
    }

    private static Set<String> tsExtras(JsonNode fixture, String dto) {
        for (JsonNode entry : fixture.get("dtos")) {
            if (dto.equals(entry.get("dto").asText())) {
                Set<String> values = new LinkedHashSet<>();
                if (entry.has("tsExtras")) {
                    entry.get("tsExtras").forEach(node -> values.add(node.asText()));
                }
                return values;
            }
        }
        throw new AssertionError("No contract entry for " + dto);
    }

    private static List<String> textList(JsonNode array) {
        List<String> values = new ArrayList<>();
        array.forEach(node -> values.add(node.asText()));
        return values;
    }
}
