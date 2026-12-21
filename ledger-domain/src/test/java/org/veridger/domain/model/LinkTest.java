// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.domain.Expect;
import org.veridger.domain.rule.CodeDirection;
import org.veridger.domain.rule.LinkKind;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.CriterionId;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.SpecId;
import org.veridger.domain.value.TaskId;

/** DOM-023: the links between records (the keys of their history rows are the application's HistoryKey). */
class LinkTest {

    private static final IssueId I1 = IssueId.of("E2E-I-0001");

    private static final IssueId I2 = IssueId.of("E2E-I-0002");

    @DisplayName("DOM-023: relations are canonical and link ids are unambiguous")
    @Test
    @VeridgerCase(testRef = "org.veridger.domain.LinksAndHistoryTest.dom023_relationsAreCanonicalAndLinkIdsAreUnambiguous()")
    void dom023_relationsAreCanonicalAndLinkIdsAreUnambiguous() {
        CodeValue kind = CodeValue.of("same_site");
        IssueRelation ab = IssueRelation.between(I1, I2, kind, CodeDirection.CANONICAL, AuthorId.OWNER);
        IssueRelation ba = IssueRelation.between(I2, I1, kind, CodeDirection.CANONICAL, AuthorId.OWNER);
        assertThat(ab).isEqualTo(ba);
        assertThat(ba.kind()).isEqualTo(LinkKind.RELATION);
        Expect.assertInvalid(() -> new IssueRelation(I1, I1, kind, AuthorId.OWNER));

        CriterionLink toTask = CriterionLink.toTask(CriterionId.of("C1"), TaskId.of("X"), AuthorId.OWNER);
        CriterionLink toIssue = CriterionLink.toIssue(CriterionId.of("C1"), IssueId.of("E2E-I-0001"), AuthorId.OWNER);
        CriterionLink toSpec = CriterionLink.toSpec(CriterionId.of("C1"), SpecId.of("E2E-I-0001"), AuthorId.OWNER);
        assertThat(toTask.kind()).isEqualTo(LinkKind.CRITERION_TASK);
        assertThat(toIssue.kind()).isEqualTo(LinkKind.CRITERION_ISSUE);
        assertThat(toSpec.kind()).isEqualTo(LinkKind.CRITERION_SPEC);
        // same string id under different entity types never shares a key
        assertThat(CriterionLink.toTask(CriterionId.of("C1"), TaskId.of("E2E-I-0001"), AuthorId.OWNER).linkKey())
                .isNotEqualTo(toIssue.linkKey())
                .isNotEqualTo(toSpec.linkKey());
        assertThat(toIssue.linkKey()).isNotEqualTo(toSpec.linkKey());
        // separator characters inside ids cannot make two distinct pairs collide
        assertThat(CriterionLink.toTask(CriterionId.of("OLD-PIPE-C"), TaskId.of("A|T"), AuthorId.OWNER).linkKey())
                .isNotEqualTo(CriterionLink.toTask(CriterionId.of("OLD-PIPE-C|A"), TaskId.of("T"), AuthorId.OWNER)
                        .linkKey());
        Expect.assertInvalid(() -> new CriterionLink("k", CriterionId.of("C1"), null, null, null, AuthorId.OWNER));
        Expect.assertInvalid(() -> new CriterionLink("k", CriterionId.of("C1"), TaskId.of("T"), I1, null, AuthorId.OWNER));
        Expect.assertInvalid(() -> new CriterionLink("k", CriterionId.of("C1"), null, I1, SpecId.of("S1"), AuthorId.OWNER));
    }
}
