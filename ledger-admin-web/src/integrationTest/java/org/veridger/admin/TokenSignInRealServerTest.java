// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.admin.support.AdminServerTest;
import org.veridger.admin.support.AdminTestSettings;
import org.veridger.admin.support.Page;
import org.veridger.admin.support.RealHttp;
import org.veridger.admin.support.RealHttp.Reply;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * PSK-TOK-06: the token form sign-in ({@code ledger.admin.sign-in=token}) in a real servlet container, because the session id
 * after the sign-in and the attributes of the cookie are what Tomcat and Spring Security do together (fixation protection).
 */
@VeridgerKind("INT")
@AdminServerTest
class TokenSignInRealServerTest {

    @LocalServerPort
    private int port;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7890")
    @Test
    @DisplayName("PSK-TOK-06: the token form gives a new session id (the id from before is dead: 401), the cookie is HttpOnly and SameSite=Strict")
    void tok06_fixationAndCookie() {
        RealHttp http = new RealHttp(port);
        Reply page = http.get("/login");
        String cookie = page.sessionCookieLine().orElseThrow();
        assertThat(cookie).startsWith("LEDGER_ADMIN_SESSION=").contains("HttpOnly").contains("SameSite=Strict");
        assertThat(Page.ofDocument(page.body()).flag("/tokenSignIn")).isTrue();

        String before = page.sessionId().orElseThrow();
        Reply login = http.postForm("/login", "username=owner&token=" + AdminTestSettings.TOKEN + "&_csrf=" + page.csrf(), "Cookie",
                RealHttp.cookie(before));
        http.assertSessionRenewed(login, before);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7891")
    @Test
    @DisplayName("ADM-081: a body that declares no length (sent in chunks) is read as it is: the token form signs in with it, and one above the limit is 413 PAYLOAD_TOO_LARGE before the sign-in reads it")
    void adm081_chunkedBodies() {
        RealHttp http = new RealHttp(port);
        Reply page = http.get("/login");
        String cookie = RealHttp.cookie(page.sessionId().orElseThrow());

        Reply tooLarge = http.postFormChunked("/login", "username=owner&token=" + "x".repeat(100_000) + "&_csrf=" + page.csrf(),
                "Cookie", cookie, "Accept", "application/json");
        Reply login = http.postFormChunked("/login",
                "username=owner&token=" + AdminTestSettings.TOKEN + "&_csrf=" + page.csrf(), "Cookie", cookie);

        assertThat(tooLarge.status()).isEqualTo(413);
        assertThat(login.status()).isEqualTo(302);
        assertThat(http.get("/api/session", "Cookie", RealHttp.cookie(login.sessionId().orElseThrow()), "Accept",
                "application/json").status()).isEqualTo(200);
    }
}
