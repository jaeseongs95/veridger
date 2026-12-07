// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** The target kinds of a verification record pick one of the fixed statements; any other kind is refused before a statement. */
class VerificationTargetKindTest {

    @Test
    @DisplayName("FUP-36: a target of a kind other than ISSUE, SPEC and TASK, a blank kind or none is refused, and so is a count of the records of such a target, before any statement; the three kinds each have their column")
    void aKindOutsideTheThreeIsRefused() {
        VerificationRepository repository = new VerificationRepository(null, null);
        for (String kind : Arrays.asList("PROJECT", "issue", "", null)) {
            assertThatThrownBy(() -> new VerificationRepository.Target(kind, "X-I-0001")).as(String.valueOf(kind))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("not a verification target kind");
            assertThatThrownBy(() -> repository.countFor(kind, "X-I-0001")).as(String.valueOf(kind))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("not a verification target kind");
        }
        assertThat(List.of("ISSUE", "SPEC", "TASK").stream().map(VerificationRepository::column))
                .containsExactly("issue_id", "spec_id", "task_id");
    }
}
