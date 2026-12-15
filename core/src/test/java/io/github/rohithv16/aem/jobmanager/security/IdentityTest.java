package io.github.rohithv16.aem.jobmanager.security;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * F7.5: both identities and the fail-closed IMS binding.
 */
class IdentityTest {

    @Test
    void anOrdinaryRequestHasOneIdentity() {
        Identity identity = Identity.of("alice", null, null, null);
        assertFalse(identity.impersonating());
        assertEquals("alice", identity.effectiveUser());
        assertEquals("alice", identity.authenticatedAs());
        assertEquals("alice", identity.actor());
        assertEquals("alice", identity.metadata().get("effectiveUser"));
        assertFalse(identity.metadata().containsKey("impersonating"));
    }

    @Test
    void anImpersonatedRequestNamesBothPrincipalsInTheActor() {
        Identity identity = Identity.of("alice", "ORG-1", "admin@adobe.com", "admin@adobe.com");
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
        assertFalse(Identity.of("alice", null, null, "alice").impersonating());
    }

    @Test
    void theEffectiveUserFallbackIsUnknownNotNull() {
        assertEquals("unknown", Identity.of(null, null, null, null).effectiveUser());
        assertEquals("unknown", Identity.none().actor());
    }

    @Test
    void noConfiguredOrgMeansNoEnforcement() {
        JobManagerSettings settings = settings("", Set.of(), false);
        Identity.Binding binding = Identity.bind(Identity.of("alice", null, null, null), settings);
        assertTrue(binding.allowed());
        assertFalse(binding.bypassed());
    }

    @Test
    void aMismatchedOrgIsDenied() {
        JobManagerSettings settings = settings("ORG-1", Set.of(), false);
        Identity.Binding binding = Identity.bind(
                Identity.of("alice", "ORG-2", "alice@adobe.com", null), settings);
        assertFalse(binding.allowed());
        assertEquals("IMS_ORG_DENIED", binding.code());
    }

    @Test
    void aMatchingOrgIsAllowed() {
        JobManagerSettings settings = settings("ORG-1", Set.of("adobe.com"), false);
        assertTrue(Identity.bind(Identity.of("alice", "ORG-1", "alice@adobe.com", null), settings)
                .allowed());
    }

    @Test
    void aMissingClaimIsDeniedWhenAnOrgIsBound() {
        JobManagerSettings settings = settings("ORG-1", Set.of(), false);
        Identity.Binding binding = Identity.bind(Identity.of("alice", null, null, null), settings);
        assertFalse(binding.allowed());
        assertEquals("IMS_CLAIM_MISSING", binding.code());
    }

    @Test
    void claimHeadersAreTruncatedAndControlCharactersStripped() {
        String huge = "a".repeat(5_000);
        Identity identity = Identity.of("alice", "ORG\r\n-1", "alice@adobe.com\nX-Injected: 1",
                "support\r\n@adobe.com");
        assertEquals("ORG-1", identity.imsOrg());
        assertEquals("alice@adobe.comX-Injected: 1", identity.imsEmail());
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
    void impersonatingWithoutAnEmailClaimAuthenticatesAsTheImpersonator() {
        Identity identity = Identity.of("alice", null, null, "support@adobe.com");
        assertTrue(identity.impersonating());
        assertEquals("alice", identity.effectiveUser());
        assertEquals("support@adobe.com", identity.authenticatedAs(),
                "the credential belongs to the impersonator, not the impersonated user");
        assertEquals("support@adobe.com", identity.impersonator());
        assertFalse(identity.imsBound());
    }

    @Test
    void aMissingEmailClaimIsDeniedWhenDomainsAreConfigured() {
        JobManagerSettings settings = settings("ORG-1", Set.of("adobe.com"), false);

        Identity.Binding binding = Identity.bind(
                Identity.of("alice", "ORG-1", null, null), settings);

        assertFalse(binding.allowed(), "a missing email claim must not skip the domain allowlist");
        assertEquals("IMS_CLAIM_MISSING", binding.code());
    }

    @Test
    void theDevBypassAllowsAMissingClaimAndSaysSo() {
        JobManagerSettings settings = settings("ORG-1", Set.of(), true);
        Identity.Binding binding = Identity.bind(Identity.of("alice", null, null, null), settings);
        assertTrue(binding.allowed());
        assertTrue(binding.bypassed(), "the bypass must be visible, not silent");
        assertNull(binding.code());
    }

    @Test
    void anEmailOutsideTheAllowedDomainsIsDenied() {
        JobManagerSettings settings = settings("ORG-1", Set.of("adobe.com"), false);
        Identity.Binding binding = Identity.bind(
                Identity.of("alice", "ORG-1", "alice@example.com", null), settings);
        assertFalse(binding.allowed());
        assertEquals("IMS_DOMAIN_DENIED", binding.code());
    }

    @Test
    void domainExtractionIsCaseInsensitiveAndNullSafe() {
        assertEquals("adobe.com", Identity.domain("A@Adobe.COM"));
        assertNull(Identity.domain("no-at-sign"));
        assertNull(Identity.domain("trailing@"));
        assertNull(Identity.domain(null));
    }

    // --- the remaining claim and binding arms ----------------------------------------------------

    @Test
    void anOrgClaimAloneOrAnEmailClaimAloneIsEnoughToCountAsBound() {
        assertTrue(Identity.of("alice", "ORG-1", null, null).imsBound(),
                "an org claim alone proves the request came through IMS");
        assertEquals("alice", Identity.of("alice", "ORG-1", null, null).authenticatedAs(),
                "with no email the resolver user is the best available attribution");
        assertTrue(Identity.of("alice", null, "alice@adobe.com", null).imsBound());
        assertFalse(Identity.of("alice", null, null, null).imsBound());
    }

    @Test
    void aBlankClaimIsNoClaimAtAll() {
        Identity identity = Identity.of("alice", "   ", "  ", "   ");
        assertFalse(identity.imsBound());
        assertEquals("alice", identity.authenticatedAs(), "a whitespace header is not an identity");
        assertEquals("alice", identity.effectiveUser());
    }

    @Test
    void aRequestWithNoRequestAtAllResolvesToNoIdentity() {
        Identity identity = Identity.resolve(null, settings("ORG-1", Set.of(), false));

        assertNull(identity.effectiveUser());
        assertEquals("unknown", identity.actor(), "no identity still prints an actor, never a blank");
        assertFalse(identity.imsBound());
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
        assertFalse(identity.imsBound(), "an unconfigured header name cannot be read as a claim");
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
        assertFalse(identity.imsBound());
    }

    @Test
    void noIdentityAtAllProducesNoAuditMetadata() {
        assertTrue(Identity.none().metadata().isEmpty(),
                "an empty identity must not stamp a row with the word unknown");
    }

    @Test
    void anEmailClaimWithoutAnOrgClaimIsDenied() {
        JobManagerSettings settings = settings("ORG-1", Set.of(), false);

        Identity.Binding binding = Identity.bind(
                Identity.of("alice", null, "alice@adobe.com", null), settings);

        // imsBound() is true when *either* claim arrives, so an email-only request used to skip the
        // organisation comparison entirely and be allowed: the binding was satisfied without ever
        // naming the allowed org. Configuring an org now requires that claim.
        assertFalse(binding.allowed(), "an email claim alone does not satisfy an org binding");
        assertEquals("IMS_CLAIM_MISSING", binding.code());
    }

    @Test
    void anEmailWithNoDomainIsDeniedWhenDomainsAreRestricted() {
        JobManagerSettings settings = settings("ORG-1", Set.of("adobe.com"), false);

        Identity.Binding binding = Identity.bind(
                Identity.of("alice", "ORG-1", "not-an-email", null), settings);

        assertFalse(binding.allowed());
        assertEquals("IMS_DOMAIN_DENIED", binding.code());
    }

    @Test
    void anEmailClaimWithNoDomainListIsAccepted() {
        JobManagerSettings settings = settings("ORG-1", Set.of(), false);
        when(settings.imsOrgHeader()).thenReturn("x-ims-org");

        assertTrue(Identity.bind(Identity.of("alice", "ORG-1", "alice@example.com", null), settings)
                .allowed(), "an empty allowlist means the domain rule is off");
    }

    @Test
    void noSettingsMeansNoBindingAndNoReportedEnforcement() {
        Identity identity = Identity.of("alice", null, null, null);

        assertTrue(Identity.bind(identity, null).allowed());

        java.util.Map<String, Object> report = Identity.bindingReport(identity, null);
        assertEquals(Boolean.FALSE, report.get("enforced"));
        assertNull(report.get("allowedOrg"));
        assertEquals(Boolean.FALSE, report.get("bypassAllowed"));
    }

    @Test
    void theBindingReportNamesTheEnforcedOrgWhenOneIsConfigured() {
        JobManagerSettings settings = settings("ORG-1", Set.of(), true);

        java.util.Map<String, Object> report = Identity.bindingReport(
                Identity.of("alice", "ORG-1", "alice@adobe.com", null), settings);

        assertEquals(Boolean.TRUE, report.get("enforced"));
        assertEquals("ORG-1", report.get("allowedOrg"));
        assertEquals(Boolean.TRUE, report.get("claimPresent"));
        assertEquals(Boolean.TRUE, report.get("bypassAllowed"));
    }

    @Test
    void aBlankConfiguredOrgIsReportedAsNotEnforced() {
        java.util.Map<String, Object> report = Identity.bindingReport(
                Identity.of("alice", null, null, null), settings("   ", Set.of(), false));

        assertEquals(Boolean.FALSE, report.get("enforced"));
        assertNull(report.get("allowedOrg"));
    }

    private static JobManagerSettings settings(String org, Set<String> domains, boolean bypass) {
        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.allowedImsOrg()).thenReturn(org);
        when(settings.allowedEmailDomains()).thenReturn(domains);
        when(settings.allowImsBypass()).thenReturn(bypass);
        return settings;
    }
}
