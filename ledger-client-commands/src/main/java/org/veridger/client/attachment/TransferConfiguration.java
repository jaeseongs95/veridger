// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.attachment;

import java.net.http.HttpClient;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Lazy;
import org.veridger.commandline.InstallDefaults;
import org.veridger.commandline.PackagedSeed;
import tools.jackson.databind.json.JsonMapper;

/**
 * The transfers of files, for the commands and for a program that is no command line ({@link AttachmentTransfers}). The program
 * that imports it gives the {@code JsonMapper} and the {@code HttpClient}. Nothing is made before a transfer is asked for.
 */
@Configuration(proxyBeanMethods = false)
@Import({ TransferEndpoint.class, InstallDefaults.class, PackagedSeed.class, UploadClient.class, AttachmentTransfers.class })
public class TransferConfiguration {

    @Bean
    @Lazy
    TransferHttp transferHttp(JsonMapper json, HttpClient httpClient) {
        return new TransferHttp(json, httpClient, TransferHttp.busyWaits());
    }

    @Bean
    @Lazy
    DownloadClient downloadClient(TransferEndpoint endpoint, TransferHttp transfer) {
        return new DownloadClient(endpoint, transfer, DownloadClient.IDLE);
    }
}
