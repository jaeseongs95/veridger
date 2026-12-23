// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.support.Fields;
import org.veridger.application.write.BatchOpInput;
import org.veridger.application.write.RecordVerificationCommand;
import org.veridger.domain.model.BatchOpKind;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;

/** DOM-025 (application side): wire records of a batch carry the exact keys of {@link BatchOpKind}. */
@VeridgerKind("UNIT")
class BatchWireTest {

    private static final JsonMapper JSON = JsonMapper.builder()
            .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE).build();

    private static BatchOpInput filled(BatchOpKind kind) {
        return switch (kind) {
            case SAVE -> new BatchOpInput.Save("issue", Fields.of("title", "x"), "reason", "id", 0L, "2.0.0");
            case TRANSITION -> new BatchOpInput.Transition("issue", "id", 1L, "OPEN", "reason", "uri", "sha",
                    "target", "attachment", "waiver");
            case RECORD_DELIVERABLE -> new BatchOpInput.RecordDeliverable("issue", "id", "code_change", "ref", "reason",
                    "loc", "summary", "check", "passed", "time", true, "attachment", "waiver");
            case RECORD_CASE -> new BatchOpInput.RecordCase("issue", "seen", "reason", "evidence", "quote", "time",
                    "attachment");
            case LINK -> new BatchOpInput.Link("kind", "a", "b", "reason", false);
            case CORRECT -> new BatchOpInput.Correct(1L, "reason", "attachment");
            case MILESTONE -> new BatchOpInput.Milestone("project", "new", "reason", false, "ms-id",
                    "description",
                    new BatchOpInput.MilestoneItems(List.of("P-I-0001"), List.of("P-S-0001"), null),
                    new BatchOpInput.MilestoneItems(List.of("P-I-0002"), null, List.of("P-T-0001")), "ms-before",
                    "ms-after", "first");
            case RECORD_VERIFICATION -> new BatchOpInput.RecordVerification("project",
                    List.of(new RecordVerificationCommand.TargetInput("issue", "P-I-0001")), "method",
                    List.of(new RecordVerificationCommand.ItemInput("what", "how", "expected", "actual", "PASS")), "PASS",
                    "reason", "time", "environment", List.of("attachment"));
            case TEST_SCOPE -> new BatchOpInput.TestScope("project", "task", "P-T-0001", "add", "ms-id", "1.0.0",
                    "INCLUDE", "TAG", "fast", 1, "reason");
            case TEST_WAIVER -> new BatchOpInput.TestWaiver("project", "request", "ms-id", "1.0.0", "P-TC-UNIT-0001",
                    "FAIL", "waiver-id", 0L, "reason");
            case TEST_TAG -> new BatchOpInput.TestTag("project", "rename", "FAST", "fast", 1L, "reason");
            case TEST_CASE_SAVE -> new BatchOpInput.TestCaseSave("project", "P-TC-UNIT-0001", 1L, "UNIT", "Title",
                    "Verify behavior", "Pre", "Inputs", "Steps", "Expected", "Post", "Environment", "P1", List.of("fast"),
                    "ACTIVE", List.of("ms-id"), List.of("1.0.0"), List.of("P-S-0001"), "reason");
        };
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1036")
    @ParameterizedTest
    @EnumSource(BatchOpKind.class)
    @DisplayName("DOM-025: an operation record has the keys of its BatchOpKind and the op discriminator")
    void wireKeysEqualTheDomainKeys(BatchOpKind kind) {
        Map<?, ?> written = JSON.readValue(JSON.writeValueAsString(filled(kind)), Map.class);
        assertThat(written.keySet()).isEqualTo(kind.allowedKeys());
        assertThat(written.get("op")).isEqualTo(kind.token());
    }
}
