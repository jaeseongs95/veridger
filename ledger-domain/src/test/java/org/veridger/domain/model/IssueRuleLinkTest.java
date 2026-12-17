// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.LinkKind;
import org.veridger.domain.rule.OidcClaimMatch;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.workrule.WorkRuleId;

/** The link of an issue to a work rule, and the claim rules of a trust policy. */
class IssueRuleLinkTest {

    private static void assertSingleReason(ValidationException e, String field, ValidationReason reason) {
        assertThat(e.issues()).hasSize(1);
        assertThat(e.issues().getFirst().path()).isEqualTo(field);
        assertThat(e.issues().getFirst().reason()).isEqualTo(reason);
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.domain.workrule.WorkRuleDomainBoundaryTest.oidcClaimRuleAndIssueRuleLinkBoundaries()")
    @DisplayName("OidcClaimRule enforces 0..1 protected flag and exact-only protection, IssueRuleLink 2-arg ctor defaults createdBy")
    void oidcClaimRuleAndIssueRuleLinkBoundaries() {
        assertThatThrownBy(() -> new OidcClaimRule("ref", OidcClaimMatch.EXACT, "refs/heads/main", -1))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertSingleReason(e, "protected_condition", ValidationReason.OUT_OF_RANGE));
        assertThatThrownBy(() -> new OidcClaimRule("ref", OidcClaimMatch.EXACT, "refs/heads/main", 2))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertSingleReason(e, "protected_condition", ValidationReason.OUT_OF_RANGE));

        assertThat(new OidcClaimRule("ref", OidcClaimMatch.EXACT, "refs/heads/main", 1).isProtected()).isTrue();
        assertThat(new OidcClaimRule("ref", OidcClaimMatch.EXACT, "refs/heads/main", 0).isProtected()).isFalse();
        assertThat(new OidcClaimRule("ref", OidcClaimMatch.GLOB, "refs/heads/*", 1).isProtected()).isFalse();

        IssueRuleLink link = new IssueRuleLink(IssueId.of("DEMO-I-0001"), WorkRuleId.of("DEMO-R-0001"));
        assertThat(link.createdBy()).isNull();
        assertThat(link.historyId()).isEqualTo("DEMO-I-0001|DEMO-R-0001");
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.domain.workrule.WorkRuleDomainTest.issueRuleLinkContract()")
    @DisplayName("IssueRuleLink exposes structural token issue_rule and ISSUE_RULE_LINK history entity")
    void issueRuleLinkContract() {
        IssueRuleLink link = new IssueRuleLink(IssueId.of("DEMO-I-0001"), WorkRuleId.of("DEMO-R-0001"), AuthorId.OWNER);
        assertThat(link.kind()).isEqualTo(LinkKind.ISSUE_RULE);
        assertThat(LinkKind.ofToken("issue_rule")).isEqualTo(LinkKind.ISSUE_RULE);
        assertThat(link.historyEntity()).isEqualTo(HistoryEntity.ISSUE_RULE_LINK);
        assertThat(link.historyId()).isEqualTo("DEMO-I-0001|DEMO-R-0001");
        assertThat(link.historyOwner()).isEqualTo("DEMO-I-0001");
    }
}
