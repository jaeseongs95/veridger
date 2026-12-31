// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.reauth;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.mock.web.MockHttpSession;
import org.veridger.testing.Waits;

/**
 * A session that stops the first request that reads one attribute right after the read, so a second request of the same session
 * can be started between the read and the removal of the attribute ({@link #inTurn}).
 */
@RequiredArgsConstructor
final class HeldSession extends MockHttpSession {

    private static final Duration LIMIT = Duration.ofSeconds(10);

    private final String attribute;
    private final AtomicBoolean stopped = new AtomicBoolean();
    private final CountDownLatch read = new CountDownLatch(1);
    private final CountDownLatch release = new CountDownLatch(1);

    @Override
    public @Nullable Object getAttribute(String name) {
        Object value = super.getAttribute(name);
        if (Objects.equals(attribute, name) && stopped.compareAndSet(false, true)) {
            read.countDown();
            try {
                if (!release.await(30, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("the first request was not released");
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted while the first request was held", interrupted);
            }
        }
        return value;
    }

    /**
     * Runs {@code first} until it has read the attribute, starts {@code second}, requires it to be blocked by the first, and lets
     * the first go on.
     *
     * @return what the two answered, the first one first
     */
    <T> List<T> inTurn(Callable<T> first, Callable<T> second) throws Exception {
        FutureTask<T> one = new FutureTask<>(first);
        FutureTask<T> two = new FutureTask<>(second);
        Thread.ofPlatform().daemon().start(one);
        try {
            awaitRead();
            Thread waiting = Thread.ofPlatform().daemon().start(two);
            Waits.untilOrFail("the second request waits for the first", LIMIT,
                    () -> waiting.getState() == Thread.State.BLOCKED);
        } finally {
            release.countDown();
        }
        return List.of(one.get(LIMIT.toSeconds(), TimeUnit.SECONDS), two.get(LIMIT.toSeconds(), TimeUnit.SECONDS));
    }

    private void awaitRead() throws InterruptedException {
        if (!read.await(LIMIT.toSeconds(), TimeUnit.SECONDS)) {
            throw new AssertionError("the first request did not read " + attribute);
        }
    }
}
