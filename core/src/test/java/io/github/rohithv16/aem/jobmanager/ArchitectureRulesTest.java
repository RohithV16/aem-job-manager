package io.github.rohithv16.aem.jobmanager;

import io.github.rohithv16.aem.jobmanager.api.support.JobActionPolicy;
import io.github.rohithv16.aem.jobmanager.util.JobMapper;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Architecture rules, checked against the SOURCE.
 *
 * <p>An earlier version of this test used ArchUnit's class-file importer. It was correct and took
 * three to six minutes, because the importer resolves the whole classpath to answer a question that
 * four text scans answer in milliseconds — and a gate that slow is a gate people skip. These rules
 * only read the files the bundle is built from, so a failure names the file and the line instead of
 * a generated class name.</p>
 *
 * <p>What this cannot see: a fully qualified reference written inline instead of imported, a
 * dependency reached through reflection, or generated source. Those are acceptable blind spots here
 * because all four rules are about annotations and imports that Sling reads as literal strings.</p>
 */
class ArchitectureRulesTest {

    private static final Path SOURCE = Paths.get("src", "main", "java");

    private static final String ROOT = "io/github/rohithv16/aem/jobmanager";
    private static final String PACKAGE_ROOT = "io.github.rohithv16.aem.jobmanager.";

    /** Layers whose dependencies are frozen. Packages outside this set (model, spi, ...) are free. */
    private static final Set<String> LAYERS =
            Set.of("api", "audit", "config", "security", "service", "util");

    /**
     * The layer dependencies this tree already has. Adding an edge between two layers fails with
     * the pair and the file that introduced it; removing one leaves a stale entry, reported so the
     * budget shrinks rather than silently widening.
     *
     * <p>{@code util -> api} (JobMapper reads JobActionPolicy.Decision) is the one worth breaking:
     * moving that value type into {@code model} would drop {@code util -> api} and
     * {@code service -> util} from the cycle set.</p>
     */
    private static final Set<String> ALLOWED_LAYER_DEPENDENCIES = Set.of(
            "api->audit", "api->config", "api->security", "api->service", "api->util",
            "audit->config", "audit->service", "audit->util",
            "security->config",
            "service->api", "service->audit", "service->config", "service->security", "service->util",
            "util->api", "util->config", "util->service");

    /** No endpoint may be bound to a path: /bin servlets are deprecated and unversioned. */
    @Test
    void no_path_bound_servlets() {
        List<String> offences = new ArrayList<>();
        for (SourceFile file : sourceFiles()) {
            // A path binding is a property the container reads, or the annotation that emits it.
            // Mentioning the phrase in a comment is how the codebase documents the rule, not a
            // violation - a text scan that cannot tell the two apart would fail on its own advice.
            boolean annotated = file.text().contains("SlingServletPaths");
            boolean property = file.propertyBindings.contains("sling.servlet.paths");
            if (annotated || property) {
                offences.add(file.relative() + " — binds a servlet to a path; use a resource type");
            }
        }
        assertTrue(offences.isEmpty(),
                "Path-bound servlets are not allowed:\n  " + String.join("\n  ", offences));
    }

    /** Every concrete servlet must declare the resource type it answers for. */
    @Test
    void servlets_have_a_resource_type() {
        List<String> offences = new ArrayList<>();
        for (SourceFile file : sourceFiles()) {
            boolean servlet = file.text().contains("implements Servlet")
                    || file.text().contains("extends SlingSafeMethodsServlet")
                    || file.text().contains("extends SlingAllMethodsServlet");
            if (!servlet || file.text().contains("abstract class")) {
                continue;
            }
            boolean declared = file.text().contains("sling.servlet.resourceTypes")
                    || file.text().contains("SlingServletResourceTypes");
            if (!declared) {
                offences.add(file.relative() + " — a servlet with no sling.servlet.resourceTypes");
            }
        }
        assertTrue(offences.isEmpty(),
                "Servlets must declare a resource type:\n  " + String.join("\n  ", offences));
    }

    /**
     * One `sling.servlet.methods` entry per verb.
     *
     * <p>Sling reads the property as a {@code String[]} and never splits a value. A comma-joined
     * {@code "sling.servlet.methods=POST,DELETE"} is one verb literally named {@code POST,DELETE},
     * so the servlet is registered for neither and every request falls through to Sling's default
     * servlet. That is how the elevation endpoint shipped unreachable while its tests passed — the
     * test resolver split on commas.</p>
     */
    @Test
    void servlet_methods_are_one_property_per_verb() {
        Pattern pattern = Pattern.compile("\"sling\\.servlet\\.methods=([^\"]*)\"");
        List<String> offences = new ArrayList<>();
        for (SourceFile file : sourceFiles()) {
            Matcher matcher = pattern.matcher(file.text());
            while (matcher.find()) {
                if (matcher.group(1).contains(",")) {
                    offences.add(file.relative() + " — " + matcher.group(0)
                            + " is one string; Sling matches neither verb");
                }
            }
        }
        assertTrue(offences.isEmpty(),
                "Declare sling.servlet.methods once per verb:\n  " + String.join("\n  ", offences));
    }

    /** Repository access stays in the tiers that own a resolver; shape code stays resolver-free. */
    @Test
    void repository_access_stays_in_the_service_tier() {
        List<String> offences = new ArrayList<>();
        for (SourceFile file : sourceFiles()) {
            String layer = layer(file.relative());
            if (!"model".equals(layer) && !"config".equals(layer) && !"util".equals(layer)) {
                continue;
            }
            if (file.text().contains("ResourceResolver")) {
                offences.add(file.relative() + " — " + layer + " must not touch a ResourceResolver");
            }
        }
        assertTrue(offences.isEmpty(),
                "Resolver access leaked out of the service tier:\n  " + String.join("\n  ", offences));
    }

    /** The layer dependency allowlist, read from the imports the compiler will honour. */
    @Test
    void no_new_layer_dependency() {
        Map<String, String> evidence = new LinkedHashMap<>();
        Set<String> actual = new TreeSet<>();
        for (SourceFile file : sourceFiles()) {
            String from = layer(file.relative());
            if (from == null) {
                continue;
            }
            for (String imported : file.imports()) {
                if (!imported.startsWith(PACKAGE_ROOT)) {
                    continue;
                }
                String to = imported.substring(PACKAGE_ROOT.length()).split("\\.")[0];
                if (LAYERS.contains(to) && !to.equals(from)) {
                    actual.add(from + "->" + to);
                    evidence.putIfAbsent(from + "->" + to, file.relative());
                }
            }
        }
        Set<String> added = new TreeSet<>(actual);
        added.removeAll(ALLOWED_LAYER_DEPENDENCIES);
        List<String> detail = new ArrayList<>();
        for (String pair : added) {
            detail.add(pair + " (first seen in " + evidence.get(pair) + ")");
        }
        assertTrue(added.isEmpty(), "A new dependency between layers was added: "
                + String.join(", ", detail)
                + "\nEither move the class or add the pair to ALLOWED_LAYER_DEPENDENCIES with a"
                + " reason — the layer order is what makes 'api calls service' a rule, not luck.");

        Set<String> stale = new TreeSet<>(ALLOWED_LAYER_DEPENDENCIES);
        stale.removeAll(actual);
        assertTrue(stale.isEmpty(), "These layer dependencies no longer exist and should be removed"
                + " from the allowlist so the budget shrinks: " + stale);
    }

    private static String layer(String relative) {
        String prefix = ROOT + "/";
        if (!relative.startsWith(prefix)) {
            return null;
        }
        String rest = relative.substring(prefix.length());
        int slash = rest.indexOf('/');
        if (slash < 0) {
            return null;
        }
        String first = rest.substring(0, slash);
        return LAYERS.contains(first) ? first : null;
    }

    private record SourceFile(Path path, String relative, String text, List<String> imports,
                              Set<String> propertyBindings) {
    }

    /** {@code key=value} entries inside an OSGi {@code property = { ... }} array. */
    private static Set<String> bindings(String text) {
        Set<String> keys = new TreeSet<>();
        Matcher matcher = BINDING.matcher(text);
        while (matcher.find()) {
            keys.add(matcher.group(1));
        }
        return keys;
    }

    private static final Pattern BINDING =
            Pattern.compile("\"([A-Za-z0-9_.-]+)=[^\"]*\"");

    private static final Pattern IMPORT =
            Pattern.compile("(?m)^\\s*import\\s+(?:static\\s+)?([\\w.]+)");

    private static List<SourceFile> sourceFiles() {
        List<SourceFile> files = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(SOURCE)) {
            List<Path> paths = walk.filter(Files::isRegularFile)
                    .filter(candidate -> candidate.toString().endsWith(".java"))
                    .toList();
            for (Path path : paths) {
                String text = Files.readString(path, StandardCharsets.UTF_8);
                List<String> imports = new ArrayList<>();
                Matcher matcher = IMPORT.matcher(text);
                while (matcher.find()) {
                    imports.add(matcher.group(1));
                }
                files.add(new SourceFile(path,
                        SOURCE.relativize(path).toString().replace('\\', '/'), text, imports,
                        bindings(text)));
            }
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
        assertTrue(!files.isEmpty(), "No Java sources found under " + SOURCE.toAbsolutePath()
                + " — the rules would pass vacuously; check the working directory");
        return files;
    }
}
