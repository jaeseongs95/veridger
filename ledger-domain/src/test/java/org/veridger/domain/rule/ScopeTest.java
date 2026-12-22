// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.domain.Expect;
import org.veridger.domain.value.Tokens;

/** DOM-016, VER-39: the scopes of the grants and the scope of a transition. */
class ScopeTest {

    @DisplayName("DOM-016: scope of a transition")
    @Test
    @VeridgerCase(testRef = "org.veridger.domain.TransitionPolicyTest.dom016_scopeOfATransition()")
    void dom016_scopeOfATransition() {
        assertThat(Scope.forTransition(HistoryEntity.ISSUE, IssueStatus.OPEN, IssueStatus.VERIFIED))
                .isEqualTo(Scope.VERIFY);
        assertThat(Scope.forTransition(HistoryEntity.ISSUE, IssueStatus.VERIFIED, IssueStatus.OPEN))
                .isEqualTo(Scope.VERIFY);
        assertThat(Scope.forTransition(HistoryEntity.ISSUE, IssueStatus.OPEN, IssueStatus.DISPUTED))
                .isEqualTo(Scope.ISSUE_UPDATE);
        assertThat(Scope.forTransition(HistoryEntity.SPEC, SpecStatus.ACTIVE, SpecStatus.COMPLETED))
                .isEqualTo(Scope.SPEC_UPDATE);
        assertThat(Scope.forTransition(HistoryEntity.SPEC, SpecStatus.COMPLETED, SpecStatus.VERIFIED))
                .isEqualTo(Scope.VERIFY);
        assertThat(Scope.forTransition(HistoryEntity.TASK, TaskState.ACTIVE, TaskState.COMPLETED))
                .isEqualTo(Scope.TASK_UPDATE);
        assertThat(Scope.forTransition(HistoryEntity.TASK, TaskState.COMPLETED, TaskState.VERIFIED))
                .isEqualTo(Scope.VERIFY);
        assertThat(Scope.forTransition(HistoryEntity.CRITERION, CriterionState.UNKNOWN, CriterionState.MET))
                .isEqualTo(Scope.VERIFY);
        assertThat(Scope.forTransition(HistoryEntity.CRITERION, CriterionState.NOT_MET, CriterionState.UNKNOWN))
                .isEqualTo(Scope.VERIFY);
        Expect.assertInvalid(() -> Scope.forTransition(HistoryEntity.DELIVERABLE, IssueStatus.OPEN, IssueStatus.DISPUTED));
    }

    @DisplayName("VER-39: the stored name of every scope fits the column of a grant (session_grant.grant_scope VARCHAR(16))")
    @Test
    @VeridgerCase(testRef = "org.veridger.domain.EnumsAndCodesTest.ver39_everyScopeNameFitsTheGrantColumn()")
    void ver39_everyScopeNameFitsTheGrantColumn() {
        assertThat(Scope.values()).allSatisfy(scope -> assertThat(scope.name().length()).as(scope.name()).isLessThanOrEqualTo(16));
        assertThat(Tokens.parse("scope", "verification_record", Scope.values()).name()).isEqualTo("VERIFICATION_REC");
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.domain.TestCaseDomainTest.scopes()")
    @DisplayName("TCM-DOM-07 all test scopes stand outside legacy bundles, remain assignable, and test rows map to them")
    void scopes() {
        for (Scope bundle : List.of(Scope.ISSUE, Scope.SPEC, Scope.TASK, Scope.DELIVERABLE)) {
            assertThat(bundle.effectiveScopes())
                    .doesNotContain(Scope.TEST_SYNC, Scope.TEST_UPLOAD, Scope.TEST_SCOPE, Scope.TEST_REVIEW);
        }
        assertThat(Scope.TEST_SYNC.bundledScope()).isNull();
        assertThat(Scope.TEST_UPLOAD.bundledScope()).isNull();
        assertThat(Scope.TEST_SCOPE.bundledScope()).isNull();
        assertThat(Scope.TEST_REVIEW.bundledScope()).isNull();
        assertThat(Scope.assignable()).contains(Scope.TEST_SYNC, Scope.TEST_UPLOAD, Scope.TEST_SCOPE,
                Scope.TEST_REVIEW, Scope.VERIFY);
        assertThat(HistoryEntity.TEST_CASE.updateScope()).isEqualTo(Scope.TEST_SYNC);
        assertThat(HistoryEntity.TEST_PLAN.createScope()).isEqualTo(Scope.TEST_SYNC);
        assertThat(HistoryEntity.TEST_RUN.updateScope()).isEqualTo(Scope.TEST_UPLOAD);
        assertThat(HistoryEntity.TEST_SCOPE.updateScope()).isEqualTo(Scope.TEST_SCOPE);
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.domain.workrule.WorkRuleDomainTest.scopesAreStandalone()")
    @DisplayName("RULE_PROPOSE and RULE_PUBLISH are standalone assignable scopes outside all bundles")
    void scopesAreStandalone() {
        assertThat(Scope.assignable()).contains(Scope.RULE_PROPOSE, Scope.RULE_PUBLISH);
        for (Scope bundle : List.of(Scope.ISSUE, Scope.SPEC, Scope.TASK, Scope.DELIVERABLE, Scope.RULE_PROPOSE)) {
            assertThat(bundle.effectiveScopes()).doesNotContain(Scope.RULE_PUBLISH);
        }
        for (Scope bundle : List.of(Scope.ISSUE, Scope.SPEC, Scope.TASK, Scope.DELIVERABLE)) {
            assertThat(bundle.effectiveScopes()).doesNotContain(Scope.RULE_PROPOSE);
        }
        assertThat(CodeGroup.RULES_ENFORCEMENT.alwaysActive()).isTrue();
        assertThat(CodeGroup.WORK_RULE_KIND.alwaysActive()).isFalse();
    }
}
