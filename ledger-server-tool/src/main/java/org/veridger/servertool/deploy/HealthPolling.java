// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import java.io.IOException;
import java.io.Serial;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import org.springframework.core.retry.RetryException;
import org.springframework.core.retry.RetryPolicy;
import org.springframework.core.retry.RetryTemplate;
import org.springframework.util.backoff.BackOff;
import org.springframework.util.backoff.BackOffExecution;
import org.springframework.util.backoff.ExponentialBackOff;

/**
 * Asks again until services answer, on a {@link RetryTemplate}. One polling has one ceiling for everything that is asked of it:
 * the waits of its {@link BackOff} add up to it at most, and no wait starts that would end after it on the clock.
 */
public final class HealthPolling {

    private static final Duration INTERVAL = Duration.ofSeconds(1);

    /** One question. */
    @FunctionalInterface
    public interface Check {
        /** Empty when the service answers; otherwise the failure that stands if no more is asked. */
        Optional<IOException> stillDown() throws IOException, InterruptedException;
    }

    /** The answer was no: asked again while the polling has waits left. */
    private static final class Down extends Exception {

        @Serial
        private static final long serialVersionUID = 1L;

        private final IOException failure;

        private Down(IOException failure) {
            super(failure);
            this.failure = failure;
        }
    }

    private final BackOffExecution waits;
    private final Clock clock;
    private final Instant deadline;

    /** @param waits the waits between two questions of a ceiling: {@link #waits} in the product */
    public HealthPolling(Function<Duration, BackOff> waits, Clock clock, Duration ceiling) {
        this.waits = waits.apply(Objects.requireNonNull(ceiling, "ceiling")).start();
        this.clock = Objects.requireNonNull(clock, "clock");
        this.deadline = clock.instant().plus(ceiling);
    }

    /** A second between two questions, until the waits add up to {@code ceiling}. */
    public static BackOff waits(Duration ceiling) {
        ExponentialBackOff waits = new ExponentialBackOff(INTERVAL.toMillis(), 1);
        waits.setMaxElapsedTime(ceiling.toMillis());
        return waits;
    }

    /**
     * Returns when {@code check} finds nothing wrong.
     *
     * @throws IOException the last failure of the check when the ceiling is reached, or one that the check itself throws, which
     *         ends the polling at once
     */
    public void await(Check check) throws IOException, InterruptedException {
        Duration remaining = Duration.between(clock.instant(), deadline);
        // a timeout of zero would mean none
        RetryTemplate tries = new RetryTemplate(RetryPolicy.builder().backOff(() -> waits).includes(Down.class)
                .timeout(remaining.isPositive() ? remaining : Duration.ofMillis(1)).build());
        try {
            tries.execute(() -> {
                Optional<IOException> failure = check.stillDown();
                if (failure.isPresent()) {
                    throw new Down(failure.orElseThrow());
                }
                return null;
            });
        } catch (RetryException given) {
            // a wait that was interrupted leaves the flag set and no InterruptedException
            if (Thread.interrupted()) {
                throw new InterruptedException();
            }
            switch (given.getCause()) {
                case Down down -> throw down.failure;
                case IOException failure -> throw failure;
                case InterruptedException interrupted -> throw interrupted;
                case RuntimeException failure -> throw failure;
                case Error error -> throw error;
                case Throwable other -> throw new IllegalStateException(other);
            }
        }
    }
}
