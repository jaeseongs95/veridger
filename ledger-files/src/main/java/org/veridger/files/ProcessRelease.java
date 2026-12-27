// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import java.time.Duration;
import java.util.Collection;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/**
 * Waits for processes until they have ended and closed their files, so that a file that one of them held can be deleted. An exit
 * code alone does not tell that: on Windows a process has its exit code before its handles are closed, and
 * {@link ProcessHandle#onExit()} waits for the code alone ({@link WindowsProcessExit} waits for the rest).
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class ProcessRelease {

    /**
     * Waits for every process of {@code processes}, not longer than {@code timeout} for all of them. An interrupt ends the wait for
     * the exit codes; the wait for the handles of an ended process that follows lasts no longer than the rest of the time.
     *
     * @return whether all of them ended and closed their files in time
     */
    public static boolean await(Collection<ProcessHandle> processes, Duration timeout) throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        CompletableFuture<?>[] exits = processes.stream().map(ProcessHandle::onExit).toArray(CompletableFuture<?>[]::new);
        try {
            CompletableFuture.allOf(exits).get(timeout.toNanos(), TimeUnit.NANOSECONDS);
        } catch (ExecutionException | TimeoutException stillRunning) {
            return false;
        }
        return processes.stream().allMatch(process ->
                WindowsProcessExit.signaled(process.pid(), Duration.ofNanos(deadline - System.nanoTime())));
    }
}
