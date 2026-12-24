// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import java.io.Closeable;
import java.io.IOException;
import java.nio.file.Path;
import lombok.RequiredArgsConstructor;

/**
 * The system clock, but its first pauses take no real time: the clock jumps over them, up to {@code skipMillis} in all, and every
 * pause after that is a real one. For a test whose client first waits its full length for a program that does not end, and then
 * waits for real processes (the forced end of that program, the start of another): the first wait is decided on the clock, as
 * long as the product makes it, and the processes get their real time.
 */
@RequiredArgsConstructor
final class SkippingTicker implements Ticker {

    private static final long NANOS_PER_MILLI = 1_000_000L;

    private final long skipMillis;
    /** Read and written by the one thread that waits. */
    private long skipped;

    @Override
    public long nanoTime() {
        return SYSTEM.nanoTime() + skipped * NANOS_PER_MILLI;
    }

    @Override
    public void sleep(long millis) throws InterruptedException {
        if (skipped + millis <= skipMillis) {
            skipped += millis;
        } else {
            SYSTEM.sleep(millis);
        }
    }

    @Override
    public Closeable awaitLock(Path file, long millis) throws IOException {
        return SYSTEM.awaitLock(file, millis);
    }
}
