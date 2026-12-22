// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.workrule;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.domain.value.Tokens;

/** The roles a work rule applies to. */
class WorkRuleRoleTest {

    private static List<WorkRuleRole> matching(@Nullable WorkRuleRole filter) {
        return Stream.of(WorkRuleRole.values()).filter(role -> role.matchesFilter(filter)).toList();
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.domain.workrule.WorkRuleDomainBoundaryTest.roleApplicabilityAndFilterMatrix()")
    @DisplayName("WorkRuleRole author applicability and role filter matching honor ALL wildcard and exclusivity")
    void roleApplicabilityAndFilterMatrix() {
        assertThat(WorkRuleRole.AUTHOR.appliesToAuthor()).isTrue();
        assertThat(WorkRuleRole.ALL.appliesToAuthor()).isTrue();
        assertThat(WorkRuleRole.REVIEWER.appliesToAuthor()).isFalse();

        assertThat(matching(null)).as("no filter").containsExactly(WorkRuleRole.AUTHOR, WorkRuleRole.REVIEWER, WorkRuleRole.ALL);
        assertThat(matching(WorkRuleRole.AUTHOR)).containsExactly(WorkRuleRole.AUTHOR, WorkRuleRole.ALL);
        assertThat(matching(WorkRuleRole.REVIEWER)).containsExactly(WorkRuleRole.REVIEWER, WorkRuleRole.ALL);
        assertThat(matching(WorkRuleRole.ALL)).containsExactly(WorkRuleRole.ALL);
        assertThat(Tokens.parse("role", "AUTHOR", WorkRuleRole.values())).isEqualTo(WorkRuleRole.AUTHOR);
    }
}
