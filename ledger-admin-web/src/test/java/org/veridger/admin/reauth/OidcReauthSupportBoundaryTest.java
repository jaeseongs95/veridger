// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.reauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;
import org.veridger.admin.security.OwnerActorResolver;
import org.veridger.domain.value.OwnerIdentity;

/**
 * Security boundary tests for {@link OidcReauthSupport}: 2-arg authorization resolver, null base/session handling,
 * {@code max_age=0}/{@code prompt=login} step-up injection, actor binding verification on OIDC callback, and safe
 * fallback redirect when returnTo is absent or non-string.
 */
class OidcReauthSupportBoundaryTest {

    private static final Instant NOW = Instant.parse("2026-12-10T12:00:00Z");
    private static final Clock FIXED_CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    private static InMemoryClientRegistrationRepository registrations() {
        ClientRegistration reg = ClientRegistration.withRegistrationId("corp")
                .clientId("cid")
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
                .authorizationUri("https://idp.example/auth")
                .tokenUri("https://idp.example/token")
                .scope("openid")
                .build();
        return new InMemoryClientRegistrationRepository(reg);
    }

    @Test
    @DisplayName("authorizationRequestResolver handles 2-arg resolve, null base request, and pending step-up params")
    void resolverBoundaries() {
        OwnerActorResolver owners = mock(OwnerActorResolver.class);
        OidcReauthSupport support = new OidcReauthSupport(owners, FIXED_CLOCK);
        OAuth2AuthorizationRequestResolver resolver = support.authorizationRequestResolver(registrations());

        // Non-matching URI -> base == null -> returns null
        MockHttpServletRequest unrelated = new MockHttpServletRequest("GET", "/other");
        assertThat(resolver.resolve(unrelated)).isNull();

        // 2-arg resolve without pending step-up leaves max_age/prompt absent
        MockHttpServletRequest normalReq = new MockHttpServletRequest("GET", "/oauth2/authorization/corp");
        OAuth2AuthorizationRequest normalResolved = resolver.resolve(normalReq, "corp");
        assertThat(normalResolved).isNotNull();
        assertThat(normalResolved.getAdditionalParameters()).doesNotContainKeys("max_age", "prompt");

        // 2-arg resolve with pending step-up appends max_age=0 and prompt=login
        MockHttpSession pendingSession = new MockHttpSession();
        pendingSession.setAttribute(ReauthSession.OIDC_PENDING_ATTR, Boolean.TRUE);
        normalReq.setSession(pendingSession);
        OAuth2AuthorizationRequest stepUpResolved = resolver.resolve(normalReq, "corp");
        assertThat(stepUpResolved.getAdditionalParameters()).containsEntry("max_age", "0").containsEntry("prompt", "login");
    }

    @Test
    @DisplayName("successHandler verifies expected actor before marking step-up and falls back to /oauth for non-string returnTo")
    void successHandlerActorBindingAndFallback() throws Exception {
        OwnerActorResolver owners = mock(OwnerActorResolver.class);
        Authentication auth = mock(Authentication.class);
        when(owners.of(auth)).thenReturn(OwnerIdentity.of("oidc:alice"));
        OidcReauthSupport support = new OidcReauthSupport(owners, FIXED_CLOCK);
        AuthenticationSuccessHandler handler = support.successHandler();

        // 1. No session -> normal login redirects to /
        MockHttpServletRequest noSessionReq = new MockHttpServletRequest("GET", "/login/oauth2/code/corp");
        MockHttpServletResponse noSessionResp = new MockHttpServletResponse();
        handler.onAuthenticationSuccess(noSessionReq, noSessionResp, auth);
        assertThat(noSessionResp.getRedirectedUrl()).isEqualTo("/");

        // 2. Pending step-up with MISMATCHED expectedActor and non-String returnTo -> NOT marked verified, redirects to /oauth
        MockHttpServletRequest mismatchReq = new MockHttpServletRequest("GET", "/login/oauth2/code/corp");
        MockHttpSession mismatchSession = new MockHttpSession();
        mismatchSession.setAttribute(ReauthSession.OIDC_PENDING_ATTR, Boolean.TRUE);
        mismatchSession.setAttribute(ReauthSession.OIDC_ACTOR_ATTR, "oidc:bob");
        mismatchSession.setAttribute(ReauthSession.OIDC_RETURN_ATTR, 12345);
        mismatchReq.setSession(mismatchSession);
        MockHttpServletResponse mismatchResp = new MockHttpServletResponse();
        handler.onAuthenticationSuccess(mismatchReq, mismatchResp, auth);
        assertThat(mismatchResp.getRedirectedUrl()).isEqualTo("/oauth");
        assertThat(ReauthSession.resolve(mismatchReq, OwnerIdentity.of("oidc:alice"), FIXED_CLOCK).verified()).isFalse();

        // 3. Pending step-up with MATCHING expectedActor and valid returnTo -> marked verified, redirects to target
        MockHttpServletRequest matchReq = new MockHttpServletRequest("GET", "/login/oauth2/code/corp");
        MockHttpSession matchSession = new MockHttpSession();
        matchSession.setAttribute(ReauthSession.OIDC_PENDING_ATTR, Boolean.TRUE);
        matchSession.setAttribute(ReauthSession.OIDC_ACTOR_ATTR, "oidc:alice");
        matchSession.setAttribute(ReauthSession.OIDC_RETURN_ATTR, "/projects/DEMO/ci");
        matchReq.setSession(matchSession);
        MockHttpServletResponse matchResp = new MockHttpServletResponse();
        handler.onAuthenticationSuccess(matchReq, matchResp, auth);
        assertThat(matchResp.getRedirectedUrl()).isEqualTo("/projects/DEMO/ci");
        assertThat(ReauthSession.resolve(matchReq, OwnerIdentity.of("oidc:alice"), FIXED_CLOCK).verified()).isTrue();
    }
}
