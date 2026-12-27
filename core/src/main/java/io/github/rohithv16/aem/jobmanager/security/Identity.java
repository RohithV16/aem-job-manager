package io.github.rohithv16.aem.jobmanager.security;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import org.apache.sling.api.SlingHttpServletRequest;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Who the request is <em>authenticated</em> as, and who it is <em>effective</em> as.
 *
 * <p>The two are the same for an ordinary request. They differ when a named impersonator claim
 * identifies another principal: the repository resolver then runs as the impersonated user (that
 * is the identity whose permissions apply), while the credential belongs to the impersonator. An
 * audit row that names only the effective user is therefore a false attribution, so every row
 * records both.</p>
 *
 * <p><b>Claim source.</b> AEM's IMS handler forwards the impersonator claim to the servlet
 * container as a request header ({@code x-ims-impersonator} by default). The system trusts it only
 * because the edge is expected to strip client-supplied copies before the request reaches AEM —
 * that trust boundary is documented in {@code docs/security/access-control.md}. A present
 * {@code sling.sudo} cookie marks the session as impersonating even without a header claim; the
 * header still names the impersonator when available. When neither is present the console
 * degrades to the previous behaviour: the resolver user is both identities.</p>
 */
public final class Identity {

    /** Claim headers are bounded before they are stored or stamped into an audit row. */
    static final int MAX_CLAIM_LENGTH = 200;
    /** Presence of this cookie marks the session as an impersonated (read-only) session. */
    static final String SUDO_COOKIE = "sling.sudo";
    private static final Identity NONE = new Identity(null, null, null, false, null);

    private final String effectiveUser;
    private final String authenticatedAs;
    private final String impersonator;
    private final boolean impersonating;
    /** The raw (sanitized) header claim, kept separate from the authenticated identity. */
    private final String impersonatorClaim;

    private Identity(String effectiveUser, String authenticatedAs, String impersonator,
                     boolean impersonating, String impersonatorClaim) {
        this.effectiveUser = effectiveUser;
        this.authenticatedAs = authenticatedAs;
        this.impersonator = impersonator;
        this.impersonating = impersonating;
        this.impersonatorClaim = impersonatorClaim;
    }

    public static Identity none() {
        return NONE;
    }

    /**
     * Pure decision function, so the attribution rules are unit-testable without a request.
     *
     * @param effectiveUser     the repository user the resolver runs as
     * @param impersonatorClaim the principal impersonating {@code effectiveUser}, or null
     */
    public static Identity of(String effectiveUser, String impersonatorClaim) {
        return of(effectiveUser, impersonatorClaim, false);
    }

    /**
     * @param sudo whether the request carries the {@code sling.sudo} impersonation cookie
     */
    public static Identity of(String effectiveUser, String impersonatorClaim, boolean sudo) {
        String effective = blank(effectiveUser) ? "unknown" : effectiveUser.trim();
        String claim = sanitizeClaim(impersonatorClaim);
        // A claim that names the effective user is not a distinct impersonator; it is the same
        // principal. The sudo cookie still marks the session as impersonating.
        boolean claimedImpersonation = claim != null && !claim.equalsIgnoreCase(effective);
        boolean impersonating = claimedImpersonation || sudo;
        String namedImpersonator = claimedImpersonation ? claim : null;
        // When impersonating with a named user, the credential belongs to the impersonator;
        // recording the impersonated user as authenticatedAs would misattribute the request.
        // The raw claim is never substituted for authenticatedAs on an ordinary session.
        String authenticated = namedImpersonator != null ? namedImpersonator : effective;
        return new Identity(effective, authenticated, namedImpersonator, impersonating, claim);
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
        boolean sudo = hasSudoCookie(request);
        if (settings == null) {
            return of(effective, null, sudo);
        }
        try {
            java.util.List<String> claims = headerValues(request, settings.impersonatorHeader());
            if (claims.size() > 1) {
                // Multiple x-ims-impersonator headers are never trusted as an authenticated
                // identity: mark impersonating with no claimed user, so writes stay blocked and
            // no caller-chosen name reaches authenticatedAs or user.
                return of(effective, null, true);
            }
            return of(effective, claims.isEmpty() ? null : claims.get(0), sudo);
        } catch (RuntimeException exception) {
            // If the header cannot be read we cannot prove this is not an impersonated session;
            // fail closed and treat it as impersonating (writes stay blocked).
            return of(effective, null, true);
        }
    }

    /**
     * The identity to print in the {@code user} column. When impersonating, both principals are
     * present in one string, so even a consumer that only reads {@code user} cannot mistake the
     * write for the impersonated user's own.
     */
    public String user() {
        if (impersonating && impersonator != null) {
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

        /** The sanitized raw claim as sent by the edge, never used as an authenticated identity. */
    public String impersonatorClaim() {
        return impersonatorClaim;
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
        if (impersonatorClaim != null) {
            metadata.put("impersonatorClaim", impersonatorClaim);
        }
        if (impersonating) {
            metadata.put("impersonating", "true");
            if (impersonator != null) {
                metadata.put("impersonator", impersonator);
            }
        }
        return metadata;
    }

    /** Serialised for {@code /meta}, so the shell can render the impersonation banner. */
    public Map<String, Object> describe() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("effectiveUser", effectiveUser);
        body.put("authenticatedAs", authenticatedAs);
        body.put("impersonator", impersonator);
        body.put("impersonatorClaim", impersonatorClaim);
        body.put("impersonating", impersonating);
        return body;
    }

    /**
     * Detects duplicate or conflicting claim headers. A legitimate edge sends exactly one value;
     * more than one means the header was not stripped and cannot be attributed to an authenticated
     * impersonator.
     */

    /**
     * Reads the claim header values once. An {@link java.util.Enumeration} is single-pass, so
     * checking for duplicates and reading the first claim must share one materialised list.
     */
    private static java.util.List<String> headerValues(SlingHttpServletRequest request, String name) {
        if (name == null || name.isBlank()) {
            return java.util.List.of();
        }
        java.util.List<String> cleaned = new java.util.ArrayList<>();
        java.util.Enumeration<String> values = request.getHeaders(name);
        if (values != null) {
            while (values.hasMoreElements()) {
                String candidate = sanitizeClaim(values.nextElement());
                if (candidate != null) {
                    cleaned.add(candidate);
                }
            }
        } else {
            String single = sanitizeClaim(request.getHeader(name));
            if (single != null) {
                cleaned.add(single);
            }
        }
        return cleaned;
    }

    private static boolean hasSudoCookie(SlingHttpServletRequest request) {
        try {
            javax.servlet.http.Cookie[] cookies = request.getCookies();
            if (cookies == null || cookies.length == 0) {
                // Some containers/mock requests expose only the single lookup; fall back to it.
                javax.servlet.http.Cookie cookie = request.getCookie(SUDO_COOKIE);
                if (cookie == null) {
                    return false;
                }
                String value = cookie.getValue();
                return value != null && !value.isBlank() && !"-".equals(value.trim());
            }
            for (javax.servlet.http.Cookie cookie : cookies) {
                if (cookie == null || !SUDO_COOKIE.equals(cookie.getName())) {
                    continue;
                }
                String value = cookie.getValue();
                // Sling keeps the cookie around when clearing sudo, using an empty value or "-".
                // A duplicate active cookie anywhere in the request must still block writes.
                if (value != null && !value.isBlank() && !"-".equals(value.trim())) {
                    return true;
                }
            }
            return false;
        } catch (RuntimeException exception) {
            // An unreadable cookie set is indistinguishable from an active sudo session.
            return true;
        }
    }

    private static final java.util.regex.Pattern INVISIBLE_OR_CONTROL =
            java.util.regex.Pattern.compile("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]");

    /**
     * Header values are attacker-influenced when the edge does not strip them. Control characters
     * are removed (so a header cannot forge a newline in an audit row or log line) and the value is
     * capped before it is stored or stamped.
     */
    static String sanitizeClaim(String value) {
        if (value == null) {
            return null;
        }
        // Strip every Unicode control/format character and line/paragraph separator: C1 controls,
        // bidi overrides and zero-width joiners are format characters (Cf), not ASCII controls.
        String cleaned = INVISIBLE_OR_CONTROL.matcher(value).replaceAll("").strip();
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
