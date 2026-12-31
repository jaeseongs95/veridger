// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.attachment;

import java.time.Duration;
import java.util.List;
import org.springframework.util.backoff.BackOff;
import org.springframework.util.backoff.BackOffExecution;

/** The waits of the product as a back-off that a test hands to the transfers, so that it reads them and waits for none. */
final class RecordingBackOff {

    private RecordingBackOff() {
    }

    /** Each wait of the product is added to {@code waits}, and {@code millis} are waited in its place. */
    static BackOff of(List<Duration> waits, long millis) {
        return () -> {
            BackOffExecution product = TransferHttp.busyWaits().start();
            return () -> {
                long wait = product.nextBackOff();
                if (wait == BackOffExecution.STOP) {
                    return BackOffExecution.STOP;
                }
                waits.add(Duration.ofMillis(wait));
                return millis;
            };
        };
    }
}
