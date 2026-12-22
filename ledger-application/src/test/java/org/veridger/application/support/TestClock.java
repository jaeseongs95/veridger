// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.support;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

/** A UTC clock the test sets. */
public final class TestClock extends Clock {

    /** Where the clock of a test context starts. */
    public static final Instant START = Instant.parse("2026-11-05T10:00:00Z");

    private volatile Instant now;

    public TestClock(Instant start) {
        this.now = start;
    }

    public void set(Instant instant) {
        this.now = instant;
    }

    /** Lets {@code delta} pass; called by the one thread of the test. */
    public void advance(Duration delta) {
        set(now.plus(delta));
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
        return now;
    }
}
