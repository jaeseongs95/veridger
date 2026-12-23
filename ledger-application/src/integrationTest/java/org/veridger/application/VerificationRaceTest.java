// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Optional;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.api.DisplayName;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.VerificationRuleTest.Path;
import org.veridger.application.support.Expect;
import org.veridger.application.support.HeldTransaction;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.write.WriteResult.RecordVerificationResult;
import org.veridger.domain.error.ErrorCode;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.rule.HistoryEntity;

/**
 * VER-24 and VER-25: a verification record and a completion of the same issue or task are serialized by the row of the issue or
 * task. One is run in a transaction that stays open ({@link HeldTransaction}); the other is started on its own connection and the
 * test waits until the database shows it waiting for the first, then lets the first commit. No clock and no sleep decide the order.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class VerificationRaceTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8790")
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

        Optional<ErrorCode> outcome = failing.commitBefore(() -> Expect.outcome(
                () -> VerificationRuleTest.complete(s, path, kind, id, null)));

        assertThat(outcome).contains(TransitionCode.VERIFICATION_REQUIRED);
        assertThat(VerificationRuleTest.state(s, kind, id)).isEqualTo(before);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8791")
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
        Optional<ErrorCode> outcome = completing.commitBefore(() -> Expect.outcome(
                () -> VerificationRuleTest.verify(s, checker, "FAIL", kind, id)));

        assertThat(outcome).isEmpty();
        assertThat(VerificationRuleTest.state(s, kind, id)).isEqualTo(VerificationRuleTest.done(kind));
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM verification_target WHERE issue_id = ? OR task_id = ?").param(id).param(id).query(Long.class).single())
                .isEqualTo(2);
    }
}
