// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;

/**
 * Steps on a host that need no order among themselves, such as stopping the two servers, run side by side, so that they take as
 * long as the longest of them. Every step runs to its end whether or not another fails.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class SideBySide {

    /** A step on the host. */
    @FunctionalInterface
    public interface Step {
        void run() throws IOException, InterruptedException;
    }

    /** Runs the steps and returns when all ended; the failure of the first one that failed is thrown, the others with it. */
    public static void run(List<Step> steps) throws IOException, InterruptedException {
        if (steps.isEmpty()) {
            return;
        }
        List<Future<@Nullable Void>> ended;
        try (ExecutorService workers = Executors.newFixedThreadPool(steps.size())) {
            ended = workers.invokeAll(steps.stream().<Callable<@Nullable Void>>map(step -> () -> {
                step.run();
                return null;
            }).toList());
        }
        List<Throwable> failures = new ArrayList<>();
        for (Future<@Nullable Void> step : ended) {
            try {
                step.get();
            } catch (ExecutionException failed) {
                failures.add(failed.getCause());
            }
        }
        if (failures.isEmpty()) {
            return;
        }
        Throwable first = failures.getFirst();
        failures.stream().skip(1).forEach(first::addSuppressed);
        switch (first) {
            case IOException failure -> throw failure;
            case InterruptedException interrupted -> throw interrupted;
            case RuntimeException failure -> throw failure;
            case Error error -> throw error;
            default -> throw new IllegalStateException(first);
        }
    }
}
