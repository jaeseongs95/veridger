// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.domain.DomainFixtures;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.JsonDocument;
import org.veridger.domain.value.OperationKey;

/** DOM-039: the entities of the history and the scopes that write them. */
class HistoryEntityTest {

    private static HistoryEntry create(String reason) {
        return new HistoryEntry(null, DomainFixtures.NOW, AuthorId.OWNER, Channel.AUTHOR.login(),
                ActorAssurance.DECLARED, HistoryEntity.ISSUE, "E2E-I-0001", HistoryOp.CREATE, null, null,
                JsonDocument.EMPTY_OBJECT, null, reason, null, null, null,
                new OperationKey(UUID.randomUUID().toString()), null, null);
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.domain.ValueKnowledgeTest.writeScopeOfEveryEntity()")
    @DisplayName("DOM-039 every history entity names the scope that writes it")
    void writeScopeOfEveryEntity() {
        assertThat(HistoryEntity.ISSUE.createScope()).isEqualTo(Scope.ISSUE_CREATE);
        assertThat(HistoryEntity.SPEC.createScope()).isEqualTo(Scope.SPEC_CREATE);
        assertThat(HistoryEntity.TASK.createScope()).isEqualTo(Scope.TASK_CREATE);
        assertThat(HistoryEntity.CRITERION.createScope()).isEqualTo(Scope.CRITERION_CREATE);
        assertThat(HistoryEntity.ISSUE.updateScope()).isEqualTo(Scope.ISSUE_UPDATE);
        assertThat(HistoryEntity.SPEC.updateScope()).isEqualTo(Scope.SPEC_UPDATE);
        assertThat(HistoryEntity.TASK.updateScope()).isEqualTo(Scope.TASK_UPDATE);
        assertThat(HistoryEntity.CRITERION.updateScope()).isEqualTo(Scope.CRITERION_UPDATE);
        assertThat(HistoryEntity.DELIVERABLE.updateScope()).isEqualTo(Scope.DELIVERABLE_EDIT);
        assertThat(HistoryEntity.ISSUE_TASK.updateScope()).isEqualTo(Scope.ISSUE_UPDATE);
        assertThat(HistoryEntity.ISSUE_SPEC.updateScope()).isEqualTo(Scope.SPEC_UPDATE);
        assertThat(HistoryEntity.SPEC_TASK.updateScope()).isEqualTo(Scope.SPEC_UPDATE);
        assertThat(HistoryEntity.ISSUE_RELATION.updateScope()).isEqualTo(Scope.ISSUE_UPDATE);
        assertThat(HistoryEntity.CRITERION_LINK.updateScope()).isEqualTo(Scope.CRITERION_UPDATE);
        assertThat(HistoryEntity.ISSUE_CASE.updateScope()).isEqualTo(Scope.ISSUE_UPDATE);
        for (HistoryEntity entity : List.of(HistoryEntity.ISSUE, HistoryEntity.SPEC, HistoryEntity.TASK,
                HistoryEntity.CRITERION)) {
            assertThat(Scope.forTransition(entity, IssueStatus.OPEN, IssueStatus.DISPUTED))
                    .isEqualTo(entity.updateScope());
        }
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.domain.DomainModelsAndRulesBoundaryTest.historyEntityWorkRuleScopes()")
    @DisplayName("HistoryEntity maps work-rule entity create and update scopes accurately")
    void historyEntityWorkRuleScopes() {
        assertThat(HistoryEntity.RULE.createScope()).isEqualTo(Scope.RULE_PUBLISH);
        assertThat(HistoryEntity.RULE_PROPOSAL.createScope()).isEqualTo(Scope.RULE_PROPOSE);
        assertThat(HistoryEntity.RULE_ACK.createScope()).isEqualTo(Scope.RULE_PROPOSE);

        assertThat(HistoryEntity.RULE.updateScope()).isEqualTo(Scope.RULE_PUBLISH);
        assertThat(HistoryEntity.RULE_PROPOSAL.updateScope()).isEqualTo(Scope.RULE_PUBLISH);
        assertThat(HistoryEntity.RULE_ACK.updateScope()).isEqualTo(Scope.RULE_PROPOSE);
    }
}
