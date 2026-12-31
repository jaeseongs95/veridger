// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.attachment;

import java.net.http.HttpClient;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.veridger.client.HttpConnections;

/**
 * The HTTP client of the transfers, for a program that is no command line and imports it beside {@link TransferConfiguration}. The
 * commands have the one client of their process, so their scan leaves this configuration out.
 */
@Configuration(proxyBeanMethods = false)
public class TransferClientConfiguration {

    /**
     * A client of its own, apart from every other of the program: the signed ticket of a transfer is its only credential. The end
     * of the program does not wait for a transfer to finish: the same command resumes an upload and receives a download again.
     */
    @Bean(destroyMethod = "shutdownNow")
    @Lazy
    HttpClient transferClient() {
        return HttpConnections.clientOfThisProcess();
    }
}
