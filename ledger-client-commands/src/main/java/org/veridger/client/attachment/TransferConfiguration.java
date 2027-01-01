// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.attachment;

import java.net.http.HttpClient;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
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
    DownloadClient downloadClient(TransferEndpoint endpoint, TransferHttp transfer,
            @Qualifier("idleReadExecutor") SimpleAsyncTaskExecutor idleReadExecutor) {
        return new DownloadClient(endpoint, transfer, DownloadClient.IDLE, idleReadExecutor);
    }

    /**
     * The reads of a download, each on a daemon thread of its own, so that a body that stops can be given up. It is for these reads
     * alone: as a default candidate it would keep Boot from making the task executor of the program that imports this.
     */
    @Bean(defaultCandidate = false)
    @Lazy
    SimpleAsyncTaskExecutor idleReadExecutor() {
        SimpleAsyncTaskExecutor executor = new SimpleAsyncTaskExecutor("idle-input-");
        executor.setDaemon(true);
        return executor;
    }
}
