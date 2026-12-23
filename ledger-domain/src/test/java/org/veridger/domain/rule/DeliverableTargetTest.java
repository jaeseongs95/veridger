// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** The records a deliverable can belong to. */
@VeridgerKind("UNIT")
class DeliverableTargetTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5902")
    @Test
    @DisplayName("an issue, a spec and a task are targets, each its own history entity and token; no other entity is, nor none")
    void theTargetsAndTheirEntities() {
        for (DeliverableTarget target : DeliverableTarget.values()) {
            assertThat(DeliverableTarget.of(target.historyEntity())).isSameAs(target);
            assertThat(target.token()).isEqualTo(target.name().toLowerCase(Locale.ROOT));
        }
        assertThat(DeliverableTarget.ISSUE.historyEntity()).isEqualTo(HistoryEntity.ISSUE);
        assertThat(DeliverableTarget.SPEC.historyEntity()).isEqualTo(HistoryEntity.SPEC);
        assertThat(DeliverableTarget.TASK.historyEntity()).isEqualTo(HistoryEntity.TASK);
        List<@Nullable HistoryEntity> others = new ArrayList<>(
                EnumSet.complementOf(EnumSet.of(HistoryEntity.ISSUE, HistoryEntity.SPEC, HistoryEntity.TASK)));
        others.add(null);
        for (HistoryEntity other : others) {
            assertThatThrownBy(() -> DeliverableTarget.of(other)).isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("not a target entity: " + other);
        }
    }
}
