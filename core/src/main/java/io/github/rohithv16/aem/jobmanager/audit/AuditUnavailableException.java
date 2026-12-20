package io.github.rohithv16.aem.jobmanager.audit;

/**
 * The audit store could not be read or updated.
 *
 * <p>Layer-neutral on purpose: the audit layer does not know HTTP status codes or response
 * envelopes. The API layer maps this to {@code 503 AUDIT_UNAVAILABLE}, and keeping the exception
 * here preserves the audit layer's dependency direction (audit never imports api).</p>
 */
public class AuditUnavailableException extends RuntimeException {

    /** The stable code the API layer maps this failure to. */
    public static final String CODE = "AUDIT_UNAVAILABLE";

    public AuditUnavailableException(String message) {
        super(message);
    }

    public AuditUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
