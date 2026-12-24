// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.CriterionFields;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.Scope;

/** MSO-20: the id of a milestone as a caller gives it. */
@VeridgerKind("UNIT")
class MilestoneIdsTest {

    private static ValidationIssue refusal(String field, @Nullable String raw) {
        return catchThrowableOfType(ValidationException.class, () -> MilestoneIds.required(field, raw)).issues()
                .getFirst();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2273")
    @Test
    @DisplayName("MSO-20: a milestone id is required and kept as given; blank is REQUIRED, more than 200 characters is MUST_BE_AT_MOST_CHARS, a control character is CONTAINS_CONTROL_CHAR, each on the field named; optional takes blank as none; a milestone row is created with milestone_create and edited with milestone_update; a criterion names its milestone by name or by id")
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
        ValidationIssue control = refusal("move_after_id", "a\u0007b");
        assertThat(control.reason()).isEqualTo(ValidationReason.CONTAINS_CONTROL_CHAR);
        assertThat(control.reasonArgs()).containsExactly("U+0007");
        assertThat(refusal("move_after_id", "ab\n").path()).isEqualTo("move_after_id");

        assertThat(HistoryEntity.MILESTONE.token()).isEqualTo("milestone");
        assertThat(HistoryEntity.MILESTONE.createScope()).isEqualTo(Scope.MILESTONE_CREATE);
        assertThat(HistoryEntity.MILESTONE.updateScope()).isEqualTo(Scope.MILESTONE_UPDATE);

        Patch<String> none = Patch.absent();
        assertThat(CriterionFields.of(none, none, none, none, none, none).milestoneMentioned()).isFalse();
        assertThat(CriterionFields.of(none, Patch.set("1.0"), none, none, none, none).milestoneMentioned()).isTrue();
        assertThat(CriterionFields.of(none, none, Patch.set("m-1"), none, none, none).milestoneMentioned()).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7816")
    @Test
    @DisplayName("a milestone id follows the one rule of human-entered text: a bidirectional or zero-width character and a lone control character are CONTAINS_CONTROL_CHAR, Hangul fillers only are REQUIRED")
    void aMilestoneIdHoldsNoInvisibleOrFormatCharacter() {
        ValidationIssue bidi = refusal(MilestoneIds.FIELD, "\u202Ems-1");
        assertThat(bidi.reason()).isEqualTo(ValidationReason.CONTAINS_CONTROL_CHAR);
        assertThat(bidi.reasonArgs()).containsExactly("U+202E");
        assertThat(refusal(MilestoneIds.FIELD, "ms\u200B1").reasonArgs()).containsExactly("U+200B");
        ValidationIssue tab = refusal(MilestoneIds.FIELD, "\t");
        assertThat(tab.reason()).isEqualTo(ValidationReason.CONTAINS_CONTROL_CHAR);
        assertThat(tab.reasonArgs()).containsExactly("U+0009");
        String hangulFiller = Character.toString(0x3164);
        String brailleBlank = Character.toString(0x2800);
        assertThat(refusal(MilestoneIds.FIELD, hangulFiller + hangulFiller).reason()).isEqualTo(ValidationReason.REQUIRED);
        assertThat(refusal(MilestoneIds.FIELD, "\u00A0" + brailleBlank).reason()).isEqualTo(ValidationReason.REQUIRED);
        assertThat(MilestoneIds.optional(hangulFiller)).isNull();
        assertThat(catchThrowableOfType(ValidationException.class, () -> MilestoneIds.optional("\u202E")).issues()
                .getFirst().reason()).isEqualTo(ValidationReason.CONTAINS_CONTROL_CHAR);
    }
}
