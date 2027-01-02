// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.reauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import jakarta.servlet.http.Cookie;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Callable;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.web.server.autoconfigure.ServerProperties;
import org.springframework.context.MessageSource;
import org.springframework.context.support.StaticMessageSource;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.client.authentication.OAuth2LoginAuthenticationToken;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationExchange;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationResponse;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.security.web.savedrequest.HttpSessionRequestCache;
import org.springframework.security.web.savedrequest.RequestCache;
import org.springframework.web.servlet.LocaleResolver;
import org.springframework.web.servlet.i18n.FixedLocaleResolver;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.AdminTestBeans;
import org.veridger.admin.security.CorrelatedAuthorizationRequestRepository;
import org.veridger.admin.security.OwnerActorResolver;
import org.veridger.admin.session.AdminSessionCookies;
import org.veridger.application.admin.AdminSessionService;
import org.veridger.domain.value.OwnerIdentity;
import tools.jackson.databind.json.JsonMapper;

/**
 * The step-up re-authentication of {@link OidcReauthSupport} and the page that ends an OpenID Connect sign-in: the step-up
 * rides on the authorization request (the callback brings no session), it holds only for the same owner with an
 * {@code auth_time} after the start of the step-up and after the sign-in it re-authenticates, a refused one fails before
 * anything of it is stored and leaves the browser signed in as it was, and every completed sign-in or refused step-up answers
 * with a page of this site that moves on to the target.
 */
@VeridgerKind("UNIT")
class OidcReauthSupportBoundaryTest {

    private static final Instant NOW = Instant.parse("2026-12-10T12:00:00Z");
    private static final Clock FIXED_CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final String ALICE = "oidc:https://idp.example#alice";

    private final OwnerActorResolver owners = mock(OwnerActorResolver.class);
    private final AdminSessionService sessions = mock(AdminSessionService.class);
    private final CorrelatedAuthorizationRequestRepository repository = new CorrelatedAuthorizationRequestRepository(
            FIXED_CLOCK, new ServerProperties(), JsonMapper.builder().build(), new SecureRandom());
    @AutoClose
    private final AdminTestBeans beans = new AdminTestBeans();
    private final OidcReauthSupport support = beans.open(givens -> {
        givens.registerBean(OwnerActorResolver.class, () -> owners);
        givens.registerBean(Clock.class, () -> FIXED_CLOCK);
        givens.registerBean(AdminSessionService.class, () -> sessions);
        givens.registerBean("messageSource", MessageSource.class, OidcReauthSupportBoundaryTest::messages);
        givens.registerBean(LocaleResolver.class, () -> new FixedLocaleResolver(Locale.ENGLISH));
        givens.registerBean(RequestCache.class, HttpSessionRequestCache::new);
    }, OidcReauthSupport.class).getBean(OidcReauthSupport.class);

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    private static StaticMessageSource messages() {
        StaticMessageSource messages = new StaticMessageSource();
        messages.addMessage("login.continue.title", Locale.ENGLISH, "Signed in");
        messages.addMessage("login.continue.link", Locale.ENGLISH, "Continue");
        messages.addMessage("reauth.oidc.authTimeStale", Locale.ENGLISH, "No fresh sign-in");
        messages.addMessage("reauth.oidc.otherAccount", Locale.ENGLISH, "Another account");
        return messages;
    }

    private static ClientRegistration registration() {
        return ClientRegistration.withRegistrationId("corp")
                .clientId("cid")
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
                .authorizationUri("https://idp.example/auth")
                .tokenUri("https://idp.example/token")
                .scope("openid")
                .build();
    }

    private static InMemoryClientRegistrationRepository registrations() {
        return new InMemoryClientRegistrationRepository(registration());
    }

    private static OAuth2AuthenticationToken oidc(@Nullable Instant authTime) {
        Map<String, Object> claims = new HashMap<>(Map.of("iss", "https://idp.example", "sub", "alice"));
        if (authTime != null) {
            claims.put("auth_time", authTime);
        }
        OidcIdToken token = new OidcIdToken("tok", NOW.minusSeconds(1), NOW.plusSeconds(300), claims);
        return new OAuth2AuthenticationToken(new DefaultOidcUser(List.of(new SimpleGrantedAuthority("ROLE_OWNER")), token),
                List.of(new SimpleGrantedAuthority("ROLE_OWNER")), "corp");
    }

    private static MockHttpSession pendingStepUp(String actor, String returnTo) {
        MockHttpSession session = new MockHttpSession();
        ReauthSession.requestOidc(session, OwnerIdentity.of(actor), returnTo);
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

    /**
     * Ends the callback with the identity the provider proved, as the login filter does: the result of the sign-in first, then
     * the success handler, or the failure handler when there is no result.
     */
    private MockHttpServletResponse complete(MockHttpServletRequest callback, OAuth2AuthenticationToken proved)
            throws Exception {
        when(owners.of(any())).thenReturn(OwnerIdentity.of(ALICE));
        OAuth2AuthorizationRequest request = Objects.requireNonNull(
                CorrelatedAuthorizationRequestRepository.taken(callback));
        OAuth2AuthorizationResponse answer = OAuth2AuthorizationResponse.success("a-code")
                .redirectUri(Objects.requireNonNull(request.getRedirectUri()))
                .state(Objects.requireNonNull(request.getState())).build();
        MockHttpServletResponse response = new MockHttpServletResponse();
        OAuth2AuthenticationToken signedIn;
        try {
            signedIn = support.signInResult(new OAuth2LoginAuthenticationToken(registration(),
                    new OAuth2AuthorizationExchange(request, answer), Objects.requireNonNull(proved.getPrincipal()),
                    proved.getAuthorities(), new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, "access",
                            NOW.minusSeconds(1), NOW.plusSeconds(300))));
        } catch (AuthenticationException refused) {
            support.failureHandler((_, _, other) -> {
                throw new AssertionError("not a refused step-up", other);
            }).onAuthenticationFailure(callback, response, refused);
            return response;
        }
        assertThat(signedIn).isEqualTo(proved);
        support.successHandler().onAuthenticationSuccess(callback, response, signedIn);
        return response;
    }

    private static boolean verified(MockHttpServletRequest callback) {
        return ReauthSession.resolve(callback, OwnerIdentity.of(ALICE), FIXED_CLOCK).verified();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7321")
    @Test
    @DisplayName("a pending step-up adds max_age=0 and prompt=login, moves into the authorization request with the auth_time of the "
            + "current sign-in, and leaves the session; a plain sign-in carries none")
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
        session.setAttribute(AdminSessionCookies.FAMILY_ID_ATTR, "family-1");
        MockHttpServletRequest start = new MockHttpServletRequest("GET", "/oauth2/authorization/corp");
        start.setSession(session);
        OAuth2AuthorizationRequest stepUp = Objects.requireNonNull(resolver.resolve(start));

        assertThat(stepUp.getAdditionalParameters()).containsEntry("max_age", "0").containsEntry("prompt", "login");
        assertThat(stepUp.getAttributes().values()).allMatch(String.class::isInstance);
        assertThat(OidcReauthSupport.StepUp.readFrom(stepUp.getAttributes())).isEqualTo(
                new OidcReauthSupport.StepUp(ALICE, "/projects/DEMO/ci", NOW, NOW.minusSeconds(900), "family-1"));
        assertThat(session.getAttribute(ReauthSession.OIDC_PENDING_ATTR)).isNull();

        // a page to return to that leaves this site becomes the default page
        MockHttpServletRequest hijack = new MockHttpServletRequest("GET", "/oauth2/authorization/corp");
        hijack.setSession(pendingStepUp(ALICE, "//evil.example/hijack"));
        assertThat(OidcReauthSupport.StepUp.readFrom(Objects.requireNonNull(resolver.resolve(hijack)).getAttributes()))
                .isNotNull().extracting(OidcReauthSupport.StepUp::returnTo).isEqualTo("/oauth");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7322")
    @Test
    @DisplayName("a sign-in without a step-up answers 200 with a page of this site that refreshes to the start page and links to it, "
            + "never a redirect")
    void aSignInEndsOnAPageOfThisSite() throws Exception {
        MockHttpServletResponse response = complete(callbackOf(null), oidc(NOW));

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getRedirectedUrl()).isNull();
        assertThat(response.getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store, no-transform");
        assertThat(response.getContentAsString()).contains("<meta http-equiv=\"refresh\" content=\"0;url=/\">")
                .contains("<a href=\"/\">Continue</a>").contains("lang=\"en\"");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7323")
    @Test
    @DisplayName("the step-up of the same owner with an auth_time after its start and after the sign-in it re-authenticates is verified "
            + "and continues to the page it came from, escaped")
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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7324")
    @Test
    @DisplayName("an accepted step-up ends the session family it was started in when the callback got another one, and leaves the family "
            + "alone when the callback came back to the same session")
    void anAcceptedStepUpReplacesTheFamilyItContinues() throws Exception {
        for (String familyOfCallback : List.of("family-2", "family-1")) {
            MockHttpSession started = pendingStepUp(ALICE, "/oauth");
            started.setAttribute(AdminSessionCookies.FAMILY_ID_ATTR, "family-1");
            MockHttpServletRequest callback = callbackOf(started);
            Objects.requireNonNull(callback.getSession()).setAttribute(AdminSessionCookies.FAMILY_ID_ATTR,
                    familyOfCallback);

            complete(callback, oidc(NOW));

            assertThat(verified(callback)).isTrue();
        }
        verify(sessions).revokeOnLogout("family-1", null);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7325")
    @Test
    @DisplayName("a provider that answers the step-up from its existing session repeats the auth_time of the sign-in, which is refused "
            + "even inside the clock skew; so are a missing and a stale auth_time, and none of them makes a session or a cookie")
    void anAuthTimeThatIsNotANewAuthenticationIsRefused() throws Exception {
        Instant signedIn = NOW.minusSeconds(30);
        for (OAuth2AuthenticationToken answer : List.of(oidc(signedIn), oidc(null), oidc(NOW.minusSeconds(7200)))) {
            SecurityContextHolder.getContext().setAuthentication(oidc(signedIn));
            MockHttpServletRequest callback = callbackOf(pendingStepUp(ALICE, "/oauth"));
            SecurityContextHolder.clearContext();

            MockHttpServletResponse response = complete(callback, answer);

            assertThat(verified(callback)).as("verified by %s", answer).isFalse();
            assertThat(callback.getSession(false)).as("a session made for %s", answer).isNull();
            assertThat(response.getHeaders(HttpHeaders.SET_COOKIE)).isEmpty();
            assertThat(response.getContentAsString()).contains("url=/oauth?reauthError=OIDC_AUTH_TIME_STALE");
            assertThat(response.getContentAsString()).contains("No fresh sign-in").doesNotContain("Signed in");
        }
        verifyNoInteractions(sessions);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7326")
    @Test
    @DisplayName("a step-up answered by another identity is refused, with a fresh auth_time or a stale one: the session the callback came "
            + "with stays as it was, no cookie is written, and the browser returns to its page with the reason")
    void anotherIdentityChangesNothing() throws Exception {
        for (Instant authTime : List.of(NOW.minusSeconds(2), NOW.minusSeconds(7200))) {
            MockHttpServletRequest callback = callbackOf(pendingStepUp("oidc:https://idp.example#bob", "/oauth"));
            MockHttpSession session = new MockHttpSession();
            session.setAttribute(AdminSessionCookies.FAMILY_ID_ATTR, "family-1");
            callback.setSession(session);

            MockHttpServletResponse response = complete(callback, oidc(authTime));

            assertThat(response.getContentAsString()).contains("url=/oauth?reauthError=OIDC_OTHER_ACCOUNT")
                    .contains("Another account").doesNotContain("Signed in");
            assertThat(session.isInvalid()).isFalse();
            assertThat(Collections.list(session.getAttributeNames())).containsExactly(AdminSessionCookies.FAMILY_ID_ATTR);
            assertThat(response.getHeaders(HttpHeaders.SET_COOKIE)).isEmpty();
        }
        verifyNoInteractions(sessions);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7327")
    @Test
    @DisplayName("a failed sign-in that is no refused step-up goes to the failure handler of the other sign-ins")
    void anyOtherFailureGoesToTheOtherHandler() throws Exception {
        List<AuthenticationException> passed = new ArrayList<>();
        AuthenticationException failure = new BadCredentialsException("no");
        MockHttpServletResponse response = new MockHttpServletResponse();

        support.failureHandler((_, _, other) -> passed.add(other))
                .onAuthenticationFailure(new MockHttpServletRequest(), response, failure);

        assertThat(passed).containsExactly(failure);
        assertThat(response.getContentAsString()).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7328")
    @Test
    @DisplayName("the parameter of a refused step-up names the sentence of its reason, and any other text names none")
    void theParameterNamesTheSentence() {
        assertThat(StepUpRefusal.messageKeyOf("OIDC_AUTH_TIME_STALE")).isEqualTo("reauth.oidc.authTimeStale");
        assertThat(StepUpRefusal.messageKeyOf("OIDC_OTHER_ACCOUNT")).isEqualTo("reauth.oidc.otherAccount");
        assertThat(StepUpRefusal.messageKeyOf("oidc_other_account")).isNull();
        assertThat(StepUpRefusal.messageKeyOf(null)).isNull();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5815")
    @Test
    @DisplayName("hasFreshAuthTime: without prior auth_time pre-request tokens before the step-up second are refused, with prior "
            + "auth_time the minimal skew floor is inclusive and prior itself is refused, and future auth_time beyond skew or non-OIDC "
            + "principals are refused")
    void hasFreshAuthTimeBoundaries() {
        Instant started = NOW.minusSeconds(10);
        OidcReauthSupport.StepUp noPrior = new OidcReauthSupport.StepUp(ALICE, "/oauth", started, null, null);
        Instant stepUpSecond = started.truncatedTo(ChronoUnit.SECONDS);
        assertThat(OidcReauthSupport.hasFreshAuthTime(oidc(stepUpSecond), noPrior, NOW)).isTrue();
        assertThat(OidcReauthSupport.hasFreshAuthTime(oidc(stepUpSecond.minusSeconds(1)), noPrior, NOW)).isFalse();

        Instant prior = NOW.minusSeconds(20);
        OidcReauthSupport.StepUp withPrior = new OidcReauthSupport.StepUp(ALICE, "/oauth", started, prior, null);
        Instant floor = started.minus(OidcReauthSupport.AUTH_TIME_CLOCK_SKEW);
        assertThat(OidcReauthSupport.hasFreshAuthTime(oidc(floor), withPrior, NOW)).isTrue();
        assertThat(OidcReauthSupport.hasFreshAuthTime(oidc(floor.minusSeconds(1)), withPrior, NOW)).isFalse();
        assertThat(OidcReauthSupport.hasFreshAuthTime(oidc(prior), withPrior, NOW)).isFalse();

        Instant priorNear = floor.plusSeconds(1);
        OidcReauthSupport.StepUp withPriorInsideFloor = new OidcReauthSupport.StepUp(ALICE, "/oauth", started, priorNear,
                null);
        assertThat(OidcReauthSupport.hasFreshAuthTime(oidc(priorNear), withPriorInsideFloor, NOW)).isFalse();
        assertThat(OidcReauthSupport.hasFreshAuthTime(oidc(priorNear.plusSeconds(1)), withPriorInsideFloor, NOW)).isTrue();

        assertThat(OidcReauthSupport.hasFreshAuthTime(oidc(NOW.plus(OidcReauthSupport.AUTH_TIME_CLOCK_SKEW)
                .plusSeconds(1)), noPrior, NOW)).isFalse();
        Authentication plain = mock(Authentication.class);
        when(plain.getPrincipal()).thenReturn("plain-user");
        assertThat(OidcReauthSupport.hasFreshAuthTime(plain, noPrior, NOW)).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7329")
    @Test
    @DisplayName("a step-up travels as text attributes and comes back equal, with and without the auth_time and the session "
            + "family of the prior sign-in; attributes that carry only a part of one, or a time that is not one, are no step-up")
    void aStepUpComesBackFromItsTextAttributes() {
        Instant prior = NOW.minusSeconds(30);
        OidcReauthSupport.StepUp whole = new OidcReauthSupport.StepUp(ALICE, "/oauth", NOW, prior, "family-1");
        OidcReauthSupport.StepUp noPrior = new OidcReauthSupport.StepUp(ALICE, "/oauth", NOW, null, "family-1");
        OidcReauthSupport.StepUp noFamily = new OidcReauthSupport.StepUp(ALICE, "/oauth", NOW, prior, null);
        for (OidcReauthSupport.StepUp stepUp : java.util.List.of(whole, noPrior, noFamily)) {
            java.util.Map<String, Object> attributes = new java.util.LinkedHashMap<>();
            stepUp.writeTo(attributes);
            assertThat(attributes.values()).allMatch(String.class::isInstance);
            assertThat(OidcReauthSupport.StepUp.readFrom(attributes)).isEqualTo(stepUp);
        }

        java.util.Map<String, Object> written = new java.util.LinkedHashMap<>();
        whole.writeTo(written);
        Map<String, OidcReauthSupport.StepUp> optional = Map.of(
                OidcReauthSupport.STEP_UP_ATTRIBUTE + ".priorAuthTime", noPrior,
                OidcReauthSupport.STEP_UP_ATTRIBUTE + ".family", noFamily);
        for (String name : java.util.List.copyOf(written.keySet())) {
            java.util.Map<String, Object> part = new java.util.LinkedHashMap<>(written);
            part.remove(name);
            assertThat(OidcReauthSupport.StepUp.readFrom(part)).as("without %s", name)
                    .isEqualTo(optional.get(name));
        }
        java.util.Map<String, Object> badTime = new java.util.LinkedHashMap<>(written);
        badTime.put(OidcReauthSupport.STEP_UP_ATTRIBUTE + ".startedAt", "yesterday");
        assertThat(OidcReauthSupport.StepUp.readFrom(badTime)).isNull();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7330")
    @Test
    @DisplayName("a pending OIDC step-up is taken out under the lock of the session: an authorization request that comes while another "
            + "one takes it waits and is a plain sign-in, only the first one carries the step-up")
    void pendingStepUpIsConsumedOnceConcurrently() throws Exception {
        OAuth2AuthorizationRequestResolver resolver = support.authorizationRequestResolver(registrations());
        HeldSession session = new HeldSession(ReauthSession.OIDC_PENDING_ATTR);
        ReauthSession.requestOidc(session, OwnerIdentity.of(ALICE), "/oauth");
        Callable<Boolean> carriesTheStepUp = () -> {
            MockHttpServletRequest req = new MockHttpServletRequest("GET", "/oauth2/authorization/corp");
            req.setSession(session);
            OAuth2AuthorizationRequest resolved = Objects.requireNonNull(resolver.resolve(req));
            return OidcReauthSupport.StepUp.readFrom(resolved.getAttributes()) != null;
        };

        List<Boolean> carried = session.inTurn(carriesTheStepUp, carriesTheStepUp);

        assertThat(carried).containsExactly(true, false);
        assertThat(session.getAttribute(ReauthSession.OIDC_PENDING_ATTR)).isNull();
    }
}
