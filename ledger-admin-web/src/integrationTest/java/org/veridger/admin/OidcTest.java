// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.nimbusds.jwt.JWTClaimsSet;
import jakarta.servlet.http.Cookie;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.admin.app.SignInMethod;
import org.veridger.admin.reauth.ReauthSession;
import org.veridger.admin.security.CorrelatedAuthorizationRequestRepository;
import org.veridger.admin.session.AdminSessionCookies;
import org.veridger.admin.session.ClientFingerprint;
import org.veridger.admin.session.SessionSignIn;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.AdminTestSettings;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.MockOidcProvider;
import org.veridger.admin.support.MutableClock;
import org.veridger.admin.support.Page;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.application.admin.AdminSessionService.IssuedSession;
import org.veridger.application.admin.StepUpState;
import org.veridger.domain.value.OwnerIdentity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.util.MultiValueMap;
import org.springframework.web.util.UriComponentsBuilder;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.testplatform.database.TestSql;

/**
 * ADM-030, 031, 032: the OpenID Connect sign-in, end to end against a provider inside the test JVM: the authorization
 * request (state, nonce, PKCE, the configured redirect address), the callback with the ID token validation of Spring
 * Security, the e-mail rule of the admin, the page of this site that ends a sign-in (a browser keeps the redirects of a
 * cross-site navigation cross-site, so no redirect follows the callback), the login page that names the cause of a failed
 * sign-in, and the step-up re-authentication across the cross-site callback. No real provider is contacted; the provider is
 * configuration only.
 */
@VeridgerKind("INT")
@AdminTest
@RequiredArgsConstructor
class OidcTest {

    private static final String REDIRECT = "https://admin.example/login/oauth2/code/mock";
    private static final MockOidcProvider PROVIDER = MockOidcProvider.start();

    @DynamicPropertySource
    static void oidc(DynamicPropertyRegistry registry) {
        PROVIDER.registrationProperties(REDIRECT).forEach((name, value) -> registry.add(name, () -> value));
        registry.add("ledger.admin.sign-in", () -> "oidc");
        registry.add("ledger.admin.oidc.issuer", PROVIDER::issuer);
        registry.add("ledger.admin.oidc.owner-email", () -> AdminTestSettings.OWNER_EMAIL);
    }

    @AfterAll
    static void stopProvider() {
        PROVIDER.close();
    }

    private final MockMvc mvc;

    private final TestSql jdbc;

    private final Seeds seeds;

    private final org.veridger.application.admin.AdminSessionService sessions;

    private final MutableClock clock;

    /**
     * The authorization request of the browser: where it goes, with what, and the correlation cookie that the browser sends
     * back with the callback.
     */
    private record Authorization(MultiValueMap<String, String> query, String state, String nonce, Cookie correlation) {
    }

    private Authorization start(Browser browser) throws Exception {
        return authorization(browser.perform(browser.get("/oauth2/authorization/mock")).andReturn());
    }

    private static Authorization authorization(MvcResult started) {
        assertThat(started.getResponse().getStatus()).isEqualTo(302);
        String location = started.getResponse().getHeader(HttpHeaders.LOCATION);
        MultiValueMap<String, String> query = UriComponentsBuilder.fromUriString(Objects.requireNonNull(location)).build()
                .getQueryParams();
        assertThat(location).startsWith(PROVIDER.issuer() + "/authorize");
        String state = decoded(Objects.requireNonNull(query.getFirst("state")));
        // the name has the __Secure- prefix only where cookies are Secure, which this test application turns off
        List<String> names = List.of(CorrelatedAuthorizationRequestRepository.cookieName(state, true),
                CorrelatedAuthorizationRequestRepository.cookieName(state, false));
        String line = started.getResponse().getHeaders(HttpHeaders.SET_COOKIE).stream()
                .filter(header -> names.stream().anyMatch(candidate -> header.startsWith(candidate + "=")))
                .findFirst().orElseThrow();
        String name = line.substring(0, line.indexOf('='));
        Cookie correlation = new Cookie(name, line.substring(line.indexOf('=') + 1, line.indexOf(';')));
        return new Authorization(query, state, decoded(Objects.requireNonNull(query.getFirst("nonce"))), correlation);
    }

    private static String decoded(String value) {
        return java.net.URLDecoder.decode(value, java.nio.charset.StandardCharsets.UTF_8);
    }

    private org.springframework.test.web.servlet.ResultActions callback(Browser browser, String state,
            Consumer<JWTClaimsSet.Builder> tweak, Authorization authorization) throws Exception {
        PROVIDER.issue(authorization.nonce(), tweak);
        return browser.perform(browser.get("/login/oauth2/code/mock").param("code", "a-code").param("state", state)
                .cookie(authorization.correlation()));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9759")
    @Test
    @DisplayName("the start of a sign-in by nobody signed in makes no session, and the cross-site callback, which brings the "
            + "correlation cookie but no session cookie, signs the owner in")
    void theSignInNeedsNoSessionBeforeTheCallback() throws Exception {
        MvcResult started = mvc.perform(get("/oauth2/authorization/mock").accept(MediaType.TEXT_HTML)).andReturn();
        assertThat(started.getRequest().getSession(false)).as("a session made by the start of the sign-in").isNull();
        Authorization authorization = authorization(started);

        PROVIDER.issue(authorization.nonce(), _ -> { });
        MvcResult signedIn = mvc.perform(get("/login/oauth2/code/mock").param("code", "a-code")
                .param("state", authorization.state()).cookie(authorization.correlation()).accept(MediaType.TEXT_HTML))
                .andExpect(status().isOk()).andExpect(header().doesNotExist(HttpHeaders.LOCATION))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("content=\"0;url=/\"")))
                .andReturn();

        MockHttpSession session = (MockHttpSession) Objects.requireNonNull(signedIn.getRequest().getSession(false));
        mvc.perform(get("/api/session").session(session).accept(MediaType.APPLICATION_JSON)).andExpect(status().isOk())
                .andExpect(jsonPath("$.signIn").value("OIDC"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7806")
    @Test
    @DisplayName("ADM-030: the login page offers the provider; its authorization request has state, nonce and PKCE, and the "
            + "configured external redirect address")
    void adm030_authorizationRequest() throws Exception {
        Browser browser = new Browser(mvc);

        assertThat(browser.page("/login").entry("/providers", "/id", "mock").path("name").asString())
                .isEqualTo("Mock provider");
        Authorization authorization = start(browser);

        assertThat(authorization.state()).isNotBlank();
        assertThat(authorization.nonce()).isNotBlank();
        assertThat(authorization.query().getFirst("code_challenge")).isNotBlank();
        assertThat(authorization.query().getFirst("code_challenge_method")).isEqualTo("S256");
        assertThat(authorization.query().getFirst("client_id")).isEqualTo(MockOidcProvider.CLIENT_ID);
        assertThat(java.net.URLDecoder.decode(Objects.requireNonNull(authorization.query().getFirst("redirect_uri")),
                java.nio.charset.StandardCharsets.UTF_8)).isEqualTo(REDIRECT);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7807")
    @Test
    @DisplayName("PSK-TOK-05: with sign-in=oidc the login page is told to offer no token form and a post of the admin token finds "
            + "no sign-in")
    void tok05_noTokenForm() throws Exception {
        Browser browser = new Browser(mvc);
        String csrf = browser.csrfOf("/login");

        assertThat(browser.page("/login").at("/tokenSignIn").asBoolean(true)).isFalse();
        browser.perform(browser.form("/login", Browser.Form.of("username", "owner", "token", AdminTestSettings.TOKEN), csrf)
                .accept(MediaType.APPLICATION_JSON)).andExpect(status().is4xxClientError());
        browser.perform(browser.get("/api/session").accept(MediaType.APPLICATION_JSON)).andExpect(status().isUnauthorized());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7808")
    @Test
    @DisplayName("PSK-SIN-03: with sign-in=oidc a passkey does not sign in: the options of a passkey sign-in and the sign-in itself are refused, and no session follows")
    void sin03_noPasskeySignIn() throws Exception {
        new Browser(mvc).assertPasskeySignInRefused();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7809")
    @Test
    @DisplayName("ADM-031: a valid ID token of an allowed, verified e-mail signs the owner in")
    void adm031_allowedEmailSignsIn() throws Exception {
        Browser browser = new Browser(mvc);
        Authorization authorization = start(browser);

        callback(browser, authorization.state(), _ -> { }, authorization).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("<a href=\"/\">")));

        browser.perform(browser.get("/api/session").accept(MediaType.APPLICATION_JSON)).andExpect(status().isOk())
                .andExpect(jsonPath("$.signIn").value("OIDC"));
    }

    /** One way for a sign-in to go wrong. */
    private record Refusal(String name, @Nullable String state, Consumer<JWTClaimsSet.Builder> tweak, String cause) {

        @Override
        public String toString() {
            return name;
        }
    }

    static Stream<Refusal> refusals() {
        return Stream.of(
                new Refusal("other e-mail", null, c -> c.claim("email", "intruder@example.test"), "OIDC_NOT_OWNER"),
                new Refusal("e-mail not verified", null, c -> c.claim("email_verified", false), "OIDC_EMAIL_UNVERIFIED"),
                new Refusal("no e-mail verification claim", null, c -> c.claim("email_verified", null),
                        "OIDC_EMAIL_UNVERIFIED"),
                new Refusal("wrong audience", null, c -> c.audience("another-client"), "OIDC_FAILED"),
                new Refusal("wrong issuer", null, c -> c.issuer("https://another-issuer.example"), "OIDC_FAILED"),
                new Refusal("wrong nonce", null, c -> c.claim("nonce", "not-the-nonce"), "OIDC_FAILED"),
                new Refusal("expired token", null, c -> c.expirationTime(Date.from(Instant.now().minusSeconds(3600)))
                        .issueTime(Date.from(Instant.now().minusSeconds(7200))), "OIDC_FAILED"),
                new Refusal("wrong state", "not-the-state", _ -> { }, "OIDC_SIGN_IN_EXPIRED"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7810")
    @ParameterizedTest
    @MethodSource("refusals")
    @DisplayName("ADM-031: any other e-mail, an unverified one, a wrong audience, issuer, nonce or state, or an expired token "
            + "opens no authenticated session and sends the browser back to the login page, which names the cause")
    void adm031_refusals(Refusal refusal) throws Exception {
        Browser browser = new Browser(mvc);
        Authorization authorization = start(browser);

        callback(browser, Objects.requireNonNullElse(refusal.state(), authorization.state()), refusal.tweak(), authorization)
                .andExpect(redirectedUrl("/login?error=" + refusal.cause()));

        browser.perform(browser.get("/api/session").accept(MediaType.APPLICATION_JSON)).andExpect(status().isUnauthorized());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9760")
    @Test
    @DisplayName("a failed sign-in of a client that is not a browser is a 403 problem with the code of the cause, and the login "
            + "page is told the sentence of the cause")
    void aFailedSignInNamesItsCause() throws Exception {
        // a client that says HTML is not acceptable is no browser either
        for (String accept : List.of("application/json", "text/html;q=0, application/json", "text/html;q=0.0")) {
            Authorization authorization = start(new Browser(mvc));
            PROVIDER.issue(authorization.nonce(), c -> c.claim("email_verified", false));
            mvc.perform(get("/login/oauth2/code/mock").param("code", "a-code").param("state", authorization.state())
                    .cookie(authorization.correlation()).header(HttpHeaders.ACCEPT, accept))
                    .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("OIDC_EMAIL_UNVERIFIED"));
        }

        Browser browser = new Browser(mvc);
        Page login = Page.of(browser.perform(browser.get("/login").param("error", "OIDC_SIGN_IN_EXPIRED")));
        assertThat(login.text("/errorKey")).isEqualTo("login.error.oidcExpired");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9761")
    @Test
    @DisplayName("a step-up started in the session survives the cross-site callback that brings no session: the provider's repeated auth_time of the sign-in is not a re-authentication, a later one is")
    void theStepUpCrossesTheCallbackAndNeedsANewAuthentication() throws Exception {
        Date signedInAt = Date.from(clock.instant().minusSeconds(30));
        Browser browser = signedIn(signedInAt);
        String family = familyOf(browser.session());

        // the provider keeps its own session and answers without asking again: the auth_time of the sign-in comes back
        refusedStepUp(browser, c -> c.claim("auth_time", signedInAt), "OIDC_AUTH_TIME_STALE");
        assertThat(reauthErrorKey(browser, "OIDC_AUTH_TIME_STALE", "en")).isEqualTo("reauth.oidc.authTimeStale");
        assertThat(reauthErrorKey(browser, "OIDC_AUTH_TIME_STALE", "ko")).isEqualTo("reauth.oidc.authTimeStale");

        MvcResult back = crossSite(stepUp(browser, c -> c.claim("auth_time", Date.from(clock.instant()))));
        assertThat(back.getResponse().getContentAsString()).contains("content=\"0;url=/oauth\"");
        MockHttpSession fresh = (MockHttpSession) Objects.requireNonNull(back.getRequest().getSession(false));
        assertThat(fresh.getAttribute(ReauthSession.PROOF_ATTR)).isInstanceOfSatisfying(ReauthSession.Proof.class,
                proof -> assertThat(proof.method()).isEqualTo(StepUpState.METHOD_OIDC));
        assertThat(revocationOf(family)).as("the family the step-up replaced").isEqualTo("LOGOUT");
        assertThat(revocationOf(familyOf(fresh))).as("the family of the callback").isNull();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9762")
    @Test
    @DisplayName("a step-up that the provider answers with another account leaves the owner signed in as before, and the page "
            + "shows the reason, with a fresh auth_time and with a stale one")
    void aStepUpOfAnotherAccountChangesNothing() throws Exception {
        Browser browser = signedIn(Date.from(clock.instant().minusSeconds(30)));
        for (Date authTime : List.of(Date.from(clock.instant()), Date.from(clock.instant().minusSeconds(7200)))) {
            refusedStepUp(browser, c -> c.subject("subject-0002").claim("auth_time", authTime), "OIDC_OTHER_ACCOUNT");
        }
        assertThat(reauthErrorKey(browser, "OIDC_OTHER_ACCOUNT", "en")).isEqualTo("reauth.oidc.otherAccount");
    }

    /** The key of the sentence that the page a refused step-up returns to is told to show. */
    private static @Nullable String reauthErrorKey(Browser browser, String reason, String language) throws Exception {
        return Page.of(browser.perform(browser.get("/oauth").param("reauthError", reason)
                        .header(HttpHeaders.ACCEPT_LANGUAGE, language))
                .andExpect(status().isOk())).text("/app/reauthErrorKey");
    }

    /** A browser signed in with an {@code auth_time} of {@code signedInAt}. */
    private Browser signedIn(Date signedInAt) throws Exception {
        Browser browser = new Browser(mvc);
        Authorization signIn = start(browser);
        callback(browser, signIn.state(), c -> c.claim("auth_time", signedInAt), signIn).andExpect(status().isOk());
        return browser;
    }

    private static String familyOf(MockHttpSession session) {
        return Objects.requireNonNull((String) session.getAttribute(AdminSessionCookies.FAMILY_ID_ATTR));
    }

    private @Nullable String revocationOf(String family) {
        return jdbc.sql("SELECT revocation_reason FROM admin_session_family WHERE family_id = :id").param("id", family)
                .query((row, _) -> Optional.ofNullable(row.getString(1))).single().orElse(null);
    }

    private long families() {
        return jdbc.sql("SELECT count(*) FROM admin_session_family").query(Long.class).single();
    }

    /**
     * Lets the provider answer a step-up of the browser with a token changed by {@code tweak}, brings the callback back once
     * without the session cookie (as a cross-site navigation does) and once with it, and asserts that both are refused with
     * {@code reason} and leave everything as it was: no session, no cookie and no session family is made, and the browser is
     * still signed in with its own family and without a proof.
     */
    private void refusedStepUp(Browser browser, Consumer<JWTClaimsSet.Builder> tweak, String reason) throws Exception {
        String family = familyOf(browser.session());
        long before = families();

        MvcResult apart = crossSite(stepUp(browser, tweak));
        assertThat(apart.getRequest().getSession(false)).as("a session made by the refused callback").isNull();
        Authorization again = stepUp(browser, tweak);
        MvcResult together = browser.perform(browser.get("/login/oauth2/code/mock").param("code", "a-code")
                .param("state", again.state()).cookie(again.correlation()).accept(MediaType.TEXT_HTML)).andReturn();

        for (MvcResult refused : List.of(apart, together)) {
            assertThat(refused.getResponse().getStatus()).isEqualTo(200);
            assertThat(refused.getResponse().getContentAsString())
                    .contains("content=\"0;url=/oauth?reauthError=" + reason + "\"");
            assertThat(refused.getResponse().getHeaders(HttpHeaders.SET_COOKIE))
                    .noneMatch(line -> line.startsWith(AdminSessionCookies.COOKIE_NAME + "="));
        }
        assertThat(families()).as("session families").isEqualTo(before);
        assertThat(familyOf(browser.session())).isEqualTo(family);
        assertThat(revocationOf(family)).isNull();
        assertThat(browser.session().getAttribute(ReauthSession.PROOF_ATTR)).isNull();
        browser.perform(browser.get("/api/session").accept(MediaType.APPLICATION_JSON)).andExpect(status().isOk())
                .andExpect(jsonPath("$.signIn").value("OIDC"));
    }

    /** Starts a step-up from the browser's session and lets the provider answer it with a token changed by {@code tweak}. */
    private Authorization stepUp(Browser browser, Consumer<JWTClaimsSet.Builder> tweak) throws Exception {
        String begin = Objects.requireNonNull(browser.perform(browser.get("/reauth/oidc").param("returnTo", "/oauth"))
                .andExpect(status().is3xxRedirection()).andReturn().getResponse().getRedirectedUrl());
        Authorization authorization = authorization(browser.perform(browser.get(begin)).andReturn());
        assertThat(authorization.query().getFirst("max_age")).isEqualTo("0");
        assertThat(authorization.query().getFirst("prompt")).isEqualTo("login");
        PROVIDER.issue(authorization.nonce(), tweak);
        return authorization;
    }

    /** The callback of {@code authorization} without the session cookie, as a cross-site navigation brings it back. */
    private MvcResult crossSite(Authorization authorization) throws Exception {
        return mvc.perform(get("/login/oauth2/code/mock").param("code", "a-code")
                .param("state", authorization.state()).cookie(authorization.correlation()).accept(MediaType.TEXT_HTML))
                .andExpect(status().isOk()).andReturn();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7811")
    @Test
    @DisplayName("ADM-067: an owner operation of an OIDC session is recorded with the issuer and the subject of the sign-in")
    void adm067_auditActorOfAnOidcSession() throws Exception {
        String audience = "OIDCAUD_" + seeds.project().code();
        Browser browser = new Browser(mvc);
        Authorization authorization = start(browser);
        callback(browser, authorization.state(), _ -> { }, authorization).andExpect(status().isOk());

        browser.perform(browser.form("/codes", Browser.Form.of("group", "ISSUE_CATEGORY", "code", audience, "nameKo",
                "감사", "nameEn", "Audit", "state", "ACTIVE"), browser.csrfOf("/codes")))
                .andExpect(status().is3xxRedirection());

        assertThat(jdbc.sql("SELECT actor FROM owner_audit WHERE operation = 'CODE_SET' AND subject = :subject")
                .param("subject", "ISSUE_CATEGORY/" + audience).query(String.class).list())
                .containsExactly("oidc:" + PROVIDER.issuer() + "#" + MockOidcProvider.SUBJECT);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7812")
    @Test
    @DisplayName("ADM-032: an OIDC session needs the CSRF token and ends with the logout, like a token session")
    void adm032_sameRulesAsTokenSessions() throws Exception {
        // a project of its own beside the one of the seeds, which makes the name unique
        Seeded seed = seeds.project();
        String id = seed.project() + "-oidc";
        String code = seed.code() + "_OIDC";
        Browser browser = new Browser(mvc);
        Authorization authorization = start(browser);
        callback(browser, authorization.state(), _ -> { }, authorization).andExpect(status().isOk());

        browser.perform(browser.form("/projects", Browser.Form.of("id", id, "code", code, "title", "t"), null)
                .accept(MediaType.APPLICATION_JSON)).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("CSRF_REJECTED"));
        browser.perform(browser.form("/projects", Browser.Form.of("id", id, "code", code, "title", "t"),
                browser.csrfOf("/projects"))).andExpect(status().is3xxRedirection());

        browser.perform(browser.form("/logout", Browser.Form.of(), browser.csrfOf("/projects")))
                .andExpect(status().is3xxRedirection());
        browser.perform(browser.get("/api/session").accept(MediaType.APPLICATION_JSON)).andExpect(status().isUnauthorized());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7813")
    @Test
    @DisplayName("with sign-in=oidc the cookie of an OpenID Connect sign-in restores a session in a new browser, while an OpenID Connect family bound to another owner address or another issuer and a token family restore nothing (sent to /login) and are revoked as SIGN_IN_CHANGED")
    void anOidcFamilyRestoresOnlyForTheCurrentOwner() throws Exception {
        Browser browser = new Browser(mvc);
        Authorization authorization = start(browser);
        String signedIn = callback(browser, authorization.state(), _ -> { }, authorization)
                .andExpect(status().isOk()).andReturn().getResponse().getHeaders(HttpHeaders.SET_COOKIE)
                .stream().filter(line -> line.startsWith(AdminSessionCookies.COOKIE_NAME + "=")).findFirst()
                .orElseThrow();
        String cookie = signedIn.substring(AdminSessionCookies.COOKIE_NAME.length() + 1, signedIn.indexOf(';'));
        Browser restarted = new Browser(mvc);
        restarted.perform(restarted.get("/api/session").accept(MediaType.APPLICATION_JSON)
                .cookie(new Cookie(AdminSessionCookies.COOKIE_NAME, cookie)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.signIn").value("OIDC"));

        OwnerIdentity owner = OwnerIdentity.of("oidc:" + PROVIDER.issuer() + "#" + MockOidcProvider.SUBJECT);
        String client = ClientFingerprint.classifyUserAgent(null);
        IssuedSession otherAddress = sessions.createSession(owner, "owner",
                SessionSignIn.bindingOf(SignInMethod.OIDC, null, PROVIDER.issuer(), "former-owner@example.test", null),
                client);
        IssuedSession otherIssuer = sessions.createSession(owner, "owner",
                SessionSignIn.bindingOf(SignInMethod.OIDC, null, "https://another-issuer.example",
                        AdminTestSettings.OWNER_EMAIL, null), client);
        IssuedSession token = sessions.createSession(OwnerIdentity.of("token:owner"), "owner",
                SessionSignIn.bindingOf(SignInMethod.TOKEN, AdminTestSettings.TOKEN, null, null,
                        sessions.credentialSalt()), client);
        for (IssuedSession refused : java.util.List.of(otherAddress, otherIssuer, token)) {
            Browser other = new Browser(mvc);
            other.perform(other.get("/sessions")
                    .cookie(new Cookie(AdminSessionCookies.COOKIE_NAME, refused.rawToken())))
                    .andExpect(status().is3xxRedirection())
                    .andExpect(header().string(HttpHeaders.LOCATION, org.hamcrest.Matchers.endsWith("/login")));
            assertThat(jdbc.sql("SELECT revocation_reason FROM admin_session_family WHERE family_id = :id")
                    .param("id", refused.familyId()).query(String.class).single()).isEqualTo("SIGN_IN_CHANGED");
        }
    }
}
