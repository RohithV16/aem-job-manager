package io.github.rohithv16.aem.jobmanager.security;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * F7.5: effective vs authenticated identity and impersonation attribution.
 */
class IdentityTest {

    @Test
    void anOrdinaryRequestHasOneIdentity() {
        Identity identity = Identity.of("alice", null);
        assertFalse(identity.impersonating());
        assertEquals("alice", identity.effectiveUser());
        assertEquals("alice", identity.authenticatedAs());
        assertEquals("alice", identity.actor());
        assertEquals("alice", identity.metadata().get("effectiveUser"));
        assertFalse(identity.metadata().containsKey("impersonating"));
    }

    @Test
    void anImpersonatedRequestNamesBothPrincipalsInTheActor() {
        Identity identity = Identity.of("alice", "admin@adobe.com");
        assertTrue(identity.impersonating());
        assertEquals("admin@adobe.com as alice", identity.actor(),
                "an impersonated write must never be attributed to the impersonated user alone");
        assertEquals("alice", identity.effectiveUser());
        assertEquals("admin@adobe.com", identity.authenticatedAs());
        assertEquals("true", identity.metadata().get("impersonating"));
        assertEquals("admin@adobe.com", identity.metadata().get("impersonator"));
    }

    @Test
    void anImpersonatorNamingTheEffectiveUserIsNotImpersonation() {
        assertFalse(Identity.of("alice", "alice").impersonating());
    }

    @Test
    void theEffectiveUserFallbackIsUnknownNotNull() {
        assertEquals("unknown", Identity.of(null, null).effectiveUser());
        assertEquals("unknown", Identity.none().actor());
    }

    @Test
    void claimHeadersAreTruncatedAndControlCharactersStripped() {
        String huge = "a".repeat(5_000);
        Identity identity = Identity.of("alice", "support\r\n@adobe.com");
        assertEquals("support@adobe.com", identity.impersonator());
        assertFalse(identity.metadata().values().stream().anyMatch(value -> value.indexOf('\r') >= 0
                || value.indexOf('\n') >= 0), "no control character reaches metadata");

        assertEquals(Identity.MAX_CLAIM_LENGTH, Identity.sanitizeClaim(huge).length());
        assertEquals("a", Identity.sanitizeClaim(" \t a \n "));
        assertNull(Identity.sanitizeClaim("\r\n\t"));
    }

    @Test
    void unicodeControlsAndFormatCharactersAreStrippedAndTruncationCountsCodePoints() {
        assertEquals("ab", Identity.sanitizeClaim("a\u0085\u202E\u2028\u2029b"));
        assertEquals("a b", Identity.sanitizeClaim(" \u2028 a b \u2029 "));
        String emoji = "😀".repeat(Identity.MAX_CLAIM_LENGTH + 5);
        String cleaned = Identity.sanitizeClaim(emoji);
        assertEquals(Identity.MAX_CLAIM_LENGTH,
                cleaned.codePointCount(0, cleaned.length()));
        assertFalse(Character.isHighSurrogate(cleaned.charAt(cleaned.length() - 1)),
                "a surrogate pair must never be split");
    }

    @Test
    void aBlankClaimIsNoClaimAtAll() {
        Identity identity = Identity.of("alice", "   ");
        assertFalse(identity.impersonating());
        assertEquals("alice", identity.authenticatedAs(), "a whitespace header is not an identity");
        assertEquals("alice", identity.effectiveUser());
    }

    @Test
    void aRequestWithNoRequestAtAllResolvesToNoIdentity() {
        Identity identity = Identity.resolve(null, mock(JobManagerSettings.class));

        assertNull(identity.effectiveUser());
        assertEquals("unknown", identity.actor(), "no identity still prints an actor, never a blank");
        assertFalse(identity.impersonating());
    }

    @Test
    void aSettingsWithoutHeaderNamesReadsNoClaimsRatherThanGuessingTheShippedNames() {
        JobManagerSettings settings = mock(JobManagerSettings.class);
        org.apache.sling.api.SlingHttpServletRequest request =
                mock(org.apache.sling.api.SlingHttpServletRequest.class);
        org.apache.sling.api.resource.ResourceResolver resolver =
                mock(org.apache.sling.api.resource.ResourceResolver.class);
        when(resolver.getUserID()).thenReturn("alice");
        when(request.getResourceResolver()).thenReturn(resolver);

        Identity identity = Identity.resolve(request, settings);

        assertEquals("alice", identity.effectiveUser());
        assertFalse(identity.impersonating(), "an unconfigured header name cannot be read as a claim");
    }

    @Test
    void aResolverThatCannotAnswerIsRecordedAsUnknownRatherThanFailingTheRequest() {
        org.apache.sling.api.SlingHttpServletRequest request =
                mock(org.apache.sling.api.SlingHttpServletRequest.class);
        when(request.getResourceResolver()).thenThrow(new IllegalStateException("no session"));

        assertEquals("unknown", Identity.resolve(request, null).effectiveUser());
    }

    @Test
    void resolveWithoutSettingsUsesOnlyTheResolverUser() {
        org.apache.sling.api.SlingHttpServletRequest request =
                mock(org.apache.sling.api.SlingHttpServletRequest.class);
        org.apache.sling.api.resource.ResourceResolver resolver =
                mock(org.apache.sling.api.resource.ResourceResolver.class);
        when(resolver.getUserID()).thenReturn("alice");
        when(request.getResourceResolver()).thenReturn(resolver);

        Identity identity = Identity.resolve(request, null);

        assertEquals("alice", identity.effectiveUser());
        assertFalse(identity.impersonating());
    }

    @Test
    void aSudoCookieMarksTheSessionAsImpersonatingWithoutAHeaderClaim() {
        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.impersonatorHeader()).thenReturn("x-ims-impersonator");
        org.apache.sling.api.SlingHttpServletRequest request =
                mock(org.apache.sling.api.SlingHttpServletRequest.class);
        org.apache.sling.api.resource.ResourceResolver resolver =
                mock(org.apache.sling.api.resource.ResourceResolver.class);
        when(resolver.getUserID()).thenReturn("bob");
        when(request.getResourceResolver()).thenReturn(resolver);
        when(request.getCookie("sling.sudo")).thenReturn(
                new javax.servlet.http.Cookie("sling.sudo", "true"));

        Identity identity = Identity.resolve(request, settings);

        assertTrue(identity.impersonating());
        assertEquals("bob", identity.effectiveUser());
        assertEquals("bob", identity.authenticatedAs());
        assertEquals("bob", identity.actor(), "no header claim, so only the effective user is known");
        assertEquals("true", identity.metadata().get("impersonating"));
        assertFalse(identity.metadata().containsKey("impersonator"));
    }

    @Test
    void aSudoCookieAndAnImpersonatorHeaderStillNameBothPrincipals() {
        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.impersonatorHeader()).thenReturn("x-ims-impersonator");
        org.apache.sling.api.SlingHttpServletRequest request =
                mock(org.apache.sling.api.SlingHttpServletRequest.class);
        org.apache.sling.api.resource.ResourceResolver resolver =
                mock(org.apache.sling.api.resource.ResourceResolver.class);
        when(resolver.getUserID()).thenReturn("bob");
        when(request.getResourceResolver()).thenReturn(resolver);
        when(request.getHeader("x-ims-impersonator")).thenReturn("support@adobe.com");
        when(request.getCookie("sling.sudo")).thenReturn(
                new javax.servlet.http.Cookie("sling.sudo", "true"));

        Identity identity = Identity.resolve(request, settings);

        assertTrue(identity.impersonating());
        assertEquals("support@adobe.com as bob", identity.actor());
        assertEquals("support@adobe.com", identity.authenticatedAs());
        assertEquals("support@adobe.com", identity.metadata().get("impersonator"));
    }

    @Test
    void aCookieLookupFailureFailsClosedAndMarksTheSessionAsImpersonating() {
        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.impersonatorHeader()).thenReturn("x-ims-impersonator");
        org.apache.sling.api.SlingHttpServletRequest request =
                mock(org.apache.sling.api.SlingHttpServletRequest.class);
        org.apache.sling.api.resource.ResourceResolver resolver =
                mock(org.apache.sling.api.resource.ResourceResolver.class);
        when(resolver.getUserID()).thenReturn("alice");
        when(request.getResourceResolver()).thenReturn(resolver);
        when(request.getCookie("sling.sudo")).thenThrow(new IllegalStateException("no cookies"));

        Identity identity = Identity.resolve(request, settings);

        assertTrue(identity.impersonating());
        assertEquals("alice", identity.effectiveUser());
    }

    @Test
    void aClearedSudoCookieIsNotImpersonation() {
        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.impersonatorHeader()).thenReturn("x-ims-impersonator");
        org.apache.sling.api.SlingHttpServletRequest request =
                mock(org.apache.sling.api.SlingHttpServletRequest.class);
        org.apache.sling.api.resource.ResourceResolver resolver =
                mock(org.apache.sling.api.resource.ResourceResolver.class);
        when(resolver.getUserID()).thenReturn("alice");
        when(request.getResourceResolver()).thenReturn(resolver);

        for (String cleared : new String[] {"", "   ", "-", " - "}) {
            when(request.getCookie("sling.sudo")).thenReturn(
                    new javax.servlet.http.Cookie("sling.sudo", cleared));

            Identity identity = Identity.resolve(request, settings);

            assertFalse(identity.impersonating(), "cleared sudo value: '" + cleared + "'");
            assertFalse(identity.metadata().containsKey("impersonating"));
        }

        javax.servlet.http.Cookie nullValue = mock(javax.servlet.http.Cookie.class);
        when(nullValue.getValue()).thenReturn(null);
        when(request.getCookie("sling.sudo")).thenReturn(nullValue);
        assertFalse(Identity.resolve(request, settings).impersonating());
    }

    @Test
    void aDuplicateSudoCookieArrayFailsClosedToImpersonating() {
        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.impersonatorHeader()).thenReturn("x-ims-impersonator");
        org.apache.sling.api.SlingHttpServletRequest request =
                mock(org.apache.sling.api.SlingHttpServletRequest.class);
        org.apache.sling.api.resource.ResourceResolver resolver =
                mock(org.apache.sling.api.resource.ResourceResolver.class);
        when(resolver.getUserID()).thenReturn("bob");
        when(request.getResourceResolver()).thenReturn(resolver);
        when(request.getCookies()).thenReturn(new javax.servlet.http.Cookie[] {
                new javax.servlet.http.Cookie("sling.sudo", ""),
                new javax.servlet.http.Cookie("other-cookie", "x"),
                new javax.servlet.http.Cookie("sling.sudo", "true")
        });

        Identity identity = Identity.resolve(request, settings);

        assertTrue(identity.impersonating());
        assertEquals("bob", identity.effectiveUser());
    }

    @Test
    void anEmptyCookieArrayFallsBackToTheSingleCookieLookup() {
        org.apache.sling.api.resource.ResourceResolver resolver =
                mock(org.apache.sling.api.resource.ResourceResolver.class);
        when(resolver.getUserID()).thenReturn("bob");
        org.apache.sling.api.SlingHttpServletRequest request =
                mock(org.apache.sling.api.SlingHttpServletRequest.class);
        when(request.getResourceResolver()).thenReturn(resolver);
        when(request.getCookies()).thenReturn(new javax.servlet.http.Cookie[0]);
        when(request.getCookie("sling.sudo")).thenReturn(
                new javax.servlet.http.Cookie("sling.sudo", "true"));

        assertTrue(Identity.resolve(request, null).impersonating());
    }

    @Test
    void anUnreadableImpersonatorHeaderFailsClosed() {
        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.impersonatorHeader()).thenReturn("x-ims-impersonator");
        org.apache.sling.api.SlingHttpServletRequest request =
                mock(org.apache.sling.api.SlingHttpServletRequest.class);
        org.apache.sling.api.resource.ResourceResolver resolver =
                mock(org.apache.sling.api.resource.ResourceResolver.class);
        when(resolver.getUserID()).thenReturn("bob");
        when(request.getResourceResolver()).thenReturn(resolver);
        when(request.getHeader("x-ims-impersonator")).thenThrow(new IllegalStateException("boom"));

        Identity identity = Identity.resolve(request, settings);

        assertTrue(identity.impersonating());
        assertEquals("bob", identity.effectiveUser());
    }

    @Test
    void noIdentityAtAllProducesNoAuditMetadata() {
        assertTrue(Identity.none().metadata().isEmpty(),
                "an empty identity must not stamp a row with the word unknown");
    }
}
