// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetAddress;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.admin.support.AdminTestInfrastructure;
import org.veridger.admin.support.AdminTestSettings;
import org.veridger.admin.support.CaughtSessions;
import org.veridger.admin.support.RemoteAddressProbe;
import org.veridger.testplatform.database.ClonedDatabaseInitializer;
import org.springframework.test.context.ContextConfiguration;
import org.veridger.admin.support.RealHttp;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.veridger.testing.database.TestDatabaseScanFilter;
import org.veridger.testing.database.TestDriverRegistration;
import org.springframework.boot.test.context.filter.annotation.TypeExcludeFilters;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * ADM-026 (untrusted peer): a peer that is not one of the trusted proxies of the product (here another loopback address than the
 * one of the proxy) cannot make the cookie {@code Secure} with the forwarding headers: they are ignored. The settings are those
 * of {@link ForwardedProtoTrustedTest}, in the same order, so both classes use one application.
 */
@VeridgerKind("INT")
@ContextConfiguration(initializers = {ClonedDatabaseInitializer.class, TestDriverRegistration.class})
@SpringBootTest(classes = LedgerAdminApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {AdminTestSettings.TOKEN_PROPERTY, AdminTestSettings.AGENT_TOKEN_PROPERTY, AdminTestSettings.INSECURE_COOKIE,
            AdminTestSettings.NO_GLOBAL_CAP, AdminTestSettings.QUIET_BANNER, AdminTestSettings.QUIET_LOG,
            AdminTestSettings.NO_JMX})
@TypeExcludeFilters(TestDatabaseScanFilter.class)
@Import({AdminTestInfrastructure.class, RemoteAddressProbe.Configuration.class, CaughtSessions.Configuration.class})
class ForwardedProtoUntrustedTest {

    @LocalServerPort
    private int port;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7672")
    @Test
    @DisplayName("ADM-026: X-Forwarded-Proto: https from a peer that is not a trusted proxy is ignored")
    void adm026_untrustedPeerCannotMakeTheCookieSecure() {
        RealHttp http = new RealHttp(port, InetAddress.ofLiteral("127.0.0.2"));

        String cookie = http.get("/login", "X-Forwarded-Proto", "https", "X-Forwarded-For", "203.0.113.9")
                .sessionCookieLine().orElseThrow();

        assertThat(cookie).doesNotContain("Secure").contains("SameSite=Strict");
    }
}
