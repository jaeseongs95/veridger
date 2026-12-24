// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.filter.annotation.TypeExcludeFilters;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ContextConfiguration;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.session.AdminSessionCookies;
import org.veridger.admin.support.AdminTestInfrastructure;
import org.veridger.admin.support.AdminTestSettings;
import org.veridger.admin.support.RealHttp;
import org.veridger.admin.support.RealHttp.Reply;
import org.veridger.admin.support.Seeds;
import org.veridger.testing.database.TestDatabaseScanFilter;
import org.veridger.testing.database.TestDriverRegistration;
import org.veridger.testplatform.database.ClonedDatabaseInitializer;

/**
 * Real embedded Tomcat verification for persistent admin session cookie attributes ({@code HttpOnly},
 * {@code SameSite=Strict}, {@code Path=/}, {@code Max-Age=86400}), transparent session restoration when
 * {@code LEDGER_ADMIN_SESSION} is discarded, token rotation, and {@code GET /login -> /} auto-redirect.
 */
@VeridgerKind("INT")
@ContextConfiguration(initializers = {ClonedDatabaseInitializer.class, TestDriverRegistration.class})
@SpringBootTest(classes = LedgerAdminApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {AdminTestSettings.TOKEN_PROPERTY, AdminTestSettings.AGENT_TOKEN_PROPERTY,
            AdminTestSettings.INSECURE_COOKIE, AdminTestSettings.NO_GLOBAL_CAP, AdminTestSettings.QUIET_BANNER,
            AdminTestSettings.QUIET_LOG, AdminTestSettings.NO_JMX, "ledger.admin.sign-in=token"})
@TypeExcludeFilters(TestDatabaseScanFilter.class)
@Import({AdminTestInfrastructure.class, Seeds.class})
class AdminSessionRealServerTest {

    private static final String UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36";

    @LocalServerPort
    private int port;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7519")
    @Test
    @DisplayName("Real Tomcat issues hardened LEDGER_ADMIN_AUTH cookie, restores session when JSESSION cookie is discarded, and redirects GET /login to /")
    void persistentCookieRestoresSessionAcrossRestartInRealTomcat() {
        RealHttp http = new RealHttp(port);
        Reply loginPage = http.get("/login", "User-Agent", UA);
        String initialSession = loginPage.sessionId().orElseThrow();

        Reply login = http.postForm("/login",
                "username=owner&token=" + AdminTestSettings.TOKEN + "&_csrf=" + loginPage.csrf(),
                "Cookie", RealHttp.cookie(initialSession), "User-Agent", UA);
        assertThat(login.status()).isEqualTo(302);

        String authCookieLine = authCookieLine(login).orElseThrow();
        assertThat(authCookieLine).contains("HttpOnly").contains("SameSite=Strict").contains("Path=/")
                .contains("Max-Age=86400");
        String firstAuthToken = cookieValue(authCookieLine);

        // Discard LEDGER_ADMIN_SESSION (browser restart) and access /issues with only LEDGER_ADMIN_AUTH
        Reply restored = http.get("/issues", "Cookie", AdminSessionCookies.COOKIE_NAME + "=" + firstAuthToken,
                "User-Agent", UA);
        assertThat(restored.status()).isEqualTo(200);
        assertThat(restored.sessionId()).isPresent();
        String rotatedCookieLine = authCookieLine(restored).orElseThrow();
        String secondAuthToken = cookieValue(rotatedCookieLine);
        assertThat(secondAuthToken).isNotBlank().isNotEqualTo(firstAuthToken);

        // Discard LEDGER_ADMIN_SESSION again and visit /login -> 302 redirect to / (no login screen)
        Reply skippedLogin = http.get("/login", "Cookie", AdminSessionCookies.COOKIE_NAME + "=" + secondAuthToken,
                "User-Agent", UA);
        assertThat(skippedLogin.status()).isEqualTo(302);
        assertThat(skippedLogin.header("Location")).hasValueSatisfying(loc -> assertThat(loc).endsWith("/"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7520")
    @Test
    @DisplayName("on real Tomcat a sign-in restored from LEDGER_ADMIN_AUTH lives only in a server session with a new id: the request carries an anonymous session made before, the restoring response sets a different LEDGER_ADMIN_SESSION, the new id opens /issues and the earlier id alone opens nothing")
    void restoredSignInGetsANewServerSessionId() {
        RealHttp http = new RealHttp(port);
        Reply loginPage = http.get("/login", "User-Agent", UA);
        Reply login = http.postForm("/login",
                "username=owner&token=" + AdminTestSettings.TOKEN + "&_csrf=" + loginPage.csrf(),
                "Cookie", RealHttp.cookie(loginPage.sessionId().orElseThrow()), "User-Agent", UA);
        assertThat(login.status()).isEqualTo(302);
        String authToken = cookieValue(authCookieLine(login).orElseThrow());

        String anonymous = http.get("/login", "User-Agent", UA).sessionId().orElseThrow();
        assertThat(http.get("/issues", "Cookie", RealHttp.cookie(anonymous), "User-Agent", UA).status())
                .as("the anonymous session alone opens nothing").isIn(302, 401);

        Reply restored = http.get("/issues", "Cookie", RealHttp.cookie(anonymous) + "; "
                + AdminSessionCookies.COOKIE_NAME + "=" + authToken, "User-Agent", UA);
        assertThat(restored.status()).isEqualTo(200);
        String issued = restored.sessionId().orElseThrow(() -> new AssertionError("the restore set no new session id"));
        assertThat(issued).isNotEqualTo(anonymous);

        assertThat(http.get("/issues", "Cookie", RealHttp.cookie(issued), "User-Agent", UA).status()).isEqualTo(200);
        Reply earlier = http.get("/issues", "Cookie", RealHttp.cookie(anonymous), "User-Agent", UA);
        assertThat(earlier.status()).as("the session id from before the restore is not signed in").isIn(302, 401);
    }

    private static Optional<String> authCookieLine(Reply reply) {
        String prefix = AdminSessionCookies.COOKIE_NAME + "=";
        return reply.headers().allValues("Set-Cookie").stream().filter(line -> line.startsWith(prefix)).findFirst();
    }

    private static String cookieValue(String line) {
        int eq = line.indexOf('=');
        int semi = line.indexOf(';');
        return semi < 0 ? line.substring(eq + 1) : line.substring(eq + 1, semi);
    }
}
