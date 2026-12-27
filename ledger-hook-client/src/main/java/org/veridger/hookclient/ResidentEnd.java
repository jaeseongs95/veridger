// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;

/** Waits for a resident program to end, and ends one that does not end by itself. */
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
final class ResidentEnd {

    /** How a wait for the end of a program ended ({@link #await}). */
    enum GoneWait {
        /** The program is gone. */
        GONE,
        /** The program is still alive after the whole wait of its own length: it does not end by itself. */
        WAITED_IN_FULL,
        /** The program is still alive when the limit cut the wait short: it may still be ending, and the time is out. */
        OUT_OF_TIME
    }

    private final ResidentLauncher.ProcessControl processes;
    private final long goneWaitMillis;
    /** The clock and the pause of every wait. */
    private final Ticker ticker;

    /** Waits until the program is gone, no longer than {@code goneWaitMillis} and the limit; says which of the two ended the wait. */
    GoneWait await(ResidentAddress address, Deadline limit) throws ResidentException {
        Deadline.Wait wait = limit.waitUpTo(goneWaitMillis);
        long end = ticker.nanoTime() + wait.millis() * 1_000_000L;
        while (processes.isLive(address)) {
            if (ticker.nanoTime() - end >= 0) {
                return wait.cutByBudget() ? GoneWait.OUT_OF_TIME : GoneWait.WAITED_IN_FULL;
            }
            pause();
        }
        return GoneWait.GONE;
    }

    void force(ResidentAddress address) {
        processes.destroy(address);
    }

    /** One pause between two looks at what is waited for. */
    void pause() throws ResidentException {
        try {
            ticker.sleep(ResidentLauncher.POLL_MILLIS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new ResidentException("the client was interrupted while waiting for the resident hook program", interrupted);
        }
    }
}
