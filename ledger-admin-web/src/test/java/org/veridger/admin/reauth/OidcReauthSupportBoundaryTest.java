// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.reauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import jakarta.servlet.http.Cookie;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.web.server.autoconfigure.ServerProperties;
import org.springframework.context.support.StaticMessageSource;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;
import org.springframework.web.servlet.i18n.FixedLocaleResolver;
import org.veridger.admin.security.CorrelatedAuthorizationRequestRepository;
import org.veridger.admin.security.OwnerActorResolver;
import org.veridger.admin.session.AdminSessionCookies;
import org.veridger.domain.value.OwnerIdentity;
import tools.jackson.databind.json.JsonMapper;

/**
 * The step-up re-authentication of {@link OidcReauthSupport} and the page that ends an OpenID Connect sign-in: the step-up
 * rides on the authorization request (the callback brings no session), it holds only for the same owner with an
 * {@code auth_time} after the start of the step-up and after the sign-in it re-authenticates, another identity signs the
 * browser out, and every completed sign-in answers with a page of this site that moves on to the target.
 */
class OidcReauthSupportBoundaryTest {

    private static final Instant NOW = Instant.parse("2026-12-10T12:00:00Z");
    private static final Clock FIXED_CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final String ALICE = "oidc:https://idp.example#alice";

    private final OwnerActorResolver owners = mock(OwnerActorResolver.class);
    private final CorrelatedAuthorizationRequestRepository repository = new CorrelatedAuthorizationRequestRepository(
            FIXED_CLOCK, new ServerProperties(), JsonMapper.builder().build());
    private final OidcReauthSupport support = new OidcReauthSupport(owners, FIXED_CLOCK,
            new AdminSessionCookies(new ServerProperties()), messages(), new FixedLocaleResolver(Locale.ENGLISH));

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    private static StaticMessageSource messages() {
        StaticMessageSource messages = new StaticMessageSource();
        messages.addMessage("login.continue.title", Locale.ENGLISH, "Signed in");
        messages.addMessage("login.continue.link", Locale.ENGLISH, "Continue");
        return messages;
    }

    private static InMemoryClientRegistrationRepository registrations() {
        return new InMemoryClientRegistrationRepository(ClientRegistration.withRegistrationId("corp")
                .clientId("cid")
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
                .authorizationUri("https://idp.example/auth")
                .tokenUri("https://idp.example/token")
                .scope("openid")
                .build());
    }

    private static Authentication oidc(@Nullable Instant authTime) {
        Map<String, Object> claims = new HashMap<>(Map.of("iss", "https://idp.example", "sub", "alice"));
        if (authTime != null) {
            claims.put("auth_time", authTime);
        }
        OidcIdToken token = new OidcIdToken("tok", NOW.minusSeconds(1), NOW.plusSeconds(300), claims);
        return new OAuth2AuthenticationToken(new DefaultOidcUser(List.of(new SimpleGrantedAuthority("ROLE_OWNER")), token),
                List.of(new SimpleGrantedAuthority("ROLE_OWNER")), "corp");
    }

    private static MockHttpSession pendingStepUp(String actor, @Nullable Object returnTo) {
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(ReauthSession.OIDC_PENDING_ATTR, Boolean.TRUE);
        session.setAttribute(ReauthSession.OIDC_ACTOR_ATTR, actor);
        session.setAttribute(ReauthSession.OIDC_RETURN_ATTR, returnTo);
        return session;
    }

    /** Starts a sign-in from {@code session} (null: none) and returns the callback request that comes back for it. */
    private MockHttpServletRequest callbackOf(@Nullable MockHttpSession session) {
        MockHttpServletRequest start = new MockHttpServletRequest("GET", "/oauth2/authorization/corp");
        if (session != null) {
            start.setSession(session);
        }
        OAuth2AuthorizationRequest request = Objects.requireNonNull(
                support.authorizationRequestResolver(registrations()).resolve(start, "corp"));
        MockHttpServletResponse started = new MockHttpServletResponse();
        repository.saveAuthorizationRequest(request, start, started);
        String line = Objects.requireNonNull(started.getHeader(HttpHeaders.SET_COOKIE));
        MockHttpServletRequest callback = new MockHttpServletRequest("GET", "/login/oauth2/code/corp");
        callback.setParameter("state", Objects.requireNonNull(request.getState()));
        callback.setCookies(new Cookie(CorrelatedAuthorizationRequestRepository.cookieName(request.getState()),
                line.substring(line.indexOf('=') + 1, line.indexOf(';'))));
        // the cross-site callback brings no session cookie: what the session held must ride on the request
        repository.removeAuthorizationRequest(callback, new MockHttpServletResponse());
        return callback;
    }

    private MockHttpServletResponse complete(MockHttpServletRequest callback, Authentication authentication)
            throws Exception {
        when(owners.of(authentication)).thenReturn(OwnerIdentity.of(ALICE));
        MockHttpServletResponse response = new MockHttpServletResponse();
        AuthenticationSuccessHandler handler = support.successHandler();
        handler.onAuthenticationSuccess(callback, response, authentication);
        return response;
    }

    private static boolean verified(MockHttpServletRequest callback) {
        return ReauthSession.resolve(callback, OwnerIdentity.of(ALICE), FIXED_CLOCK).verified();
    }

    @Test
    @DisplayName("a pending step-up adds max_age=0 and prompt=login, moves into the authorization request with the auth_time of the current sign-in, and leaves the session; a plain sign-in carries none")
    void theStepUpRidesOnTheAuthorizationRequest() {
        OAuth2AuthorizationRequestResolver resolver = support.authorizationRequestResolver(registrations());
        assertThat(resolver.resolve(new MockHttpServletRequest("GET", "/other"))).isNull();

        OAuth2AuthorizationRequest plain = Objects.requireNonNull(
                resolver.resolve(new MockHttpServletRequest("GET", "/oauth2/authorization/corp"), "corp"));
        assertThat(plain.getAdditionalParameters()).doesNotContainKeys("max_age", "prompt");
        assertThat(OidcReauthSupport.StepUp.readFrom(plain.getAttributes())).isNull();
        assertThat(plain.getAttributes().keySet()).noneMatch(name -> name.startsWith(OidcReauthSupport.STEP_UP_ATTRIBUTE));

        SecurityContextHolder.getContext().setAuthentication(oidc(NOW.minusSeconds(900)));
        MockHttpSession session = pendingStepUp(ALICE, "/projects/DEMO/ci");
        MockHttpServletRequest start = new MockHttpServletRequest("GET", "/oauth2/authorization/corp");
        start.setSession(session);
        OAuth2AuthorizationRequest stepUp = Objects.requireNonNull(resolver.resolve(start));

        assertThat(stepUp.getAdditionalParameters()).containsEntry("max_age", "0").containsEntry("prompt", "login");
        assertThat(stepUp.getAttributes().values()).allMatch(String.class::isInstance);
        assertThat(OidcReauthSupport.StepUp.readFrom(stepUp.getAttributes())).isEqualTo(
                new OidcReauthSupport.StepUp(ALICE, "/projects/DEMO/ci", NOW, NOW.minusSeconds(900)));
        assertThat(session.getAttribute(ReauthSession.OIDC_PENDING_ATTR)).isNull();
        assertThat(session.getAttribute(ReauthSession.OIDC_ACTOR_ATTR)).isNull();
        assertThat(session.getAttribute(ReauthSession.OIDC_RETURN_ATTR)).isNull();

        // a page to return to that leaves this site becomes the default page
        MockHttpServletRequest hijack = new MockHttpServletRequest("GET", "/oauth2/authorization/corp");
        hijack.setSession(pendingStepUp(ALICE, "//evil.example/hijack"));
        assertThat(OidcReauthSupport.StepUp.readFrom(Objects.requireNonNull(resolver.resolve(hijack)).getAttributes()))
                .isNotNull().extracting(OidcReauthSupport.StepUp::returnTo).isEqualTo("/oauth");
    }

    @Test
    @DisplayName("a sign-in without a step-up answers 200 with a page of this site that refreshes to the start page and links to it, never a redirect")
    void aSignInEndsOnAPageOfThisSite() throws Exception {
        MockHttpServletResponse response = complete(callbackOf(null), oidc(NOW));

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getRedirectedUrl()).isNull();
        assertThat(response.getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
        assertThat(response.getContentAsString()).contains("<meta http-equiv=\"refresh\" content=\"0;url=/\">")
                .contains("<a href=\"/\">Continue</a>").contains("lang=\"en\"");
    }

    @Test
    @DisplayName("the step-up of the same owner with an auth_time after its start and after the sign-in it re-authenticates is verified and continues to the page it came from, escaped")
    void aFreshStepUpIsVerified() throws Exception {
        SecurityContextHolder.getContext().setAuthentication(oidc(NOW.minusSeconds(900)));
        MockHttpServletRequest callback = callbackOf(
                pendingStepUp(ALICE, "/projects/DEMO/ci?a=1&b=2&reauthError=OIDC_AUTH_TIME_STALE"));
        SecurityContextHolder.clearContext();

        MockHttpServletResponse response = complete(callback, oidc(NOW.minusSeconds(2)));

        assertThat(verified(callback)).isTrue();
        assertThat(response.getContentAsString()).contains("content=\"0;url=/projects/DEMO/ci?a=1&amp;b=2\"");
        assertThat(response.getContentAsString()).doesNotContain("reauthError");
    }

    @Test
    @DisplayName("a provider that answers the step-up from its existing session repeats the auth_time of the sign-in, which is refused even inside the clock skew; so are a missing and a stale auth_time")
    void anAuthTimeThatIsNotANewAuthenticationIsRefused() throws Exception {
        Instant signedIn = NOW.minusSeconds(30);
        for (Authentication answer : List.of(oidc(signedIn), oidc(null), oidc(NOW.minusSeconds(7200)))) {
            SecurityContextHolder.getContext().setAuthentication(oidc(signedIn));
            MockHttpServletRequest callback = callbackOf(pendingStepUp(ALICE, "/oauth"));
            SecurityContextHolder.clearContext();

            MockHttpServletResponse response = complete(callback, answer);

            assertThat(verified(callback)).as("verified by %s", answer).isFalse();
            assertThat(response.getContentAsString()).contains("url=/oauth?reauthError=OIDC_AUTH_TIME_STALE");
        }
    }

    @Test
    @DisplayName("a step-up answered by another identity is not verified and signs the browser out to the login page")
    void anotherIdentitySignsTheBrowserOut() throws Exception {
        MockHttpServletRequest callback = callbackOf(pendingStepUp("oidc:https://idp.example#bob", "/oauth"));
        MockHttpSession session = new MockHttpSession();
        callback.setSession(session);

        MockHttpServletResponse response = complete(callback, oidc(NOW.minusSeconds(2)));

        assertThat(response.getRedirectedUrl()).isEqualTo("/login?error=OIDC_OTHER_ACCOUNT");
        assertThat(session.isInvalid()).isTrue();
        assertThat(response.getHeaders(HttpHeaders.SET_COOKIE))
                .anyMatch(line -> line.startsWith(AdminSessionCookies.COOKIE_NAME + "=;"));
    }

    @Test
    @DisplayName("hasFreshAuthTime: without prior auth_time pre-request tokens before the step-up second are refused, with prior auth_time the minimal skew floor is inclusive and prior itself is refused, and future auth_time beyond skew or non-OIDC principals are refused")
    void hasFreshAuthTimeBoundaries() {
        Instant started = NOW.minusSeconds(10);
        OidcReauthSupport.StepUp noPrior = new OidcReauthSupport.StepUp(ALICE, "/oauth", started, null);
        Instant stepUpSecond = started.truncatedTo(ChronoUnit.SECONDS);
        assertThat(OidcReauthSupport.hasFreshAuthTime(oidc(stepUpSecond), noPrior, NOW)).isTrue();
        assertThat(OidcReauthSupport.hasFreshAuthTime(oidc(stepUpSecond.minusSeconds(1)), noPrior, NOW)).isFalse();

        Instant prior = NOW.minusSeconds(20);
        OidcReauthSupport.StepUp withPrior = new OidcReauthSupport.StepUp(ALICE, "/oauth", started, prior);
        Instant floor = started.minus(OidcReauthSupport.AUTH_TIME_CLOCK_SKEW);
        assertThat(OidcReauthSupport.hasFreshAuthTime(oidc(floor), withPrior, NOW)).isTrue();
        assertThat(OidcReauthSupport.hasFreshAuthTime(oidc(floor.minusSeconds(1)), withPrior, NOW)).isFalse();
        assertThat(OidcReauthSupport.hasFreshAuthTime(oidc(prior), withPrior, NOW)).isFalse();

        Instant priorNear = floor.plusSeconds(1);
        OidcReauthSupport.StepUp withPriorInsideFloor = new OidcReauthSupport.StepUp(ALICE, "/oauth", started, priorNear);
        assertThat(OidcReauthSupport.hasFreshAuthTime(oidc(priorNear), withPriorInsideFloor, NOW)).isFalse();
        assertThat(OidcReauthSupport.hasFreshAuthTime(oidc(priorNear.plusSeconds(1)), withPriorInsideFloor, NOW)).isTrue();

        assertThat(OidcReauthSupport.hasFreshAuthTime(oidc(NOW.plus(OidcReauthSupport.AUTH_TIME_CLOCK_SKEW)
                .plusSeconds(1)), noPrior, NOW)).isFalse();
        Authentication plain = mock(Authentication.class);
        when(plain.getPrincipal()).thenReturn("plain-user");
        assertThat(OidcReauthSupport.hasFreshAuthTime(plain, noPrior, NOW)).isFalse();
    }

    @Test
    @DisplayName("a step-up travels as text attributes and comes back equal, with and without the auth_time of the prior "
            + "sign-in; attributes that carry only a part of one, or a time that is not one, are no step-up")
    void aStepUpComesBackFromItsTextAttributes() {
        OidcReauthSupport.StepUp withPrior = new OidcReauthSupport.StepUp(ALICE, "/oauth", NOW, NOW.minusSeconds(30));
        OidcReauthSupport.StepUp noPrior = new OidcReauthSupport.StepUp(ALICE, "/oauth", NOW, null);
        for (OidcReauthSupport.StepUp stepUp : java.util.List.of(withPrior, noPrior)) {
            java.util.Map<String, Object> attributes = new java.util.LinkedHashMap<>();
            stepUp.writeTo(attributes);
            assertThat(attributes.values()).allMatch(String.class::isInstance);
            assertThat(OidcReauthSupport.StepUp.readFrom(attributes)).isEqualTo(stepUp);
        }

        java.util.Map<String, Object> written = new java.util.LinkedHashMap<>();
        withPrior.writeTo(written);
        for (String name : java.util.List.copyOf(written.keySet())) {
            java.util.Map<String, Object> part = new java.util.LinkedHashMap<>(written);
            part.remove(name);
            boolean onlyPriorMissing = name.endsWith(".priorAuthTime");
            assertThat(OidcReauthSupport.StepUp.readFrom(part)).as("without %s", name)
                    .isEqualTo(onlyPriorMissing ? noPrior : null);
        }
        java.util.Map<String, Object> badTime = new java.util.LinkedHashMap<>(written);
        badTime.put(OidcReauthSupport.STEP_UP_ATTRIBUTE + ".startedAt", "yesterday");
        assertThat(OidcReauthSupport.StepUp.readFrom(badTime)).isNull();
    }

    @Test
    @DisplayName("a pending OIDC step-up is consumed by exactly one concurrent authorization request")
    void pendingStepUpIsConsumedOnceConcurrently() throws Exception {
        OAuth2AuthorizationRequestResolver resolver = support.authorizationRequestResolver(registrations());
        MockHttpSession session = pendingStepUp(ALICE, "/oauth");
        java.util.concurrent.CyclicBarrier start = new java.util.concurrent.CyclicBarrier(2);
        java.util.concurrent.atomic.AtomicInteger stepUpRequests = new java.util.concurrent.atomic.AtomicInteger();
        Runnable attempt = () -> {
            MockHttpServletRequest req = new MockHttpServletRequest("GET", "/oauth2/authorization/corp");
            req.setSession(session);
            try {
                start.await();
                OAuth2AuthorizationRequest resolved = resolver.resolve(req);
                if (resolved != null && OidcReauthSupport.StepUp.readFrom(resolved.getAttributes()) != null) {
                    stepUpRequests.incrementAndGet();
                }
            } catch (InterruptedException | java.util.concurrent.BrokenBarrierException ex) {
                Thread.currentThread().interrupt();
                throw new RuntimeException(ex);
            }
        };
        Thread first = Thread.ofVirtual().start(attempt);
        Thread second = Thread.ofVirtual().start(attempt);
        first.join();
        second.join();
        assertThat(stepUpRequests.get()).isEqualTo(1);
        assertThat(session.getAttribute(ReauthSession.OIDC_PENDING_ATTR)).isNull();
        assertThat(session.getAttribute(ReauthSession.OIDC_ACTOR_ATTR)).isNull();
        assertThat(session.getAttribute(ReauthSession.OIDC_RETURN_ATTR)).isNull();
    }
}
