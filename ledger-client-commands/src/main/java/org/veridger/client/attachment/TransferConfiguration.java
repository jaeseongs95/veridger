// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.attachment;

import java.net.http.HttpClient;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.veridger.client.ClientProcessConfiguration;
import tools.jackson.databind.json.JsonMapper;

/** The transfers of the commands; {@link AttachmentTransfers} makes them for a program that is no command line. */
@Configuration(proxyBeanMethods = false)
@Import({ ClientProcessConfiguration.class, TransferEndpoint.class })
class TransferConfiguration {

    @Bean
    TransferHttp transferHttp(JsonMapper json, HttpClient httpClient) {
        return TransferHttp.create(json, httpClient);
    }

    @Bean
    DownloadClient downloadClient(TransferEndpoint endpoint, TransferHttp transfer) {
        return new DownloadClient(endpoint, transfer, DownloadClient.IDLE);
    }
}
