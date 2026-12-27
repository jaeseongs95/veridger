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

/** DOM-004: the code and the id of a project. */
@VeridgerKind("UNIT")
class ProjectCodeTest {

    @DisplayName("DOM-004: project codes")
    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2177")
    void dom004_projectCodes() {
        for (String ok : List.of("E2E", "A", "A" + "B".repeat(31))) {
            assertThat(ProjectCode.of(ok).value()).isEqualTo(ok);
        }
        for (String bad : List.of("A" + "B".repeat(32), "e2e", "1AB", "A-B", "", " A")) {
            assertThatThrownBy(() -> ProjectCode.of(bad))
                    .satisfies(refusal("project_code", ValidationReason.MUST_MATCH, ProjectCode.FORMAT.pattern()));
        }
        assertThat(ProjectId.of("e2e").value()).isEqualTo("e2e");
        assertThatThrownBy(() -> ProjectId.of("a b"))
                .satisfies(refusal("project_id", ValidationReason.MUST_MATCH, ProjectId.FORMAT.pattern()));
        assertThatThrownBy(() -> ProjectId.of("x".repeat(65)))
                .satisfies(refusal("project_id", ValidationReason.MUST_MATCH, ProjectId.FORMAT.pattern()));
    }
}
