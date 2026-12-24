// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.support;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/**
 * Runs callables at the same time on platform threads (Spring task executors) and collects their outcomes.
 * Platform threads, because a blocked JDBC call pins a virtual thread's carrier and a test JVM with one processor
 * would then never let the lock holder finish.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class Parallel {

    /** What one task ended with: its value or the exception it threw. */
    public record Outcome<T>(@Nullable T value, @Nullable Throwable failure) {

        public boolean succeeded() {
            return failure == null;
        }
    }

    /** Runs all tasks concurrently (all start together) and returns the outcome of each, in task order. */
    public static <T> List<Outcome<T>> all(List<Callable<T>> tasks) {
        return all(tasks, tasks.size());
    }

    /** Same with at most {@code threads} tasks running at a time. */
    public static <T> List<Outcome<T>> all(List<Callable<T>> tasks, int threads) {
        CountDownLatch start = new CountDownLatch(1);
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(threads);
        executor.setMaxPoolSize(threads);
        executor.setThreadNamePrefix("parallel-");
        executor.initialize();
        try {
            List<Future<T>> futures = new ArrayList<>();
            for (Callable<T> task : tasks) {
                futures.add(executor.submit(() -> {
                    start.await();
                    return task.call();
                }));
            }
            start.countDown();
            List<Outcome<T>> results = new ArrayList<>();
            for (Future<T> future : futures) {
                results.add(outcome(future));
            }
            return results;
        } catch (TimeoutException e) {
            throw new IllegalStateException("parallel run did not finish", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("parallel run interrupted", e);
        } finally {
            executor.shutdown();
        }
    }

    /** The value of a finished task, or the failure it ended with (the cause of the execution failure). */
    private static <T> Outcome<T> outcome(Future<T> future) throws InterruptedException, TimeoutException {
        try {
            return new Outcome<>(future.get(180, TimeUnit.SECONDS), null);
        } catch (ExecutionException e) {
            return new Outcome<>(null, e.getCause());
        }
    }

    /**
     * Starts the task on its own thread and returns the future. The executor only starts the thread: closing it right
     * after (no termination timeout is set) refuses further tasks and leaves the started one running.
     */
    public static <T> Future<T> start(Callable<T> task) {
        try (SimpleAsyncTaskExecutor executor = new SimpleAsyncTaskExecutor("parallel-")) {
            return executor.submit(task);
        }
    }
}
