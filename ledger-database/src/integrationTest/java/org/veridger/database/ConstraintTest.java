// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.groups.Tuple.tuple;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.database.repository.Counter;
import org.veridger.database.repository.DeliverableRepository;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.LinkRepository;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.Seed;
import org.veridger.domain.model.Criterion;
import org.veridger.domain.model.CriterionLink;
import org.veridger.domain.model.Deliverable;
import org.veridger.domain.model.Issue;
import org.veridger.domain.model.IssueRelation;
import org.veridger.domain.model.IssueSpecLink;
import org.veridger.domain.model.IssueTaskLink;
import org.veridger.domain.model.Project;
import org.veridger.domain.model.Spec;
import org.veridger.domain.model.SpecTaskLink;
import org.veridger.domain.model.Task;
import org.veridger.domain.rule.CheckResult;
import org.veridger.domain.rule.CodeDirection;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.TaskId;
import org.springframework.dao.DuplicateKeyException;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * REPO-021, REPO-022: what the keys that the application makes for links and deliverables keep apart. That the schema has its
 * keys is in {@code SchemaCatalogTest}.
 */
@VeridgerKind("INT")
@DatabaseTest
class ConstraintTest {

    private LedgerTestContext ctx;
    private Seed seed;
    private LinkRepository links;

    @BeforeEach
    void setUp(LedgerTestContext context) {
        ctx = context;
        seed = new Seed(ctx);
        links = ctx.bean(LinkRepository.class);
    }

    private static final AuthorId BY = Seed.ALICE;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0189")
    @DisplayName("REPO-021: task issue and spec with the same id text are distinct targets of a criterion")
    @Test
    void repo021_taskIssueAndSpecWithTheSameIdTextAreDistinctTargetsOfACriterion() {
        Project project = seed.project();
        Issue issue = seed.issue(project, 1, "linked", LedgerTestContext.START);
        Spec spec = seed.spec(project, 1, "spec", LedgerTestContext.START);
        Task sameText = seed.task(project, TaskId.of(issue.id().value()), "same text");
        Criterion c = seed.criterion(project, project.code().value() + "-C", "1.0", "C");
        CriterionLink toTask = CriterionLink.toTask(c.id(), sameText.id(), BY);
        CriterionLink toIssue = CriterionLink.toIssue(c.id(), issue.id(), BY);
        CriterionLink toSpec = CriterionLink.toSpec(c.id(), spec.id(), BY);
        assertThat(ctx.tx(() -> links.add(toTask))).isTrue();
        assertThat(ctx.tx(() -> links.add(toTask))).as("a duplicate adds nothing").isFalse();
        assertThat(ctx.tx(() -> links.add(toIssue))).isTrue();
        assertThat(ctx.tx(() -> links.add(toSpec))).isTrue();
        assertThat(links.linksOf(c.id())).containsExactlyInAnyOrder(toTask, toIssue, toSpec);
        assertThat(ctx.tx(() -> links.remove(toTask))).isTrue();
        assertThat(ctx.tx(() -> links.remove(toTask))).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0191")
    @DisplayName("REPO-021: a pipe in an id never makes two different pairs collide")
    @Test
    void repo021_aPipeInAnIdNeverMakesTwoDifferentPairsCollide() {
        Project project = seed.project();
        Task pipeTask = seed.task(project, TaskId.of("A|T"), "pipe task");
        Task plainTask = seed.task(project, TaskId.of("T"), "plain task");
        Criterion first = seed.criterion(project, "OLD-PIPE-C", "1.0", "P1");
        Criterion second = seed.criterion(project, "OLD-PIPE-C|A", "1.0", "P2");
        assertThat(ctx.tx(() -> links.add(CriterionLink.toTask(first.id(), pipeTask.id(), BY)))).isTrue();
        assertThat(ctx.tx(() -> links.add(CriterionLink.toTask(second.id(), plainTask.id(), BY)))).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0187")
    @DisplayName("REPO-022: deliverable is unique per target kind and ref")
    @Test
    void repo022_deliverableIsUniquePerTargetKindAndRef() {
        Project project = seed.project();
        Issue i1 = seed.issue(project, 1, "one", LedgerTestContext.START);
        IdAllocator ids = ctx.bean(IdAllocator.class);
        DeliverableRepository delivs = ctx.bean(DeliverableRepository.class);
        CodeValue kind = CodeValue.of("CODE_PATCH");
        String ref = "commit:" + "c".repeat(40);
        ctx.tx(() -> delivs.insert(Deliverable.record(ids.next(Counter.DELIVERABLE), DeliverableTarget.ISSUE,
                i1.id().value(), kind, ref, null, "first", null, null, null, null, BY, LedgerTestContext.START)));
        assertThatThrownBy(() -> ctx.tx(() -> delivs.insert(Deliverable.record(ids.next(Counter.DELIVERABLE),
                DeliverableTarget.ISSUE, i1.id().value(), kind, ref, null, "dup", null, null, null, null, BY,
                LedgerTestContext.START))))
                .isInstanceOf(DuplicateKeyException.class);
        assertThat(ctx.tx(() -> delivs.insert(Deliverable.record(ids.next(Counter.DELIVERABLE),
                DeliverableTarget.ISSUE, i1.id().value(), kind, ref, "org/repo-a", "with location", null, null, null,
                null, BY, LedgerTestContext.START)))).isNotNull();
        assertThat(ctx.tx(() -> delivs.insert(Deliverable.record(ids.next(Counter.DELIVERABLE),
                DeliverableTarget.ISSUE, i1.id().value(), kind, ref, "org/repo-b", "other location", null, null, null,
                null, BY, LedgerTestContext.START)))).isNotNull();
        assertThatThrownBy(() -> ctx.tx(() -> delivs.insert(Deliverable.record(ids.next(Counter.DELIVERABLE),
                DeliverableTarget.ISSUE, i1.id().value(), kind, ref, "org/repo-a", "dup location", null, null, null,
                null, BY, LedgerTestContext.START))))
                .isInstanceOf(DuplicateKeyException.class);
        assertThat(ctx.tx(() -> delivs.insert(Deliverable.record(ids.next(Counter.DELIVERABLE),
                DeliverableTarget.ISSUE, i1.id().value(), CodeValue.of("DOCUMENT"), ref, null, "other kind", "ref",
                CheckResult.PASSED, null, null, BY, LedgerTestContext.START)))).isNotNull();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0190")
    @DisplayName("REPO-022 / LDIR-03: relations and spec links enforce uniqueness and direction")
    @Test
    void repo022_relationsAndSpecLinksEnforceUniquenessAndDirection() {
        Project project = seed.project();
        Issue i1 = seed.issue(project, 1, "one", LedgerTestContext.START);
        Issue i2 = seed.issue(project, 2, "two", LedgerTestContext.START);
        Spec spec = seed.spec(project, 1, "spec", LedgerTestContext.START);
        Task task = seed.task(project, 1, "task");
        CodeValue sameSite = CodeValue.of("same_site");
        assertThat(ctx.tx(() -> links.add(IssueRelation.between(i2.id(), i1.id(), sameSite, CodeDirection.CANONICAL,
                BY)))).isTrue();
        assertThat(ctx.tx(() -> links.add(IssueRelation.between(i1.id(), i2.id(), sameSite, CodeDirection.CANONICAL,
                BY)))).as("the pair is the same relation in either order").isFalse();
        assertThat(ctx.tx(() -> links.add(IssueRelation.between(i1.id(), i2.id(), CodeValue.of("blocks"),
                CodeDirection.GIVEN, BY)))).as("another kind is another relation").isTrue();
        assertThat(ctx.tx(() -> links.add(IssueRelation.between(i2.id(), i1.id(), CodeValue.of("blocks"),
                CodeDirection.GIVEN, BY)))).isTrue();
        assertThat(links.relationsOf(i1.id())).extracting(IssueRelation::a, IssueRelation::b, r -> r.relation().value())
                .containsExactlyInAnyOrder(
                        tuple(i1.id(), i2.id(), "same_site"),
                        tuple(i1.id(), i2.id(), "blocks"),
                        tuple(i2.id(), i1.id(), "blocks"));
        assertThat(links.countRelations(CodeValue.of("blocks"))).isEqualTo(2);
        assertThat(links.countRelations(sameSite)).isEqualTo(1);
        assertThat(ctx.tx(() -> links.add(new IssueTaskLink(i1.id(), task.id(), BY)))).isTrue();
        assertThat(ctx.tx(() -> links.add(new IssueTaskLink(i1.id(), task.id(), BY)))).isFalse();
        assertThat(links.tasksOf(i1.id())).hasSize(1);
        assertThat(ctx.tx(() -> links.add(new IssueSpecLink(i1.id(), spec.id(), BY)))).isTrue();
        assertThat(ctx.tx(() -> links.add(new SpecTaskLink(spec.id(), task.id(), BY)))).isTrue();
        assertThat(links.specsOfIssue(i1.id())).containsExactly(spec.id().value());
        assertThat(links.tasksOfSpec(spec.id())).containsExactly(task.id().value());
    }
}
