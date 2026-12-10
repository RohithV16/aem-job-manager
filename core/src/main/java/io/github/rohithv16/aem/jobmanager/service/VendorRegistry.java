package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.util.TopicLabels;
import org.osgi.service.cm.Configuration;
import org.osgi.service.cm.ConfigurationAdmin;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Reads vendor/OAG factory configurations and performs cached, read-only health checks.
 *
 * <p>Secrets are resolved from environment variables at call time and are never logged or
 * returned. A configuration change is picked up within {@value #CONFIG_TTL_MS} ms.</p>
 */
@Component(service = VendorRegistry.class, immediate = true)
public class VendorRegistry {

    private static final Logger LOG = LoggerFactory.getLogger(VendorRegistry.class);
    private static final String FACTORY_PID = "io.github.rohithv16.aem.jobmanager.config.VendorOagConfig";
    private static final long CONFIG_TTL_MS = 30_000L;

    @Reference
    private ConfigurationAdmin configurationAdmin;

    @Reference
    private JobManagerSettings settings;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(3))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    private final Map<String, CachedHealth> healthCache = new ConcurrentHashMap<>();
    private volatile List<VendorDef> definitions = List.of();
    private volatile long definitionsReadAt;

    public List<JobDtos.Vendor> list() {
        return definitions().stream()
                .filter(VendorDef::enabled)
                .sorted(Comparator.comparingInt(VendorDef::displayOrder).thenComparing(VendorDef::name))
                .map(this::toDto)
                .toList();
    }

    public List<VendorDef> definitions() {
        long now = System.currentTimeMillis();
        if (now - definitionsReadAt > CONFIG_TTL_MS) {
            synchronized (this) {
                if (now - definitionsReadAt > CONFIG_TTL_MS) {
                    definitions = readDefinitions();
                    definitionsReadAt = now;
                    healthCache.clear();
                }
            }
        }
        return definitions;
    }

    public VendorDef forTopic(String topic) {
        if (topic == null) {
            return null;
        }
        VendorDef best = null;
        int bestScore = -1;
        for (VendorDef definition : definitions()) {
            if (!definition.enabled()) {
                continue;
            }
            for (String pattern : definition.topicPatterns()) {
                if (TopicLabels.matches(pattern, topic)) {
                    int score = pattern.endsWith("*") ? pattern.length() - 1 : pattern.length() + 10_000;
                    if (score > bestScore) {
                        best = definition;
                        bestScore = score;
                    }
                }
            }
        }
        return best;
    }

    public List<String> topics(String vendorId) {
        List<String> topics = new ArrayList<>();
        for (VendorDef definition : definitions()) {
            if (definition.id().equals(vendorId)) {
                topics.addAll(java.util.Arrays.asList(definition.topicPatterns()));
            }
        }
        return topics;
    }

    public boolean isConfiguredTopic(String topic) {
        return forTopic(topic) != null;
    }

    public Map<String, Object> health(String vendorId) {
        VendorDef definition = definitions().stream()
                .filter(vendor -> vendor.id().equals(vendorId))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unknown vendor: " + vendorId));
        if (!definition.oagEnabled() || definition.oagBaseUrl().isBlank()) {
            return Map.of("status", "DISABLED", "message", "OAG health checks are not configured.", "vendorId", vendorId);
        }
        if (!settings.vendorHealthEnabled()) {
            return Map.of("status", "DISABLED", "message", "Vendor health checks are disabled in the console configuration.", "vendorId", vendorId);
        }
        long ttl = Math.max(settings.vendorHealthCacheSeconds(), definition.cacheSeconds()) * 1000L;
        CachedHealth cached = healthCache.get(vendorId);
        long now = System.currentTimeMillis();
        if (cached != null && now - cached.checkedAt < ttl) {
            return cached.payload;
        }
        Map<String, Object> payload = check(definition);
        healthCache.put(vendorId, new CachedHealth(now, payload));
        return payload;
    }

    private Map<String, Object> check(VendorDef definition) {
        long started = System.currentTimeMillis();
        try {
            URI uri = URI.create(stripTrailingSlash(definition.oagBaseUrl()) + normalizePath(definition.healthPath()));
            if (!"https".equalsIgnoreCase(uri.getScheme()) && !"http".equalsIgnoreCase(uri.getScheme())) {
                return result(definition, "DOWN", null, started, "OAG URL must use http or https.", null);
            }
            HttpRequest.Builder request = HttpRequest.newBuilder(uri)
                    .timeout(Duration.ofMillis(definition.timeoutMs()))
                    .header("Accept", "application/json")
                    .GET();
            String authError = applyAuth(definition, request);
            if (authError != null) {
                return result(definition, "DOWN", null, started, authError, null);
            }
            HttpResponse<Void> response = httpClient.send(request.build(), HttpResponse.BodyHandlers.discarding());
            boolean up = response.statusCode() >= 200 && response.statusCode() < 400;
            return result(definition, up ? "UP" : "DOWN", response.statusCode(), started,
                    up ? "Gateway reachable." : "Gateway returned an unhealthy status.", null);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return result(definition, "UNKNOWN", null, started, "Health check was interrupted.", null);
        } catch (Exception exception) {
            LOG.debug("Vendor health check failed for {}", definition.id(), exception);
            return result(definition, "DOWN", null, started, safeMessage(exception), null);
        }
    }

    private String applyAuth(VendorDef definition, HttpRequest.Builder request) {
        String authType = definition.authType().toUpperCase(Locale.ROOT);
        return switch (authType) {
            case "NONE" -> null;
            case "API_KEY" -> {
                String key = env(definition.apiKeyEnv());
                if (key == null) {
                    yield "API key environment variable is not set.";
                }
                request.header(definition.apiKeyHeader().isBlank() ? "X-API-Key" : definition.apiKeyHeader(), key);
                yield null;
            }
            case "BEARER" -> {
                String token = env(definition.bearerTokenEnv());
                if (token == null) {
                    yield "Bearer token environment variable is not set.";
                }
                request.header("Authorization", "Bearer " + token);
                yield null;
            }
            case "BASIC" -> {
                String user = env(definition.usernameEnv());
                String password = env(definition.passwordEnv());
                if (user == null || password == null) {
                    yield "Basic auth environment variables are not set.";
                }
                String encoded = Base64.getEncoder().encodeToString((user + ":" + password).getBytes(StandardCharsets.UTF_8));
                request.header("Authorization", "Basic " + encoded);
                yield null;
            }
            default -> "Unsupported OAG auth type: " + definition.authType();
        };
    }

    private Map<String, Object> result(VendorDef definition, String status, Integer httpStatus, long started,
                                       String message, String ignored) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("vendorId", definition.id());
        payload.put("status", status);
        payload.put("httpStatus", httpStatus);
        payload.put("latencyMs", Math.max(0, System.currentTimeMillis() - started));
        payload.put("message", message);
        payload.put("checkedAt", Instant.now().toString());
        return payload;
    }

    private JobDtos.Vendor toDto(VendorDef definition) {
        return new JobDtos.Vendor(
                definition.id(),
                definition.name(),
                definition.enabled(),
                definition.displayOrder(),
                definition.owner(),
                definition.contact(),
                definition.slaMinutes(),
                definition.oagEnabled(),
                definition.oagBaseUrl(),
                definition.healthPath(),
                definition.authType(),
                credentialsConfigured(definition),
                java.util.Arrays.asList(definition.topicPatterns()));
    }

    private boolean credentialsConfigured(VendorDef definition) {
        return switch (definition.authType().toUpperCase(Locale.ROOT)) {
            case "NONE" -> true;
            case "API_KEY" -> env(definition.apiKeyEnv()) != null;
            case "BEARER" -> env(definition.bearerTokenEnv()) != null;
            case "BASIC" -> env(definition.usernameEnv()) != null && env(definition.passwordEnv()) != null;
            default -> false;
        };
    }

    private List<VendorDef> readDefinitions() {
        List<VendorDef> result = new ArrayList<>();
        try {
            Configuration[] configurations = configurationAdmin.listConfigurations("(service.pid=" + FACTORY_PID + "*)");
            if (configurations == null) {
                return List.of();
            }
            for (Configuration configuration : configurations) {
                var props = configuration.getProperties();
                if (props == null) {
                    continue;
                }
                String id = string(props.get("vendorId"));
                if (id.isBlank()) {
                    continue;
                }
                result.add(new VendorDef(
                        id,
                        defaultIfBlank(string(props.get("vendorName")), TopicLabels.format(id)),
                        strings(props.get("topicPatterns")),
                        bool(props.get("enabled"), true),
                        integer(props.get("displayOrder"), 100),
                        string(props.get("owner")),
                        string(props.get("contact")),
                        integer(props.get("slaMinutes"), 0),
                        bool(props.get("oagEnabled"), false),
                        string(props.get("oagBaseUrl")),
                        defaultIfBlank(string(props.get("oagHealthPath")), "/health"),
                        defaultIfBlank(string(props.get("oagAuthType")), "NONE"),
                        defaultIfBlank(string(props.get("oagApiKeyHeader")), "X-API-Key"),
                        string(props.get("oagApiKeyEnv")),
                        string(props.get("oagBearerTokenEnv")),
                        string(props.get("oagUsernameEnv")),
                        string(props.get("oagPasswordEnv")),
                        integer(props.get("oagTimeoutMs"), settings.vendorHealthTimeoutMs()),
                        integer(props.get("oagCacheSeconds"), settings.vendorHealthCacheSeconds())));
            }
        } catch (Exception exception) {
            LOG.warn("Unable to read vendor/OAG configurations", exception);
        }
        return List.copyOf(result);
    }

    private static String env(String name) {
        if (name == null || name.isBlank()) {
            return null;
        }
        String value = System.getenv(name.trim());
        return value == null || value.isBlank() ? null : value;
    }

    private static String string(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    private static String[] strings(Object value) {
        if (value instanceof String[] array) {
            return array;
        }
        if (value instanceof String text) {
            return text.split(",");
        }
        return new String[0];
    }

    private static boolean bool(Object value, boolean fallback) {
        if (value instanceof Boolean bool) {
            return bool;
        }
        if (value instanceof String text) {
            return Boolean.parseBoolean(text);
        }
        return fallback;
    }

    private static int integer(Object value, int fallback) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        try {
            return value == null ? fallback : Integer.parseInt(String.valueOf(value).trim());
        } catch (NumberFormatException exception) {
            return fallback;
        }
    }

    private static String defaultIfBlank(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.trim();
    }

    private static String stripTrailingSlash(String value) {
        String trimmed = value == null ? "" : value.trim();
        return trimmed.endsWith("/") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
    }

    private static String normalizePath(String path) {
        String value = path == null || path.isBlank() ? "/health" : path.trim();
        return value.startsWith("/") ? value : "/" + value;
    }

    private static String safeMessage(Exception exception) {
        String message = exception.getMessage();
        if (message == null || message.isBlank()) {
            return exception.getClass().getSimpleName();
        }
        return message.length() > 180 ? message.substring(0, 180) : message;
    }

    public record VendorDef(String id, String name, String[] topicPatterns, boolean enabled, int displayOrder,
                            String owner, String contact, int slaMinutes, boolean oagEnabled, String oagBaseUrl,
                            String healthPath, String authType, String apiKeyHeader, String apiKeyEnv,
                            String bearerTokenEnv, String usernameEnv, String passwordEnv, int timeoutMs,
                            int cacheSeconds) {
    }

    private record CachedHealth(long checkedAt, Map<String, Object> payload) {
    }
}
