// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.nimbusds.jwt.JWTClaimsSet;
import jakarta.servlet.http.Cookie;
import java.time.Instant;
import java.util.Date;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.admin.app.SignInMethod;
import org.veridger.admin.security.CorrelatedAuthorizationRequestRepository;
import org.veridger.admin.session.AdminSessionCookies;
import org.veridger.admin.session.ClientFingerprint;
import org.veridger.admin.session.SessionSignIn;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.AdminTestSettings;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.MockOidcProvider;
import org.veridger.application.admin.AdminSessionService.IssuedSession;
import org.veridger.domain.value.OwnerIdentity;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.util.MultiValueMap;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * ADM-030, 031, 032: the OpenID Connect sign-in, end to end against a provider inside the test JVM: the authorization
 * request (state, nonce, PKCE, the configured redirect address), the callback with the ID token validation of Spring
 * Security, and the e-mail rule of the admin. No real provider is contacted; the provider is configuration only.
 */
@AdminTest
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

    @Autowired
    private MockMvc mvc;

    @Autowired
    private org.springframework.jdbc.core.simple.JdbcClient jdbc;

    @Autowired
    private org.veridger.application.admin.AdminSessionService sessions;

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
        String line = started.getResponse().getHeaders(HttpHeaders.SET_COOKIE).stream()
                .filter(header -> header.startsWith(CorrelatedAuthorizationRequestRepository.COOKIE_NAME + "="))
                .findFirst().orElseThrow();
        Cookie correlation = new Cookie(CorrelatedAuthorizationRequestRepository.COOKIE_NAME,
                line.substring(line.indexOf('=') + 1, line.indexOf(';')));
        return new Authorization(query, decoded(Objects.requireNonNull(query.getFirst("state"))),
                decoded(Objects.requireNonNull(query.getFirst("nonce"))), correlation);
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
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string(HttpHeaders.LOCATION, org.hamcrest.Matchers.endsWith("/"))).andReturn();

        MockHttpSession session = (MockHttpSession) Objects.requireNonNull(signedIn.getRequest().getSession(false));
        mvc.perform(get("/api/session").session(session).accept(MediaType.APPLICATION_JSON)).andExpect(status().isOk())
                .andExpect(jsonPath("$.signIn").value("OIDC"));
    }

    @Test
    @DisplayName("ADM-030: the login page offers the provider; its authorization request has state, nonce and PKCE, and the "
            + "configured external redirect address")
    void adm030_authorizationRequest() throws Exception {
        Browser browser = new Browser(mvc);

        assertThat(browser.perform(browser.get("/login")).andReturn().getResponse().getContentAsString())
                .contains("/oauth2/authorization/mock").contains("Mock provider");
        Authorization authorization = start(browser);

        assertThat(authorization.state()).isNotBlank();
        assertThat(authorization.nonce()).isNotBlank();
        assertThat(authorization.query().getFirst("code_challenge")).isNotBlank();
        assertThat(authorization.query().getFirst("code_challenge_method")).isEqualTo("S256");
        assertThat(authorization.query().getFirst("client_id")).isEqualTo(MockOidcProvider.CLIENT_ID);
        assertThat(java.net.URLDecoder.decode(Objects.requireNonNull(authorization.query().getFirst("redirect_uri")),
                java.nio.charset.StandardCharsets.UTF_8)).isEqualTo(REDIRECT);
    }

    @Test
    @DisplayName("PSK-TOK-05: with sign-in=oidc the login page has no token form and a post of the admin token finds no sign-in")
    void tok05_noTokenForm() throws Exception {
        Browser browser = new Browser(mvc);
        String csrf = browser.csrfOf("/login");

        assertThat(browser.perform(browser.get("/login")).andReturn().getResponse().getContentAsString())
                .doesNotContain("type=\"password\"");
        browser.perform(browser.form("/login", Browser.Form.of("username", "owner", "token", AdminTestSettings.TOKEN), csrf)
                .accept(MediaType.APPLICATION_JSON)).andExpect(status().is4xxClientError());
        browser.perform(browser.get("/api/session").accept(MediaType.APPLICATION_JSON)).andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("PSK-SIN-03: with sign-in=oidc a passkey does not sign in: the options of a passkey sign-in and the sign-in itself are refused, and no session follows")
    void sin03_noPasskeySignIn() throws Exception {
        new Browser(mvc).assertPasskeySignInRefused();
    }

    @Test
    @DisplayName("ADM-031: a valid ID token of an allowed, verified e-mail signs the owner in")
    void adm031_allowedEmailSignsIn() throws Exception {
        Browser browser = new Browser(mvc);
        Authorization authorization = start(browser);

        callback(browser, authorization.state(), _ -> { }, authorization).andExpect(status().is3xxRedirection())
                .andExpect(header().string(HttpHeaders.LOCATION, org.hamcrest.Matchers.endsWith("/")));

        browser.perform(browser.get("/api/session").accept(MediaType.APPLICATION_JSON)).andExpect(status().isOk())
                .andExpect(jsonPath("$.signIn").value("OIDC"));
    }

    /** One way for a sign-in to go wrong. */
    private record Refusal(String name, @Nullable String state, Consumer<JWTClaimsSet.Builder> tweak) {

        @Override
        public String toString() {
            return name;
        }
    }

    static Stream<Refusal> refusals() {
        return Stream.of(
                new Refusal("other e-mail", null, c -> c.claim("email", "intruder@example.test")),
                new Refusal("e-mail not verified", null, c -> c.claim("email_verified", false)),
                new Refusal("no e-mail verification claim", null, c -> c.claim("email_verified", null)),
                new Refusal("wrong audience", null, c -> c.audience("another-client")),
                new Refusal("wrong issuer", null, c -> c.issuer("https://another-issuer.example")),
                new Refusal("wrong nonce", null, c -> c.claim("nonce", "not-the-nonce")),
                new Refusal("expired token", null, c -> c.expirationTime(Date.from(Instant.now().minusSeconds(3600)))
                        .issueTime(Date.from(Instant.now().minusSeconds(7200)))),
                new Refusal("wrong state", "not-the-state", _ -> { }));
    }

    @ParameterizedTest
    @MethodSource("refusals")
    @DisplayName("ADM-031: any other e-mail, an unverified one, a wrong audience, issuer, nonce or state, or an expired token "
            + "is 403 and opens no authenticated session")
    void adm031_refusals(Refusal refusal) throws Exception {
        Browser browser = new Browser(mvc);
        Authorization authorization = start(browser);

        callback(browser, Objects.requireNonNullElse(refusal.state(), authorization.state()), refusal.tweak(), authorization)
                .andExpect(status().isForbidden());

        browser.perform(browser.get("/api/session").accept(MediaType.APPLICATION_JSON)).andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("ADM-067: an owner operation of an OIDC session is recorded with the issuer and the subject of the sign-in")
    void adm067_auditActorOfAnOidcSession() throws Exception {
        Browser browser = new Browser(mvc);
        Authorization authorization = start(browser);
        callback(browser, authorization.state(), _ -> { }, authorization).andExpect(status().is3xxRedirection());

        browser.perform(browser.form("/codes", Browser.Form.of("group", "ISSUE_CATEGORY", "code", "OIDCAUD", "nameKo",
                "감사", "nameEn", "Audit", "state", "ACTIVE"), browser.csrfOf("/codes")))
                .andExpect(status().is3xxRedirection());

        assertThat(jdbc.sql("SELECT actor FROM owner_audit WHERE operation = 'CODE_SET' AND subject = :subject")
                .param("subject", "ISSUE_CATEGORY/OIDCAUD").query(String.class).list())
                .containsExactly("oidc:" + PROVIDER.issuer() + "#" + MockOidcProvider.SUBJECT);
    }

    @Test
    @DisplayName("ADM-032: an OIDC session needs the CSRF token and ends with the logout, like a token session")
    void adm032_sameRulesAsTokenSessions() throws Exception {
        Browser browser = new Browser(mvc);
        Authorization authorization = start(browser);
        callback(browser, authorization.state(), _ -> { }, authorization).andExpect(status().is3xxRedirection());

        browser.perform(browser.form("/projects", Browser.Form.of("id", "oidcp", "code", "OIDCP", "title", "t"), null)
                .accept(MediaType.APPLICATION_JSON)).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("CSRF_REJECTED"));
        browser.perform(browser.form("/projects", Browser.Form.of("id", "oidcp", "code", "OIDCP", "title", "t"),
                browser.csrfOf("/projects"))).andExpect(status().is3xxRedirection());

        browser.perform(browser.form("/logout", Browser.Form.of(), browser.csrfOf("/projects")))
                .andExpect(status().is3xxRedirection());
        browser.perform(browser.get("/api/session").accept(MediaType.APPLICATION_JSON)).andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("with sign-in=oidc the cookie of an OpenID Connect sign-in restores a session in a new browser, while an OpenID Connect family bound to another owner address or another issuer and a token family restore nothing (sent to /login) and are revoked as SIGN_IN_CHANGED")
    void anOidcFamilyRestoresOnlyForTheCurrentOwner() throws Exception {
        Browser browser = new Browser(mvc);
        Authorization authorization = start(browser);
        String signedIn = callback(browser, authorization.state(), _ -> { }, authorization)
                .andExpect(status().is3xxRedirection()).andReturn().getResponse().getHeaders(HttpHeaders.SET_COOKIE)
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
