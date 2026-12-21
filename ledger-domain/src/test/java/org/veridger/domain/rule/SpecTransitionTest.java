// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import static org.assertj.core.api.Assertions.assertThatCode;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.domain.Expect;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.Evidence;

/** SPEC-20: the transitions of a spec. */
class SpecTransitionTest {

    private static final Evidence EVIDENCE = Evidence.of("https://ci.example/run/1", null);

    @Test
    @VeridgerCase(testRef = "org.veridger.domain.TransitionPolicyTest.spec20_specLifecycleEnforcesCompletionEvidenceAndIndependentReview()")
    void spec20_specLifecycleEnforcesCompletionEvidenceAndIndependentReview() {
        AuthorId owner = AuthorId.of("claude:owner");
        AuthorId worker = AuthorId.of("codex:worker");
        AuthorId reviewer = AuthorId.of("claude:reviewer");
        SpecReports reports = new SpecReports(List.of(
                new SpecTransition(SpecStatus.ACTIVE, SpecStatus.COMPLETED, worker),
                new SpecTransition(SpecStatus.COMPLETED, SpecStatus.VERIFIED, reviewer),
                new SpecTransition(SpecStatus.VERIFIED, SpecStatus.COMPLETED, reviewer)));
        Expect.assertFailsWith(TransitionCode.EVIDENCE_REQUIRED, () -> SpecStatus.ACTIVE.requireTransitionTo(
                SpecStatus.COMPLETED, Evidence.NONE, worker.sessionKey(), List.of(), new SpecReports(List.of())));
        Expect.assertFailsWith(TransitionCode.TRANSITION_INVALID, () -> SpecStatus.ACTIVE.requireTransitionTo(
                SpecStatus.VERIFIED, EVIDENCE, reviewer.sessionKey(), List.of(), reports));
        Expect.assertFailsWith(TransitionCode.SAME_SESSION, () -> SpecStatus.COMPLETED.requireTransitionTo(
                SpecStatus.VERIFIED, EVIDENCE, owner.sessionKey(), List.of(owner.sessionKey()), reports));
        Expect.assertFailsWith(TransitionCode.SAME_SESSION, () -> SpecStatus.COMPLETED.requireTransitionTo(
                SpecStatus.VERIFIED, EVIDENCE, worker.sessionKey(), List.of(owner.sessionKey()), reports));
        assertThatCode(() -> SpecStatus.COMPLETED.requireTransitionTo(
                SpecStatus.VERIFIED, EVIDENCE, reviewer.sessionKey(), List.of(owner.sessionKey()), reports))
                .doesNotThrowAnyException();
        Expect.assertFailsWith(TransitionCode.EVIDENCE_REQUIRED, () -> SpecStatus.VERIFIED.requireTransitionTo(
                SpecStatus.ACTIVE, Evidence.NONE, reviewer.sessionKey(), List.of(), reports));
    }
}
