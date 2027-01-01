// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.attachment;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.util.backoff.BackOff;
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
     * The containers of one test. Their beans are for use while they are open: closing one ends its HTTP client, so a test keeps
     * this in an {@code @AutoClose} field.
     */
    static final class Containers implements AutoCloseable {

        private final List<AnnotationConfigApplicationContext> open = new ArrayList<>();

        /** The bean of a new container with these doubles, as {@link TransferTestBeans#context} makes it. */
        <T> T bean(Class<T> type, Object... doubles) {
            AnnotationConfigApplicationContext made = context(doubles);
            open.add(made);
            return made.getBean(type);
        }

        @Override
        public void close() {
            open.forEach(AnnotationConfigApplicationContext::close);
        }
    }

    /**
     * A new container of the transfer clients; the caller closes it. A double takes the place of the product class or of the
     * value (the wait while the server is busy, the idle time of a download) that it is an instance of. The reads of a download
     * run on the executor of the product's configuration.
     */
    static AnnotationConfigApplicationContext context(Object... doubles) {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        List<Object> values = new ArrayList<>(List.of(doubles));
        for (Object otherwise : List.of(JsonMapper.builder().build(), TransferHttp.busyWaits(), DownloadClient.IDLE,
                new TransferConfiguration().idleReadExecutor())) {
            if (Stream.of(JsonMapper.class, BackOff.class, Duration.class, AsyncTaskExecutor.class)
                    .noneMatch(type -> type.isInstance(otherwise) && values.stream().anyMatch(type::isInstance))) {
                values.add(otherwise);
            }
        }
        for (int index = 0; index < values.size(); index++) {
            context.getBeanFactory().registerSingleton("given" + index, values.get(index));
        }
        PRODUCT.stream().filter(type -> values.stream().noneMatch(type::isInstance))
                .forEach(type -> context.registerBean(type, definition -> definition.setLazyInit(true)));
        // the client of the product, which the container ends when it is closed
        if (values.stream().noneMatch(HttpClient.class::isInstance)) {
            context.register(TransferClientConfiguration.class);
        }
        context.refresh();
        return context;
    }
}
