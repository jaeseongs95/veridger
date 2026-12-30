// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.attachment;

import java.net.http.HttpClient;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.veridger.client.HttpConnections;

/** The client of the transfers for a program that has none of its own for them, apart from any client that carries a token. */
@Configuration(proxyBeanMethods = false)
public class TransferClientConfiguration {

    /** A {@code @Bean} method because the client is the one that the options of this process name. */
    @Bean
    @Lazy
    HttpClient transferClient() {
        return HttpConnections.clientOfThisProcess();
    }
}
