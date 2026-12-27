// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.veridger.testing.Refusals.refusal;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.value.Tokens;

/** DOM-016, VER-39: the scopes of the grants and the scope of a transition. */
@VeridgerKind("UNIT")
class ScopeTest {

    @DisplayName("DOM-016: scope of a transition")
    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2160")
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
        assertThatThrownBy(() -> Scope.forTransition(HistoryEntity.DELIVERABLE, IssueStatus.OPEN, IssueStatus.DISPUTED))
                .satisfies(refusal("entity", ValidationReason.HAS_NO_STATE, "deliverable"));
    }

    @DisplayName("VER-39: the stored name of every scope fits the column of a grant (session_grant.grant_scope VARCHAR(16))")
    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2250")
    void ver39_everyScopeNameFitsTheGrantColumn() {
        assertThat(Scope.values()).allSatisfy(scope -> assertThat(scope.name().length()).as(scope.name()).isLessThanOrEqualTo(16));
        assertThat(Tokens.parse("scope", "verification_record", Scope.values()).name()).isEqualTo("VERIFICATION_REC");
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2199")
    @DisplayName("TCM-DOM-07 the rows of the tests map to the test scopes")
    void scopes() {
        assertThat(HistoryEntity.TEST_CASE.updateScope()).isEqualTo(Scope.TEST_SYNC);
        assertThat(HistoryEntity.TEST_PLAN.createScope()).isEqualTo(Scope.TEST_SYNC);
        assertThat(HistoryEntity.TEST_RUN.updateScope()).isEqualTo(Scope.TEST_UPLOAD);
        assertThat(HistoryEntity.TEST_SCOPE.updateScope()).isEqualTo(Scope.TEST_SCOPE);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7775")
    @Test
    @DisplayName("every scope is one permission that is granted by itself; the names that stood for several are no scopes")
    void everyScopeIsAssignable() {
        assertThat(Scope.assignable()).containsExactly(Scope.values());
        for (String retired : List.of("issue", "spec", "task", "deliverable")) {
            assertThatThrownBy(() -> Tokens.parse("scope", retired, Scope.values()))
                    .satisfies(refusal("scope", ValidationReason.UNKNOWN_VALUE, retired));
        }
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2193")
    @DisplayName("the codes of the rule enforcement are always active, those of the kinds of a work rule are not")
    void theRuleCodeGroupsSayWhetherTheyAreAlwaysActive() {
        assertThat(CodeGroup.RULES_ENFORCEMENT.alwaysActive()).isTrue();
        assertThat(CodeGroup.WORK_RULE_KIND.alwaysActive()).isFalse();
    }
}
