// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.domain.Expect;
import org.veridger.domain.rule.CodeDirection;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.IssueId;

/** DOM-042, LDIR-02: the relation of two issues and the order of its pair. */
class IssueRelationTest {

    private static final IssueId I1 = IssueId.of("E2E-I-0001");

    private static final IssueId I2 = IssueId.of("E2E-I-0002");

    @Test
    @VeridgerCase(testRef = "org.veridger.domain.ValueKnowledgeTest.relationPairOrder()")
    @DisplayName("DOM-042 relation pair ordering honors CodeDirection")
    void relationPairOrder() {
        IssueId one = IssueId.of("E2E-I-0001");
        IssueId two = IssueId.of("E2E-I-0002");
        assertThat(IssueRelation.Pair.of(two, one, CodeDirection.CANONICAL)).isEqualTo(new IssueRelation.Pair(one, two));
        assertThat(IssueRelation.Pair.of(one, two, CodeDirection.CANONICAL)).isEqualTo(new IssueRelation.Pair(one, two));
        assertThat(IssueRelation.Pair.of(two, one, CodeDirection.GIVEN)).isEqualTo(new IssueRelation.Pair(two, one));
        assertThat(IssueRelation.Pair.of(one, two, CodeDirection.GIVEN)).isEqualTo(new IssueRelation.Pair(one, two));
        for (CodeDirection direction : CodeDirection.values()) {
            Expect.invalid(() -> IssueRelation.Pair.of(one, one, direction));
            Expect.invalid(() -> IssueRelation.between(one, one, CodeValue.of("same_site"), direction, AuthorId.OWNER));
        }
        IssueRelation relation = IssueRelation.between(two, one, CodeValue.of("same_site"), CodeDirection.CANONICAL,
                AuthorId.OWNER);
        assertThat(relation.a()).isEqualTo(one);
        assertThat(relation.b()).isEqualTo(two);
        IssueRelation directed = IssueRelation.between(two, one, CodeValue.of("caused_by"), CodeDirection.GIVEN,
                AuthorId.OWNER);
        assertThat(directed.a()).isEqualTo(two);
        assertThat(directed.b()).isEqualTo(one);
        assertThat(IssueRelation.Pair.of(IssueId.of("E2E-I-10000"), IssueId.of("E2E-I-9999"), CodeDirection.CANONICAL)
                .first().value()).isEqualTo("E2E-I-10000");
        assertThat(IssueRelation.Pair.of(IssueId.of("E2E-I-9999"), IssueId.of("E2E-I-10000"), CodeDirection.GIVEN)
                .first().value()).isEqualTo("E2E-I-9999");
    }

    @DisplayName("LDIR-02: a directed relation keeps the order of the caller and its history id follows it")
    @Test
    @VeridgerCase(testRef = "org.veridger.domain.LinksAndHistoryTest.ldir02_aDirectedRelationKeepsTheOrderOfTheCallerAndItsHistoryIdFollowsIt()")
    void ldir02_aDirectedRelationKeepsTheOrderOfTheCallerAndItsHistoryIdFollowsIt() {
        CodeValue kind = CodeValue.of("caused_by");
        IssueRelation ab = IssueRelation.between(I1, I2, kind, CodeDirection.GIVEN, AuthorId.OWNER);
        IssueRelation ba = IssueRelation.between(I2, I1, kind, CodeDirection.GIVEN, AuthorId.OWNER);
        assertThat(ab).as("(a, b) and (b, a) of a directed kind are two relations").isNotEqualTo(ba);
        assertThat(ab.a()).isEqualTo(I1);
        assertThat(ab.b()).isEqualTo(I2);
        assertThat(ba.a()).isEqualTo(I2);
        assertThat(ba.b()).isEqualTo(I1);
        assertThat(ab.historyId()).isEqualTo("E2E-I-0001|E2E-I-0002|caused_by");
        assertThat(ba.historyId()).isEqualTo("E2E-I-0002|E2E-I-0001|caused_by");
        Expect.invalid(() -> IssueRelation.between(I1, I1, kind, CodeDirection.GIVEN, AuthorId.OWNER));
    }
}
