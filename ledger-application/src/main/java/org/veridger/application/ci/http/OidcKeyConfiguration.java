// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.ci.http;

import java.net.InetAddress;
import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.veridger.application.json.LedgerJson;
import org.veridger.database.repository.OidcTrustRepository;

/** Gives the loader of the OIDC keys the real network: the HTTP transport of the server and the DNS of the machine. */
@Configuration(proxyBeanMethods = false)
public class OidcKeyConfiguration {

    @Bean
    HttpOidcKeySource httpOidcKeySource(OidcTrustRepository trusts, LedgerJson json, Clock clock) {
        return new HttpOidcKeySource(trusts, json, clock, HttpOidcKeySource.defaultTransport(), InetAddress::getAllByName);
    }
}
