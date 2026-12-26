// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident;

import java.time.Duration;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import lombok.AccessLevel;
import lombok.Getter;

/**
 * The share of the heap that the calls in flight may take, so that the resident program never runs out of memory: a call takes
 * its share, from the length it declares, before a byte of its body is read, and gives it back when it is answered. The share of
 * a call is {@link #EXPANSION} times its length (the body, the decoded call, what the hook builds from the input and the answer),
 * counted in mebibytes; the budget is three quarters of the largest heap of the program. A call waits while the budget is taken
 * by others; past its wait it is answered as busy. The largest call the wire allows fits in the budget of a heap of 512 MiB; in a
 * smaller one it takes the whole budget. The MCP requests of the agents take their share of the same budget.
 */
public final class CallMemory {

    /** Bytes of heap that one byte of a call may take while it is answered. */
    static final int EXPANSION = 8;
    private static final long UNIT = 1024L * 1024L;

    private final Semaphore shares;
    @Getter(AccessLevel.PACKAGE)
    private final int total;
    private final Duration wait;

    /** @param wait how long a call waits for its share while other calls hold the budget */
    CallMemory(long heapBytes, Duration wait) {
        this.wait = wait;
        // a heap of more mebibytes than an int counts would overflow the count of shares
        this.total = Math.clamp(heapBytes / 4 * 3 / UNIT, 1, Integer.MAX_VALUE);
        this.shares = new Semaphore(total, true);
    }

    /** The share of a call of {@code declaredBytes}, at least one and at most the whole budget. */
    public int shareOf(long declaredBytes) {
        long needed = (declaredBytes * EXPANSION + UNIT - 1) / UNIT;
        return Math.clamp(needed, 1, total);
    }

    /** Takes {@code share}, waiting for the calls that hold the budget; false when it stays taken or the thread is interrupted. */
    public boolean enter(int share) {
        try {
            return shares.tryAcquire(share, wait.toNanos(), TimeUnit.NANOSECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** Gives {@code share} back. */
    public void leave(int share) {
        shares.release(share);
    }
}
