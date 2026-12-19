// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.EnumSet;
import java.util.Locale;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** The records a deliverable can belong to. */
class DeliverableTargetTest {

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
        EnumSet<HistoryEntity> others = EnumSet.complementOf(EnumSet.of(HistoryEntity.ISSUE, HistoryEntity.SPEC, HistoryEntity.TASK));
        for (HistoryEntity other : others) {
            assertThatThrownBy(() -> DeliverableTarget.of(other)).isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("not a target entity: " + other);
        }
        assertThatThrownBy(() -> DeliverableTarget.of(null)).isInstanceOf(IllegalArgumentException.class)
                .hasMessage("not a target entity: null");
    }
}
