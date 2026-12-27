// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.veridger.testing.Refusals.refusal;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.error.ValidationReason;

/** DOM-005, DOM-046: the server-issued id of an issue. */
@VeridgerKind("UNIT")
class IssueIdTest {

    @DisplayName("DOM-005: issue ids")
    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2178")
    void dom005_issueIds() {
        assertThat(IssueId.of("E2E-I-0001").number()).isEqualTo(1);
        assertThat(IssueId.of("E2E-I-10000").number()).isEqualTo(10000);
        assertThat(IssueId.of("E2E-I-0001").projectCode()).isEqualTo(ProjectCode.of("E2E"));
        for (String bad : List.of("E2E-I-001", "e2e-I-0001", "E2E-I-", "E2E-T-0001", "")) {
            assertThatThrownBy(() -> IssueId.of(bad)).satisfies(refusal("issue_id", ValidationReason.ISSUE_ID_FORMAT));
        }
        assertThat(IssueId.of(ProjectCode.of("E2E"), 1).value()).isEqualTo("E2E-I-0001");
        assertThat(IssueId.of(ProjectCode.of("E2E"), 9999).value()).isEqualTo("E2E-I-9999");
        assertThat(IssueId.of(ProjectCode.of("E2E"), 10000).value()).isEqualTo("E2E-I-10000");
    }

    @DisplayName("DOM-046: issue number has an upper bound of eighteen digits")
    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2186")
    void dom005_issueNumberHasAnUpperBoundOfEighteenDigits() {
        String eighteen = "E2E-I-" + "9".repeat(18);
        String nineteen = "E2E-I-" + "9".repeat(19);
        assertThat(IssueId.of(eighteen).number()).isEqualTo(999_999_999_999_999_999L);
        assertThat(IssueId.parse(eighteen)).isPresent();
        assertThat(IssueId.FORMAT.matcher(eighteen).matches()).isTrue();
        assertThatThrownBy(() -> IssueId.of(nineteen)).satisfies(refusal("issue_id", ValidationReason.ISSUE_ID_FORMAT));
        assertThatThrownBy(() -> IssueId.of("E2E-I-" + "9".repeat(40)))
                .satisfies(refusal("issue_id", ValidationReason.ISSUE_ID_FORMAT));
        assertThat(IssueId.parse(nineteen)).isEmpty();
        assertThat(IssueId.FORMAT.matcher(nineteen).matches()).isFalse();
        assertThat(IssueId.of(ProjectCode.of("E2E"), 999_999_999_999_999_999L).value()).isEqualTo(eighteen);
        assertThatThrownBy(() -> IssueId.of(ProjectCode.of("E2E"), 1_000_000_000_000_000_000L))
                .satisfies(refusal("number", ValidationReason.OUT_OF_RANGE, "1", "999999999999999999"));
        assertThatThrownBy(() -> IssueId.of(ProjectCode.of("E2E"), Long.MAX_VALUE))
                .satisfies(refusal("number", ValidationReason.OUT_OF_RANGE, "1", "999999999999999999"));
        assertThatThrownBy(() -> TaskId.issue(ProjectCode.of("E2E"), Long.MAX_VALUE))
                .satisfies(refusal("number", ValidationReason.OUT_OF_RANGE, "1", "999999999999999999"));
        assertThatThrownBy(() -> SpecId.issue(ProjectCode.of("E2E"), Long.MAX_VALUE))
                .satisfies(refusal("number", ValidationReason.OUT_OF_RANGE, "1", "999999999999999999"));
    }
}
