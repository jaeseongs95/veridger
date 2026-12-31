// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.attachment;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.util.backoff.BackOff;
import org.veridger.client.HttpConnections;
import org.veridger.commandline.InstallDefaults;
import org.veridger.commandline.PackagedSeed;
import tools.jackson.databind.json.JsonMapper;

/** The transfer clients as the container assembles them, with the doubles of a test in place of the parts that they replace. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class TransferTestBeans {

    private static final List<Class<?>> PRODUCT = List.of(TransferEndpoint.class, InstallDefaults.class, PackagedSeed.class,
            TransferHttp.class, UploadClient.class, TestUploadClient.class, CiUploadClient.class, DownloadClient.class,
            AttachmentsDownloadCommand.class);

    /**
     * A new container of the transfer clients; the caller closes it. A double takes the place of the product class or of the
     * value (the wait while the server is busy, the idle time of a download) that it is an instance of.
     */
    static AnnotationConfigApplicationContext context(Object... doubles) {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        List<Object> values = new java.util.ArrayList<>(List.of(doubles));
        for (Object otherwise : List.of(JsonMapper.builder().build(), TransferHttp.busyWaits(), DownloadClient.IDLE,
                HttpConnections.clientOfThisProcess())) {
            if (List.of(JsonMapper.class, BackOff.class, Duration.class, HttpClient.class).stream()
                    .noneMatch(type -> type.isInstance(otherwise) && values.stream().anyMatch(type::isInstance))) {
                values.add(otherwise);
            }
        }
        for (int index = 0; index < values.size(); index++) {
            context.getBeanFactory().registerSingleton("given" + index, values.get(index));
        }
        PRODUCT.stream().filter(type -> values.stream().noneMatch(type::isInstance))
                .forEach(type -> context.registerBean(type, definition -> definition.setLazyInit(true)));
        if (values.stream().noneMatch(AsyncTaskExecutor.class::isInstance)) {
            context.registerBean("idleReadExecutor", SimpleAsyncTaskExecutor.class,
                    () -> new TransferConfiguration().idleReadExecutor(), definition -> definition.setLazyInit(true));
        }
        context.refresh();
        return context;
    }
}
