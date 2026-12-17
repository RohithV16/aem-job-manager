package io.github.rohithv16.aem.jobmanager.security;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import org.apache.sling.api.SlingHttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * F7.5: who the request is <em>authenticated</em> as, and who it is <em>effective</em> as.
 *
 * <p>The two are the same for an ordinary request. They differ when a principal impersonates
 * another: the repository resolver then runs as the impersonated user (that is the identity whose
 * permissions apply), while the credential belongs to the impersonator. An audit row that names
 * only the effective user is therefore a false attribution, so every row records both.</p>
 *
 * <p><b>Claim source.</b> AEM's IMS handler forwards the authenticated claim set to the servlet
 * container as request headers; the shipped contract is {@code x-ims-org}, {@code x-ims-email} and
 * {@code x-ims-impersonator}, and all three names are configurable. The system trusts them only
 * because the edge is expected to strip client-supplied copies before the request reaches AEM —
 * that trust boundary is documented in {@code docs/security/access-control.md}. When no claim is present the
 * console degrades to the pre-F7.5 behaviour: the resolver user is both identities, {@code imsBound}
 * is false, and nothing is enforced.</p>
 */
public final class Identity {

    private static final Logger LOG = LoggerFactory.getLogger(Identity.class);
    /** Claim headers are bounded before they are stored or stamped into an audit row. */
    static final int MAX_CLAIM_LENGTH = 200;
    private static final Identity NONE = new Identity(null, null, null, null, null, false, false);

    private final String effectiveUser;
    private final String authenticatedAs;
    private final String impersonator;
    private final String imsOrg;
    private final String imsEmail;
    private final boolean imsBound;
    private final boolean impersonating;

    private Identity(String effectiveUser, String authenticatedAs, String impersonator,
                     String imsOrg, String imsEmail, boolean imsBound, boolean impersonating) {
        this.effectiveUser = effectiveUser;
        this.authenticatedAs = authenticatedAs;
        this.impersonator = impersonator;
        this.imsOrg = imsOrg;
        this.imsEmail = imsEmail;
        this.imsBound = imsBound;
        this.impersonating = impersonating;
    }

    public static Identity none() {
        return NONE;
    }

    /**
     * Pure decision function, so the attribution and org rules are unit-testable without a request.
     *
     * @param effectiveUser     the repository user the resolver runs as
     * @param orgClaim          the IMS organisation claim, or null
     * @param emailClaim        the IMS email claim, or null
     * @param impersonatorClaim the principal impersonating {@code effectiveUser}, or null
     */
    public static Identity of(String effectiveUser, String orgClaim, String emailClaim,
                              String impersonatorClaim) {
        String effective = blank(effectiveUser) ? "unknown" : effectiveUser.trim();
        String email = sanitizeClaim(emailClaim);
        String org = sanitizeClaim(orgClaim);
        String actor = sanitizeClaim(impersonatorClaim);
        // A claim that names the effective user is not impersonation; it is the same principal.
        boolean impersonating = actor != null && !actor.equalsIgnoreCase(effective);
        // When impersonating without an email claim, the credential belongs to the impersonator;
        // recording the impersonated user as authenticatedAs would misattribute the request.
        String authenticated = email != null ? email : (impersonating ? actor : effective);
        boolean bound = org != null || email != null;
        return new Identity(effective, authenticated, impersonating ? actor : null, org, email,
                bound, impersonating);
    }

    public static Identity resolve(SlingHttpServletRequest request, JobManagerSettings settings) {
        if (request == null) {
            return NONE;
        }
        String effective;
        try {
            effective = request.getResourceResolver().getUserID();
        } catch (RuntimeException exception) {
            effective = null;
        }
        if (settings == null) {
            return of(effective, null, null, null);
        }
        return of(effective,
                header(request, settings.imsOrgHeader()),
                header(request, settings.imsEmailHeader()),
                header(request, settings.impersonatorHeader()));
    }

    /**
     * The identity to print in the {@code actor} column. When impersonating, both principals are
     * present in one string, so even a consumer that only reads {@code actor} cannot mistake the
     * write for the impersonated user's own.
     */
    public String actor() {
        if (impersonating) {
            return impersonator + " as " + effectiveUser;
        }
        return effectiveUser == null ? "unknown" : effectiveUser;
    }

    public String effectiveUser() {
        return effectiveUser;
    }

    public String authenticatedAs() {
        return authenticatedAs;
    }

    public String impersonator() {
        return impersonator;
    }

    public String imsOrg() {
        return imsOrg;
    }

    public String imsEmail() {
        return imsEmail;
    }

    public boolean imsBound() {
        return imsBound;
    }

    public boolean impersonating() {
        return impersonating;
    }

    /** The audit metadata every write path stamps; empty when the request is an ordinary one. */
    public Map<String, String> metadata() {
        Map<String, String> metadata = new LinkedHashMap<>();
        if (effectiveUser != null) {
            metadata.put("effectiveUser", effectiveUser);
        }
        if (authenticatedAs != null) {
            metadata.put("authenticatedAs", authenticatedAs);
        }
        if (impersonating) {
            metadata.put("impersonating", "true");
            metadata.put("impersonator", impersonator);
        }
        if (imsOrg != null) {
            metadata.put("imsOrg", imsOrg);
        }
        if (imsEmail != null) {
            metadata.put("imsEmail", imsEmail);
        }
        if (imsBound) {
            metadata.put("imsBound", "true");
        }
        return metadata;
    }

    /** Serialised for {@code /meta}, so the shell can render the impersonation banner. */
    public Map<String, Object> describe() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("effectiveUser", effectiveUser);
        body.put("authenticatedAs", authenticatedAs);
        body.put("impersonator", impersonator);
        body.put("impersonating", impersonating);
        body.put("imsBound", imsBound);
        body.put("imsOrg", imsOrg);
        body.put("imsEmail", imsEmail);
        return body;
    }

    // --- IMS binding ----------------------------------------------------------------------------

    /** The outcome of the fail-closed org/domain binding. */
    public record Binding(boolean allowed, String code, String message, boolean bypassed) {

        static Binding allow() {
            return new Binding(true, null, null, false);
        }

        static Binding deny(String code, String message) {
            return new Binding(false, code, message, false);
        }
    }

    /**
     * Fail-closed org binding.
     *
     * <p>When {@code allowedImsOrg} is empty the binding is off and every request is allowed - the
     * pre-F7.5 behaviour, reported as {@code imsEnforced:false}. When it is set:</p>
     * <ul>
     *   <li>a claim that does not match the configured org is refused ({@code IMS_ORG_DENIED});</li>
     *   <li>an email outside {@code allowedEmailDomains} is refused ({@code IMS_DOMAIN_DENIED});</li>
     *   <li>a request with no claim at all is refused ({@code IMS_CLAIM_MISSING}) unless the
     *       development bypass is on, in which case it is allowed and logged at WARN.</li>
     * </ul>
     */
    public static Binding bind(Identity identity, JobManagerSettings settings) {
        if (settings == null) {
            return Binding.allow();
        }
        String allowedOrg = settings.allowedImsOrg();
        if (allowedOrg == null || allowedOrg.isBlank()) {
            return Binding.allow();
        }
        if (!identity.imsBound()) {
            if (settings.allowImsBypass()) {
                LOG.warn("AEM Job Manager: IMS org binding is configured ({}) but this request has "
                        + "no IMS claim; the development bypass allowed user '{}'. That bypass is not "
                        + "for production.", allowedOrg, identity.effectiveUser());
                return new Binding(true, null, null, true);
            }
            return Binding.deny("IMS_CLAIM_MISSING",
                    "This console is bound to IMS organisation '" + allowedOrg + "' and the request "
                            + "carried no IMS claim. Sign in through IMS.");
        }
        // `imsBound()` is true when *either* claim arrives. An email-only request must not skip the
        // organisation comparison: that was a fail-open path where a header set the edge happened
        // not to strip could satisfy the binding without ever naming the allowed org.
        String org = identity.imsOrg();
        if (org == null || org.isBlank()) {
            return Binding.deny("IMS_CLAIM_MISSING",
                    "This console is bound to IMS organisation '" + allowedOrg + "' and the request "
                            + "carried no IMS organisation claim. Sign in through IMS.");
        }
        if (!allowedOrg.equalsIgnoreCase(org)) {
            return Binding.deny("IMS_ORG_DENIED",
                    "Your IMS organisation '" + org + "' is not allowed on this "
                            + "environment.");
        }
        String email = identity.imsEmail();
        if (!settings.allowedEmailDomains().isEmpty()) {
            if (email == null || email.isBlank()) {
                // SEC: a configured domain allowlist is fail-closed; a missing email claim must
                // not skip the check and admit every domain.
                return Binding.deny("IMS_CLAIM_MISSING",
                        "This console is bound to an IMS organisation with an email domain allowlist, "
                                + "and the request carried no IMS email claim. Sign in through IMS.");
            }
            String domain = domain(email);
            boolean allowed = domain != null && settings.allowedEmailDomains().stream()
                    .anyMatch(candidate -> candidate.equalsIgnoreCase(domain));
            if (!allowed) {
                return Binding.deny("IMS_DOMAIN_DENIED",
                        "Your IMS email domain is not allowed on this environment.");
            }
        }
        return Binding.allow();
    }

    /** The IMS binding the response reports, so a client never has to guess whether it was applied. */
    public static Map<String, Object> bindingReport(Identity identity, JobManagerSettings settings) {
        Map<String, Object> body = new LinkedHashMap<>();
        boolean enforced = settings != null && settings.allowedImsOrg() != null
                && !settings.allowedImsOrg().isBlank();
        body.put("enforced", enforced);
        body.put("allowedOrg", enforced ? settings.allowedImsOrg() : null);
        body.put("claimPresent", identity.imsBound());
        body.put("org", identity.imsOrg());
        body.put("email", identity.imsEmail());
        body.put("bypassAllowed", settings != null && settings.allowImsBypass());
        return body;
    }

    static String domain(String email) {
        int at = email == null ? -1 : email.lastIndexOf('@');
        if (at < 0 || at == email.length() - 1) {
            return null;
        }
        return email.substring(at + 1).toLowerCase(Locale.ROOT);
    }

    private static String header(SlingHttpServletRequest request, String name) {
        if (name == null || name.isBlank()) {
            return null;
        }
        try {
            return request.getHeader(name);
        } catch (RuntimeException exception) {
            return null;
        }
    }

    /**
     * SEC-03: header values are attacker-influenced when the edge does not strip them. Control
     * characters are removed (so a header cannot forge a newline in an audit row or log line) and
     * the value is capped before it is stored or stamped.
     */
    static String sanitizeClaim(String value) {
        if (value == null) {
            return null;
        }
        // Strip every Unicode control/format character and line/paragraph separator: C1 controls,
        // bidi overrides and zero-width joiners are format characters (Cf), not ASCII controls.
        String cleaned = value.replaceAll("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]", "").strip();
        if (cleaned.isEmpty()) {
            return null;
        }
        if (cleaned.codePointCount(0, cleaned.length()) > MAX_CLAIM_LENGTH) {
            return cleaned.substring(0, cleaned.offsetByCodePoints(0, MAX_CLAIM_LENGTH));
        }
        return cleaned;
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
