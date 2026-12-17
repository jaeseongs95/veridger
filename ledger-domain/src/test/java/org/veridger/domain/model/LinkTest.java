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

/** DOM-023: the links between records and the ids of their history rows. */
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
        assertThat(ba.historyId()).isEqualTo("E2E-I-0001|E2E-I-0002|same_site");
        Expect.invalid(() -> new IssueRelation(I1, I1, kind, AuthorId.OWNER));

        assertThat(new IssueTaskLink(I1, TaskId.of("E2E-T-0001"), AuthorId.OWNER).historyId())
                .isEqualTo("E2E-I-0001|E2E-T-0001");
        assertThat(new IssueSpecLink(I1, SpecId.of("E2E-S-0001"), AuthorId.OWNER).historyId())
                .isEqualTo("E2E-I-0001|E2E-S-0001");
        assertThat(new SpecTaskLink(SpecId.of("E2E-S-0001"), TaskId.of("E2E-T-0001"), AuthorId.OWNER).historyId())
                .isEqualTo("E2E-S-0001|E2E-T-0001");

        CriterionLink toTask = CriterionLink.toTask(CriterionId.of("C1"), TaskId.of("X"), AuthorId.OWNER);
        CriterionLink toIssue = CriterionLink.toIssue(CriterionId.of("C1"), IssueId.of("E2E-I-0001"), AuthorId.OWNER);
        CriterionLink toSpec = CriterionLink.toSpec(CriterionId.of("C1"), SpecId.of("E2E-I-0001"), AuthorId.OWNER);
        assertThat(toTask.historyId()).isEqualTo("C1|X");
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
        Expect.invalid(() -> new CriterionLink("k", CriterionId.of("C1"), null, null, null, AuthorId.OWNER));
        Expect.invalid(() -> new CriterionLink("k", CriterionId.of("C1"), TaskId.of("T"), I1, null, AuthorId.OWNER));
        Expect.invalid(() -> new CriterionLink("k", CriterionId.of("C1"), null, I1, SpecId.of("S1"), AuthorId.OWNER));
    }

    /** a link names the entity its history rows belong to from its own ends, not from the text of the key. */
    @Test
    @VeridgerCase(testRef = "org.veridger.domain.LinksAndHistoryTest.aLinkNamesTheEntityItsHistoryRowsBelongTo()")
    @DisplayName("the history owner of a link comes from its own ends, also for ids that hold |")
    void aLinkNamesTheEntityItsHistoryRowsBelongTo() {
        CodeValue kind = CodeValue.of("caused_by");
        assertThat(new IssueTaskLink(I1, TaskId.of("E2E-T-0001"), AuthorId.OWNER).historyOwner()).isEqualTo("E2E-I-0001");
        assertThat(new IssueSpecLink(I1, SpecId.of("E2E-S-0001"), AuthorId.OWNER).historyOwner()).isEqualTo("E2E-I-0001");
        assertThat(IssueRelation.between(I2, I1, kind, CodeDirection.GIVEN, AuthorId.OWNER).historyOwner())
                .as("the first end of a directed relation, as its key starts with it").isEqualTo("E2E-I-0002");
        // the ids of a spec, a task and a criterion are free text: the owner is the end, not the part of the key before a |
        assertThat(new SpecTaskLink(SpecId.of("S|1"), TaskId.of("T|2"), AuthorId.OWNER).historyOwner()).isEqualTo("S|1");
        assertThat(CriterionLink.toTask(CriterionId.of("C|1"), TaskId.of("X"), AuthorId.OWNER).historyOwner())
                .isEqualTo("C|1");
        assertThat(CriterionLink.toIssue(CriterionId.of("C1"), I1, AuthorId.OWNER).historyOwner()).isEqualTo("C1");
        assertThat(CriterionLink.toSpec(CriterionId.of("C1"), SpecId.of("S1"), AuthorId.OWNER).historyOwner())
                .isEqualTo("C1");
    }
}
