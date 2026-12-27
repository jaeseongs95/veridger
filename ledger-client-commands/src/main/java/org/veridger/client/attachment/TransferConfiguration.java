// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.attachment;

import java.net.http.HttpClient;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.veridger.client.HttpConnections;
import tools.jackson.databind.json.JsonMapper;

/** The transfers of the commands; {@link AttachmentTransfers} makes them for a program that is no command line. */
@Configuration(proxyBeanMethods = false)
class TransferConfiguration {

    /** The one HTTP client of every request with the connections of this process; it ends with the program. */
    @Bean
    HttpClient httpClient() {
        return HttpConnections.clientOfThisProcess();
    }

    @Bean
    TransferHttp transferHttp(JsonMapper json, HttpClient httpClient) {
        return TransferHttp.create(json, httpClient);
    }

    @Bean
    DownloadClient downloadClient(TransferEndpoint endpoint, TransferHttp transfer) {
        return new DownloadClient(endpoint, transfer, DownloadClient.IDLE);
    }
}
