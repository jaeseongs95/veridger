// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.support;

import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.springframework.transaction.support.TransactionTemplate;
import org.veridger.domain.error.ErrorCode;
import org.veridger.testing.database.LockWaits;

/**
 * A transaction on its own thread and its own connection that does its work and then stays open: the rows it changed stay locked until
 * {@link #release()}, which lets it commit, or {@link #rollBack()}, which rolls it back. The test starts a second statement on another
 * connection, waits until the database shows it waiting for this connection ({@link LockWaits}), and then releases
 * ({@link #commitBefore} does all of it). This is the two-connection race of the tests, made deterministic by the database's own lock
 * and not by the clock.
 */
public final class HeldTransaction<T> {

    private static final long SECONDS = 60;

    private final LedgerAppContext ctx;
    private final CountDownLatch held = new CountDownLatch(1);
    private final CountDownLatch release = new CountDownLatch(1);
    private final AtomicInteger backend = new AtomicInteger();
    private final AtomicBoolean rollBack = new AtomicBoolean();
    private final AtomicLong written = new AtomicLong();
    private final Future<T> result;

    private HeldTransaction(LedgerAppContext ctx, Supplier<T> work) {
        this.ctx = ctx;
        this.result = Parallel.start(() -> ctx.bean(TransactionTemplate.class).execute(status -> {
            try {
                long before = rowsWritten(ctx);
                T value = work.get();
                written.set(rowsWritten(ctx) - before);
                backend.set(LockWaits.backendPid(ctx.jdbc()));
                held.countDown();
                if (!release.await(SECONDS, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("the held transaction was not released");
                }
                if (rollBack.get()) {
                    status.setRollbackOnly();
                }
                return value;
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted while the transaction was held open", interrupted);
            } finally {
                held.countDown();
            }
        }));
    }

    /** The rows that the connection of the transaction has inserted, updated and deleted, as the database counts them. */
    private static long rowsWritten(LedgerAppContext ctx) {
        return ctx.jdbc().sql("SELECT COALESCE(SUM(n_tup_ins + n_tup_upd + n_tup_del), 0) FROM pg_stat_xact_user_tables")
                .query(Long.class).single();
    }

    /** Runs the work in a transaction that stays open. */
    public static <T> HeldTransaction<T> start(LedgerAppContext ctx, Supplier<T> work) {
        return new HeldTransaction<>(ctx, work);
    }

    /**
     * Waits until the work is done and the transaction is open; the process id of its database connection.
     *
     * @throws IllegalStateException when the work failed (the cause is its failure)
     */
    public int awaitHeld() throws InterruptedException {
        if (!held.await(SECONDS, TimeUnit.SECONDS)) {
            throw new IllegalStateException("the held transaction did not reach its work");
        }
        if (backend.get() == 0) {
            try {
                result.get(SECONDS, TimeUnit.SECONDS);
            } catch (ExecutionException failure) {
                throw new IllegalStateException("the work of the held transaction failed", failure.getCause());
            } catch (TimeoutException timeout) {
                throw new IllegalStateException("the held transaction did not end", timeout);
            }
            throw new IllegalStateException("the held transaction ended before it was released");
        }
        return backend.get();
    }

    /** Lets the transaction commit and returns what the work answered. */
    public T release() throws InterruptedException, ExecutionException, TimeoutException {
        release.countDown();
        return result.get(SECONDS, TimeUnit.SECONDS);
    }

    /**
     * Starts {@code second} on its own connection once the work is done, requires the database to show it waiting for this
     * transaction (a call that ends without waiting was not serialized and fails the test), and lets this transaction commit.
     *
     * @return what {@code second} answered
     */
    public <R> R commitBefore(Callable<R> second) throws InterruptedException, ExecutionException, TimeoutException {
        int holder = awaitHeld();
        Future<R> waiting = Parallel.start(second);
        LockWaits.awaitWaitingFor(ctx.jdbc(), holder);
        release();
        return waiting.get(SECONDS, TimeUnit.SECONDS);
    }

    /**
     * Starts {@code second} on its own connection once the work is done, waits until the database shows it waiting for this
     * transaction or until it has ended without waiting, and lets this transaction commit. For a race whose assertions refuse the
     * outcome of a call that did not wait.
     *
     * @return what {@code second} ended with: no value for a success, the error code of a business failure
     */
    public Optional<ErrorCode> commitAgainst(ThrowingCallable second)
            throws InterruptedException, ExecutionException, TimeoutException {
        int holder = awaitHeld();
        Future<Optional<ErrorCode>> contender = Parallel.start(() -> Expect.outcome(second));
        await().atMost(Duration.ofSeconds(30)).pollInterval(Duration.ofMillis(10))
                .until(() -> contender.isDone() || LockWaits.waitingFor(ctx.jdbc(), holder) > 0);
        release();
        return contender.get(SECONDS, TimeUnit.SECONDS);
    }

    /** Lets the transaction end with a rollback, so nothing of its work stays, and waits for that end. */
    public void rollBack() throws InterruptedException, ExecutionException, TimeoutException {
        rollBack.set(true);
        release();
    }

    /** What two operations ended with that waited in this order. */
    public record Met<A, B>(A first, B second) {
    }

    /**
     * Queues two operations behind this transaction, each on its own connection: starts {@code first} once the work is done and
     * requires the database to show it waiting for this transaction, starts {@code second} and requires it to wait for the first
     * one, and lets this transaction commit.
     *
     * <p>The two run in this order only when this transaction locks the row without writing it ({@code SELECT ... FOR UPDATE}). The
     * row then keeps its version: the first operation waits for this transaction while it holds the tuple lock of that version, and
     * the second one waits for that tuple lock. A transaction that wrote the row would leave a new version at its commit: both would
     * let the old version go and race for the new one, and either could win.
     *
     * @throws IllegalStateException when this transaction wrote a row
     */
    public <A, B> Met<A, B> commitBeforeBoth(Callable<A> first, Callable<B> second)
            throws InterruptedException, ExecutionException, TimeoutException {
        int holder = awaitHeld();
        if (written.get() > 0) {
            rollBack();
            throw new IllegalStateException("the transaction that two operations queue behind wrote a row; lock it with SELECT ... "
                    + "FOR UPDATE, or either of the two could go first");
        }
        Future<A> one = Parallel.start(first);
        LockWaits.awaitWaitingFor(ctx.jdbc(), holder);
        int waiter = ctx.jdbc().sql("SELECT pid FROM pg_stat_activity WHERE wait_event_type = 'Lock' "
                + "AND :holder = ANY (pg_blocking_pids(pid))").param("holder", holder).query(Integer.class).single();
        Future<B> two = Parallel.start(second);
        LockWaits.awaitWaitingFor(ctx.jdbc(), waiter);
        release();
        return new Met<>(one.get(SECONDS, TimeUnit.SECONDS), two.get(SECONDS, TimeUnit.SECONDS));
    }
}
