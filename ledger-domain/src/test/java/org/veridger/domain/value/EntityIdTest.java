// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.domain.Expect;
import org.veridger.domain.error.ValidationException;

/** DOM-006, DOM-036, DOM-047: the free-text ids of tasks, specs and criteria, and the number of a server-issued one. */
class EntityIdTest {

    @DisplayName("DOM-006: task and spec ids are free text with issued pattern")
    @Test
    @VeridgerCase(testRef = "org.veridger.domain.IdentityTest.dom006_taskAndSpecIdsAreFreeTextWithIssuedPattern()")
    void dom006_taskAndSpecIdsAreFreeTextWithIssuedPattern() {
        for (String ok : List.of("E2E-T-0001", "E2E-T-1", "E2E-T|PIPE")) {
            assertThat(TaskId.of(ok).value()).isEqualTo(ok);
            assertThat(SpecId.of(ok).value()).isEqualTo(ok);
        }
        Expect.assertInvalid(() -> TaskId.of(" "));
        Expect.assertInvalid(() -> TaskId.of(""));
        Expect.assertInvalid(() -> SpecId.of(" "));
        Expect.assertInvalid(() -> TaskId.of(null));
        Expect.assertInvalid(() -> SpecId.of(null));
        Expect.assertInvalid(() -> CriterionId.of(null));
        assertThat(TaskId.issue(ProjectCode.of("E2E"), 7).value()).isEqualTo("E2E-T-0007");
        assertThat(SpecId.issue(ProjectCode.of("E2E"), 7).value()).isEqualTo("E2E-S-0007");
    }

    @DisplayName("DOM-047 / VRF-048: task and spec number of a server issued id")
    @Test
    @VeridgerCase(testRef = "org.veridger.domain.IdentityTest.dom006_taskAndSpecNumberOfAServerIssuedId()")
    void dom006_taskAndSpecNumberOfAServerIssuedId() {
        ProjectCode e2e = ProjectCode.of("E2E");
        assertThat(TaskId.of("E2E-T-0007").number()).hasValue(7);
        assertThat(TaskId.of("E2E-T-7").number()).hasValue(7);
        assertThat(TaskId.issue(e2e, 10000).number()).hasValue(10000);
        assertThat(TaskId.of("E2E-T-" + "9".repeat(18)).number()).hasValue(999_999_999_999_999_999L);
        assertThat(TaskId.of("E2E-T-" + "9".repeat(19)).number()).isEmpty();
        assertThat(TaskId.of("E2E-T|PIPE").number()).isEmpty();
        assertThat(TaskId.of("E2E-I-0001").number()).isEmpty();
        assertThat(TaskId.of("E2E-T-0007X").number()).isEmpty();
        assertThat(TaskId.of("E2E-T-0007").numberIn(e2e)).hasValue(7);
        assertThat(TaskId.of("OTHER-T-0007").numberIn(e2e)).isEmpty();
        assertThat(TaskId.of("E2E-T-" + "9".repeat(19)).numberIn(e2e)).isEmpty();
        for (String id : new String[] {"E2E-t-0005", "e2e-T-0005", "e2e-t-00005"}) {
            assertThat(TaskId.of(id).number()).as(id).hasValue(5);
            assertThat(TaskId.of(id).numberIn(e2e)).as(id).hasValue(5);
        }
        assertThat(TaskId.of("e2e-t-0005X").numberIn(e2e)).isEmpty();
        assertThat(TaskId.of("other-t-0005").numberIn(e2e)).isEmpty();

        assertThat(SpecId.of("E2E-S-0003").numberIn(e2e)).hasValue(3);
        assertThat(SpecId.of("e2e-s-00003").numberIn(e2e)).hasValue(3);
        assertThat(SpecId.of("E2E-T-0003").numberIn(e2e)).isEmpty();
    }

    @DisplayName("DOM-036: free text ids are kept")
    @Test
    @VeridgerCase(testRef = "org.veridger.domain.IdentityTest.dom036_freeTextIdsAreKept()")
    void dom036_freeTextIdsAreKept() {
        for (String ok : List.of("E2E-I-0001", "E2E-T-1", "E2E-T|PIPE", "OLD-PIPE-C|A", "OLD-C-1", "E2E-t-1", "Abc",
                "AGS:A01", "AGS:A07-a", "USER_BACKLOG:revision58:task:ledger-storage-reliability-design",
                "AGS:criterion:milestone-check-01",
                "a#b/c.d:e_f-g|h", "x", "a".repeat(120), "가".repeat(120))) {
            assertThat(EntityId.of(ok).value()).isEqualTo(ok);
            assertThat(TaskId.of(ok).value()).isEqualTo(ok);
            assertThat(SpecId.of(ok).value()).isEqualTo(ok);
            assertThat(CriterionId.of(ok).value()).isEqualTo(ok);
            assertThat(TaskId.parse(ok)).isPresent();
            assertThat(SpecId.parse(ok)).isPresent();
            assertThat(CriterionId.parse(ok)).isPresent();
        }
        String zeroWidthSpace = "A\u200BB";
        for (String bad : List.of("", " ", "   ", "a".repeat(121), "AGS A01", "A\tB", "A\nB", "A\r\nB", "A\u00A0B",
                zeroWidthSpace, "A\u0000B", "A\u0085B", "AGS:A01 ")) {
            ValidationException refused = (ValidationException) Expect.invalid(() -> EntityId.of(bad));
            assertThat(refused.issues().getFirst().reason().name()).as("reason for %s", bad).isEqualTo("MUST_BE_ID");
            Expect.assertInvalid(() -> TaskId.of(bad));
            Expect.assertInvalid(() -> SpecId.of(bad));
            Expect.assertInvalid(() -> CriterionId.of(bad));
            assertThat(TaskId.parse(bad)).isEmpty();
            assertThat(SpecId.parse(bad)).isEmpty();
            assertThat(CriterionId.parse(bad)).isEmpty();
        }
        assertThat(IssueId.of("AGS-I-0001").value()).isEqualTo("AGS-I-0001");
        ValidationException lower = (ValidationException) Expect.invalid(() -> IssueId.of("ags-i-0001"));
        assertThat(lower.issues().getFirst().reason().name()).isEqualTo("ISSUE_ID_FORMAT");
    }

    @DisplayName("equality of ids is exact")
    @Test
    @VeridgerCase(testRef = "org.veridger.domain.IdentityTest.equalityOfIdsIsExact()")
    void equalityOfIdsIsExact() {
        assertThat(TaskId.of("AGS:A07-a")).isNotEqualTo(TaskId.of("AGS:A07-A")).isEqualTo(TaskId.of("AGS:A07-a"));
        assertThat(SpecId.of("ags:s1")).isNotEqualTo(SpecId.of("AGS:S1"));
        assertThat(CriterionId.of("ags:c1")).isNotEqualTo(CriterionId.of("AGS:C1"));
    }
}
