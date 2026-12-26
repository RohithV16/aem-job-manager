package io.github.rohithv16.aem.jobmanager.security;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import org.apache.sling.api.SlingHttpServletRequest;
import org.apache.sling.api.resource.ResourceResolver;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.Vector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

    /** duplicate/conflicting impersonator headers fail closed; raw claims stay separate. */
class IdentitySecurityHardeningTest {

    private static SlingHttpServletRequest request(String user, String... claimHeaders) {
        SlingHttpServletRequest request = mock(SlingHttpServletRequest.class);
        ResourceResolver resolver = mock(ResourceResolver.class);
        when(resolver.getUserID()).thenReturn(user);
        when(request.getResourceResolver()).thenReturn(resolver);
        when(request.getHeaders("x-ims-impersonator"))
                .thenReturn(Collections.enumeration(new Vector<>(java.util.List.of(claimHeaders))));
        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.impersonatorHeader()).thenReturn("x-ims-impersonator");
        return request;
    }

    @Test
    void conflictingImpersonatorHeadersFailClosedWithoutTrustingAClaimedActor() {
        Identity identity = Identity.resolve(request("bob", "alice", "mallory"), settings());

        assertTrue(identity.impersonating(), "conflicting headers must block writes");
        assertNull(identity.impersonator());
        assertNull(identity.impersonatorClaim());
        assertEquals("bob", identity.authenticatedAs(),
                "a conflicting claim must never become the authenticated identity");
        assertFalse(identity.metadata().containsKey("impersonatorClaim"));
    }

    @Test
    void duplicateImpersonatorHeadersFailClosedEvenWhenTheyAgree() {
        Identity identity = Identity.resolve(request("bob", "alice", "alice"), settings());

        assertTrue(identity.impersonating());
        assertNull(identity.impersonator(), "duplicate headers are never trusted");
        assertEquals("bob", identity.authenticatedAs());
    }

    @Test
    void aSingleRawClaimIsStoredSeparatelyFromTheAuthenticatedIdentity() {
        Identity identity = Identity.resolve(request("bob", "alice\r\n"), settings());

        assertTrue(identity.impersonating());
        assertEquals("alice", identity.impersonatorClaim());
        assertEquals("alice", identity.authenticatedAs());
        assertEquals("alice", identity.metadata().get("impersonatorClaim"));
        assertFalse(identity.metadata().values().stream()
                .anyMatch(value -> value.contains("\r") || value.contains("\n")));
    }

    @Test
    void aClaimEqualToTheEffectiveUserIsRecordedButDoesNotSuppressImpersonationWhenSudoIsPresent() {
        SlingHttpServletRequest request = request("bob", "bob");
        when(request.getCookie(Identity.SUDO_COOKIE))
                .thenReturn(new javax.servlet.http.Cookie(Identity.SUDO_COOKIE, "true"));

        Identity identity = Identity.resolve(request, settings());

        assertTrue(identity.impersonating());
        assertEquals("bob", identity.effectiveUser());
        assertEquals("bob", identity.authenticatedAs());
        assertEquals("bob", identity.metadata().get("impersonatorClaim"));
        assertFalse(identity.metadata().containsKey("impersonator"));
    }

    @Test
    void aClaimEqualToTheEffectiveUserWithoutSudoIsNotImpersonation() {
        Identity identity = Identity.resolve(request("alice", "alice"), settings());

        assertFalse(identity.impersonating());
        assertEquals("alice", identity.authenticatedAs());
        assertEquals("alice", identity.metadata().get("impersonatorClaim"),
                "the raw claim is visible for forensics without becoming authentication");
    }

    private static JobManagerSettings settings() {
        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.impersonatorHeader()).thenReturn("x-ims-impersonator");
        return settings;
    }
}
