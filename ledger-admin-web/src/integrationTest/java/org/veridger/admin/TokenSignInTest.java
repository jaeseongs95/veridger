// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.endsWith;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.servlet.http.Cookie;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.admin.app.SignInMethod;
import org.veridger.admin.session.AdminSessionCookies;
import org.veridger.admin.session.ClientFingerprint;
import org.veridger.admin.session.SessionSignIn;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.AdminTestSettings;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Browser.Form;
import org.veridger.application.admin.AdminSessionService;
import org.veridger.application.admin.AdminSessionService.IssuedSession;
import org.veridger.application.admin.AdminSessionService.SignInBinding;
import org.veridger.domain.rule.AdminSignInMethod;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.Sha256;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * PSK-TOK-01 to PSK-TOK-04: {@code ledger.admin.sign-in=token}, the personal edition: the fixed admin token signs a browser in
 * through the application's own login page, and every change in that session still needs the approval of a passkey. The OAuth
 * surface is on only because {@link AnonymousSessionTest} needs it: with the same settings both classes use one application.
 */
@VeridgerKind("INT")
@AdminTest
@TestPropertySource(properties = {"ledger.admin.sign-in=token", "ledger.admin.oauth.enabled=true"})
class TokenSignInTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private AdminSessionService sessions;

    private static final String UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36";

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7892")
    @Test
    @DisplayName("PSK-TOK-01: with sign-in=token the login page has the token form, no passkey button and no provider link")
    void tok01_pageHasTheTokenForm() throws Exception {
        Browser browser = new Browser(mvc);

        String page = browser.perform(browser.get("/login")).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString();

        assertThat(page).contains("type=\"password\"").contains("name=\"token\"").doesNotContain("passkey-signin")
                .doesNotContain("/oauth2/authorization/");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7893")
    @Test
    @DisplayName("PSK-TOK-02: the right token signs in (the session of the owner; the new session id after a sign-in is ADM-009 of RealServerTest, since MockMvc does not show it); a wrong token and the agent token do not")
    void tok02_theTokenSignsIn() throws Exception {
        Browser wrong = new Browser(mvc);
        String csrf = wrong.csrfOf("/login");
        wrong.perform(wrong.form("/login", Form.of("username", "owner", "token", "wrong-" + AdminTestSettings.TOKEN), csrf))
                .andExpect(status().is3xxRedirection());
        wrong.perform(wrong.form("/login", Form.of("username", "owner", "token", AdminTestSettings.AGENT_TOKEN),
                wrong.csrfOf("/login"))).andExpect(status().is3xxRedirection());
        wrong.perform(wrong.get("/api/session").accept(MediaType.APPLICATION_JSON)).andExpect(status().isUnauthorized());

        Browser owner = new Browser(mvc);
        String ownerCsrf = owner.csrfOf("/login");
        owner.perform(owner.form("/login", Form.of("username", "owner", "token", AdminTestSettings.TOKEN), ownerCsrf))
                .andExpect(status().is3xxRedirection());

        owner.perform(owner.get("/api/session").accept(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.authenticated").value(true)).andExpect(jsonPath("$.signIn").value("TOKEN"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7894")
    @Test
    @DisplayName("PSK-TOK-03 (changed by PSEC, LGN-001): five wrong tokens lock nobody: the right token signs in afterwards, from the same address")
    void tok03_noLock() throws Exception {
        Browser browser = new Browser(mvc);
        for (int i = 0; i < 5; i++) {
            browser.perform(browser.form("/login", Form.of("username", "owner", "token", "wrong-" + i + AdminTestSettings.TOKEN),
                    browser.csrfOf("/login"))).andExpect(status().is3xxRedirection());
        }
        browser.perform(browser.get("/api/session").accept(MediaType.APPLICATION_JSON)).andExpect(status().isUnauthorized());

        browser.perform(browser.form("/login", Form.of("username", "owner", "token", AdminTestSettings.TOKEN),
                browser.csrfOf("/login"))).andExpect(status().is3xxRedirection());

        browser.perform(browser.get("/api/session").accept(MediaType.APPLICATION_JSON)).andExpect(status().isOk())
                .andExpect(jsonPath("$.authenticated").value(true)).andExpect(jsonPath("$.signIn").value("TOKEN"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7895")
    @Test
    @DisplayName("PSK-TOK-04: a token session writes directly with valid CSRF without passkey re-approval, and is refused 403 without CSRF")
    void tok04_aTokenSessionWritesWithCsrf() throws Exception {
        Browser owner = new Browser(mvc);
        owner.perform(owner.form("/login", Form.of("username", "owner", "token", AdminTestSettings.TOKEN),
                owner.csrfOf("/login"))).andExpect(status().is3xxRedirection());
        String id = "t" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        var project = Form.of("id", id, "code", id.toUpperCase(java.util.Locale.ROOT), "title", "t");

        owner.perform(owner.form("/projects", project, null).accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isForbidden());
        assertThat(count(id)).isZero();

        owner.perform(owner.form("/projects", project, owner.csrfOf("/projects"))).andExpect(status().is3xxRedirection());
        assertThat(count(id)).isEqualTo(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7896")
    @Test
    @DisplayName("PSK-ENR-05: a session opened with the token cannot register a passkey without the one-time code: the registration endpoints are 403 for it")
    void enr05_aTokenSessionCannotRegister() throws Exception {
        Browser owner = new Browser(mvc);
        owner.perform(owner.form("/login", Form.of("username", "owner", "token", AdminTestSettings.TOKEN),
                owner.csrfOf("/login"))).andExpect(status().is3xxRedirection());
        String csrf = owner.csrfOf("/passkeys");

        owner.perform(owner.json("/webauthn/register/options", csrf, null)).andExpect(status().isForbidden());
        owner.perform(owner.json("/webauthn/register", csrf, "{}")).andExpect(status().isForbidden());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7897")
    @Test
    @DisplayName("PSK-SIN-03: with sign-in=token the passkey is for approvals only: the options of a passkey sign-in and the sign-in itself are refused before the framework's filters answer, and no session follows")
    void sin03_noPasskeySignIn() throws Exception {
        new Browser(mvc).assertPasskeySignInRefused();
    }

    private int count(String id) {
        return jdbc.sql("SELECT COUNT(*) FROM project WHERE id = :id").param("id", id).query(Integer.class).single();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7898")
    @Test
    @DisplayName("with sign-in=token the cookie of a token sign-in restores a session in a new browser and its family holds the slow digest of the token under the salt of the installation kept in the database, while a token family bound to an earlier admin token, a token family without a binding and a passkey or OpenID Connect family restore nothing (sent to /login) and are revoked as SIGN_IN_CHANGED")
    void aTokenFamilyRestoresOnlyUnderTheCurrentToken() throws Exception {
        Browser owner = new Browser(mvc);
        String signedIn = owner.perform(owner.form("/login", Form.of("username", "owner", "token", AdminTestSettings.TOKEN),
                owner.csrfOf("/login")).header(HttpHeaders.USER_AGENT, UA)).andExpect(status().is3xxRedirection())
                .andReturn().getResponse().getHeaders(HttpHeaders.SET_COOKIE).stream()
                .filter(line -> line.startsWith(AdminSessionCookies.COOKIE_NAME + "=")).findFirst().orElseThrow();
        String cookie = signedIn.substring(AdminSessionCookies.COOKIE_NAME.length() + 1, signedIn.indexOf(';'));
        Browser restarted = new Browser(mvc);
        restarted.perform(restarted.get("/api/session").accept(MediaType.APPLICATION_JSON).header(HttpHeaders.USER_AGENT, UA)
                .cookie(new Cookie(AdminSessionCookies.COOKIE_NAME, cookie)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.signIn").value("TOKEN"));

        String salt = sessions.credentialSalt();
        assertThat(salt).as("the salt of the installation, kept in the database").matches("[0-9a-f]{32}")
                .isEqualTo(sessions.credentialSalt());
        assertThat(jdbc.sql("SELECT f.credential_binding FROM admin_session_family f JOIN admin_session_token t "
                + "ON t.family_id = f.family_id WHERE t.token_hash = :hash").param("hash", Sha256.ofText(cookie).hex())
                .query(String.class).single())
                .as("the sign-in stored the slow digest of the configured token under the salt of the installation")
                .startsWith("pbkdf2-sha256$" + SessionSignIn.ITERATIONS + "$" + salt + "$")
                .isEqualTo(SessionSignIn.bindingOf(SignInMethod.TOKEN, AdminTestSettings.TOKEN, null, null, salt)
                        .credential());

        String client = ClientFingerprint.classifyUserAgent(UA);
        OwnerIdentity tokenOwner = OwnerIdentity.of("token:owner");
        IssuedSession earlierToken = sessions.createSession(tokenOwner, "owner",
                SessionSignIn.bindingOf(SignInMethod.TOKEN, "an-earlier-admin-token-0123456789", null, null, salt), client);
        IssuedSession unbound = sessions.createSession(tokenOwner, "owner",
                new SignInBinding(AdminSignInMethod.TOKEN, null), client);
        IssuedSession passkey = sessions.createSession(OwnerIdentity.of("passkey:owner"), "owner",
                SignInBinding.ofPasskey(), client);
        IssuedSession oidc = sessions.createSession(OwnerIdentity.of("oidc:https://idp.example#s"), "owner",
                SessionSignIn.bindingOf(SignInMethod.OIDC, null, "https://idp.example", AdminTestSettings.OWNER_EMAIL, null),
                client);
        for (IssuedSession refused : java.util.List.of(earlierToken, unbound, passkey, oidc)) {
            Browser other = new Browser(mvc);
            other.perform(other.get("/sessions").header(HttpHeaders.USER_AGENT, UA)
                    .cookie(new Cookie(AdminSessionCookies.COOKIE_NAME, refused.rawToken())))
                    .andExpect(status().is3xxRedirection())
                    .andExpect(header().string(HttpHeaders.LOCATION, endsWith("/login")));
            assertThat(jdbc.sql("SELECT revocation_reason FROM admin_session_family WHERE family_id = :id")
                    .param("id", refused.familyId()).query(String.class).single()).isEqualTo("SIGN_IN_CHANGED");
        }
    }
}
