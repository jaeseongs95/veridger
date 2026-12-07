// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.CriterionFields;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.Scope;

/**
 * The rule of a milestone id as a caller gives it, the scopes of the history rows of a milestone, and whether the fields of a
 * criterion name a milestone.
 */
class MilestoneIdsTest {

    private static ValidationIssue refusal(String field, String raw) {
        return catchThrowableOfType(ValidationException.class, () -> MilestoneIds.required(field, raw)).issues()
                .getFirst();
    }

    @Test
    @DisplayName("MSO-20: a milestone id is required and kept as given; blank is REQUIRED, more than 200 characters is MUST_BE_AT_MOST_CHARS, a control character is MUST_MATCH, each on the field named; optional takes blank as none; a milestone row is created with milestone_create and edited with milestone_update; a criterion names its milestone by name or by id")
    void theRuleOfAMilestoneId() {
        assertThat(MilestoneIds.required(" ms:p:1.0 ")).isEqualTo(" ms:p:1.0 ");
        assertThat(MilestoneIds.required("x".repeat(200))).hasSize(200);
        assertThat(MilestoneIds.optional(null)).isNull();
        assertThat(MilestoneIds.optional("  ")).isNull();
        assertThat(MilestoneIds.optional("m-1")).isEqualTo("m-1");

        ValidationIssue blank = refusal("move_before_id", " ");
        assertThat(blank.path()).isEqualTo("move_before_id");
        assertThat(blank.reason()).isEqualTo(ValidationReason.REQUIRED);
        assertThat(refusal(MilestoneIds.FIELD, null).reason()).isEqualTo(ValidationReason.REQUIRED);
        ValidationIssue tooLong = refusal(MilestoneIds.FIELD, "x".repeat(201));
        assertThat(tooLong.reason()).isEqualTo(ValidationReason.MUST_BE_AT_MOST_CHARS);
        assertThat(tooLong.reasonArgs()).containsExactly("200");
        assertThat(refusal("move_after_id", "a\u0007b").reason()).isEqualTo(ValidationReason.MUST_MATCH);
        assertThat(refusal("move_after_id", "ab\n").path()).isEqualTo("move_after_id");

        assertThat(HistoryEntity.MILESTONE.token()).isEqualTo("milestone");
        assertThat(HistoryEntity.MILESTONE.createScope()).isEqualTo(Scope.MILESTONE_CREATE);
        assertThat(HistoryEntity.MILESTONE.updateScope()).isEqualTo(Scope.MILESTONE_UPDATE);

        Patch<String> none = Patch.absent();
        assertThat(CriterionFields.of(none, none, none, none, none, none).milestoneMentioned()).isFalse();
        assertThat(CriterionFields.of(none, Patch.set("1.0"), none, none, none, none).milestoneMentioned()).isTrue();
        assertThat(CriterionFields.of(none, none, Patch.set("m-1"), none, none, none).milestoneMentioned()).isTrue();
    }
}
