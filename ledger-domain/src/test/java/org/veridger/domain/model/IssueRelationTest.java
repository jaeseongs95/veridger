// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.Expect;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.CodeDirection;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.IssueId;

/** DOM-042, LDIR-02: the relation of two issues and the order of its pair. */
@VeridgerKind("UNIT")
class IssueRelationTest {

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2143")
    @DisplayName("DOM-042 relation pair ordering honors CodeDirection")
    void relationPairOrder() {
        IssueId one = IssueId.of("E2E-I-0001");
        IssueId two = IssueId.of("E2E-I-0002");
        assertThat(IssueRelation.Pair.of(two, one, CodeDirection.CANONICAL)).isEqualTo(new IssueRelation.Pair(one, two));
        assertThat(IssueRelation.Pair.of(one, two, CodeDirection.CANONICAL)).isEqualTo(new IssueRelation.Pair(one, two));
        assertThat(IssueRelation.Pair.of(two, one, CodeDirection.GIVEN)).isEqualTo(new IssueRelation.Pair(two, one));
        assertThat(IssueRelation.Pair.of(one, two, CodeDirection.GIVEN)).isEqualTo(new IssueRelation.Pair(one, two));
        for (CodeDirection direction : CodeDirection.values()) {
            Expect.assertNotStorable(IssueRelation.between(one, one, CodeValue.of("same_site"), direction, AuthorId.OWNER),
                    "b", ValidationReason.MUST_DIFFER_FROM);
        }
        IssueRelation relation = IssueRelation.between(two, one, CodeValue.of("same_site"), CodeDirection.CANONICAL,
                AuthorId.OWNER);
        assertThat(relation.a()).isEqualTo(one);
        assertThat(relation.b()).isEqualTo(two);
        IssueRelation directed = IssueRelation.between(two, one, CodeValue.of("caused_by"), CodeDirection.GIVEN,
                AuthorId.OWNER);
        assertThat(directed.a()).isEqualTo(two);
        assertThat(directed.b()).isEqualTo(one);
        assertThat(IssueRelation.between(one, two, CodeValue.of("caused_by"), CodeDirection.GIVEN, AuthorId.OWNER))
                .as("(a, b) and (b, a) of a directed kind are two relations").isNotEqualTo(directed);
        assertThat(IssueRelation.Pair.of(IssueId.of("E2E-I-10000"), IssueId.of("E2E-I-9999"), CodeDirection.CANONICAL)
                .first().value()).isEqualTo("E2E-I-10000");
        assertThat(IssueRelation.Pair.of(IssueId.of("E2E-I-9999"), IssueId.of("E2E-I-10000"), CodeDirection.GIVEN)
                .first().value()).isEqualTo("E2E-I-9999");
    }
}
