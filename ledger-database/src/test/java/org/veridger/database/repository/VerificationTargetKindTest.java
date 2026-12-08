// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.domain.rule.DeliverableTarget;

/** The target kinds of a verification record pick one of the fixed statements; null is refused before a statement. */
class VerificationTargetKindTest {

    @Test
    @DisplayName("null target kind is refused before any statement and every DeliverableTarget maps to its fixed column")
    void nullTargetKindIsRefusedAndEveryTargetMapsToItsColumn() {
        VerificationRepository repository = new VerificationRepository(null, null);
        assertThatThrownBy(() -> new VerificationRepository.Target(null, "X-I-0001"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("not a verification target kind");
        assertThatThrownBy(() -> repository.countFor(null, "X-I-0001"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("not a verification target kind");
        assertThat(List.of(DeliverableTarget.ISSUE, DeliverableTarget.SPEC, DeliverableTarget.TASK).stream()
                .map(VerificationRepository::column))
                .containsExactly("issue_id", "spec_id", "task_id");
    }
}
