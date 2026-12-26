// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.support;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.testing.database.LockWaits;

/**
 * Runs callables at the same time on platform threads (a Spring {@code SimpleAsyncTaskExecutor}: one new thread per
 * task) and collects their results. Platform threads, because a blocked JDBC call pins a virtual thread's carrier and
 * a test JVM with one processor would then never let the lock holder finish.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class Parallel {

    /** Runs all tasks concurrently; a task that fails makes the call fail with its cause. */
    public static <T> List<T> all(List<Callable<T>> tasks) {
        try (SimpleAsyncTaskExecutor executor = new SimpleAsyncTaskExecutor("parallel-")) {
            List<Future<T>> futures = new ArrayList<>();
            for (Callable<T> task : tasks) {
                futures.add(executor.submit(task));
            }
            List<T> results = new ArrayList<>();
            for (Future<T> future : futures) {
                results.add(future.get(120, TimeUnit.SECONDS));
            }
            return results;
        } catch (ExecutionException e) {
            throw new IllegalStateException("a parallel task failed", e.getCause());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("parallel run was interrupted", e);
        } catch (TimeoutException e) {
            throw new IllegalStateException("parallel run did not finish", e);
        }
    }

    /**
     * Starts {@code task} on its own thread and returns the future. The executor is closed at once: without a termination
     * timeout its close only refuses new tasks, and the started thread runs on to the end.
     */
    public static <T> Future<T> start(Callable<T> task) {
        try (SimpleAsyncTaskExecutor executor = new SimpleAsyncTaskExecutor("parallel-")) {
            return executor.submit(task);
        }
    }

    /**
     * Starts {@code task} on its own thread and returns when it waits for a lock that the transaction of the calling thread holds.
     * The task goes on when the caller ends that transaction.
     *
     * @param jdbc the client of the transaction
     */
    public static <T> Future<T> startBehind(JdbcClient jdbc, Callable<T> task) {
        int holder = LockWaits.backendPid(jdbc);
        Future<T> started = start(task);
        LockWaits.awaitWaitingFor(jdbc, holder);
        return started;
    }
}
