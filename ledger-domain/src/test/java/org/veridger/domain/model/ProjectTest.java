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
import org.veridger.domain.Expect;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.ProjectCode;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.TextRule;

/** A project: its title, its display name and whether it is active. */
@VeridgerKind("UNIT")
class ProjectTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5893")
    @Test
    @DisplayName("a new project is active, at its first numbers, shown by its code when it has no display name, else by that name")
    void aNewProject() {
        Project plain = Project.open(ProjectId.of("p1"), ProjectCode.of("WEB"), "  The web  ");
        Project named = Project.open(ProjectId.of("p2"), ProjectCode.of("API"), "API", "Service API");

        assertThat(plain.isActive()).isTrue();
        assertThat(plain.active()).isEqualTo(1);
        assertThat(plain.displayName()).isEqualTo("WEB");
        assertThat(plain.title()).isEqualTo(TextRule.PROJECT_TITLE.required("  The web  "));
        assertThat(List.of(plain.nextIssueNo(), plain.nextSpecNo(), plain.nextTaskNo(), plain.version())).containsOnly(0L);
        assertThat(plain.createdBy()).isNull();
        assertThat(named.displayName()).isEqualTo("Service API");
        assertThat(named.code()).isEqualTo(ProjectCode.of("API"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5894")
    @Test
    @DisplayName("a stored project is active as 1 and inactive as 0, the long constructor keeps it active, any other number is refused; "
            + "a blank title or display name is refused")
    void activeIsZeroOrOne() {
        Project inactive = new Project(ProjectId.of("p1"), ProjectCode.of("WEB"), "Web", null, 3, 2, 1, 0, 4, AuthorId.OWNER);
        Project restored = new Project(ProjectId.of("p1"), ProjectCode.of("WEB"), "Web", null, 3, 2, 1, 4, AuthorId.OWNER);

        assertThat(inactive.isActive()).isFalse();
        assertThat(restored.isActive()).isTrue();
        assertThat(restored.nextIssueNo()).isEqualTo(3);
        for (int other : new int[] {-1, 2}) {
            ValidationIssue issue = Expect.brokenRules(new Project(ProjectId.of("p1"), ProjectCode.of("WEB"),
                    "Web", null, 0, 0, 0, other, 0, null)).getFirst();
            assertThat(issue.path()).isEqualTo("active");
            assertThat(issue.reason()).isEqualTo(ValidationReason.OUT_OF_RANGE);
        }
        assertThatThrownBy(() -> Project.open(ProjectId.of("p1"), ProjectCode.of("WEB"), " "))
                .satisfies(refusal("project_title", ValidationReason.REQUIRED));
        assertThatThrownBy(() -> Project.open(ProjectId.of("p1"), ProjectCode.of("WEB"), "Web", " "))
                .satisfies(refusal("project_name", ValidationReason.REQUIRED));
    }
}
