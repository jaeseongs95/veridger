// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.endsWith;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.veridger.admin.support.PasskeyCeremonies.loginBody;
import static org.veridger.admin.support.PasskeyCeremonies.post;

import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.veridger.admin.app.SignInMethod;
import org.veridger.admin.session.AdminSessionCookies;
import org.veridger.admin.session.ClientFingerprint;
import org.veridger.admin.session.SessionSignIn;
import org.veridger.admin.session.SignInChangeSweep;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.AdminTestSettings;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Browser.Form;
import org.veridger.admin.support.EnrolmentCodes;
import org.veridger.admin.support.MutableClock;
import org.veridger.admin.support.TestPasskeys;
import org.veridger.application.admin.AdminSessionService;
import org.veridger.application.admin.AdminSessionService.IssuedSession;
import org.veridger.application.admin.AdminSessionService.SignInBinding;
import org.veridger.domain.rule.AdminSignInMethod;
import org.veridger.application.admin.AdminSessionService.VerifyStatus;
import org.veridger.application.admin.PasskeyService;
import org.veridger.database.repository.PasskeyRepository;
import org.veridger.domain.model.OwnerPasskey;
import org.veridger.domain.model.PasskeyUser;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.Sha256;
import org.veridger.testing.SoftwarePasskey;

/**
 * End-to-end MockMvc verification for persistent admin session expiration, transparent pre-expiry session
 * restoration, single-use rotating token theft detection, client binding, policy configuration, and revocation.
 */
@AdminTest
class AdminSessionWebTest {

    private static final String CHROME_WIN =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36";
    private static final String FIREFOX_LINUX =
            "Mozilla/5.0 (X11; Linux x86_64; rv:132.0) Gecko/20100101 Firefox/132.0";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private MutableClock clock;

    @Autowired
    private AdminSessionService sessionService;

    @Autowired
    private SignInChangeSweep signInChangeSweep;

    @Autowired
    private EnrolmentCodes enrolmentCodes;

    @Autowired
    private PasskeyService passkeys;

    @Autowired
    private PasskeyRepository passkeyRows;

    @AfterEach
    void restoreDefaultPolicy() {
        sessionService.updatePolicy(AdminSessionService.DEFAULT_TTL_MINUTES, "minutes",
                OwnerIdentity.of("test:cleanup"));
        jdbc.sql("UPDATE admin_session_family SET revoked_at = :at, revoked_by = 'cleanup', "
                + "revocation_reason = 'REVOKED_ALL' WHERE revoked_at IS NULL")
                .param("at", java.sql.Timestamp.from(clock.instant())).update();
    }

    @Test
    @DisplayName("Sessions page renders EN/KO, enforces owner access, updates expiration policy, and recovers inline on invalid values")
    void sessionsPageAndPolicyValidationWork() throws Exception {
        Browser browser = signInWithPasskey(CHROME_WIN).browser();

        String enPage = browser.perform(withUa(browser.get("/sessions").header(HttpHeaders.ACCEPT_LANGUAGE, "en"),
                CHROME_WIN)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(enPage).contains("Session expiration policy").contains("Current absolute lifetime: 1 days")
                .doesNotContain("<script>");

        String koPage = browser.perform(withUa(browser.get("/sessions").header(HttpHeaders.ACCEPT_LANGUAGE, "ko"),
                CHROME_WIN)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(koPage).contains("세션 만료 정책").contains("모든 기기 로그아웃").contains("Chrome / Windows");

        // Invalid policy inputs recover inline with 400
        String csrf = csrfOf(browser, "/sessions", CHROME_WIN);
        browser.perform(withUa(browser.form("/sessions/policy", Form.of("ttlValue", "0", "ttlUnit", "days"), csrf),
                CHROME_WIN)).andExpect(status().isBadRequest());
        browser.perform(withUa(browser.form("/sessions/policy", Form.of("ttlValue", "abc", "ttlUnit", "hours"), csrf),
                CHROME_WIN)).andExpect(status().isBadRequest());
        browser.perform(withUa(browser.form("/sessions/policy", Form.of("ttlValue", "31", "ttlUnit", "days"), csrf),
                CHROME_WIN)).andExpect(status().isBadRequest());
        browser.perform(withUa(browser.form("/sessions/policy", Form.of("ttlValue", "", "ttlUnit", "minutes"), csrf),
                CHROME_WIN)).andExpect(status().isBadRequest());
        browser.perform(withUa(browser.form("/sessions/policy", Form.of("ttlValue", "2", "ttlUnit", "weeks"), csrf),
                CHROME_WIN)).andExpect(status().isBadRequest());

        // Valid policy update persists and redirects
        browser.perform(withUa(browser.form("/sessions/policy", Form.of("ttlValue", "2", "ttlUnit", "hours"), csrf),
                CHROME_WIN)).andExpect(status().is3xxRedirection())
                .andExpect(header().string(HttpHeaders.LOCATION, endsWith("/sessions")));
        assertThat(sessionService.currentPolicy().ttlMinutes()).isEqualTo(120);

        String updatedHtml = browser.perform(withUa(browser.get("/sessions"), CHROME_WIN))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(updatedHtml).contains("Current absolute lifetime: 2 hours");
    }

    @Test
    @DisplayName("Pre-expiry cookie restores session across HttpSession loss, redirects GET /login to /, rotates tokens, and enforces HTTP method/auth boundaries")
    void preExpiryRestoreRedirectsLoginAndRotatesTokens() throws Exception {
        SignedInState signedIn = signInWithPasskey(CHROME_WIN);
        String firstToken = signedIn.authToken();
        assertThat(signedIn.setCookieHeader()).contains("LEDGER_ADMIN_AUTH=" + firstToken)
                .contains("Max-Age=86400").contains("HttpOnly").contains("SameSite=Strict").contains("Path=/");

        // Database holds only SHA-256 hash, never raw token
        Integer hashCount = jdbc.sql("SELECT COUNT(*) FROM admin_session_token WHERE token_hash = :hash")
                .param("hash", Sha256.ofText(firstToken).hex()).query(Integer.class).single();
        assertThat(hashCount).isEqualTo(1);
        Integer rawLeakCount = jdbc.sql("SELECT COUNT(*) FROM admin_session_token WHERE token_hash = :raw")
                .param("raw", firstToken).query(Integer.class).single();
        assertThat(rawLeakCount).isZero();

        // Already signed-in session visiting GET /login skips login form and redirects to /
        signedIn.browser().perform(signedIn.browser().get("/login").header("User-Agent", CHROME_WIN))
                .andExpect(status().is3xxRedirection()).andExpect(header().string(HttpHeaders.LOCATION, endsWith("/")));

        // Simulate browser/server restart: fresh Browser (new empty HttpSession), same LEDGER_ADMIN_AUTH + User-Agent
        Browser restarted = new Browser(mvc);
        MvcResult restored = restarted.perform(withUa(restarted.get("/issues"), CHROME_WIN)
                .cookie(new Cookie(AdminSessionCookies.COOKIE_NAME, firstToken)))
                .andExpect(status().isOk()).andReturn();
        assertThat(restored.getResponse().getContentAsString()).contains("issues");
        String secondToken = extractCookieValue(restored.getResponse().getHeaders(HttpHeaders.SET_COOKIE),
                AdminSessionCookies.COOKIE_NAME);
        assertThat(secondToken).isNotBlank().isNotEqualTo(firstToken);

        // Restored session preserves /api/session signIn=PASSKEY and OwnerActorResolver attribution on writes
        restarted.perform(withUa(restarted.get("/api/session").accept(MediaType.APPLICATION_JSON), CHROME_WIN))
                .andExpect(status().isOk()).andExpect(jsonPath("$.authenticated").value(true))
                .andExpect(jsonPath("$.signIn").value("PASSKEY"));
        String restoredCsrf = csrfOf(restarted, "/sessions", CHROME_WIN);
        restarted.perform(withUa(restarted.form("/sessions/policy", Form.of("ttlValue", "1", "ttlUnit", "days"),
                restoredCsrf), CHROME_WIN)).andExpect(status().is3xxRedirection());
        assertThat(sessionService.currentPolicy().updatedBy()).isEqualTo("passkey:owner");

        // Using restored session's GET /login also redirects cleanly to /
        restarted.perform(withUa(restarted.get("/login"), CHROME_WIN))
                .andExpect(status().is3xxRedirection()).andExpect(header().string(HttpHeaders.LOCATION, endsWith("/")));

        // Restart again and hit GET /login directly with rotated token -> restores AND redirects 302 /
        Browser directLoginHit = new Browser(mvc);
        MvcResult loginRedirect = directLoginHit.perform(withUa(directLoginHit.get("/login"), CHROME_WIN)
                .cookie(new Cookie(AdminSessionCookies.COOKIE_NAME, secondToken)))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string(HttpHeaders.LOCATION, endsWith("/"))).andReturn();
        String thirdToken = extractCookieValue(loginRedirect.getResponse().getHeaders(HttpHeaders.SET_COOKIE),
                AdminSessionCookies.COOKIE_NAME);
        assertThat(thirdToken).isNotBlank().isNotEqualTo(secondToken);

        // Blank cookie or nonexistent 43-char token does not restore a session
        Browser blankCookie = new Browser(mvc);
        blankCookie.perform(withUa(blankCookie.get("/issues"), CHROME_WIN)
                .cookie(new Cookie(AdminSessionCookies.COOKIE_NAME, "   ")))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string(HttpHeaders.LOCATION, endsWith("/login")));

        // State-changing POST without HttpSession must NOT restore or rotate single-use cookie
        Browser postWithoutSession = new Browser(mvc);
        MvcResult postRejected = postWithoutSession.perform(
                withUa(postWithoutSession.form("/sessions/revoke-all", Form.of(), "missing-csrf"), CHROME_WIN)
                        .cookie(new Cookie(AdminSessionCookies.COOKIE_NAME, thirdToken)))
                .andExpect(status().isForbidden()).andReturn();
        assertThat(postRejected.getResponse().getHeaders(HttpHeaders.SET_COOKIE)).isEmpty();

        // Authorization Bearer request carrying LEDGER_ADMIN_AUTH must NOT trigger cookie restoration
        Browser bearerWithCookie = new Browser(mvc);
        bearerWithCookie.perform(withUa(bearerWithCookie.get("/api/overview").accept(MediaType.APPLICATION_JSON), CHROME_WIN)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + AdminTestSettings.TOKEN)
                .cookie(new Cookie(AdminSessionCookies.COOKIE_NAME, thirdToken)))
                .andExpect(status().isOk());
        Integer rotatedThird = jdbc.sql("SELECT COUNT(*) FROM admin_session_token WHERE token_hash = :hash AND rotated_at IS NOT NULL")
                .param("hash", Sha256.ofText(thirdToken).hex()).query(Integer.class).single();
        assertThat(rotatedThird).isZero();

        // Re-signing in while sending an existing LEDGER_ADMIN_AUTH revokes that stale token family in DB
        Browser reLoginBrowser = new Browser(mvc);
        String reLoginHtml = reLoginBrowser.perform(withUa(reLoginBrowser.get("/login"), CHROME_WIN))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String reLoginCsrf = extractCsrf(reLoginHtml);
        MvcResult optRes = reLoginBrowser.perform(withUa(post(reLoginBrowser, "/webauthn/authenticate/options",
                reLoginCsrf, null), CHROME_WIN)).andExpect(status().isOk()).andReturn();
        String ch = JsonPath.read(optRes.getResponse().getContentAsString(), "$.challenge");
        reLoginBrowser.perform(withUa(post(reLoginBrowser, "/login/webauthn", reLoginCsrf,
                loginBody(TestPasskeys.OWNER.assertion(ch, TestPasskeys.RP_ID, TestPasskeys.ORIGIN))), CHROME_WIN)
                .cookie(new Cookie(AdminSessionCookies.COOKIE_NAME, thirdToken)))
                .andExpect(status().isOk());
        Browser afterStaleLogin = new Browser(mvc);
        afterStaleLogin.perform(withUa(afterStaleLogin.get("/issues"), CHROME_WIN)
                .cookie(new Cookie(AdminSessionCookies.COOKIE_NAME, thirdToken)))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string(HttpHeaders.LOCATION, endsWith("/login")));
    }

    @Test
    @DisplayName("Enrolment one-time code never receives a persistent auth cookie or restores a cookie")
    void enrolmentSessionNeverReceivesPersistentCookie() throws Exception {
        SignedInState owner = signInWithPasskey(CHROME_WIN);
        Browser enroll = new Browser(mvc);
        MvcResult result = enroll.signInWithCode(enrolmentCodes.issue()).andExpect(status().is3xxRedirection()).andReturn();
        assertThat(result.getResponse().getHeaders(HttpHeaders.SET_COOKIE))
                .noneMatch(line -> line.contains(AdminSessionCookies.COOKIE_NAME));

        // Even if browser holds an owner LEDGER_ADMIN_AUTH cookie during an enrolment session, filter never escalates it
        enroll.perform(withUa(enroll.get("/api/session").accept(MediaType.APPLICATION_JSON), CHROME_WIN)
                .cookie(new Cookie(AdminSessionCookies.COOKIE_NAME, owner.authToken())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.signIn").value("CODE"));
    }

    @Test
    @DisplayName("Token reuse past 5s grace and client mismatch trigger fail-closed family revocation and kill active victim session")
    void tokenTheftAndClientMismatchTriggerImmediateKillSwitch() throws Exception {
        SignedInState victim = signInWithPasskey(CHROME_WIN);
        String originalToken = victim.authToken();

        // Victim restarts and rotates originalToken -> rotatedToken
        Browser restarted = new Browser(mvc);
        MvcResult restored = restarted.perform(withUa(restarted.get("/sessions"), CHROME_WIN)
                .cookie(new Cookie(AdminSessionCookies.COOKIE_NAME, originalToken)))
                .andExpect(status().isOk()).andReturn();
        String rotatedToken = extractCookieValue(restored.getResponse().getHeaders(HttpHeaders.SET_COOKIE),
                AdminSessionCookies.COOKIE_NAME);

        // Concurrent request with same client within 5s grace works without re-issuing cookie
        clock.advance(Duration.ofSeconds(2));
        Browser graceTab = new Browser(mvc);
        MvcResult graceReply = graceTab.perform(withUa(graceTab.get("/issues"), CHROME_WIN)
                .cookie(new Cookie(AdminSessionCookies.COOKIE_NAME, originalToken)))
                .andExpect(status().isOk()).andReturn();
        assertThat(graceReply.getResponse().getHeaders(HttpHeaders.SET_COOKIE))
                .noneMatch(line -> line.contains(AdminSessionCookies.COOKIE_NAME + "="));

        // Attacker replays originalToken AFTER 5s grace -> REUSE_DETECTED kills entire family + clears cookie
        clock.advance(Duration.ofSeconds(10));
        Browser attacker = new Browser(mvc);
        MvcResult attackerReply = attacker.perform(withUa(attacker.get("/issues"), CHROME_WIN)
                .cookie(new Cookie(AdminSessionCookies.COOKIE_NAME, originalToken)))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string(HttpHeaders.LOCATION, endsWith("/login"))).andReturn();
        assertThat(attackerReply.getResponse().getHeaders(HttpHeaders.SET_COOKIE))
                .anyMatch(line -> line.contains(AdminSessionCookies.COOKIE_NAME + "=") && line.contains("Max-Age=0"));

        // Victim's active HttpSession is killed immediately on next request
        restarted.perform(withUa(restarted.get("/issues"), CHROME_WIN))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string(HttpHeaders.LOCATION, endsWith("/login")));

        // Rotated token is also dead
        Browser rotatedAttempt = new Browser(mvc);
        rotatedAttempt.perform(withUa(rotatedAttempt.get("/issues"), CHROME_WIN)
                .cookie(new Cookie(AdminSessionCookies.COOKIE_NAME, rotatedToken)))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string(HttpHeaders.LOCATION, endsWith("/login")));

        assertThat(jdbc.sql("SELECT COUNT(*) FROM owner_audit WHERE operation = 'SESSION_COMPROMISE'")
                .query(Integer.class).single()).isGreaterThanOrEqualTo(1);

        // Sign in cleanly again, then present cookie from a different browser/OS -> CLIENT_MISMATCH
        SignedInState secondVictim = signInWithPasskey(CHROME_WIN);
        Browser wrongBrowser = new Browser(mvc);
        MvcResult mismatchReply = wrongBrowser.perform(withUa(wrongBrowser.get("/issues"), FIREFOX_LINUX)
                .cookie(new Cookie(AdminSessionCookies.COOKIE_NAME, secondVictim.authToken())))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string(HttpHeaders.LOCATION, endsWith("/login"))).andReturn();
        assertThat(mismatchReply.getResponse().getHeaders(HttpHeaders.SET_COOKIE))
                .anyMatch(line -> line.contains(AdminSessionCookies.COOKIE_NAME + "=") && line.contains("Max-Age=0"));
        // Victim's active session also invalidated immediately on next request
        secondVictim.browser().perform(withUa(secondVictim.browser().get("/sessions"), CHROME_WIN))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string(HttpHeaders.LOCATION, endsWith("/login")));
    }

    @Test
    @DisplayName("Expiration and downward policy shortening apply immediately; logout, single revoke, and revoke-all invalidate sessions")
    void expirationPolicyShorteningAndRevocationsWorkImmediately() throws Exception {
        SignedInState sessionA = signInWithPasskey(CHROME_WIN);
        clock.advance(Duration.ofMinutes(20));

        // Shortening policy to 15 minutes immediately expires the 20-minute-old session
        SignedInState sessionB = signInWithPasskey(FIREFOX_LINUX);
        String csrfB = csrfOf(sessionB.browser(), "/sessions", FIREFOX_LINUX);
        sessionB.browser().perform(withUa(
                sessionB.browser().form("/sessions/policy", Form.of("ttlValue", "15", "ttlUnit", "minutes"), csrfB),
                FIREFOX_LINUX)).andExpect(status().is3xxRedirection());

        // SessionA fails both via active HttpSession and via persistent cookie
        sessionA.browser().perform(withUa(sessionA.browser().get("/issues"), CHROME_WIN))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string(HttpHeaders.LOCATION, endsWith("/login")));
        Browser retryA = new Browser(mvc);
        retryA.perform(withUa(retryA.get("/login"), CHROME_WIN)
                .cookie(new Cookie(AdminSessionCookies.COOKIE_NAME, sessionA.authToken())))
                .andExpect(status().isOk()).andExpect(header().string("Content-Type", containsString("text/html")));

        // Restore policy to 1 day, sign in C and D, test single revoke of C from D
        sessionB.browser().perform(withUa(
                sessionB.browser().form("/sessions/policy", Form.of("ttlValue", "1", "ttlUnit", "days"),
                        csrfOf(sessionB.browser(), "/sessions", FIREFOX_LINUX)),
                FIREFOX_LINUX)).andExpect(status().is3xxRedirection());

        SignedInState sessionC = signInWithPasskey(CHROME_WIN);
        String familyC = (String) sessionC.browser().session().getAttribute(AdminSessionCookies.FAMILY_ID_ATTR);
        assertThat(familyC).isNotBlank();
        String csrfB2 = csrfOf(sessionB.browser(), "/sessions", FIREFOX_LINUX);
        MvcResult revokeOtherRes = sessionB.browser().perform(withUa(
                sessionB.browser().form("/sessions/revoke", Form.of("familyId", familyC), csrfB2),
                FIREFOX_LINUX))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string(HttpHeaders.LOCATION, endsWith("/sessions")))
                .andReturn();
        assertThat(revokeOtherRes.getResponse().getHeaders(HttpHeaders.SET_COOKIE))
                .noneMatch(line -> line.contains("Max-Age=0"));
        assertThat(sessionB.browser().session().isInvalid()).isFalse();
        sessionC.browser().perform(withUa(sessionC.browser().get("/issues"), CHROME_WIN))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string(HttpHeaders.LOCATION, endsWith("/login")));

        // Self-session revoke invalidates HttpSession and expires both session and persistent cookies immediately
        SignedInState selfRevoke = signInWithPasskey(CHROME_WIN);
        String selfFamily = (String) selfRevoke.browser().session().getAttribute(AdminSessionCookies.FAMILY_ID_ATTR);
        String csrfSelf = csrfOf(selfRevoke.browser(), "/sessions", CHROME_WIN);
        MvcResult selfRevokeRes = selfRevoke.browser().perform(withUa(
                selfRevoke.browser().form("/sessions/revoke", Form.of("familyId", selfFamily), csrfSelf),
                CHROME_WIN).cookie(new Cookie(AdminSessionCookies.COOKIE_NAME, selfRevoke.authToken())))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string(HttpHeaders.LOCATION, endsWith("/login?logout")))
                .andReturn();
        assertThat(selfRevokeRes.getResponse().getHeaders(HttpHeaders.SET_COOKIE))
                .anyMatch(line -> line.startsWith("LEDGER_ADMIN_SESSION=") && line.contains("Max-Age=0"))
                .anyMatch(line -> line.startsWith(AdminSessionCookies.COOKIE_NAME + "=") && line.contains("Max-Age=0"));
        assertThat(selfRevoke.browser().session().isInvalid()).isTrue();
        Browser replaySelf = new Browser(mvc);
        replaySelf.perform(withUa(replaySelf.get("/issues"), CHROME_WIN)
                .cookie(new Cookie(AdminSessionCookies.COOKIE_NAME, selfRevoke.authToken())))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string(HttpHeaders.LOCATION, endsWith("/login")));

        // Single-session logout revokes family and clears auth cookie
        SignedInState sessionD = signInWithPasskey(CHROME_WIN);
        String csrfD = csrfOf(sessionD.browser(), "/sessions", CHROME_WIN);
        MvcResult logoutRes = sessionD.browser().perform(withUa(
                sessionD.browser().form("/logout", Form.of(), csrfD), CHROME_WIN)
                .cookie(new Cookie(AdminSessionCookies.COOKIE_NAME, sessionD.authToken())))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string(HttpHeaders.LOCATION, containsString("/login?logout"))).andReturn();
        assertThat(logoutRes.getResponse().getHeaders(HttpHeaders.SET_COOKIE))
                .anyMatch(line -> line.contains(AdminSessionCookies.COOKIE_NAME + "=") && line.contains("Max-Age=0"));
        Browser replayD = new Browser(mvc);
        replayD.perform(withUa(replayD.get("/issues"), CHROME_WIN)
                .cookie(new Cookie(AdminSessionCookies.COOKIE_NAME, sessionD.authToken())))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string(HttpHeaders.LOCATION, endsWith("/login")));

        // Revoke-all terminates every live family, invalidates caller HttpSession, and expires both cookies immediately
        String csrfB3 = csrfOf(sessionB.browser(), "/sessions", FIREFOX_LINUX);
        MvcResult revokeAllRes = sessionB.browser().perform(withUa(
                sessionB.browser().form("/sessions/revoke-all", Form.of(), csrfB3), FIREFOX_LINUX)
                .cookie(new Cookie(AdminSessionCookies.COOKIE_NAME, sessionB.authToken())))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string(HttpHeaders.LOCATION, containsString("/login?logout")))
                .andReturn();
        assertThat(revokeAllRes.getResponse().getHeaders(HttpHeaders.SET_COOKIE))
                .anyMatch(line -> line.startsWith("LEDGER_ADMIN_SESSION=") && line.contains("Max-Age=0"))
                .anyMatch(line -> line.startsWith(AdminSessionCookies.COOKIE_NAME + "=") && line.contains("Max-Age=0"));
        assertThat(sessionB.browser().session().isInvalid()).isTrue();
        Browser replayAll = new Browser(mvc);
        replayAll.perform(withUa(replayAll.get("/issues"), FIREFOX_LINUX)
                .cookie(new Cookie(AdminSessionCookies.COOKIE_NAME, sessionB.authToken())))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string(HttpHeaders.LOCATION, endsWith("/login")));
        // Wait out remaining TTL to verify natural clock expiry too
        SignedInState sessionE = signInWithPasskey(CHROME_WIN);
        clock.advance(Duration.ofDays(1));
        sessionE.browser().perform(withUa(sessionE.browser().get("/issues"), CHROME_WIN))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string(HttpHeaders.LOCATION, endsWith("/login")));
        Browser expiredCookieBrowser = new Browser(mvc);
        expiredCookieBrowser.perform(withUa(expiredCookieBrowser.get("/login"), CHROME_WIN)
                .cookie(new Cookie(AdminSessionCookies.COOKIE_NAME, sessionE.authToken())))
                .andExpect(status().isOk()).andExpect(header().string("Content-Type", containsString("text/html")));
    }

    @Test
    @DisplayName("I0173-01: closing a passkey from a session that signed in with a passkey ends that session in the same response: the server session is invalidated, LEDGER_ADMIN_SESSION and LEDGER_ADMIN_AUTH are expired (Max-Age=0) with the attributes of the issued cookie, the browser goes to /login?logout, and neither the old session nor the old cookie opens a page")
    void passkeyRevokeFromAPasskeySessionEndsItInTheResponse() throws Exception {
        SoftwarePasskey extra = liveExtraPasskey("i0173-self");
        SignedInState signedIn = signInWithPasskey(CHROME_WIN);
        Browser browser = signedIn.browser();
        String familyId = (String) browser.session().getAttribute(AdminSessionCookies.FAMILY_ID_ATTR);
        assertThat(familyId).isNotBlank();
        String csrf = csrfOf(browser, "/passkeys", CHROME_WIN);

        MvcResult closed = browser.perform(withUa(browser.form("/passkeys/revoke",
                Form.of("credentialId", extra.credentialId()), csrf), CHROME_WIN)
                .cookie(new Cookie(AdminSessionCookies.COOKIE_NAME, signedIn.authToken())))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string(HttpHeaders.LOCATION, endsWith("/login?logout")))
                .andReturn();

        List<String> setCookies = closed.getResponse().getHeaders(HttpHeaders.SET_COOKIE);
        String expiredSession = cookieLine(setCookies, "LEDGER_ADMIN_SESSION");
        String expiredAuth = cookieLine(setCookies, AdminSessionCookies.COOKIE_NAME);
        assertThat(expiredSession).contains("Max-Age=0");
        assertThat(expiredAuth).contains("Max-Age=0");
        assertThat(attributes(expiredAuth)).as("the expired auth cookie has the attributes of the issued one")
                .isEqualTo(attributes(signedIn.setCookieHeader()));
        assertThat(attributes(expiredSession)).as("the expired session cookie has the same attributes")
                .isEqualTo(attributes(signedIn.setCookieHeader()));
        assertThat(browser.session().isInvalid()).isTrue();
        assertThat((java.util.Map<String, Object>) closed.getFlashMap())
                .as("no flash is written into the ended session").isEmpty();
        assertThat(passkeys.findLive(extra.credentialId())).isEmpty();
        assertThat(sessionService.verifyAndTouch(familyId, ClientFingerprint.classifyUserAgent(CHROME_WIN)).status())
                .isEqualTo(VerifyStatus.EXPIRED_OR_REVOKED);

        Browser replay = new Browser(mvc);
        replay.perform(withUa(replay.get("/passkeys"), CHROME_WIN)
                .cookie(new Cookie(AdminSessionCookies.COOKIE_NAME, signedIn.authToken())))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string(HttpHeaders.LOCATION, endsWith("/login")));
    }

    @Test
    @DisplayName("I0173-02: closing a passkey from a session that signed in otherwise (a TOKEN session family) keeps that session: the answer goes back to /passkeys with the flash, expires no cookie, and the session still opens pages, while the passkey sessions are closed")
    void passkeyRevokeFromAnotherSignInKeepsTheSession() throws Exception {
        SoftwarePasskey extra = liveExtraPasskey("i0173-other");
        SignedInState passkeySession = signInWithPasskey(CHROME_WIN);
        String passkeyFamily = (String) passkeySession.browser().session()
                .getAttribute(AdminSessionCookies.FAMILY_ID_ATTR);
        IssuedSession tokenFamily = sessionService.createSession(OwnerIdentity.of("token:owner"), "owner",
                new SignInBinding(AdminSignInMethod.TOKEN, null), null);
        Browser tokenBrowser = Browser.signedIn(mvc);
        tokenBrowser.session().setAttribute(AdminSessionCookies.FAMILY_ID_ATTR, tokenFamily.familyId());

        MvcResult closed = tokenBrowser.perform(tokenBrowser.form("/passkeys/revoke",
                Form.of("credentialId", extra.credentialId()), tokenBrowser.csrfOf("/passkeys")))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string(HttpHeaders.LOCATION, endsWith("/passkeys")))
                .andReturn();

        assertThat(closed.getResponse().getHeaders(HttpHeaders.SET_COOKIE)).noneMatch(line -> line.contains("Max-Age=0"));
        assertThat((java.util.Map<String, Object>) closed.getFlashMap())
                .containsEntry("flashKey", "flash.passkeyRevoked");
        assertThat(tokenBrowser.session().isInvalid()).isFalse();
        tokenBrowser.perform(tokenBrowser.get("/passkeys")).andExpect(status().isOk());
        assertThat(sessionService.verifyAndTouch(passkeyFamily, ClientFingerprint.classifyUserAgent(CHROME_WIN))
                .status()).isEqualTo(VerifyStatus.EXPIRED_OR_REVOKED);
    }

    @Test
    @DisplayName("I0209-01: lowering the session lifetime below the age of the caller's own session ends that session in the same response: the policy is saved, the server session is invalidated, LEDGER_ADMIN_SESSION and LEDGER_ADMIN_AUTH are expired (Max-Age=0) with the attributes of the issued cookie, the browser goes to /login?logout with no flash, and neither the old session nor the old cookie opens a page")
    void loweringThePolicyBelowTheOwnSessionAgeEndsItInTheResponse() throws Exception {
        SignedInState signedIn = signInWithPasskey(CHROME_WIN);
        Browser browser = signedIn.browser();
        String familyId = (String) browser.session().getAttribute(AdminSessionCookies.FAMILY_ID_ATTR);
        clock.advance(Duration.ofMinutes(20));
        String csrf = csrfOf(browser, "/sessions", CHROME_WIN);

        MvcResult lowered = browser.perform(withUa(browser.form("/sessions/policy",
                Form.of("ttlValue", "15", "ttlUnit", "minutes"), csrf), CHROME_WIN)
                .cookie(new Cookie(AdminSessionCookies.COOKIE_NAME, signedIn.authToken())))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string(HttpHeaders.LOCATION, endsWith("/login?logout")))
                .andReturn();

        List<String> setCookies = lowered.getResponse().getHeaders(HttpHeaders.SET_COOKIE);
        String expiredSession = cookieLine(setCookies, "LEDGER_ADMIN_SESSION");
        String expiredAuth = cookieLine(setCookies, AdminSessionCookies.COOKIE_NAME);
        assertThat(expiredSession).contains("Max-Age=0");
        assertThat(expiredAuth).contains("Max-Age=0");
        assertThat(attributes(expiredAuth)).isEqualTo(attributes(signedIn.setCookieHeader()));
        assertThat(attributes(expiredSession)).isEqualTo(attributes(signedIn.setCookieHeader()));
        assertThat(browser.session().isInvalid()).isTrue();
        assertThat((java.util.Map<String, Object>) lowered.getFlashMap())
                .as("no flash is written into the ended session").isEmpty();
        assertThat(sessionService.currentPolicy().ttlMinutes()).isEqualTo(15);
        assertThat(sessionService.verifyAndTouch(familyId, ClientFingerprint.classifyUserAgent(CHROME_WIN)).status())
                .isEqualTo(VerifyStatus.EXPIRED_OR_REVOKED);

        Browser replay = new Browser(mvc);
        replay.perform(withUa(replay.get("/sessions"), CHROME_WIN)
                .cookie(new Cookie(AdminSessionCookies.COOKIE_NAME, signedIn.authToken())))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string(HttpHeaders.LOCATION, endsWith("/login")));
    }

    @Test
    @DisplayName("I0209-02: lowering the session lifetime to a limit the caller's own session is still inside keeps that session: the answer goes back to /sessions with the flash, expires no cookie, and the session still opens /sessions; an older session of another browser is ended")
    void loweringThePolicyAboveTheOwnSessionAgeKeepsIt() throws Exception {
        SignedInState older = signInWithPasskey(FIREFOX_LINUX);
        clock.advance(Duration.ofMinutes(20));
        SignedInState signedIn = signInWithPasskey(CHROME_WIN);
        Browser browser = signedIn.browser();
        String csrf = csrfOf(browser, "/sessions", CHROME_WIN);

        MvcResult lowered = browser.perform(withUa(browser.form("/sessions/policy",
                Form.of("ttlValue", "15", "ttlUnit", "minutes"), csrf), CHROME_WIN)
                .cookie(new Cookie(AdminSessionCookies.COOKIE_NAME, signedIn.authToken())))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string(HttpHeaders.LOCATION, endsWith("/sessions")))
                .andReturn();

        assertThat(lowered.getResponse().getHeaders(HttpHeaders.SET_COOKIE)).noneMatch(line -> line.contains("Max-Age=0"));
        assertThat((java.util.Map<String, Object>) lowered.getFlashMap())
                .containsEntry("flashKey", "flash.sessionPolicyUpdated");
        assertThat(browser.session().isInvalid()).isFalse();
        browser.perform(withUa(browser.get("/sessions"), CHROME_WIN)).andExpect(status().isOk());
        older.browser().perform(withUa(older.browser().get("/sessions"), FIREFOX_LINUX))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string(HttpHeaders.LOCATION, endsWith("/login")));
    }

    @Test
    @DisplayName("I0227-02: a sign-in restored from LEDGER_ADMIN_AUTH never lands under the id of the server session the request carries: that session loses the attributes it held before and gets a new id, and the sign-in and its session family are under the new id")
    void restoreReplacesTheCarriedServerSession() throws Exception {
        SignedInState signedIn = signInWithPasskey(CHROME_WIN);
        MockHttpSession carried = new MockHttpSession();
        carried.setAttribute("carried", "before the sign-in");
        String carriedId = carried.getId();

        MvcResult restored = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .get("/issues").session(carried).header("User-Agent", CHROME_WIN)
                .cookie(new Cookie(AdminSessionCookies.COOKIE_NAME, signedIn.authToken())))
                .andExpect(status().isOk()).andReturn();

        jakarta.servlet.http.HttpSession after = restored.getRequest().getSession(false);
        assertThat(after).isNotNull();
        assertThat(after.getId()).as("the restore issues a new session id").isNotEqualTo(carriedId);
        assertThat(after.getAttribute("carried")).as("nothing from before the sign-in is kept").isNull();
        assertThat(after.getAttribute(AdminSessionCookies.FAMILY_ID_ATTR)).isNotNull();
        assertThat(after.getAttribute(org.springframework.security.web.context.HttpSessionSecurityContextRepository
                .SPRING_SECURITY_CONTEXT_KEY)).isNotNull();
    }

    @Test
    @DisplayName("I0228-03: sessions that a lower lifetime ended stay ended when the lifetime is raised again: the caller that lowered it (ended in that response) and another browser signed in 20 minutes ago are ended for good; after a new session raises the lifetime to 1 day, the other browser's server session is sent to /login, neither cookie restores a session, and both families have ended")
    void sessionsEndedByALowerLifetimeStayEndedWhenItIsRaised() throws Exception {
        SignedInState caller = signInWithPasskey(CHROME_WIN);
        SignedInState other = signInWithPasskey(FIREFOX_LINUX);
        String callerFamily = (String) caller.browser().session().getAttribute(AdminSessionCookies.FAMILY_ID_ATTR);
        String otherFamily = (String) other.browser().session().getAttribute(AdminSessionCookies.FAMILY_ID_ATTR);
        clock.advance(Duration.ofMinutes(20));

        caller.browser().perform(withUa(caller.browser().form("/sessions/policy",
                Form.of("ttlValue", "15", "ttlUnit", "minutes"), csrfOf(caller.browser(), "/sessions", CHROME_WIN)),
                CHROME_WIN).cookie(new Cookie(AdminSessionCookies.COOKIE_NAME, caller.authToken())))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string(HttpHeaders.LOCATION, endsWith("/login?logout")));

        SignedInState raiser = signInWithPasskey(FIREFOX_LINUX);
        raiser.browser().perform(withUa(raiser.browser().form("/sessions/policy",
                Form.of("ttlValue", "1", "ttlUnit", "days"), csrfOf(raiser.browser(), "/sessions", FIREFOX_LINUX)),
                FIREFOX_LINUX)).andExpect(status().is3xxRedirection())
                .andExpect(header().string(HttpHeaders.LOCATION, endsWith("/sessions")));
        assertThat(sessionService.currentPolicy().ttlMinutes()).isEqualTo(1440);

        other.browser().perform(withUa(other.browser().get("/sessions"), FIREFOX_LINUX))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string(HttpHeaders.LOCATION, endsWith("/login")));
        Browser otherCookie = new Browser(mvc);
        otherCookie.perform(withUa(otherCookie.get("/sessions"), FIREFOX_LINUX)
                .cookie(new Cookie(AdminSessionCookies.COOKIE_NAME, other.authToken())))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string(HttpHeaders.LOCATION, endsWith("/login")));
        Browser callerCopy = new Browser(mvc);
        callerCopy.perform(withUa(callerCopy.get("/sessions"), CHROME_WIN)
                .cookie(new Cookie(AdminSessionCookies.COOKIE_NAME, caller.authToken())))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string(HttpHeaders.LOCATION, endsWith("/login")));
        assertThat(sessionService.hasEnded(callerFamily)).isTrue();
        assertThat(sessionService.hasEnded(otherFamily)).isTrue();
        raiser.browser().perform(withUa(raiser.browser().get("/sessions"), FIREFOX_LINUX)).andExpect(status().isOk());
    }

    @Test
    @DisplayName("I0230-02: with the passkey sign-in (the default) a token family bound to the configured admin token and an OpenID Connect family restore nothing from their cookies (sent to /login) and are revoked as SIGN_IN_CHANGED, while the cookie of a passkey sign-in restores")
    void familiesOfAnotherSignInDoNotRestoreUnderThePasskeySignIn() throws Exception {
        String client = ClientFingerprint.classifyUserAgent(CHROME_WIN);
        IssuedSession token = sessionService.createSession(OwnerIdentity.of("token:owner"), "owner",
                SessionSignIn.bindingOf(SignInMethod.TOKEN, AdminTestSettings.TOKEN, null, null,
                        sessionService.credentialSalt()), client);
        IssuedSession oidc = sessionService.createSession(OwnerIdentity.of("oidc:https://idp.example#s"), "owner",
                SessionSignIn.bindingOf(SignInMethod.OIDC, null, "https://idp.example", AdminTestSettings.OWNER_EMAIL, null),
                client);
        for (IssuedSession refused : List.of(token, oidc)) {
            Browser browser = new Browser(mvc);
            browser.perform(withUa(browser.get("/sessions"), CHROME_WIN)
                    .cookie(new Cookie(AdminSessionCookies.COOKIE_NAME, refused.rawToken())))
                    .andExpect(status().is3xxRedirection())
                    .andExpect(header().string(HttpHeaders.LOCATION, endsWith("/login")));
            assertThat(jdbc.sql("SELECT revocation_reason FROM admin_session_family WHERE family_id = :id")
                    .param("id", refused.familyId()).query(String.class).single()).isEqualTo("SIGN_IN_CHANGED");
        }

        SignedInState passkey = signInWithPasskey(CHROME_WIN);
        Browser restarted = new Browser(mvc);
        restarted.perform(withUa(restarted.get("/sessions"), CHROME_WIN)
                .cookie(new Cookie(AdminSessionCookies.COOKIE_NAME, passkey.authToken()))).andExpect(status().isOk());
    }

    @Test
    @DisplayName("FUP-10: with the passkey sign-in (the default), a live token family and a live OpenID Connect family are listed on /sessions until the revocation that runs when the admin web starts revokes them as SIGN_IN_CHANGED with one audit row of the server; after it /sessions lists neither, the passkey session is still listed and still opens it, and a second run revokes nothing and writes no row")
    void familiesOfAnotherSignInLeaveTheSessionsPageWhenTheServerStarts() throws Exception {
        String client = ClientFingerprint.classifyUserAgent(CHROME_WIN);
        IssuedSession token = sessionService.createSession(OwnerIdentity.of("token:owner"), "owner",
                SessionSignIn.bindingOf(SignInMethod.TOKEN, AdminTestSettings.TOKEN, null, null,
                        sessionService.credentialSalt()), client);
        IssuedSession oidc = sessionService.createSession(OwnerIdentity.of("oidc:https://idp.example#s"), "owner",
                SessionSignIn.bindingOf(SignInMethod.OIDC, null, "https://idp.example", AdminTestSettings.OWNER_EMAIL, null),
                client);
        SignedInState passkey = signInWithPasskey(CHROME_WIN);
        String passkeyFamily = jdbc.sql("SELECT family_id FROM admin_session_family WHERE sign_in_method = 'PASSKEY' "
                + "AND revoked_at IS NULL ORDER BY created_at DESC, family_id DESC LIMIT 1").query(String.class).single();
        String before = sessionsPage(passkey);
        assertThat(before).contains(shortIdOf(token.familyId()), shortIdOf(oidc.familyId()), shortIdOf(passkeyFamily));
        long lastAudit = jdbc.sql("SELECT COALESCE(MAX(id), 0) FROM owner_audit").query(Long.class).single();

        int revoked = signInChangeSweep.sweep();

        assertThat(revoked).as("the two families of this test and any other live one of another sign-in")
                .isGreaterThanOrEqualTo(2);
        for (IssuedSession family : List.of(token, oidc)) {
            assertThat(jdbc.sql("SELECT revocation_reason || ':' || revoked_by FROM admin_session_family "
                    + "WHERE family_id = :id").param("id", family.familyId()).query(String.class).single())
                    .isEqualTo("SIGN_IN_CHANGED:system");
        }
        assertThat(jdbc.sql("SELECT actor || '|' || operation || '|' || subject || '|' || detail FROM owner_audit "
                + "WHERE id > :after ORDER BY id").param("after", lastAudit).query(String.class).list())
                .containsExactly("system|SIGN_IN_CHANGED|admin-session|revoked=" + revoked);
        String after = sessionsPage(passkey);
        assertThat(after).contains(shortIdOf(passkeyFamily)).doesNotContain(shortIdOf(token.familyId()),
                shortIdOf(oidc.familyId()));

        long afterSweep = jdbc.sql("SELECT COALESCE(MAX(id), 0) FROM owner_audit").query(Long.class).single();
        assertThat(signInChangeSweep.sweep()).isZero();
        assertThat(jdbc.sql("SELECT COALESCE(MAX(id), 0) FROM owner_audit").query(Long.class).single())
                .isEqualTo(afterSweep);
    }

    /** The sessions page as the browser of {@code signedIn} sees it. */
    private String sessionsPage(SignedInState signedIn) throws Exception {
        return signedIn.browser().perform(withUa(signedIn.browser().get("/sessions"), CHROME_WIN))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    /** The short id of a family as the sessions page shows it, inside its code element. */
    private static String shortIdOf(String familyId) {
        return "<code>" + familyId.substring(0, 8) + "</code>";
    }

    /** A second live passkey (as an installation from before the one-passkey rule has it), so that one can be closed. */
    private SoftwarePasskey liveExtraPasskey(String label) {
        SoftwarePasskey key = new SoftwarePasskey();
        PasskeyUser owner = passkeys.owner().orElseThrow();
        passkeyRows.insert(new OwnerPasskey(key.credentialId(), owner.userId(), key.publicKey(), 0, 1, 0, 0, "",
                key.attestationObject(TestPasskeys.RP_ID), label, PasskeyService.fingerprint(key.publicKey()),
                "legacy", clock.instant()));
        return key;
    }

    private static String cookieLine(List<String> setCookies, String name) {
        return setCookies.stream().filter(line -> line.startsWith(name + "=")).findFirst()
                .orElseThrow(() -> new AssertionError("no Set-Cookie for " + name + ": " + setCookies));
    }

    /** The attributes of a Set-Cookie line other than its value and its lifetime (Path, HttpOnly, Secure, SameSite). */
    private static java.util.Set<String> attributes(String setCookie) {
        return java.util.Arrays.stream(setCookie.split(";")).skip(1).map(String::strip)
                .filter(part -> !part.startsWith("Max-Age=") && !part.startsWith("Expires="))
                .collect(java.util.stream.Collectors.toSet());
    }

    private record SignedInState(Browser browser, String authToken, String setCookieHeader) {
    }

    private SignedInState signInWithPasskey(String userAgent) throws Exception {
        Browser browser = new Browser(mvc);
        String loginHtml = browser.perform(withUa(browser.get("/login"), userAgent))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String csrf = extractCsrf(loginHtml);
        MvcResult optionsResult = browser.perform(withUa(post(browser, "/webauthn/authenticate/options", csrf, null),
                userAgent)).andExpect(status().isOk()).andReturn();
        String challenge = JsonPath.read(optionsResult.getResponse().getContentAsString(), "$.challenge");
        SoftwarePasskey.Assertion assertion = TestPasskeys.OWNER.assertion(challenge, TestPasskeys.RP_ID,
                TestPasskeys.ORIGIN);
        MvcResult loginResult = browser.perform(withUa(post(browser, "/login/webauthn", csrf, loginBody(assertion)),
                userAgent)).andExpect(status().isOk()).andReturn();
        List<String> setCookies = loginResult.getResponse().getHeaders(HttpHeaders.SET_COOKIE);
        String header = setCookies.stream().filter(line -> line.startsWith(AdminSessionCookies.COOKIE_NAME + "="))
                .findFirst().orElseThrow(() -> new AssertionError("Missing LEDGER_ADMIN_AUTH cookie: " + setCookies));
        String token = extractCookieValue(setCookies, AdminSessionCookies.COOKIE_NAME);
        return new SignedInState(browser, token, header);
    }

    private static String csrfOf(Browser browser, String uri, String userAgent) throws Exception {
        String html = browser.perform(withUa(browser.get(uri), userAgent)).andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        return extractCsrf(html);
    }

    private static MockHttpServletRequestBuilder withUa(MockHttpServletRequestBuilder builder, String userAgent) {
        return builder.header("User-Agent", userAgent);
    }

    private static String extractCookieValue(List<String> setCookies, String name) {
        String prefix = name + "=";
        return setCookies.stream().filter(line -> line.startsWith(prefix)).findFirst()
                .map(line -> {
                    int semi = line.indexOf(';');
                    return semi < 0 ? line.substring(prefix.length()) : line.substring(prefix.length(), semi);
                }).orElse(null);
    }

    private static String extractCsrf(String html) {
        int idx = html.indexOf("name=\"_csrf\" value=\"");
        assertThat(idx).isGreaterThanOrEqualTo(0);
        int start = idx + "name=\"_csrf\" value=\"".length();
        int end = html.indexOf('"', start);
        return html.substring(start, end);
    }
}
