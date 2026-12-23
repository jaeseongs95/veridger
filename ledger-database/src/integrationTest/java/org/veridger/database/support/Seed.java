// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.support;

import java.time.Instant;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.veridger.database.repository.Counter;
import org.veridger.database.repository.CriterionRepository;
import org.veridger.database.repository.DeliverableRepository;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.IssueRepository;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.ProjectRepository;
import org.veridger.database.repository.SpecRepository;
import org.veridger.database.repository.TaskRepository;
import org.veridger.domain.model.Criterion;
import org.veridger.domain.model.CriterionFields;
import org.veridger.domain.model.Deliverable;
import org.veridger.domain.model.Issue;
import org.veridger.domain.model.IssueFields;
import org.veridger.domain.model.Project;
import org.veridger.domain.model.Spec;
import org.veridger.domain.model.SpecFields;
import org.veridger.domain.model.Task;
import org.veridger.domain.model.TaskFields;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.CriterionId;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.Patch;
import org.veridger.domain.value.ProjectCode;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.SpecId;
import org.veridger.domain.value.TaskId;
import org.springframework.context.ApplicationContext;

/** Creates unique projects and rows for a test, so tests of one database do not collide. */
public final class Seed {

    public static final AuthorId ALICE = AuthorId.of("claude:alice");
    public static final AuthorId BOB = AuthorId.of("codex:bob");

    private static final AtomicInteger SEQUENCE = new AtomicInteger();

    /** Three issues of a project, one for each issue kind of the attention list; both open ones have no owner. */
    public record AttentionIssues(Issue openWithDeliverable, Issue openWithoutDeliverable, Issue resolvedWithoutDeliverable) {
    }

    private interface Beans {
        <T> T get(Class<T> type);
    }

    private interface Transactions {
        <T> T run(Supplier<T> work);
    }

    private final Beans beans;
    private final Transactions transactions;

    public Seed(LedgerTestContext ctx) {
        this.beans = ctx::bean;
        this.transactions = ctx::tx;
    }

    public Seed(ApplicationContext context) {
        this.beans = context::getBean;
        this.transactions = Supplier::get;
    }

    /** A project with a unique code; counters start at 0. */
    public Project project() {
        int n = SEQUENCE.incrementAndGet();
        Project project = Project.open(ProjectId.of("p" + n), ProjectCode.of("P" + n), "Project " + n);
        return LedgerTestContext.as(AuthorId.OWNER, () -> transactions.run(() -> beans.get(ProjectRepository.class)
                .insert(project)));
    }

    public Issue issue(Project project, long number, String title, Instant createdAt) {
        IssueFields fields = IssueFields.of(Patch.set(project.id().value()), Patch.set(title), Patch.set("PROCESS"),
                Patch.set("P2"), Patch.set("symptom of " + title), Patch.set("cause of " + title), Patch.absent());
        Issue issue = Issue.open(IssueId.of(project.code(), number), fields, createdAt);
        return LedgerTestContext.as(ALICE, () -> transactions.run(() -> beans.get(IssueRepository.class).save(issue)));
    }

    public Spec spec(Project project, long number, String title, Instant createdAt) {
        return spec(project, SpecId.issue(project.code(), number), title, createdAt);
    }

    public Spec spec(Project project, SpecId id, String title, Instant createdAt) {
        SpecFields fields = SpecFields.of(Patch.set(project.id().value()), Patch.absent(), Patch.set(title),
                Patch.set("summary of " + title), Patch.set("acceptance criteria of " + title), Patch.set("P2"),
                Patch.absent(), Patch.absent(), Patch.absent());
        Spec spec = Spec.create(id, fields, createdAt);
        return LedgerTestContext.as(ALICE, () -> transactions.run(() -> beans.get(SpecRepository.class).save(spec)));
    }

    /** The issues 1 to 3 of {@code project}: an open one with a deliverable, an open one and a resolved one without any. */
    public AttentionIssues attentionIssues(Project project) {
        Issue withDeliverable = issue(project, 1, "open with deliverable", LedgerTestContext.START);
        Issue withoutDeliverable = issue(project, 2, "open no owner", LedgerTestContext.START);
        Issue toResolve = issue(project, 3, "resolved", LedgerTestContext.START);
        Issue resolved = LedgerTestContext.as(ALICE, () -> transactions.run(() -> beans.get(IssueRepository.class)
                .save(toResolve.transitioned(IssueStatus.RESOLVED, null, LedgerTestContext.START))));
        transactions.run(() -> beans.get(DeliverableRepository.class).insert(Deliverable.record(
                beans.get(IdAllocator.class).next(Counter.DELIVERABLE), DeliverableTarget.ISSUE,
                withDeliverable.id().value(), CodeValue.of("CODE_PATCH"), "d".repeat(40), null, "a deliverable",
                null, null, null, null, ALICE, LedgerTestContext.START)));
        return new AttentionIssues(withDeliverable, withoutDeliverable, resolved);
    }

    public Task task(Project project, long number, String title) {
        return task(project, TaskId.issue(project.code(), number), title);
    }

    public Task task(Project project, TaskId id, String title) {
        TaskFields fields = TaskFields.of(Patch.set(project.id().value()), Patch.set(title), Patch.set("purpose"),
                Patch.set("success"), Patch.absent(), Patch.absent(), Patch.absent());
        Task task = Task.plan(id, fields, LedgerTestContext.START);
        return LedgerTestContext.as(ALICE, () -> transactions.run(() -> beans.get(TaskRepository.class).save(task)));
    }

    public Criterion criterion(Project project, String id, String milestone, String code) {
        CriterionFields fields = CriterionFields.of(Patch.set(project.id().value()), Patch.set(milestone),
                Patch.absent(), Patch.absent(), Patch.set(code), Patch.set("criterion text"));
        MilestoneRepository milestones = beans.get(MilestoneRepository.class);
        return LedgerTestContext.as(ALICE, () -> transactions.run(() -> {
            String msId = milestones.find(project.id().value(), milestone)
                    .map(MilestoneRepository.Stored::id)
                    .orElseGet(() -> {
                        String createdId = "ms:" + project.id().value() + ":" + milestone;
                        milestones.insert(project.id().value(), createdId, milestone, null);
                        return createdId;
                    });
            Criterion criterion = Criterion.open(CriterionId.of(id), fields, msId);
            return beans.get(CriterionRepository.class).save(criterion);
        }));
    }
}
