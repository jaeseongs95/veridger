// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import java.time.Duration;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import lombok.Getter;

/**
 * The share of the heap that the calls in flight may take, so that a program never runs out of memory: in the resident program a call
 * takes its share, from the length it declares, before a byte of its body is read, and gives it back when it is answered. The share of
 * a call is {@link #EXPANSION} times its length (the body, the decoded call, what the hook builds from the input and the answer),
 * counted in mebibytes; the budget is three quarters of the largest heap of the program. A call waits while the budget is taken
 * by others; past its wait it is answered as busy. The largest call the wire allows fits in the budget of a heap of 512 MiB; in a
 * smaller one it takes the whole budget. The hook calls, the commands of {@code ledger-cli} and the MCP requests of the agents take
 * their shares of the one budget. The program that an agent runs ({@link AgentPipe}) has a budget of its own for the messages that it
 * hands on ({@link #ofOneLargestCall}).
 */
public final class CallMemory {

    /** Bytes of heap that one byte of a call may take while it is answered. */
    static final int EXPANSION = 8;
    private static final long UNIT = 1024L * 1024L;
    /** How long a call waits for its share of the memory while other calls hold it. */
    public static final Duration DEFAULT_WAIT = Duration.ofSeconds(10);

    private final Semaphore shares;
    @Getter
    private final int total;
    private final Duration longestWait;

    private CallMemory(int total, Duration wait) {
        this.total = total;
        this.longestWait = wait;
        this.shares = new Semaphore(total, true);
    }

    /**
     * The budget of a program with this heap.
     *
     * @param wait how long a call waits for its share while other calls hold the budget
     */
    public static CallMemory ofHeap(long heapBytes, Duration wait) {
        // a heap of more mebibytes than an int counts would overflow the count of shares
        return new CallMemory(Math.clamp(heapBytes / 4 * 3 / UNIT, 1, Integer.MAX_VALUE), wait);
    }

    /**
     * The budget that the largest call takes alone: a program has to have room for that one, and all the calls in flight get no more
     * than it.
     */
    static CallMemory ofOneLargestCall(Duration wait) {
        return new CallMemory(Math.toIntExact(needed(Wire.MAX_REQUEST_BYTES)), wait);
    }

    private static long needed(long bytes) {
        return (bytes * EXPANSION + UNIT - 1) / UNIT;
    }

    /** The share of a call of {@code declaredBytes}, at least one and at most the whole budget. */
    public int shareOf(long declaredBytes) {
        return Math.clamp(needed(declaredBytes), 1, total);
    }

    /** Takes {@code share}, waiting for the calls that hold the budget; false when it stays taken or the thread is interrupted. */
    public boolean enter(int share) {
        try {
            return shares.tryAcquire(share, longestWait.toNanos(), TimeUnit.NANOSECONDS);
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
