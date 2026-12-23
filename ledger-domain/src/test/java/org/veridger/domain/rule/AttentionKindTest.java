// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** DOM-040: the kinds of the attention list. */
@VeridgerKind("UNIT")
class AttentionKindTest {

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2138")
    @DisplayName("DOM-040 attention kinds cover issue, spec, and task")
    void attentionKindEntity() {
        assertThat(AttentionKind.OPEN_WITH_DELIVERABLE.entity()).isEqualTo(HistoryEntity.ISSUE);
        assertThat(AttentionKind.RESOLVED_WITHOUT_DELIVERABLE.entity()).isEqualTo(HistoryEntity.ISSUE);
        assertThat(AttentionKind.OPEN_NO_OWNER.entity()).isEqualTo(HistoryEntity.ISSUE);
        assertThat(AttentionKind.SPEC_COMPLETED_NOT_VERIFIED.entity()).isEqualTo(HistoryEntity.SPEC);
        assertThat(AttentionKind.TASK_UNKNOWN.entity()).isEqualTo(HistoryEntity.TASK);
        assertThat(AttentionKind.DONE_NOT_VERIFIED.entity()).isEqualTo(HistoryEntity.TASK);
        assertThat(AttentionKind.CRITERION_NOT_MET.entity()).isEqualTo(HistoryEntity.CRITERION);
        assertThat(AttentionKind.CRITERION_COMPLETED_NOT_VERIFIED.entity()).isEqualTo(HistoryEntity.CRITERION);
        assertThat(AttentionKind.of(HistoryEntity.ISSUE)).containsExactly(AttentionKind.OPEN_WITH_DELIVERABLE,
                AttentionKind.RESOLVED_WITHOUT_DELIVERABLE, AttentionKind.OPEN_NO_OWNER, AttentionKind.RESOLVED_TESTS_WAIVED,
                AttentionKind.RESOLVED_THEN_FAILED);
        assertThat(AttentionKind.of(HistoryEntity.SPEC)).containsExactly(AttentionKind.SPEC_COMPLETED_NOT_VERIFIED);
        assertThat(AttentionKind.of(HistoryEntity.TASK)).containsExactly(AttentionKind.TASK_UNKNOWN,
                AttentionKind.DONE_NOT_VERIFIED, AttentionKind.DONE_TESTS_WAIVED, AttentionKind.DONE_THEN_FAILED);
        assertThat(AttentionKind.of(HistoryEntity.CRITERION)).containsExactly(AttentionKind.CRITERION_NOT_MET,
                AttentionKind.CRITERION_COMPLETED_NOT_VERIFIED);
        for (AttentionKind kind : AttentionKind.values()) {
            assertThat(AttentionKind.of(kind.entity())).contains(kind);
        }
    }
}
