// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.support;

import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.veridger.database.repository.Counter;
import org.veridger.database.repository.DeliverableRepository;
import org.veridger.database.repository.HistoryRepository;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.IssueRepository;
import org.veridger.database.repository.ProjectRepository;
import org.veridger.database.repository.SpecRepository;
import org.veridger.database.repository.TaskRepository;
import org.veridger.domain.model.Deliverable;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.model.Issue;
import org.veridger.domain.model.IssueFields;
import org.veridger.domain.model.Project;
import org.veridger.domain.model.Spec;
import org.veridger.domain.model.SpecFields;
import org.veridger.domain.model.Task;
import org.veridger.domain.model.TaskFields;
import org.veridger.domain.rule.ActorAssurance;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.JsonDocument;
import org.veridger.domain.value.OperationKey;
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

    /**
     * The history row of an edit of the first task of {@code project} by which cases left its test scope, for the rows that name
     * the change that dropped a case; returns its id.
     */
    public long historyOfDrop(Project project, Instant at) {
        long id = transactions.run(() -> beans.get(IdAllocator.class).next(Counter.HISTORY));
        transactions.run(() -> beans.get(HistoryRepository.class).insert(new HistoryEntry(id, at, ALICE, Channel.AUTHOR.login(),
                ActorAssurance.DECLARED, HistoryEntity.TASK, project.code().value() + "-T-0001", HistoryOp.EDIT, null, null,
                JsonDocument.EMPTY_OBJECT, null, "the case is not needed", null, null, null,
                new OperationKey(UUID.randomUUID().toString()), null, null, null, project.id().value())));
        return id;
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
}
