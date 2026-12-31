// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.ci.http;

import java.net.InetAddress;
import java.time.Clock;
import org.apache.hc.core5.ssl.SSLContexts;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.veridger.application.json.LedgerJson;
import org.veridger.database.repository.OidcTrustRepository;

/** Gives the loader of the OIDC keys the real network: the HTTP transport of the server and the DNS of the machine. */
@Configuration(proxyBeanMethods = false)
public class OidcKeyConfiguration {

    @Bean
    OidcHttpTransport oidcHttpTransport() {
        return new PinnedOidcTransport(System::nanoTime, new PinnedHttpClients(SSLContexts::createDefault));
    }

    @Bean
    OidcHttpTransport.HostResolver oidcHostResolver() {
        return InetAddress::getAllByName;
    }

    @Bean
    HttpOidcKeySource httpOidcKeySource(OidcTrustRepository trusts, LedgerJson json, Clock clock,
            OidcHttpTransport transport, OidcHttpTransport.HostResolver hostResolver) {
        return new HttpOidcKeySource(trusts, json, clock, transport, hostResolver);
    }
}
