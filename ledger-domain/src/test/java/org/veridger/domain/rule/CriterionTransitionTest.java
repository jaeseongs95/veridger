// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import static org.assertj.core.api.Assertions.assertThatCode;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.domain.Expect;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.Evidence;
import org.veridger.domain.value.SessionKey;

/** DOM-019, VRF-017: the transitions of a criterion. */
class CriterionTransitionTest {

    private static final Evidence EVIDENCE = Evidence.of("https://ci.example/run/1", null);

    private static final AuthorId ME = AuthorId.of("claude:me");

    private static final AuthorId OTHER = AuthorId.of("codex:other");

    @Test
    @VeridgerCase(testRef = "org.veridger.domain.TransitionPolicyTest.dom019_criterionPolicy()")
    @DisplayName("DOM-019: a criterion moves to COMPLETED, MET or NOT_MET only with evidence (EVIDENCE_REQUIRED), leaving MET to UNKNOWN needs evidence too, and a move to the same state is TRANSITION_INVALID")
    void dom019_criterionPolicy() {
        CriterionReports none = new CriterionReports(List.of());
        for (CriterionState to : List.of(CriterionState.COMPLETED, CriterionState.MET, CriterionState.NOT_MET)) {
            Expect.assertFailsWith(TransitionCode.EVIDENCE_REQUIRED, () -> CriterionState.UNKNOWN.requireTransitionTo(to,
                    Evidence.NONE, ME.sessionKey(), List.of(), none));
            assertThatCode(() -> CriterionState.UNKNOWN.requireTransitionTo(to, EVIDENCE, ME.sessionKey(), List.of(),
                    none)).doesNotThrowAnyException();
        }
        Expect.assertFailsWith(TransitionCode.EVIDENCE_REQUIRED, () -> CriterionState.MET.requireTransitionTo(
                CriterionState.UNKNOWN, Evidence.NONE, ME.sessionKey(), List.of(), none));
        assertThatCode(() -> CriterionState.MET.requireTransitionTo(CriterionState.UNKNOWN, EVIDENCE,
                ME.sessionKey(), List.of(), none)).doesNotThrowAnyException();
        Expect.assertFailsWith(TransitionCode.TRANSITION_INVALID,
                () -> CriterionState.MET.requireTransitionTo(CriterionState.MET, EVIDENCE, ME.sessionKey(), List.of(),
                        none));
    }

    @DisplayName("VRF-017: the registrant and the completer of a criterion do not judge it; another session or no known registrant may; evidence comes first")
    @Test
    @VeridgerCase(testRef = "org.veridger.domain.TransitionPolicyTest.vrf017_theSessionThatRegisteredOrCompletedACriterionDoesNotJudgeIt()")
    void vrf017_theSessionThatRegisteredOrCompletedACriterionDoesNotJudgeIt() {
        List<SessionKey> registrants = List.of(ME.sessionKey());
        CriterionReports completedByOther = new CriterionReports(
                List.of(new CriterionTransition(CriterionState.ACTIVE, CriterionState.COMPLETED, OTHER)));
        for (CriterionState to : List.of(CriterionState.MET, CriterionState.NOT_MET)) {
            Expect.assertFailsWith(TransitionCode.SAME_SESSION, () -> CriterionState.UNKNOWN.requireTransitionTo(to,
                    EVIDENCE, ME.sessionKey(), registrants, completedByOther));
            Expect.assertFailsWith(TransitionCode.SAME_SESSION, () -> CriterionState.COMPLETED.requireTransitionTo(to,
                    EVIDENCE, OTHER.sessionKey(), registrants, completedByOther));
            assertThatCode(() -> CriterionState.UNKNOWN.requireTransitionTo(to, EVIDENCE,
                    AuthorId.of("claude:independent").sessionKey(), registrants, completedByOther))
                    .doesNotThrowAnyException();
        }
        Expect.assertFailsWith(TransitionCode.EVIDENCE_REQUIRED, () -> CriterionState.MET.requireTransitionTo(
                CriterionState.UNKNOWN, Evidence.NONE, ME.sessionKey(), registrants, completedByOther));
        assertThatCode(() -> CriterionState.MET.requireTransitionTo(CriterionState.UNKNOWN, EVIDENCE,
                ME.sessionKey(), registrants, completedByOther)).doesNotThrowAnyException();
        Expect.assertFailsWith(TransitionCode.EVIDENCE_REQUIRED, () -> CriterionState.UNKNOWN.requireTransitionTo(
                CriterionState.MET, Evidence.NONE, ME.sessionKey(), registrants, completedByOther));
        Expect.assertFailsWith(TransitionCode.EVIDENCE_REQUIRED, () -> CriterionState.UNKNOWN.requireTransitionTo(
                CriterionState.NOT_MET, Evidence.NONE, ME.sessionKey(), registrants, completedByOther));
        // no registrant is known and nobody reported the completion: any session may judge it
        CriterionReports unreported = new CriterionReports(List.of());
        for (CriterionState to : List.of(CriterionState.MET, CriterionState.NOT_MET)) {
            assertThatCode(() -> CriterionState.UNKNOWN.requireTransitionTo(to, EVIDENCE, ME.sessionKey(), List.of(),
                    unreported)).doesNotThrowAnyException();
            assertThatCode(() -> CriterionState.COMPLETED.requireTransitionTo(to, EVIDENCE, OTHER.sessionKey(),
                    List.of(), unreported)).doesNotThrowAnyException();
        }
    }
}
