// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.api.DisplayName;
import org.veridger.application.VerificationRuleTest.Path;
import org.veridger.application.support.HeldTransaction;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Parallel;
import org.veridger.application.support.Scenario;
import org.veridger.application.write.WriteResult.RecordVerificationResult;
import org.veridger.domain.error.ErrorCode;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.testing.database.LockWaits;

/**
 * VER-24 .. VER-25: a verification record and a completion of the same issue or task are serialized by the row of the issue or
 * task. One is run in a transaction that stays open ({@link HeldTransaction}); the other is started on its own connection and the
 * test waits until the database shows it waiting for the first, then lets the first commit. No clock and no sleep decide the order.
 */
@LedgerServiceTest
class VerificationRaceTest {

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("org.veridger.application.VerificationRuleTest#pathsAndKinds")
    @DisplayName("VER-24: a completion that meets a failed record being written waits for it and is refused with LATEST_FAILED; the passing record before it does not let it through")
    void completionWaitsForAFailedRecord(Path path, HistoryEntity kind, Scenario s) throws Exception {
        s.requireVerification();
        String id = VerificationRuleTest.target(s, kind);
        VerificationRuleTest.verify(s, "PASS", kind, id);
        String before = VerificationRuleTest.state(s, kind, id);
        // a separate checker session with only the verification scope: the two writes share no grant row, so only the row of the
        // issue or task can make the completion wait
        String checker = s.actorWith("verification_record");
        HeldTransaction<RecordVerificationResult> failing = HeldTransaction.start(s.ctx(),
                () -> VerificationRuleTest.verify(s, checker, "FAIL", kind, id));

        Optional<ErrorCode> outcome = contend(s, failing, () -> VerificationRuleTest.complete(s, path, kind, id, null));

        assertThat(outcome).contains(TransitionCode.VERIFICATION_REQUIRED);
        assertThat(VerificationRuleTest.state(s, kind, id)).isEqualTo(before);
    }

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("org.veridger.application.VerificationRuleTest#pathsAndKinds")
    @DisplayName("VER-25: a failed record that meets a completion being written waits for it and is then recorded; the completion stays (no retroactive refusal)")
    void recordWaitsForACompletion(Path path, HistoryEntity kind, Scenario s) throws Exception {
        s.requireVerification();
        String id = VerificationRuleTest.target(s, kind);
        VerificationRuleTest.verify(s, "PASS", kind, id);
        HeldTransaction<Long> completing = HeldTransaction.start(s.ctx(),
                () -> VerificationRuleTest.complete(s, path, kind, id, null));

        String checker = s.actorWith("verification_record");
        Optional<ErrorCode> outcome = contend(s, completing, () -> VerificationRuleTest.verify(s, checker, "FAIL", kind, id));

        assertThat(outcome).isEmpty();
        assertThat(VerificationRuleTest.state(s, kind, id)).isEqualTo(VerificationRuleTest.done(kind));
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM verification_target WHERE issue_id = ? OR task_id = ?").param(id).param(id).query(Long.class).single())
                .isEqualTo(2);
    }

    /**
     * Starts {@code write} once {@code held} has done its work, requires the database to show the write waiting for {@code held}
     * (a write that ends without waiting was not serialized and fails the test), lets {@code held} commit, and answers what the
     * write ended with.
     */
    private static <T> Optional<ErrorCode> contend(Scenario s, HeldTransaction<T> held, Callable<?> write) throws Exception {
        int holder = held.awaitHeld();
        Future<?> contender = Parallel.start(write);
        await().atMost(Duration.ofSeconds(30)).pollInterval(Duration.ofMillis(10))
                .until(() -> contender.isDone() || LockWaits.waitingFor(s.ctx().jdbc(), holder) > 0);
        assertThat(contender.isDone()).as("the second write must wait for the row the first one holds").isFalse();
        held.release();
        try {
            contender.get(60, TimeUnit.SECONDS);
            return Optional.empty();
        } catch (ExecutionException e) {
            assertThat(e.getCause()).as("only business failures are expected").isInstanceOf(LedgerException.class);
            return Optional.of(((LedgerException) e.getCause()).code());
        }
    }
}
