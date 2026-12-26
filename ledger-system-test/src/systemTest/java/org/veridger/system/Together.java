// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.system;

import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Stream;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/** Steps that do not need each other: most of a step is the start of a program, so they run at the same time. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class Together {

    /** A step, with an answer that nobody asks for. */
    @FunctionalInterface
    interface Step {

        Object take() throws Exception;
    }

    /** Runs the steps and waits for all of them; the first one in the order given that failed fails the test. */
    static void run(Step... steps) throws InterruptedException, ExecutionException {
        try (ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Callable<Object>> calls = Stream.of(steps).<Callable<Object>>map(step -> step::take).toList();
            for (Future<Object> step : threads.invokeAll(calls)) {
                step.get();
            }
        }
    }
}
