// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.workrule;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.domain.value.Tokens;

/** The roles a work rule applies to. */
class WorkRuleRoleTest {

    @Test
    @VeridgerCase(testRef = "org.veridger.domain.workrule.WorkRuleDomainBoundaryTest.roleApplicabilityAndFilterMatrix()")
    @DisplayName("WorkRuleRole author applicability and role filter matching honor ALL wildcard and exclusivity")
    void roleApplicabilityAndFilterMatrix() {
        assertThat(WorkRuleRole.AUTHOR.appliesToAuthor()).isTrue();
        assertThat(WorkRuleRole.ALL.appliesToAuthor()).isTrue();
        assertThat(WorkRuleRole.REVIEWER.appliesToAuthor()).isFalse();

        assertThat(WorkRuleRole.AUTHOR.matchesFilter(null)).isTrue();
        assertThat(WorkRuleRole.REVIEWER.matchesFilter(null)).isTrue();
        assertThat(WorkRuleRole.ALL.matchesFilter(WorkRuleRole.AUTHOR)).isTrue();
        assertThat(WorkRuleRole.ALL.matchesFilter(WorkRuleRole.REVIEWER)).isTrue();
        assertThat(WorkRuleRole.AUTHOR.matchesFilter(WorkRuleRole.AUTHOR)).isTrue();
        assertThat(WorkRuleRole.AUTHOR.matchesFilter(WorkRuleRole.REVIEWER)).isFalse();
        assertThat(WorkRuleRole.REVIEWER.matchesFilter(WorkRuleRole.REVIEWER)).isTrue();
        assertThat(WorkRuleRole.REVIEWER.matchesFilter(WorkRuleRole.AUTHOR)).isFalse();
        assertThat(Tokens.parse("role", "AUTHOR", WorkRuleRole.values())).isEqualTo(WorkRuleRole.AUTHOR);
    }
}
