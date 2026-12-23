// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.LinkKind;
import org.veridger.domain.rule.OidcClaimMatch;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.workrule.WorkRuleId;

/** The link of an issue to a work rule, and the claim rules of a trust policy. */
@VeridgerKind("UNIT")
class IssueRuleLinkTest {

    private static void assertProtectedConditionOutOfRange(ValidationException e) {
        assertThat(e.issues()).hasSize(1);
        assertThat(e.issues().getFirst().path()).isEqualTo("protected_condition");
        assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.OUT_OF_RANGE);
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2208")
    @DisplayName("OidcClaimRule enforces 0..1 protected flag and exact-only protection, IssueRuleLink 2-arg ctor defaults createdBy")
    void oidcClaimRuleAndIssueRuleLinkBoundaries() {
        assertThatThrownBy(() -> new OidcClaimRule("ref", OidcClaimMatch.EXACT, "refs/heads/main", -1))
                .isInstanceOfSatisfying(ValidationException.class,
                        IssueRuleLinkTest::assertProtectedConditionOutOfRange);
        assertThatThrownBy(() -> new OidcClaimRule("ref", OidcClaimMatch.EXACT, "refs/heads/main", 2))
                .isInstanceOfSatisfying(ValidationException.class,
                        IssueRuleLinkTest::assertProtectedConditionOutOfRange);

        assertThat(new OidcClaimRule("ref", OidcClaimMatch.EXACT, "refs/heads/main", 1).isProtected()).isTrue();
        assertThat(new OidcClaimRule("ref", OidcClaimMatch.EXACT, "refs/heads/main", 0).isProtected()).isFalse();
        assertThat(new OidcClaimRule("ref", OidcClaimMatch.GLOB, "refs/heads/*", 1).isProtected()).isFalse();

        IssueRuleLink link = new IssueRuleLink(IssueId.of("DEMO-I-0001"), WorkRuleId.of("DEMO-R-0001"));
        assertThat(link.createdBy()).isNull();
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2194")
    @DisplayName("IssueRuleLink exposes structural token issue_rule and ISSUE_RULE_LINK history entity")
    void issueRuleLinkContract() {
        IssueRuleLink link = new IssueRuleLink(IssueId.of("DEMO-I-0001"), WorkRuleId.of("DEMO-R-0001"), AuthorId.OWNER);
        assertThat(link.kind()).isEqualTo(LinkKind.ISSUE_RULE);
        assertThat(LinkKind.ofToken("issue_rule")).isEqualTo(LinkKind.ISSUE_RULE);
        assertThat(link.historyEntity()).isEqualTo(HistoryEntity.ISSUE_RULE_LINK);
    }
}
