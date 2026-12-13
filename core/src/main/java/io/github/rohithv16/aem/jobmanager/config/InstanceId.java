package io.github.rohithv16.aem.jobmanager.config;

import org.apache.sling.settings.SlingSettingsService;
import org.osgi.framework.FrameworkUtil;

/**
 * The single answer to "which instance is this?", shared by every surface that reports it.
 *
 * <p>This question used to be answered in nine places: five Sling Models and servlets built the id
 * themselves, {@code InstanceRegistration}, {@code JobQueryServiceImpl}, {@code MetricsSamplerTask}
 * and {@code ApiRequestFilter} each had their own copy with a framework-property fallback, and
 * {@code AuditKeyService} and {@code QueueInspector} had a third, shorter variant. They drifted —
 * {@code health} reported the real Sling id while {@code stats} reported {@code "unknown"} for the
 * same instance, because only some copies fell through to the {@code sling.id} framework property.
 *
 * <p>Two outcomes are needed and they are not the same, so both are explicit here:
 * {@link #orNull} for callers that store the value (an audit key seed, a queue owner) and must not
 * persist a placeholder, and {@link #stamp} for callers that report it, where a missing id has to
 * stay a visible {@code "unknown"} rather than become null in a payload.
 *
 * <p>Never throws: a Sling settings service that is missing, still binding, or failing must not take
 * an endpoint down while it asks a diagnostic question.
 */
public final class InstanceId {

    /** Reported when the instance cannot identify itself. Deliberately visible, never blank. */
    public static final String UNKNOWN = "unknown";

    /** Framework property carrying the same id as {@link SlingSettingsService#getSlingId()}. */
    private static final String FRAMEWORK_PROPERTY = "sling.id";

    private InstanceId() {
    }

    /**
     * The instance id, or {@code null} when it cannot be resolved.
     *
     * <p>Order: the Sling settings service, then the framework property, which survives a settings
     * service that is absent or not yet bound.
     */
    public static String orNull(SlingSettingsService settings) {
        try {
            if (settings != null) {
                String id = settings.getSlingId();
                if (id != null && !id.isBlank()) {
                    return id;
                }
            }
        } catch (RuntimeException exception) {
            // A diagnostic must not fail because the thing it diagnoses is failing; fall through.
        }
        try {
            var context = FrameworkUtil.getBundle(InstanceId.class).getBundleContext();
            Object id = context == null ? null : context.getProperty(FRAMEWORK_PROPERTY);
            return id instanceof String text && !text.isBlank() ? text : null;
        } catch (RuntimeException exception) {
            return null;
        }
    }

    /** The instance id for a reported payload: {@link #UNKNOWN} when it cannot be resolved. */
    public static String stamp(SlingSettingsService settings) {
        String id = orNull(settings);
        return id == null ? UNKNOWN : id;
    }
}
