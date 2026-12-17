// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.reauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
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

        // 3. Pending step-up with MATCHING expectedActor but missing or stale auth_time -> NOT marked verified
        OidcIdToken noAuthTime = new OidcIdToken("tok", NOW, NOW.plusSeconds(300),
                Map.of("iss", "https://idp.example", "sub", "alice"));
        Authentication noAuthTimeAuth = new OAuth2AuthenticationToken(
                new DefaultOidcUser(List.of(new SimpleGrantedAuthority("ROLE_OWNER")), noAuthTime),
                List.of(new SimpleGrantedAuthority("ROLE_OWNER")), "corp");
        when(owners.of(noAuthTimeAuth)).thenReturn(OwnerIdentity.of("oidc:alice"));
        MockHttpServletRequest missingReq = new MockHttpServletRequest("GET", "/login/oauth2/code/corp");
        MockHttpSession missingSession = new MockHttpSession();
        missingSession.setAttribute(ReauthSession.OIDC_PENDING_ATTR, Boolean.TRUE);
        missingSession.setAttribute(ReauthSession.OIDC_ACTOR_ATTR, "oidc:alice");
        missingSession.setAttribute(ReauthSession.OIDC_STARTED_AT_ATTR, NOW.minusSeconds(5));
        missingReq.setSession(missingSession);
        handler.onAuthenticationSuccess(missingReq, new MockHttpServletResponse(), noAuthTimeAuth);
        assertThat(ReauthSession.resolve(missingReq, OwnerIdentity.of("oidc:alice"), FIXED_CLOCK).verified()).isFalse();

        OidcIdToken staleAuthTime = new OidcIdToken("tok", NOW, NOW.plusSeconds(300),
                Map.of("iss", "https://idp.example", "sub", "alice", "auth_time", NOW.minusSeconds(7200)));
        Authentication staleAuth = new OAuth2AuthenticationToken(
                new DefaultOidcUser(List.of(new SimpleGrantedAuthority("ROLE_OWNER")), staleAuthTime),
                List.of(new SimpleGrantedAuthority("ROLE_OWNER")), "corp");
        when(owners.of(staleAuth)).thenReturn(OwnerIdentity.of("oidc:alice"));
        MockHttpServletRequest staleReq = new MockHttpServletRequest("GET", "/login/oauth2/code/corp");
        MockHttpSession staleSession = new MockHttpSession();
        staleSession.setAttribute(ReauthSession.OIDC_PENDING_ATTR, Boolean.TRUE);
        staleSession.setAttribute(ReauthSession.OIDC_ACTOR_ATTR, "oidc:alice");
        staleSession.setAttribute(ReauthSession.OIDC_STARTED_AT_ATTR, NOW.minusSeconds(5));
        staleReq.setSession(staleSession);
        handler.onAuthenticationSuccess(staleReq, new MockHttpServletResponse(), staleAuth);
        assertThat(ReauthSession.resolve(staleReq, OwnerIdentity.of("oidc:alice"), FIXED_CLOCK).verified()).isFalse();

        // 4. Pending step-up with MATCHING expectedActor, fresh auth_time, and valid returnTo -> marked verified
        OidcIdToken freshToken = new OidcIdToken("tok", NOW, NOW.plusSeconds(300),
                Map.of("iss", "https://idp.example", "sub", "alice", "auth_time", NOW.minusSeconds(2)));
        Authentication freshAuth = new OAuth2AuthenticationToken(
                new DefaultOidcUser(List.of(new SimpleGrantedAuthority("ROLE_OWNER")), freshToken),
                List.of(new SimpleGrantedAuthority("ROLE_OWNER")), "corp");
        when(owners.of(freshAuth)).thenReturn(OwnerIdentity.of("oidc:alice"));
        MockHttpServletRequest matchReq = new MockHttpServletRequest("GET", "/login/oauth2/code/corp");
        MockHttpSession matchSession = new MockHttpSession();
        matchSession.setAttribute(ReauthSession.OIDC_PENDING_ATTR, Boolean.TRUE);
        matchSession.setAttribute(ReauthSession.OIDC_ACTOR_ATTR, "oidc:alice");
        matchSession.setAttribute(ReauthSession.OIDC_STARTED_AT_ATTR, NOW.minusSeconds(5));
        matchSession.setAttribute(ReauthSession.OIDC_RETURN_ATTR, "/projects/DEMO/ci");
        matchReq.setSession(matchSession);
        MockHttpServletResponse matchResp = new MockHttpServletResponse();
        handler.onAuthenticationSuccess(matchReq, matchResp, freshAuth);
        assertThat(matchResp.getRedirectedUrl()).isEqualTo("/projects/DEMO/ci");
        assertThat(ReauthSession.resolve(matchReq, OwnerIdentity.of("oidc:alice"), FIXED_CLOCK).verified()).isTrue();
    }

    @Test
    @DisplayName("hasFreshAuthTime rejects null auth, non-OIDC principal, null ID token, future clock-skew auth_time, and enforces startedAt floor")
    void hasFreshAuthTimeBoundaries() {
        assertThat(OidcReauthSupport.hasFreshAuthTime(null, NOW, NOW)).isFalse();
        Authentication nonOidc = mock(Authentication.class);
        when(nonOidc.getPrincipal()).thenReturn("plain-user");
        assertThat(OidcReauthSupport.hasFreshAuthTime(nonOidc, NOW, NOW)).isFalse();

        org.springframework.security.oauth2.core.oidc.user.OidcUser nullTokenUser =
                mock(org.springframework.security.oauth2.core.oidc.user.OidcUser.class);
        when(nullTokenUser.getIdToken()).thenReturn(null);
        Authentication nullIdTokenAuth = mock(Authentication.class);
        when(nullIdTokenAuth.getPrincipal()).thenReturn(nullTokenUser);
        assertThat(OidcReauthSupport.hasFreshAuthTime(nullIdTokenAuth, NOW, NOW)).isFalse();

        OidcIdToken futureToken = new OidcIdToken("tok", NOW, NOW.plusSeconds(300),
                Map.of("iss", "https://idp.example", "sub", "alice", "auth_time", NOW.plusSeconds(120)));
        Authentication futureAuth = new OAuth2AuthenticationToken(
                new DefaultOidcUser(List.of(new SimpleGrantedAuthority("ROLE_OWNER")), futureToken),
                List.of(new SimpleGrantedAuthority("ROLE_OWNER")), "corp");
        assertThat(OidcReauthSupport.hasFreshAuthTime(futureAuth, NOW.minusSeconds(5), NOW)).isFalse();

        // startedAt null uses MAX_STEP_UP_AUTH_AGE floor; old startedAt leaves MAX_STEP_UP_AUTH_AGE as tighter floor
        OidcIdToken okToken = new OidcIdToken("tok", NOW, NOW.plusSeconds(300),
                Map.of("iss", "https://idp.example", "sub", "alice", "auth_time", NOW.minusSeconds(10)));
        Authentication okAuth = new OAuth2AuthenticationToken(
                new DefaultOidcUser(List.of(new SimpleGrantedAuthority("ROLE_OWNER")), okToken),
                List.of(new SimpleGrantedAuthority("ROLE_OWNER")), "corp");
        assertThat(OidcReauthSupport.hasFreshAuthTime(okAuth, null, NOW)).isTrue();
        assertThat(OidcReauthSupport.hasFreshAuthTime(okAuth, NOW.minusSeconds(600), NOW)).isTrue();
    }
}
