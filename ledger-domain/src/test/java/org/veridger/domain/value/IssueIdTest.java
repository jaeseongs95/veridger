// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.domain.Expect;

/** DOM-005, DOM-046: the server-issued id of an issue. */
class IssueIdTest {

    @DisplayName("DOM-005: issue ids")
    @Test
    @VeridgerCase(testRef = "org.veridger.domain.IdentityTest.dom005_issueIds()")
    void dom005_issueIds() {
        assertThat(IssueId.of("E2E-I-0001").number()).isEqualTo(1);
        assertThat(IssueId.of("E2E-I-10000").number()).isEqualTo(10000);
        assertThat(IssueId.of("E2E-I-0001").projectCode()).isEqualTo(ProjectCode.of("E2E"));
        for (String bad : List.of("E2E-I-001", "e2e-I-0001", "E2E-I-", "E2E-T-0001", "")) {
            Expect.assertInvalid(() -> IssueId.of(bad));
        }
        assertThat(IssueId.of(ProjectCode.of("E2E"), 1).value()).isEqualTo("E2E-I-0001");
        assertThat(IssueId.of(ProjectCode.of("E2E"), 9999).value()).isEqualTo("E2E-I-9999");
        assertThat(IssueId.of(ProjectCode.of("E2E"), 10000).value()).isEqualTo("E2E-I-10000");
    }

    @DisplayName("DOM-046: issue number has an upper bound of eighteen digits")
    @Test
    @VeridgerCase(testRef = "org.veridger.domain.IdentityTest.dom005_issueNumberHasAnUpperBoundOfEighteenDigits()")
    void dom005_issueNumberHasAnUpperBoundOfEighteenDigits() {
        String eighteen = "E2E-I-" + "9".repeat(18);
        String nineteen = "E2E-I-" + "9".repeat(19);
        assertThat(IssueId.of(eighteen).number()).isEqualTo(999_999_999_999_999_999L);
        assertThat(IssueId.parse(eighteen)).isPresent();
        assertThat(IssueId.FORMAT.matcher(eighteen).matches()).isTrue();
        Expect.assertInvalid(() -> IssueId.of(nineteen));
        Expect.assertInvalid(() -> IssueId.of("E2E-I-" + "9".repeat(40)));
        assertThat(IssueId.parse(nineteen)).isEmpty();
        assertThat(IssueId.FORMAT.matcher(nineteen).matches()).isFalse();
        assertThat(IssueId.of(ProjectCode.of("E2E"), 999_999_999_999_999_999L).value()).isEqualTo(eighteen);
        Expect.assertInvalid(() -> IssueId.of(ProjectCode.of("E2E"), 1_000_000_000_000_000_000L));
        Expect.assertInvalid(() -> IssueId.of(ProjectCode.of("E2E"), Long.MAX_VALUE));
        Expect.assertInvalid(() -> TaskId.issue(ProjectCode.of("E2E"), Long.MAX_VALUE));
        Expect.assertInvalid(() -> SpecId.issue(ProjectCode.of("E2E"), Long.MAX_VALUE));
    }
}
