// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.attachment;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.function.Consumer;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.springframework.context.support.GenericApplicationContext;
import tools.jackson.databind.json.JsonMapper;

/** The seam of the waits before a busy chunk is sent again: a test of the command line reads how long the program would wait. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class RecordedWaits {

    /** Registers the transfer client of the product with waits that are added to the list and not waited. */
    public static Consumer<GenericApplicationContext> into(List<Duration> waits) {
        return context -> context.registerBean("testTransferHttp", TransferHttp.class,
                () -> new TransferHttp(context.getBean(JsonMapper.class), context.getBean(HttpClient.class),
                        RecordingBackOff.of(waits, 0)),
                definition -> definition.setPrimary(true));
    }
}
