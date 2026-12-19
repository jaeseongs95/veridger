// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.support;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/**
 * The clock of a test context whose tests move time. It follows the system clock until a test freezes or advances it; a test
 * that moves it puts it back with {@link #reset()} when it ends, so the next test of the shared context starts on the system
 * clock again. Import {@link InTheContext} to make it the clock of the server under test.
 */
public final class MovableClock extends Clock {

    private final AtomicReference<Reading> reading = new AtomicReference<>(new Running(Duration.ZERO));

    /** Stops the clock at its current reading: it stands still until {@link #advance(Duration)} or {@link #reset()}. */
    public void freeze() {
        reading.updateAndGet(current -> new Stopped(current.instant()));
    }

    /** Moves the clock forward: a running clock keeps running that much ahead, a frozen one stands still that much later. */
    public void advance(Duration by) {
        reading.updateAndGet(current -> current.plus(by));
    }

    /** Puts the clock back on the system clock. */
    public void reset() {
        reading.set(new Running(Duration.ZERO));
    }

    @Override
    public ZoneId getZone() {
        return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
        return this;
    }

    @Override
    public Instant instant() {
        return reading.get().instant();
    }

    private sealed interface Reading permits Running, Stopped {

        Instant instant();

        Reading plus(Duration by);
    }

    /** The system clock plus an offset. */
    private record Running(Duration offset) implements Reading {

        @Override
        public Instant instant() {
            return Instant.now().plus(offset);
        }

        @Override
        public Reading plus(Duration by) {
            return new Running(offset.plus(by));
        }
    }

    /** A clock that stands still at one instant. */
    private record Stopped(Instant at) implements Reading {

        @Override
        public Instant instant() {
            return at;
        }

        @Override
        public Reading plus(Duration by) {
            return new Stopped(at.plus(by));
        }
    }

    /** Declares the one movable clock of the context, preferred over the system clock of the server. */
    @TestConfiguration(proxyBeanMethods = false)
    public static class InTheContext {

        @Bean
        @Primary
        MovableClock movableClock() {
            return new MovableClock();
        }
    }
}
