// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.veridger.application.attachment.AttachmentLinks;
import org.veridger.application.gate.Resolution;
import org.veridger.application.gate.Target;
import org.veridger.application.history.ChangeSet;
import org.veridger.application.history.EntryMilestones;
import org.veridger.application.history.HistoryKey;
import org.veridger.application.history.HistoryWriter;
import org.veridger.application.history.Snapshot;
import org.veridger.application.write.WriteResult.RecordDeliverableResult;
import org.veridger.database.repository.Counter;
import org.veridger.database.repository.DeliverableRepository;
import org.veridger.database.repository.HistoryRepository;
import org.veridger.database.repository.IdAllocator;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.Deliverable;
import org.veridger.domain.model.Issue;
import org.veridger.domain.model.ReceiptOperation;
import org.veridger.domain.model.Spec;
import org.veridger.domain.model.Task;
import org.veridger.domain.rule.CheckResult;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.rule.SpecStatus;
import org.veridger.domain.rule.TaskState;
import org.veridger.domain.value.ActorId;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CanonicalPayload;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.Evidence;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.SpecId;
import org.veridger.domain.value.TaskId;
import org.veridger.domain.value.TextRule;
import org.veridger.domain.value.Tokens;
import org.veridger.domain.value.UtcInstant;
import org.veridger.domain.value.VisibleText;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;

/**
 * Records a deliverable produced for an issue, specification, or task (or amends external check facts on an already
 * recorded deliverable). With {@code mark_done=true} it also completes its target, whether the deliverable is new or was
 * recorded before, through the same gates as a transition.
 *
 * <p>The target entity row is pinned before the grants are locked, and read and saved before any counter is allocated, in
 * the order of {@code LockOrder}: a deliverable waits for a concurrent write to its target and goes on from what that write
 * left. Recording on a {@code VERIFIED} entity is refused ({@code VERIFIED_ENTITY}).
 *
 * <p>A new deliverable takes nothing away from what that write left. An amendment replaces check facts, and a completion the
 * state and the owner, so both are made only from the version of the target that the author read ({@code expected_version}).
 *
 * <p>The deliverable itself is read only after the target entity is pinned: every write to a deliverable of a target is a
 * write to that target too, so a deliverable read at that point is the row the write goes on from. Read before, it would be
 * overwritten with the values it had before the other write ({@code deliverable} has no version column).
 */
@Component
public class RecordDeliverableOperation extends WriteOperation<RecordDeliverableCommand, RecordDeliverableResult> {

    private static final String EXPECTED_VERSION = "expected_version";

    private final CodeRules codeRules;
    private final DeliverableRepository deliverables;
    private final IdAllocator ids;
    private final HistoryRepository historyRows;
    private final AttachmentLinks attachments;
    private final VerificationGate verificationGate;
    private final TestGate testGate;
    private final ItemChecks itemChecks;
    private final CoverageGate coverageGate;
    private final WorkRuleCheckGate workRuleCheckGate;

    public RecordDeliverableOperation(WriteTools tools, CodeRules codeRules, DeliverableRepository deliverables, IdAllocator ids,
            AttachmentLinks attachments, HistoryRepository historyRows, VerificationGate verificationGate, TestGate testGate,
            WorkRuleCheckGate workRuleCheckGate, ItemChecks itemChecks, CoverageGate coverageGate) {
        super(tools, ReceiptOperation.RECORD_DELIVERABLE, RecordDeliverableResult.class);
        this.codeRules = codeRules;
        this.deliverables = deliverables;
        this.ids = ids;
        this.historyRows = historyRows;
        this.attachments = attachments;
        this.verificationGate = verificationGate;
        this.testGate = testGate;
        this.workRuleCheckGate = workRuleCheckGate;
        this.itemChecks = itemChecks;
        this.coverageGate = coverageGate;
    }

    @Override
    protected Resolution resolve(RecordDeliverableCommand c) {
        DeliverableTarget target = Tokens.parse("target_entity", c.targetEntity(), DeliverableTarget.values());
        CodeValue kind = CodeValue.of(TextRule.CODE_NAME.required(c.kind()));
        String reference = TextRule.DELIVERABLE_REF.required(c.deliverableRef());
        String location = TextRule.LOCATION.optional(c.location());
        boolean exists = findDeliverable(target, c.targetId(), kind, reference, location).isPresent();
        Scope[] scopes = scopes(target, exists, completes(c)).toArray(Scope[]::new);
        return switch (target) {
            case ISSUE -> rows().issueTarget(IssueId.of(c.targetId()), scopes);
            case SPEC -> rows().specTarget(SpecId.of(c.targetId()), scopes);
            case TASK -> rows().taskTarget(TaskId.of(c.targetId()), scopes);
        };
    }

    @Override
    protected List<Target> targetsAnswered(RecordDeliverableCommand command, RecordDeliverableResult stored,
            List<Target> now) {
        return historyRows.findById(stored.historyId()).map(row -> {
            DeliverableTarget target = Tokens.parse("target_entity", stored.targetEntity(), DeliverableTarget.values());
            return targets(now.getFirst().project(), target, row.op() != HistoryOp.CREATE, completes(command));
        }).orElse(now);
    }

    /** Whether the call asks for the completion of its target: only an explicit {@code mark_done=true} does. */
    private static boolean completes(RecordDeliverableCommand c) {
        return Boolean.TRUE.equals(c.markDone());
    }

    /**
     * What a call needs in {@code project}: the permission for the deliverable, and with {@code completes} that of the state
     * of its target too, as a transition that completes it does, whether or not the target can still be completed.
     */
    static List<Target> targets(ProjectId project, DeliverableTarget target, boolean exists, boolean completes) {
        return scopes(target, exists, completes).stream().map(scope -> new Target(project, scope)).toList();
    }

    private static List<Scope> scopes(DeliverableTarget target, boolean exists, boolean completes) {
        Scope deliverable = exists ? Scope.DELIVERABLE_EDIT : Scope.DELIVERABLE_ADD;
        return completes ? List.of(deliverable, target.historyEntity().updateScope()) : List.of(deliverable);
    }

    @Override
    protected Prepared<RecordDeliverableResult> prepare(RecordDeliverableCommand c) {
        DeliverableTarget target = Tokens.parse("target_entity", c.targetEntity(), DeliverableTarget.values());
        String targetId = switch (target) {
            case ISSUE -> IssueId.of(c.targetId()).value();
            case SPEC -> SpecId.of(c.targetId()).value();
            case TASK -> TaskId.of(c.targetId()).value();
        };
        CodeValue kind = CodeValue.of(TextRule.CODE_NAME.required(c.kind()));
        String deliverableRef = TextRule.DELIVERABLE_REF.required(c.deliverableRef());
        String location = TextRule.LOCATION.optional(c.location());
        String summary = TextRule.DELIVERABLE_SUMMARY.required(c.summary());
        String checkRef = TextRule.CHECK_REF.optional(c.checkRef());
        CheckResult checkResult = VisibleText.isBlank("check_result", c.checkResult()) ? null
                : Tokens.parse("check_result", c.checkResult(), CheckResult.values());
        Instant checkedAt = VisibleText.isBlank("checked_at", c.checkedAt()) ? null
                : UtcInstant.parse("checked_at", c.checkedAt()).value();
        if (checkResult != null && checkRef == null) {
            throw ValidationException.invalid("check_ref", ValidationReason.REQUIRED_WHEN_SET, "check_result");
        }
        boolean mark = completes(c);
        String testsWaiver = TextRule.TESTS_WAIVED_REASON.optional(c.testsWaivedReason());
        CanonicalPayload.Fields payload = CanonicalPayload.Fields.empty()
                .text("target_entity", target.token())
                .text("target_id", targetId)
                .text("kind", kind.value())
                .text("deliverable_ref", deliverableRef)
                .text("location", location)
                .text("summary", summary)
                .text("check_ref", checkRef)
                .text("check_result", checkResult == null ? null : checkResult.name())
                .text("checked_at", ChangeSet.text(checkedAt))
                .text("mark", Boolean.toString(mark))
                .text("attachment_id", c.attachmentId())
                .text("tests_waived_reason", testsWaiver)
                .text("v", ChangeSet.text(c.expectedVersion()));
        return new Prepared<>(payload, ctx -> execute(ctx, target, targetId, kind, deliverableRef, location, summary,
                checkRef, checkResult, checkedAt, new Completion(mark, testsWaiver), c.expectedVersion(),
                c.attachmentId()));
    }

    private RecordDeliverableResult execute(WriteContext ctx, DeliverableTarget target, String targetId,
            CodeValue kind, String deliverableRef, @Nullable String location, String summary, @Nullable String checkRef,
            @Nullable CheckResult checkResult, @Nullable Instant checkedAt, Completion mark, @Nullable Long expected,
            @Nullable String attachment) {
        attachments.requireOwnedBy(attachment, ctx.author());
        if (mark.done() && expected == null) {
            throw ValidationException.invalid(EXPECTED_VERSION, ValidationReason.REQUIRED_WHEN_SET, "mark_done");
        }
        Instant now = now();
        AuthorId author = ctx.author();
        Evidence evidence = Evidence.of(checkRef, null);
        Supplier<Known> afterTheTarget = () -> readKnown(target, targetId, kind, deliverableRef, location, checkRef,
                checkResult, checkedAt);

        TargetUpdate targetUpdate = switch (target) {
            case ISSUE -> updateIssue(ctx, IssueId.of(targetId), afterTheTarget, author, mark, expected, now, attachment);
            case SPEC -> updateSpec(ctx, SpecId.of(targetId), afterTheTarget, author, mark, expected, now, attachment);
            case TASK -> updateTask(ctx, TaskId.of(targetId), afterTheTarget, author, mark, expected, now, attachment);
        };

        String delivHistoryId = HistoryKey.deliverableEntityId(target.token(), targetId, kind.value(), deliverableRef);
        DeliverableWrite write = switch (targetUpdate.known()) {
            case Known.Recorded recorded when recorded.unchanged() != null ->
                    new DeliverableWrite(recorded.row().id(), null);
            case Known.Recorded recorded -> amendDeliverable(ctx, recorded.row(), delivHistoryId, checkRef,
                    checkResult, checkedAt, evidence, recorded.amended(), attachment, targetUpdate.projectId());
            case Known.New _ -> insertDeliverable(ctx, target, targetId, delivHistoryId, kind,
                    deliverableRef, location, summary, checkRef, checkResult, checkedAt, evidence, now, attachment,
                    targetUpdate.projectId());
        };

        Long transitionHistoryId = null;
        if (targetUpdate.completed()) {
            ChangeSet changes = ChangeSet.empty().with("deliverable", null, deliverableRef)
                    .withIfChanged("owner_actor_id", targetUpdate.oldOwner(), targetUpdate.newOwner());
            if (targetUpdate.testsWaived() != null || targetUpdate.coverageWaived() != null) {
                changes = changes.with(TransitionOperation.TESTS_WAIVED, null, mark.testsWaiver());
            }
            transitionHistoryId = append(ctx, HistoryWriter.Entry.of(target.historyEntity(), targetId,
                    HistoryOp.TRANSITION, changes)
                    .withStates(targetUpdate.fromState(), targetUpdate.toState())
                    .withEvidence(evidence)
                    .withBefore(targetUpdate.before())
                    .withAttachment(write.historyId() == null ? attachment : null)
                    .withProject(targetUpdate.projectId().value()));
            if (targetUpdate.testsWaived() != null) {
                testGate.recordWaiver(ctx, transitionHistoryId, target.historyEntity(), targetId,
                        targetUpdate.projectId(), targetUpdate.toState(), Objects.requireNonNull(mark.testsWaiver()),
                        targetUpdate.testsWaived());
            } else if (targetUpdate.coverageWaived() != null) {
                coverageGate.recordWaiver(ctx, transitionHistoryId, target.historyEntity(), targetId,
                        targetUpdate.projectId(), targetUpdate.toState(), Objects.requireNonNull(mark.testsWaiver()),
                        targetUpdate.coverageWaived());
            }
        }

        Long historyId = Objects.requireNonNull(write.historyId() == null ? transitionHistoryId : write.historyId());
        return new RecordDeliverableResult(WriteStatus.COMMITTED, target.token(), targetId, write.deliverableId(),
                targetUpdate.toState(), targetUpdate.newOwner(), targetUpdate.version(), historyId,
                transitionHistoryId, author.value(), ctx.login());
    }

    /** The deliverable of the request as it is when the target is held, and what an amendment would change in it. */
    private sealed interface Known {

        /** No such deliverable yet: the request records it. */
        record New() implements Known {
        }

        /**
         * The deliverable is recorded: the request amends its check facts, with these changes. {@code unchanged} is set when
         * there are none, and says why; such a request is refused unless it completes the target.
         */
        record Recorded(Deliverable row, ChangeSet amended, @Nullable TransitionCode unchanged) implements Known {
        }

        default boolean exists() {
            return this instanceof Recorded;
        }

        /** An amendment replaces check facts, so the author names the version of the target that showed the present ones. */
        default void requireRead(@Nullable Long expected) {
            if (expected == null && this instanceof Recorded(_, _, TransitionCode unchanged) && unchanged == null) {
                throw ValidationException.invalid(EXPECTED_VERSION, ValidationReason.REQUIRED_TO_EDIT);
            }
        }

        default void requireNews() {
            if (this instanceof Recorded(_, _, TransitionCode unchanged) && unchanged != null) {
                throw new TransitionException(unchanged, List.of());
            }
        }
    }

    /**
     * Reads the deliverable of the request. Called by the update of the target once it has the row of the target and
     * not before (see the class comment); refuses a kind that is not a code when the deliverable is new.
     */
    private Known readKnown(DeliverableTarget target, String targetId, CodeValue kind, String deliverableRef,
            @Nullable String location, @Nullable String checkRef, @Nullable CheckResult checkResult,
            @Nullable Instant checkedAt) {
        return findDeliverable(target, targetId, kind, deliverableRef, location)
                .<Known>map(row -> amendment(row, checkRef, checkResult, checkedAt))
                .orElseGet(() -> {
                    codeRules.checkDeliverableKind(kind);
                    return new Known.New();
                });
    }

    private Optional<Deliverable> findDeliverable(DeliverableTarget target, String targetId, CodeValue kind,
            String reference, @Nullable String location) {
        return deliverables.findByTargetEntityAndTargetIdAndKindAndDeliverableRefAndLocationKey(target, targetId, kind,
                reference, Deliverable.locationKeyOf(location))
                .or(() -> location == null ? soleDeliverable(target, targetId, kind, reference) : Optional.empty());
    }


    private Optional<Deliverable> soleDeliverable(DeliverableTarget target, String targetId, CodeValue kind,
            String deliverableRef) {
        List<Deliverable> byRef = deliverables.findByTargetEntityAndTargetIdAndKindAndDeliverableRef(target, targetId,
                kind, deliverableRef);
        return byRef.size() == 1 ? Optional.of(byRef.getFirst()) : Optional.empty();
    }

    /** What the call did to its target: {@code completed} it, which also makes the author its owner, or neither. */
    private record TargetUpdate(ProjectId projectId, boolean completed, String fromState, String toState,
            @Nullable String oldOwner, @Nullable String newOwner, long version, Snapshot before, Known known,
            TestGate.@Nullable Status testsWaived, CoverageGate.@Nullable Waived coverageWaived) {

        static TargetUpdate recorded(ProjectId projectId, String state, @Nullable String owner, long version,
                Snapshot before, Known known) {
            return new TargetUpdate(projectId, false, state, state, owner, owner, version, before, known, null, null);
        }
    }

    /** Whether the call completes its target ({@code mark_done}), and why work without a test case is complete. */
    private record Completion(boolean done, @Nullable String testsWaiver) {
    }

    private TargetUpdate updateIssue(WriteContext ctx, IssueId id, Supplier<Known> afterTheTarget, AuthorId author,
            Completion mark, @Nullable Long expected, Instant now, @Nullable String attachment) {
        ProjectId project = ctx.pinIssue(rows(), id);
        Issue row = rows().issueForWrite(id, null);
        Known known = afterTheTarget.get();
        authorize(ctx, targets(project, DeliverableTarget.ISSUE, known.exists(), mark.done()));
        Rows.requireVersion(DeliverableTarget.ISSUE.token(), id.value(), expected, row.version());
        row.requireNotVerified();
        known.requireRead(expected);
        if (!known.exists()) {
            AttachmentLinks.requireId(attachment);
        }
        String oldOwner = row.ownerActorId() == null ? null : row.ownerActorId().value();
        Snapshot before = Snapshot.IssueRow.of(row);
        if (row.status() == IssueStatus.OPEN && mark.done()) {
            verificationGate.requireForCompletion(ctx, HistoryEntity.ISSUE, id.value(), row.projectId(),
                    IssueStatus.RESOLVED, null);
            TestGate.Status testsWaived = testGate.waiverOf(ctx, HistoryEntity.ISSUE, id.value(), row.projectId(),
                    IssueStatus.RESOLVED, mark.testsWaiver());
            workRuleCheckGate.waiverOf(ctx, HistoryEntity.ISSUE, id.value(), row.projectId(), IssueStatus.RESOLVED, null);
            CoverageGate.Waived coverageWaived = coverageGate.waiverOf(ctx, HistoryEntity.ISSUE, id.value(), row.projectId(),
                    mark.testsWaiver());
            Issue after = row.transitioned(IssueStatus.RESOLVED, null, now).ownedBy(author, now);
            long version = rows().saveIssue(after).version();
            return new TargetUpdate(row.projectId(), true, IssueStatus.OPEN.name(), IssueStatus.RESOLVED.name(), oldOwner,
                    author.value(), version, before, known, testsWaived, coverageWaived);
        }
        known.requireNews();
        // the deliverable is a write to the issue: its version goes up, and its state and owner stay
        long version = rows().saveIssue(row.ownedBy(row.ownerActorId(), now)).version();
        return TargetUpdate.recorded(row.projectId(), row.status().name(), oldOwner, version, before, known);
    }

    private TargetUpdate updateSpec(WriteContext ctx, SpecId id, Supplier<Known> afterTheTarget, AuthorId author,
            Completion mark, @Nullable Long expected, Instant now, @Nullable String attachment) {
        ProjectId pinnedProject = ctx.pinSpec(rows(), id);
        Spec row = rows().specForWrite(id, null);
        Known known = afterTheTarget.get();
        authorize(ctx, targets(pinnedProject, DeliverableTarget.SPEC, known.exists(), mark.done()));
        Rows.requireVersion(DeliverableTarget.SPEC.token(), id.value(), expected, row.version());
        row.requireNotVerified();
        known.requireRead(expected);
        if (!known.exists()) {
            AttachmentLinks.requireId(attachment);
        }
        String oldOwner = row.ownerActorId() == null ? null : row.ownerActorId().value();
        Snapshot before = Snapshot.SpecRow.of(row);
        boolean canComplete = row.status() == SpecStatus.DRAFT || row.status() == SpecStatus.PLANNED
                || row.status() == SpecStatus.ACTIVE || row.status() == SpecStatus.BLOCKED;
        if (canComplete && mark.done()) {
            itemChecks.requireReturned(ctx, HistoryEntity.SPEC, id.value(), pinnedProject.value(), row.acceptanceCriteria(),
                    null);
            CoverageGate.Waived coverageWaived = coverageGate.waiverOf(ctx, HistoryEntity.SPEC, id.value(), pinnedProject,
                    mark.testsWaiver());
            Spec after = row.transitioned(SpecStatus.COMPLETED, now).ownedBy(author, now);
            long version = rows().saveSpec(after).version();
            return new TargetUpdate(row.projectId(), true, row.status().name(), SpecStatus.COMPLETED.name(), oldOwner,
                    author.value(), version, before, known, null, coverageWaived);
        }
        known.requireNews();
        long version = rows().saveSpec(row.ownedBy(row.ownerActorId(), now)).version();
        return TargetUpdate.recorded(row.projectId(), row.status().name(), oldOwner, version, before, known);
    }

    private TargetUpdate updateTask(WriteContext ctx, TaskId id, Supplier<Known> afterTheTarget, AuthorId author,
            Completion mark, @Nullable Long expected, Instant now, @Nullable String attachment) {
        ProjectId pinnedProject = ctx.pinTask(rows(), id);
        Task row = rows().taskForWrite(id, null);
        Known known = afterTheTarget.get();
        authorize(ctx, targets(pinnedProject, DeliverableTarget.TASK, known.exists(), mark.done()));
        Rows.requireVersion(DeliverableTarget.TASK.token(), id.value(), expected, row.version());
        row.requireNotVerified();
        known.requireRead(expected);
        if (!known.exists()) {
            AttachmentLinks.requireId(attachment);
        }
        String oldOwner = row.ownerActorId() == null ? null : row.ownerActorId().value();
        Snapshot before = Snapshot.TaskRow.of(row);
        boolean canComplete = row.state() == TaskState.PLANNED || row.state() == TaskState.ACTIVE
                || row.state() == TaskState.BLOCKED;
        if (canComplete && mark.done()) {
            verificationGate.requireForCompletion(ctx, HistoryEntity.TASK, id.value(), pinnedProject,
                    TaskState.COMPLETED, null);
            TestGate.Status testsWaived = testGate.waiverOf(ctx, HistoryEntity.TASK, id.value(), pinnedProject,
                    TaskState.COMPLETED, mark.testsWaiver());
            workRuleCheckGate.waiverOf(ctx, HistoryEntity.TASK, id.value(), pinnedProject, TaskState.COMPLETED, null);
            itemChecks.requireReturned(ctx, HistoryEntity.TASK, id.value(), pinnedProject.value(), row.successCondition(),
                    null);
            CoverageGate.Waived coverageWaived = coverageGate.waiverOf(ctx, HistoryEntity.TASK, id.value(), pinnedProject,
                    mark.testsWaiver());
            long version = rows().saveTask(written(row, TaskState.COMPLETED, author, now)).version();
            return new TargetUpdate(row.projectId(), true, row.state().name(), TaskState.COMPLETED.name(), oldOwner,
                    author.value(), version, before, known, testsWaived, coverageWaived);
        }
        known.requireNews();
        long version = rows().saveTask(written(row, row.state(), row.ownerActorId(), now)).version();
        return TargetUpdate.recorded(row.projectId(), row.state().name(), oldOwner, version, before, known);
    }

    private static Task written(Task row, TaskState state, @Nullable ActorId owner, Instant now) {
        return new Task(row.id(), row.projectId(), row.title(), row.purpose(), row.successCondition(), state, owner,
                row.originRef(), row.originQuote(), row.version(), row.createdAt(), now, row.createdBy(), row.idKey());
    }

    /** The deliverable of the call and the history entry of its change; none when only its target is completed. */
    private record DeliverableWrite(long deliverableId, @Nullable Long historyId) {
    }

    private DeliverableWrite insertDeliverable(WriteContext ctx, DeliverableTarget target, String targetId,
            String delivHistoryId, CodeValue kind, String deliverableRef, @Nullable String location, String summary,
            @Nullable String checkRef, @Nullable CheckResult checkResult, @Nullable Instant checkedAt,
            Evidence evidence, Instant now, @Nullable String attachment, ProjectId projectId) {
        Deliverable row = Deliverable.record(ids.next(Counter.DELIVERABLE), target, targetId, kind, deliverableRef,
                location, summary, checkRef, checkResult, checkedAt, attachment, ctx.author(), now);
        long deliverableId = inserted(() -> deliverables.insert(row), target.token() + " " + targetId).id();
        ChangeSet changes = ChangeSet.empty()
                .with("target_entity", null, target.token())
                .with("target_id", null, targetId)
                .with("kind", null, kind.value())
                .with("deliverable_ref", null, deliverableRef)
                .with("location", null, location)
                .with("summary", null, summary)
                .with("check_ref", null, checkRef)
                .with("check_result", null, name(checkResult));
        long historyId = append(ctx, HistoryWriter.Entry.of(HistoryEntity.DELIVERABLE, delivHistoryId,
                HistoryOp.CREATE, changes).withEvidence(evidence).withAttachment(attachment)
                .withOwner(targetId).withProject(projectId.value())
                .withMilestonesOf(new EntryMilestones.Item(target.historyEntity(), targetId)));
        return new DeliverableWrite(deliverableId, historyId);
    }

    private static Known.Recorded amendment(Deliverable known, @Nullable String checkRef,
            @Nullable CheckResult checkResult, @Nullable Instant checkedAt) {
        if (checkRef == null) {
            return new Known.Recorded(known, ChangeSet.empty(), TransitionCode.DELIVERABLE_ALREADY_RECORDED);
        }
        ChangeSet changes = ChangeSet.empty()
                .withIfChanged("check_ref", known.checkRef(), checkRef)
                .withIfChanged("check_result", ChangeSet.text(name(known.checkResult())), name(checkResult))
                .withIfChanged("checked_at", ChangeSet.text(known.checkedAt()), ChangeSet.text(checkedAt));
        return new Known.Recorded(known, changes, changes.isEmpty() ? TransitionCode.NOTHING_CHANGES : null);
    }

    private DeliverableWrite amendDeliverable(WriteContext ctx, Deliverable known, String delivHistoryId,
            @Nullable String checkRef, @Nullable CheckResult checkResult, @Nullable Instant checkedAt,
            Evidence evidence, ChangeSet changes, @Nullable String attachment, ProjectId projectId) {
        deliverables.update(known.withCheck(checkRef, checkResult, checkedAt));
        long historyId = append(ctx, HistoryWriter.Entry.of(HistoryEntity.DELIVERABLE, delivHistoryId,
                HistoryOp.EDIT, changes).withEvidence(evidence).withBefore(Snapshot.DeliverableRow.of(known))
                .withAttachment(attachment)
                .withOwner(known.targetId())
                .withProject(projectId.value())
                .withMilestonesOf(new EntryMilestones.Item(known.targetEntity().historyEntity(), known.targetId())));
        return new DeliverableWrite(known.id(), historyId);
    }

    private static @Nullable String name(@Nullable CheckResult checkResult) {
        return checkResult == null ? null : checkResult.name();
    }

    private static <T> T inserted(Supplier<T> insert, String targetLabel) {
        try {
            return insert.get();
        } catch (DuplicateKeyException e) {
            throw new ConflictException(ConflictCode.DUPLICATE_KEY, List.of("deliverable_of", targetLabel), e);
        }
    }
}
