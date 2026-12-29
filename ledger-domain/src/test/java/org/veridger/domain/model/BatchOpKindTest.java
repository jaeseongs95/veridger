// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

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

/** DOM-025: the operations of a batch. */
@VeridgerKind("UNIT")
class BatchOpKindTest {

    @DisplayName("DOM-025: each batch operation kind carries the keys it requires and the keys it allows")
    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2102")
    void dom025_eachBatchOperationKindCarriesItsRequiredAndAllowedKeys() {
        assertThat(Tokens.allowed(BatchOpKind.values())).containsExactly("save", "transition", "record_deliverable",
                "record_case", "link", "correct", "milestone", "record_verification", "test_link",
                "test_tag", "purpose", "test_case_save");
        assertThat(BatchOpKind.TEST_CASE_SAVE.requiredKeys()).containsExactlyInAnyOrder("project_id", "reason");
        assertThat(BatchOpKind.TEST_CASE_SAVE.allowedKeys()).containsExactlyInAnyOrder("project_id", "reason", "id",
                "expected_version", "kind", "title", "summary", "purpose", "preconditions", "inputs", "steps", "expected_result",
                "postconditions", "environment", "priority", "tags", "state", "milestone_ids", "milestones", "op");
        assertThat(BatchOpKind.TEST_LINK.requiredKeys()).containsExactlyInAnyOrder("project_id", "entity", "id", "action",
                "reason");
        assertThat(BatchOpKind.TEST_LINK.allowedKeys()).containsExactlyInAnyOrder("project_id", "entity", "id", "action",
                "reason", "milestone_id", "milestone", "mode", "kind", "pattern", "item", "link_no", "op");
        assertThat(BatchOpKind.PURPOSE.requiredKeys()).containsExactlyInAnyOrder("project_id", "action", "reason");
        assertThat(BatchOpKind.PURPOSE.allowedKeys()).containsExactlyInAnyOrder("project_id", "action", "reason", "id",
                "purpose_text", "expected_version", "op");
        assertThat(BatchOpKind.TEST_TAG.requiredKeys()).containsExactlyInAnyOrder("project_id", "action", "code", "reason");
        assertThat(BatchOpKind.TEST_TAG.allowedKeys()).containsExactlyInAnyOrder("project_id", "action", "code", "name",
                "expected_version", "reason", "op");
        // The verification record op of a batch takes the arguments of ledger_record_verification, and both completion
        // operations take the reason of work without a test case; the reasons of the owner have no key
        assertThat(BatchOpKind.RECORD_VERIFICATION.requiredKeys()).containsExactlyInAnyOrder("project_id", "targets",
                "method_summary", "items", "result", "reason");
        assertThat(BatchOpKind.RECORD_VERIFICATION.allowedKeys()).containsExactlyInAnyOrder("project_id", "targets",
                "method_summary", "items", "result", "reason", "performed_at", "environment", "attachment_ids", "op");
        assertThat(List.of(BatchOpKind.TRANSITION, BatchOpKind.RECORD_DELIVERABLE)).allSatisfy(kind -> {
            assertThat(kind.allowedKeys()).contains("tests_waived_reason").doesNotContain("verification_waived_reason", "rules_waived_reason");
            assertThat(kind.requiredKeys()).doesNotContain("tests_waived_reason");
        });
        assertThat(BatchOpKind.SAVE.requiredKeys()).containsExactlyInAnyOrder("entity", "fields", "reason");
        assertThat(BatchOpKind.SAVE.allowedKeys()).containsExactlyInAnyOrder("entity", "fields", "reason", "id",
                "expected_version", "milestone", "milestone_id", "op");
        // a milestone operation names its milestone by milestone_id or by name, so neither is required; it moves one with
        // exactly one of the move keys
        assertThat(BatchOpKind.MILESTONE.requiredKeys()).containsExactlyInAnyOrder("project_id", "reason");
        assertThat(BatchOpKind.MILESTONE.allowedKeys()).contains("name", "milestone_id", "move_before_id",
                "move_after_id", "move_to").doesNotContain("original_name");
        // OPK-005: an operation of a batch carries no key of its own; its key is derived from the batch key
        for (BatchOpKind kind : BatchOpKind.values()) {
            assertThat(kind.allowedKeys()).doesNotContain("request_id", "operationKey", "operation_key");
        }
        assertThat(BatchOpKind.TRANSITION.requiredKeys()).containsExactlyInAnyOrder("entity", "id",
                "expected_version", "to", "reason");
        assertThat(BatchOpKind.RECORD_DELIVERABLE.allowedKeys()).contains("location", "check_ref", "check_result",
                "checked_at", "mark_done");
        // both write over what others may have changed only in some of their uses, so the version is not required of every one
        assertThat(List.of(BatchOpKind.RECORD_DELIVERABLE, BatchOpKind.MILESTONE)).allSatisfy(kind -> {
            assertThat(kind.allowedKeys()).contains("expected_version");
            assertThat(kind.requiredKeys()).doesNotContain("expected_version");
        });
        assertThat(BatchOpKind.RECORD_CASE.requiredKeys()).containsExactlyInAnyOrder("issue_id", "observation",
                "reason");
        assertThat(BatchOpKind.LINK.allowedKeys()).contains("remove");
        assertThat(BatchOpKind.CORRECT.allowedKeys()).containsExactlyInAnyOrder("history_id", "reason", "op",
                "attachment_id");
        // ATA-012: the four operations that write a history row of their own entity take an optional attachment_id
        assertThat(List.of(BatchOpKind.TRANSITION, BatchOpKind.RECORD_DELIVERABLE, BatchOpKind.RECORD_CASE,
                BatchOpKind.CORRECT)).allSatisfy(kind -> {
                    assertThat(kind.allowedKeys()).contains("attachment_id");
                    assertThat(kind.requiredKeys()).doesNotContain("attachment_id");
                });
        assertThat(BatchOpKind.SAVE.allowedKeys()).doesNotContain("attachment_id");
        assertThat(BatchOpKind.LINK.allowedKeys()).doesNotContain("attachment_id");
        // review is not a batch operation; nothing and null are not either
        assertThatThrownBy(() -> Tokens.parse("op", "review", BatchOpKind.values()))
                .satisfies(refusal("op", ValidationReason.UNKNOWN_VALUE, "review"));
        assertThatThrownBy(() -> Tokens.parse("op", null, BatchOpKind.values()))
                .satisfies(refusal("op", ValidationReason.UNKNOWN_VALUE, "null"));
    }
}
