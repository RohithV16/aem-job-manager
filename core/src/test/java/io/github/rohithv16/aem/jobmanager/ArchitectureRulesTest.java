package io.github.rohithv16.aem.jobmanager;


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
 * six text scans answer in milliseconds — and a gate that slow is a gate people skip. These rules
 * only read the files the bundle is built from, so a failure names the file and the line instead of
 * a generated class name.</p>
 *
 * <p>What this cannot see: a fully qualified reference written inline instead of imported, a
 * dependency reached through reflection, or generated source. Those are acceptable blind spots here
 * because all six rules are about annotations, literals and imports that Sling reads directly.</p>
 */
class ArchitectureRulesTest {

    private static final Path SOURCE = Paths.get("src", "main", "java");

    private static final String ROOT = "io/github/rohithv16/aem/jobmanager";
    private static final String PACKAGE_ROOT = "io.github.rohithv16.aem.jobmanager.";

    /** Layers whose dependencies are frozen. Packages outside this set (model, relay, ...) are free. */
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
     *
     * <p>{@code audit -> security} is the nightly {@code AuditRetentionJobExecutor} orchestrating
     * {@code ElevationService.lapsed()} / {@code clearLapsed} beside the audit and request retention sweeps. The
     * task owns the schedule and the audit rows; it does not write elevation records directly.</p>
     */
    private static final Set<String> ALLOWED_LAYER_DEPENDENCIES = Set.of(
            "api->audit", "api->config", "api->security", "api->service", "api->util",
            "audit->config", "audit->security", "audit->service", "audit->util",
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

    /** Raw registration properties are replaced by Apache Sling's R6 annotations. */
    private static final Set<String> RAW_REGISTRATION_PROPERTIES = Set.of(
            "sling.servlet.resourceTypes", "sling.servlet.resourceSuperType",
            "sling.servlet.methods", "sling.servlet.extensions", "sling.servlet.selectors",
            "sling.filter.scope", "sling.filter.pattern", "sling.filter.resource_pattern",
            "sling.filter.request_pattern", "sling.filter.suffix_pattern",
            "sling.filter.resourceTypes", "sling.filter.methods",
            "sling.filter.extensions", "sling.filter.selectors");

    /** Every concrete servlet/filter uses the Sling R6 annotations and declares its binding. */
    @Test
    void servlets_have_a_resource_type() {
        List<String> offences = new ArrayList<>();
        for (SourceFile file : sourceFiles()) {
            for (String key : file.propertyBindings) {
                if (RAW_REGISTRATION_PROPERTIES.contains(key)) {
                    offences.add(file.relative() + " — uses raw " + key
                            + " property; use @SlingServletResourceTypes/@SlingServletFilter");
                }
            }
            boolean servlet = file.text().contains("implements Servlet")
                    || file.text().contains("extends SlingSafeMethodsServlet")
                    || file.text().contains("extends SlingAllMethodsServlet")
                    || file.text().contains("extends ApiServlet");
            if (servlet && !file.text().contains("abstract class")
                    && !file.text().contains("@SlingServletResourceTypes")) {
                offences.add(file.relative() + " — a servlet with no @SlingServletResourceTypes");
            }
            if (file.text().contains("implements Filter")
                    && !file.text().contains("@SlingServletFilter")) {
                offences.add(file.relative() + " — a filter with no @SlingServletFilter");
            }
        }
        assertTrue(offences.isEmpty(),
                "Servlets and filters must use Sling R6 annotations:\n  "
                        + String.join("\n  ", offences));
    }

    /**
     * One `methods` array entry per verb in `@SlingServletResourceTypes`.
     *
     * <p>Sling reads the generated property as a {@code String[]} and never splits a value. A
     * comma-joined method string is one verb literally named {@code POST,DELETE}, so the servlet is
     * registered for neither and every request falls through to Sling's default servlet. That is
     * how the elevation endpoint shipped unreachable while its tests passed — the test resolver
     * split on commas.</p>
     */
    @Test
    void servlet_methods_are_one_array_entry_per_verb() {
        Pattern annotation = Pattern.compile("@SlingServletResourceTypes\\s*\\(([^)]*)\\)");
        Pattern methods = Pattern.compile("methods\\s*=\\s*(\\{[^}]*\\}|\"[^\"]*\")");
        Pattern literal = Pattern.compile("\"([^\"]*)\"");
        List<String> offences = new ArrayList<>();
        for (SourceFile file : sourceFiles()) {
            Matcher annotationMatcher = annotation.matcher(file.text());
            while (annotationMatcher.find()) {
                Matcher methodsMatcher = methods.matcher(annotationMatcher.group(1));
                while (methodsMatcher.find()) {
                    Matcher literalMatcher = literal.matcher(methodsMatcher.group(1));
                    while (literalMatcher.find()) {
                        String value = literalMatcher.group(1);
                        if (value.contains(",")) {
                            offences.add(file.relative() + " — methods entry \"" + value
                                    + "\" is one string; Sling matches neither verb");
                        }
                    }
                }
            }
        }
        assertTrue(offences.isEmpty(),
                "Declare each method as its own array entry:\n  " + String.join("\n  ", offences));
    }

    /**
     * Sling job topics become OSGi EventAdmin topics, which are slash-separated segments whose
     * names allow letters, digits, underscores and hyphens. A dotted topic is rejected at runtime.
     */
    @Test
    void job_topics_are_legal_event_topics() {
        Pattern jobTopic = Pattern.compile("\\bJOB_TOPIC\\s*=\\s*\"([^\"]*)\"");
        Pattern legal = Pattern.compile("[A-Za-z0-9_-]+(?:/[A-Za-z0-9_-]+)*");
        List<String> offences = new ArrayList<>();
        for (SourceFile file : sourceFiles()) {
            Matcher matcher = jobTopic.matcher(file.text());
            while (matcher.find()) {
                String topic = matcher.group(1);
                if (!legal.matcher(topic).matches()) {
                    offences.add(file.relative() + " — illegal job topic \"" + topic
                            + "\"; use slash-separated OSGi EventAdmin segments");
                }
            }
        }
        assertTrue(offences.isEmpty(),
                "Job topics must be legal OSGi EventAdmin topics:\n  "
                        + String.join("\n  ", offences));
    }

    /** Repository access stays in the tiers that own a resolver; shape code stays resolver-free. */
    @Test
    void repository_access_stays_in_the_service_tier() {
        List<String> offences = new ArrayList<>();
        for (SourceFile file : sourceFiles()) {
            // model is outside LAYERS (its dependencies are free), so read the package segment
            // directly instead of going through layer(), which would skip every model file.
            String layer = topLevelPackage(file.relative());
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

    private static String topLevelPackage(String relative) {
        String prefix = ROOT + "/";
        if (!relative.startsWith(prefix)) {
            return null;
        }
        String rest = relative.substring(prefix.length());
        int slash = rest.indexOf('/');
        if (slash < 0) {
            return null;
        }
        return rest.substring(0, slash);
    }

    private static String layer(String relative) {
        String first = topLevelPackage(relative);
        return first != null && LAYERS.contains(first) ? first : null;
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
