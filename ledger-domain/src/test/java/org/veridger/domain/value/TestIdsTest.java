// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.TestIngestState;

/** The ids of test cases and test runs. */
@VeridgerKind("UNIT")
class TestIdsTest {

    private static ValidationReason reasonOf(Runnable call) {
        ValidationException caught = catchThrowableOfType(ValidationException.class, call::run);
        assertThat(caught).isNotNull();
        return caught.issues().getFirst().reason();
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2213")
    void testIdentifiersValidateNullExtractProjectCodeAndExposeIngestStateTokens() {
        assertThatThrownBy(() -> TestRunId.of(null))
                .isInstanceOfSatisfying(ValidationException.class, e -> assertThat(e.issues()).containsExactly(
                        new ValidationIssue("run_id", ValidationReason.TEST_ID_FORMAT, List.of("<PROJECT_CODE>-TR-<number>"))));
        assertThat(TestRunId.of(ProjectCode.of("ACME"), 7).projectCode()).isEqualTo("ACME");

        assertThatThrownBy(() -> TestCaseId.of(null))
                .isInstanceOfSatisfying(ValidationException.class, e -> assertThat(e.issues()).containsExactly(
                        new ValidationIssue("case_id", ValidationReason.TEST_ID_FORMAT, List.of(TestCaseId.FORM))));
        assertThat(TestCaseId.of(ProjectCode.of("ACME"), "UNIT", 42).projectCode()).isEqualTo("ACME");
        assertThat(TestCaseId.of(ProjectCode.of("ACME"), "UNIT", 42).kindCode()).isEqualTo("UNIT");

        for (TestIngestState state : TestIngestState.values()) {
            assertThat(state.token()).isEqualTo(state.name());
        }
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2200")
    @DisplayName("TCM-DOM-01 test ids carry the project code, kind code, and zero-padded number, and refuse other forms")
    void ids() {
        ProjectCode code = ProjectCode.of("VDG");
        assertThat(TestCaseId.of(code, "UNIT", 7).value()).isEqualTo("VDG-TC-UNIT-0007");
        assertThat(TestCaseId.of(code, "MANUAL", 12345).value()).isEqualTo("VDG-TC-MANUAL-12345");
        assertThat(TestRunId.of(code, 12345).value()).isEqualTo("VDG-TR-12345");
        assertThat(TestCaseId.of("VDG-TC-UNIT-0007").projectCode()).isEqualTo("VDG");
        assertThat(TestCaseId.of("VDG-TC-UNIT-0007").kindCode()).isEqualTo("UNIT");
        assertThat(TestCaseId.isValid("VDG-TC-UNIT-0007")).isTrue();
        assertThat(TestCaseId.isValid("VDG-TC-000007")).isFalse();
        assertThat(TestCaseId.isValid(null)).isFalse();
        assertThat(TestCaseId.isPreV17Format("VDG-TC-000007")).isTrue();
        assertThat(TestCaseId.isPreV17Format("VDG-TC-UNIT-0007")).isFalse();
        assertThat(TestCaseId.isPreV17Format(null)).isFalse();
        for (String bad : List.of("VDG-TC-7", "VDG-TC-000007", "VDG-TC-UNIT-7", "VDG-TC-unit-0007",
                "VDG-T-000007", "vdg-TC-UNIT-0007", "VDG-TC-UNIT-000x")) {
            assertThat(reasonOf(() -> TestCaseId.of(bad))).isEqualTo(ValidationReason.TEST_ID_FORMAT);
        }
        assertThatThrownBy(() -> TestCaseId.of(code, "UNIT", 0)).isInstanceOf(IllegalArgumentException.class);
        assertThat(reasonOf(() -> TestRunId.of("VDG-TR-12"))).isEqualTo(ValidationReason.TEST_ID_FORMAT);
    }
}
