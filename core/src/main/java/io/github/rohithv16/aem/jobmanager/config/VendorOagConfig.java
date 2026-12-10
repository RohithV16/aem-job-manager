package io.github.rohithv16.aem.jobmanager.config;

import org.osgi.service.metatype.annotations.AttributeDefinition;
import org.osgi.service.metatype.annotations.AttributeType;
import org.osgi.service.metatype.annotations.ObjectClassDefinition;

/**
 * Factory configuration describing an external vendor and the OAG (outbound API gateway)
 * endpoint that fronts it.
 *
 * <p>Secrets are never stored in this configuration. Each credential property holds the name
 * of a Cloud Manager environment variable; the value is resolved at request time and is never
 * returned by the API.</p>
 */
@ObjectClassDefinition(
        name = "AEM Job Manager - Vendor / OAG",
        description = "Maps a vendor's job topics to its gateway endpoint, SLA and ownership."
)
public @interface VendorOagConfig {

    @AttributeDefinition(
            name = "Vendor id",
            description = "Stable lowercase id used in URLs and audit records (for example dwp).",
            type = AttributeType.STRING
    )
    String vendorId();

    @AttributeDefinition(name = "Vendor name")
    String vendorName() default "";

    @AttributeDefinition(
            name = "Topic patterns",
            description = "Exact topics or prefixes ending in * (for example com/acme/dwp/*)."
    )
    String[] topicPatterns() default {};

    @AttributeDefinition(name = "Enabled", type = AttributeType.BOOLEAN)
    boolean enabled() default true;

    @AttributeDefinition(name = "Display order", type = AttributeType.INTEGER)
    int displayOrder() default 100;

    @AttributeDefinition(name = "Business owner")
    String owner() default "";

    @AttributeDefinition(name = "Support contact")
    String contact() default "";

    @AttributeDefinition(
            name = "SLA minutes",
            description = "Expected maximum end-to-end runtime. 0 disables SLA highlighting.",
            type = AttributeType.INTEGER
    )
    int slaMinutes() default 0;

    @AttributeDefinition(
            name = "OAG health checks enabled",
            description = "Call the gateway health endpoint from the Vendors view.",
            type = AttributeType.BOOLEAN
    )
    boolean oagEnabled() default false;

    @AttributeDefinition(
            name = "OAG base URL",
            description = "Scheme and host of the outbound API gateway, without a trailing slash."
    )
    String oagBaseUrl() default "";

    @AttributeDefinition(name = "OAG health path")
    String oagHealthPath() default "/health";

    @AttributeDefinition(
            name = "OAG auth type",
            description = "NONE, API_KEY, BEARER or BASIC. Credentials are read from environment variables.",
            type = AttributeType.STRING
    )
    String oagAuthType() default "NONE";

    @AttributeDefinition(name = "API key header name")
    String oagApiKeyHeader() default "X-API-Key";

    @AttributeDefinition(name = "API key environment variable")
    String oagApiKeyEnv() default "";

    @AttributeDefinition(name = "Bearer token environment variable")
    String oagBearerTokenEnv() default "";

    @AttributeDefinition(name = "Basic auth username environment variable")
    String oagUsernameEnv() default "";

    @AttributeDefinition(name = "Basic auth password environment variable")
    String oagPasswordEnv() default "";

    @AttributeDefinition(name = "OAG timeout (ms)", type = AttributeType.INTEGER)
    int oagTimeoutMs() default 2000;

    @AttributeDefinition(name = "OAG cache (seconds)", type = AttributeType.INTEGER)
    int oagCacheSeconds() default 60;
}
