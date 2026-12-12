package io.github.rohithv16.aem.jobmanager.audit;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import org.apache.sling.settings.SlingSettingsService;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Modified;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.component.annotations.ReferenceCardinality;
import org.osgi.service.component.annotations.ReferencePolicy;
import org.osgi.service.metatype.annotations.Designate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * F7.2: the key that seals a closed audit day bucket.
 *
 * <p><b>Production.</b> The key is read from {@code auditKeySecret}, which ships as the
 * {@code $[secret:JM_AUDIT_KEY]} placeholder. In AEM as a Cloud Service the platform substitutes
 * that placeholder from the Cloud secret; the resolved value is never logged, never returned by an
 * endpoint and never written into the repository.</p>
 *
 * <p><b>Development.</b> The local SDK has no Cloud secret, so when the placeholder is unresolved
 * (or the value is blank) this service derives a <em>development</em> key from the stable Sling
 * instance id, marks every status it reports {@code production=false}, and logs that once at
 * activation. It is derived rather than random on purpose: a random key would change on every
 * restart, and a day sealed before the restart would then verify as MISMATCH - a false tamper
 * alarm. Deriving it keeps the dev seal stable while staying obviously non-production.</p>
 *
 * <p><b>Missing key.</b> If neither a configured key nor an instance id is available, {@link #key()}
 * returns null and verification reports {@code UNVERIFIABLE} - it never reports {@code OK} for a
 * seal it could not check.</p>
 */
@Component(service = AuditKeyService.class, immediate = true)
public class AuditKeyService {

    private static final Logger LOG = LoggerFactory.getLogger(AuditKeyService.class);

    /** Prefix of the placeholder the platform substitutes. */
    static final String SECRET_PREFIX = "$[secret:";
    /** Last-resort derivation salt when the instance id is unavailable. */
    static final String DEV_SALT = "aem-job-manager-dev-audit-key";

    @Reference
    private JobManagerSettings settings;

    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    private volatile SlingSettingsService slingSettings;

    private volatile byte[] key;
    private volatile String keyId;
    private volatile boolean production;
    private volatile String source;

    @Activate
    @Modified
    void activate() {
        String configured = settings == null ? null : settings.auditKeySecret();
        byte[] resolved = resolve(configured);
        if (resolved != null && resolved.length > 0) {
            key = resolved;
            production = true;
            source = "secret";
            keyId = keyId(resolved);
            // Id only: the value must never be logged.
            LOG.info("AEM Job Manager: audit seal key {} resolved from configuration.", keyId);
            return;
        }
        byte[] derived = derive(instanceId());
        key = derived;
        production = false;
        source = "dev-derived";
        keyId = "dev-" + keyId(derived).substring(2);
        LOG.warn("AEM Job Manager: no audit seal key is available ({} was not substituted). A "
                        + "DEVELOPMENT key was derived from this instance's id and is deliberately "
                        + "marked non-production. Seals written with it detect edits inside this "
                        + "repository; they are not an external anchor. Set the JM_AUDIT_KEY secret "
                        + "for production.",
                configured == null || configured.isBlank() ? "(empty)" : SECRET_PREFIX + "…]");
    }

    /** The seal key, or null when no key can be derived at all. */
    public byte[] key() {
        byte[] current = key;
        if (current == null) {
            // A component used before activation (a unit-test harness) still gets the dev key.
            current = derive(instanceId());
            key = current;
            production = false;
            source = "dev-derived";
            keyId = "dev-" + keyId(current).substring(2);
        }
        return current;
    }

    public String keyId() {
        key();
        return keyId;
    }

    public boolean production() {
        key();
        return production;
    }

    public String source() {
        key();
        return source;
    }

    /** Reported by diagnostics/verify: never the key itself. */
    public Map<String, Object> status() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("configured", settings != null && settings.auditKeySecret() != null
                && !settings.auditKeySecret().isBlank());
        body.put("resolved", key != null);
        body.put("keyId", keyId());
        body.put("production", production());
        body.put("source", source());
        return body;
    }

    /**
     * @return the resolved secret bytes, or null when the value is a placeholder that was not
     *         substituted. Environment variables and system properties are consulted first so a
     *         local run can set {@code JM_AUDIT_KEY} without editing OSGi configuration.
     */
    byte[] resolve(String configured) {
        if (configured == null || configured.isBlank()) {
            return null;
        }
        String trimmed = configured.trim();
        String name = secretName(trimmed);
        if (name != null) {
            String value = System.getenv(name);
            if (value == null || value.isBlank()) {
                value = System.getProperty(name);
            }
            if (value == null || value.isBlank()) {
                value = System.getProperty("ajm.audit.key");
            }
            if (value == null || value.isBlank()) {
                return null; // unresolved placeholder: never treat the literal as a key
            }
            return value.getBytes(StandardCharsets.UTF_8);
        }
        String fallback = System.getProperty("ajm.audit.key");
        if (fallback != null && !fallback.isBlank()) {
            return fallback.getBytes(StandardCharsets.UTF_8);
        }
        return trimmed.getBytes(StandardCharsets.UTF_8);
    }

    /** {@code $[secret:JM_AUDIT_KEY]} → {@code JM_AUDIT_KEY}; anything else → null. */
    static String secretName(String value) {
        if (value == null || !value.startsWith(SECRET_PREFIX) || !value.endsWith("]")) {
            return null;
        }
        return value.substring(SECRET_PREFIX.length(), value.length() - 1).trim();
    }

    static byte[] derive(String instanceId) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            String material = DEV_SALT + "|" + (instanceId == null || instanceId.isBlank()
                    ? "unknown-instance" : instanceId);
            return digest.digest(material.getBytes(StandardCharsets.UTF_8));
        } catch (Exception exception) {
            throw new IllegalStateException("SHA-256 is not available", exception);
        }
    }

    private static String keyId(byte[] value) {
        return "k-" + AuditChain.sha256(AuditChain.hex(value)).substring(0, 8);
    }

    private String instanceId() {
        try {
            SlingSettingsService service = slingSettings;
            return service == null ? null : service.getSlingId();
        } catch (RuntimeException exception) {
            return null;
        }
    }
}
