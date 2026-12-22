// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.veridger.application.attachment.AttachmentLinks;
import org.veridger.application.gate.Lookup;
import org.veridger.application.gate.Resolution;
import org.veridger.application.gate.Target;
import org.veridger.application.gate.WriteGate;
import org.veridger.application.history.Change;
import org.veridger.application.history.ChangeSet;
import org.veridger.application.history.EntryMilestones;
import org.veridger.application.history.HistoryKey;
import org.veridger.application.history.HistoryWriter;
import org.veridger.application.history.Snapshot;
import org.veridger.application.json.LedgerJson;
import org.veridger.application.receipt.ReceiptService;
import org.veridger.application.write.WriteResult.CorrectResult;
import org.veridger.database.repository.AdrRepository;
import org.veridger.database.repository.HistoryRepository;
import org.veridger.database.repository.VerificationRepository;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.Adr;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.model.ReceiptOperation;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.rule.LinkKind;
import org.veridger.domain.rule.LockOrder;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.AdrId;
import org.veridger.domain.value.CanonicalPayload;
import org.veridger.domain.value.CriterionId;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.SpecId;
import org.veridger.domain.value.TaskId;
import org.veridger.domain.value.Tokens;
import org.springframework.stereotype.Component;

/**
 * Appends a {@code CORRECT} history row pointing at an erroneous history row without altering the original row.
 *
 * <p>Resolves endpoints without throwing before caller authentication (F8). The endpoints of a composite row come from
 * the row itself: its before-snapshot or changes when they name them, otherwise its key and {@code owner_key} read by
 * {@link HistoryKey}; a key that does not name its records one way is refused, never matched against the rows that
 * exist. Pins mutable-project entities ({@code spec}, {@code task}, {@code milestone_criterion}) inside the write
 * transaction to prevent concurrent project-move races (F7).
 */
@Component
public class CorrectOperation extends WriteOperation<CorrectCommand, CorrectResult> {

    private final WriteGate gate;
    private final Rows rows;
    private final HistoryRepository historyRows;
    private final HistoryWriter history;
    private final AttachmentLinks attachments;
    private final LedgerJson json;
    private final VerificationRepository verifications;
    private final AdrRepository adrs;
    private final Clock clock;

    public CorrectOperation(WriteGate gate, ReceiptService receipts, Rows rows, HistoryRepository historyRows,
            HistoryWriter history, AttachmentLinks attachments, LedgerJson json,
            VerificationRepository verifications, AdrRepository adrs, Clock clock) {
        super(gate, receipts, ReceiptOperation.CORRECT, CorrectResult.class);
        this.gate = gate;
        this.rows = rows;
        this.historyRows = historyRows;
        this.history = history;
        this.attachments = attachments;
        this.json = json;
        this.verifications = verifications;
        this.adrs = adrs;
        this.clock = clock;
    }

    sealed interface EndpointRef {
        record IssueRef(IssueId id, Scope scope) implements EndpointRef {}
        record SpecRef(SpecId id, Scope scope) implements EndpointRef {}
        record TaskRef(TaskId id, Scope scope) implements EndpointRef {}
        record CriterionRef(CriterionId id, Scope scope) implements EndpointRef {}
        /** A decision record: its project is pinned, as every write of a record does ({@link AdrSaveOperation}). */
        record AdrRef(ProjectId project, Scope scope) implements EndpointRef {}
    }

    private sealed interface Endpoint {
        record IssueEnd(IssueId id, Scope scope) implements Endpoint {}
        record SpecEnd(SpecId id, Scope scope) implements Endpoint {}
        record TaskEnd(TaskId id, Scope scope) implements Endpoint {}
        record CriterionEnd(CriterionId id, Scope scope) implements Endpoint {}
        record AdrEnd(AdrId id, ProjectId project, Scope scope) implements Endpoint {}
    }

    private record ResolvedPlan(List<Endpoint> endpoints, Resolution resolution) {
    }

    /** Read-only endpoint discovery for {@link BatchLockPlanner} before Phase 1 locks are acquired. */
    List<EndpointRef> referencedEndpoints(@Nullable Long historyId) {
        if (historyId == null) {
            return List.of();
        }
        return historyRows.findById(historyId).map(row -> inspect(row).endpoints().stream()
                .map(endpoint -> switch (endpoint) {
                    case Endpoint.IssueEnd e -> (EndpointRef) new EndpointRef.IssueRef(e.id(), e.scope());
                    case Endpoint.SpecEnd e -> new EndpointRef.SpecRef(e.id(), e.scope());
                    case Endpoint.TaskEnd e -> new EndpointRef.TaskRef(e.id(), e.scope());
                    case Endpoint.CriterionEnd e -> new EndpointRef.CriterionRef(e.id(), e.scope());
                    case Endpoint.AdrEnd e -> new EndpointRef.AdrRef(e.project(), e.scope());
                }).toList()).orElse(List.of());
    }

    @Override
    protected Lookup resolve(CorrectCommand c) {
        return Lookup.verifiable(() -> {
            if (c.historyId() == null) {
                return Resolution.unresolved(ValidationException.invalid("history_id", ValidationReason.REQUIRED));
            }
            return historyRows.findById(c.historyId()).map(row -> inspect(row).resolution())
                    .orElseGet(() -> Resolution.unresolved(Rows.notFound("history", c.historyId().toString())));
        });
    }

    private ResolvedPlan inspect(HistoryEntry row) {
        HistoryEntry origin = originRow(row);
        Scope scope = origin.involvesVerification() ? Scope.VERIFY : origin.entity().updateScope();
        List<Endpoint> endpoints = new ArrayList<>();
        List<Resolution> parts = new ArrayList<>();
        switch (origin.entity()) {
            case ISSUE -> {
                addIssue(origin.entityId(), scope, endpoints, parts);
                mergedInto(origin).ifPresent(merged -> addIssue(merged.value(), Scope.ISSUE_UPDATE, endpoints, parts));
            }
            case SPEC -> addSpec(origin.entityId(), scope, endpoints, parts);
            case TASK -> addTask(origin.entityId(), scope, endpoints, parts);
            case CRITERION -> addCriterion(origin.entityId(), scope, endpoints, parts);
            case ISSUE_CASE -> HistoryKey.issueCase(origin.entityId(), origin.ownerKey()).ifPresentOrElse(
                    key -> addIssue(key.issue().value(), scope, endpoints, parts), () -> unreadable(origin, parts));
            case DELIVERABLE -> addDeliverableTarget(origin, scope, endpoints, parts);
            case ISSUE_TASK -> HistoryKey.issueTask(origin.entityId(), origin.ownerKey()).ifPresentOrElse(link -> {
                addIssue(link.issueId().value(), scope, endpoints, parts);
                addTask(link.taskId().value(), scope, endpoints, parts);
            }, () -> unreadable(origin, parts));
            case ISSUE_SPEC -> HistoryKey.issueSpec(origin.entityId(), origin.ownerKey()).ifPresentOrElse(link -> {
                addIssue(link.issueId().value(), scope, endpoints, parts);
                addSpec(link.specId().value(), scope, endpoints, parts);
            }, () -> unreadable(origin, parts));
            case SPEC_TASK -> addSpecTaskTargets(origin, scope, endpoints, parts);
            case ISSUE_RELATION -> HistoryKey.issueRelation(origin.entityId(), origin.ownerKey()).ifPresentOrElse(
                    relation -> {
                        addIssue(relation.a().value(), scope, endpoints, parts);
                        addIssue(relation.b().value(), scope, endpoints, parts);
                    }, () -> unreadable(origin, parts));
            case CRITERION_LINK -> addCriterionLinkTargets(origin, scope, endpoints, parts);
            // a milestone has no record of its own to correct: its rows are changed by a new operation on the milestone
            case MILESTONE -> parts.add(Resolution.unresolved(ValidationException.invalid("history_id",
                    ValidationReason.CANNOT_BE_SAVED, HistoryEntity.MILESTONE.token())));
            // a row about test cases or work rules is changed by a new operation rather than history correction
            case TEST_CASE, TEST_PLAN, TEST_RUN, TEST_SCOPE, RULE, RULE_PROPOSAL, RULE_ACK, ISSUE_RULE_LINK ->
                parts.add(Resolution.unresolved(ValidationException.invalid(
                        "history_id", ValidationReason.CANNOT_BE_SAVED, origin.entity().token())));
            case VERIFICATION -> addVerificationTargets(origin, scope, endpoints, parts);
            // a row of a decision record or of one of its links is corrected with the update grant of the record
            case ADR, ADR_LINK -> addAdr(new HistoryKey(origin.entity(), origin.entityId()).ownerId(), scope, endpoints,
                    parts);
        }
        return new ResolvedPlan(endpoints, combine(parts));
    }

    /**
     * The targets of a verification record: a correction of the record retracts it, and is made holding the rows of its targets,
     * as the record was written and as their completion is decided ({@link VerificationGate}).
     */
    private void addVerificationTargets(HistoryEntry origin, Scope scope, List<Endpoint> endpoints, List<Resolution> parts) {
        // a record is written with at least one target in the transaction of its CREATE row
        for (VerificationRepository.Target target : verifications.targets(origin.entityId())) {
            switch (target.entity()) {
                case ISSUE -> addIssue(target.id(), scope, endpoints, parts);
                case SPEC -> addSpec(target.id(), scope, endpoints, parts);
                case TASK -> addTask(target.id(), scope, endpoints, parts);
            }
        }
    }

    private void addIssue(String raw, Scope scope, List<Endpoint> endpoints, List<Resolution> parts) {
        Optional<IssueId> parsed = IssueId.parse(raw);
        if (parsed.isEmpty()) {
            parts.add(Resolution.unresolved(IssueId.malformed()));
            return;
        }
        IssueId id = parsed.orElseThrow();
        endpoints.add(new Endpoint.IssueEnd(id, scope));
        parts.add(rows.issueTarget(id, scope));
    }

    private void addSpec(String raw, Scope scope, List<Endpoint> endpoints, List<Resolution> parts) {
        Optional<SpecId> parsed = SpecId.parse(raw);
        if (parsed.isEmpty()) {
            parts.add(Resolution.unresolved(SpecId.malformed()));
            return;
        }
        SpecId id = parsed.orElseThrow();
        endpoints.add(new Endpoint.SpecEnd(id, scope));
        parts.add(rows.specTarget(id, scope));
    }

    private void addTask(String raw, Scope scope, List<Endpoint> endpoints, List<Resolution> parts) {
        Optional<TaskId> parsed = TaskId.parse(raw);
        if (parsed.isEmpty()) {
            parts.add(Resolution.unresolved(TaskId.malformed()));
            return;
        }
        TaskId id = parsed.orElseThrow();
        endpoints.add(new Endpoint.TaskEnd(id, scope));
        parts.add(rows.taskTarget(id, scope));
    }

    private void addCriterion(String raw, Scope scope, List<Endpoint> endpoints, List<Resolution> parts) {
        Optional<CriterionId> parsed = CriterionId.parse(raw);
        if (parsed.isEmpty()) {
            parts.add(Resolution.unresolved(CriterionId.malformed()));
            return;
        }
        CriterionId id = parsed.orElseThrow();
        endpoints.add(new Endpoint.CriterionEnd(id, scope));
        parts.add(rows.criterionTarget(id, scope));
    }

    private void addAdr(String raw, Scope scope, List<Endpoint> endpoints, List<Resolution> parts) {
        Optional<AdrId> parsed = AdrId.parse(raw);
        if (parsed.isEmpty()) {
            parts.add(Resolution.unresolved(AdrId.malformed()));
            return;
        }
        AdrId id = parsed.orElseThrow();
        Optional<Adr> adr = adrs.findById(id);
        if (adr.isEmpty()) {
            parts.add(Resolution.unresolved(Rows.notFound(HistoryEntity.ADR.token(), id.value())));
            return;
        }
        ProjectId project = adr.orElseThrow().projectId();
        endpoints.add(new Endpoint.AdrEnd(id, project, scope));
        parts.add(Resolution.of(new Target(project, scope)));
    }

    private void addDeliverableTarget(HistoryEntry origin, Scope scope, List<Endpoint> endpoints,
            List<Resolution> parts) {
        if (origin.beforeData() != null) {
            Snapshot.DeliverableRow snap = json.read(origin.beforeData(), Snapshot.DeliverableRow.class);
            Optional<DeliverableTarget> kind = Tokens.find(snap.targetEntity().toLowerCase(java.util.Locale.ROOT),
                    DeliverableTarget.values());
            if (kind.isPresent()) {
                addByDeliverableTarget(kind.orElseThrow(), snap.targetId(), scope, endpoints, parts);
                return;
            }
        }
        ChangeSet parsed = json.read(origin.changes(), ChangeSet.class);
        Change entityChange = parsed.entries().get("target_entity");
        Change idChange = parsed.entries().get("target_id");
        String targetEntity = entityChange == null ? null : entityChange.after();
        String targetId = idChange == null ? null : idChange.after();
        if (targetEntity != null && targetId != null) {
            Optional<DeliverableTarget> kind = Tokens.find(targetEntity, DeliverableTarget.values());
            if (kind.isPresent()) {
                addByDeliverableTarget(kind.orElseThrow(), targetId, scope, endpoints, parts);
                return;
            }
        }
        HistoryKey.deliverable(origin.entityId(), origin.ownerKey()).ifPresentOrElse(
                key -> addByDeliverableTarget(key.target(), key.targetId(), scope, endpoints, parts),
                () -> unreadable(origin, parts));
    }

    private void addByDeliverableTarget(DeliverableTarget target, String targetId, Scope scope,
            List<Endpoint> endpoints, List<Resolution> parts) {
        switch (target) {
            case ISSUE -> addIssue(targetId, scope, endpoints, parts);
            case SPEC -> addSpec(targetId, scope, endpoints, parts);
            case TASK -> addTask(targetId, scope, endpoints, parts);
        }
    }

    /**
     * The ends of a spec-task link row: the row before an UNLINK, otherwise its key read by {@link HistoryKey} (both ids are
     * free text, so the key is read from the owner of the row, or not at all when two readings remain).
     */
    private void addSpecTaskTargets(HistoryEntry origin, Scope scope, List<Endpoint> endpoints,
            List<Resolution> parts) {
        if (origin.beforeData() != null) {
            Snapshot.SpecTaskRow snap = json.read(origin.beforeData(), Snapshot.SpecTaskRow.class);
            addSpec(snap.specId(), scope, endpoints, parts);
            addTask(snap.taskId(), scope, endpoints, parts);
            return;
        }
        HistoryKey.specTask(origin.entityId(), origin.ownerKey()).ifPresentOrElse(link -> {
            addSpec(link.specId().value(), scope, endpoints, parts);
            addTask(link.taskId().value(), scope, endpoints, parts);
        }, () -> unreadable(origin, parts));
    }

    /**
     * The ends of a criterion link row: the row before an UNLINK, which names exactly one target, otherwise its key read by
     * {@link HistoryKey} with the link kind that the row's changes record (the key does not say whether the target is a
     * task, an issue or a spec).
     */
    private void addCriterionLinkTargets(HistoryEntry origin, Scope scope, List<Endpoint> endpoints,
            List<Resolution> parts) {
        if (origin.beforeData() != null) {
            Snapshot.CriterionLinkRow snap = json.read(origin.beforeData(), Snapshot.CriterionLinkRow.class);
            int targets = (snap.taskId() != null ? 1 : 0) + (snap.issueId() != null ? 1 : 0)
                    + (snap.specId() != null ? 1 : 0);
            if (targets != 1) {
                unreadable(origin, parts);
                return;
            }
            addCriterion(snap.criterionId(), scope, endpoints, parts);
            if (snap.taskId() != null) {
                addTask(snap.taskId(), scope, endpoints, parts);
            } else if (snap.issueId() != null) {
                addIssue(snap.issueId(), scope, endpoints, parts);
            } else {
                addSpec(snap.specId(), scope, endpoints, parts);
            }
            return;
        }
        criterionLinkKind(origin)
                .flatMap(kind -> HistoryKey.criterionLink(origin.entityId(), origin.ownerKey(), kind))
                .ifPresentOrElse(link -> {
                    addCriterion(link.criterionId().value(), scope, endpoints, parts);
                    switch (link.kind()) {
                        case CRITERION_TASK -> addTask(Objects.requireNonNull(link.taskId()).value(), scope, endpoints, parts);
                        case CRITERION_ISSUE -> addIssue(Objects.requireNonNull(link.issueId()).value(), scope, endpoints, parts);
                        default -> addSpec(Objects.requireNonNull(link.specId()).value(), scope, endpoints, parts);
                    }
                }, () -> unreadable(origin, parts));
    }

    /** The link kind a criterion link row records in its changes (after a LINK, before an UNLINK). */
    private Optional<LinkKind> criterionLinkKind(HistoryEntry origin) {
        Change kindChange = json.read(origin.changes(), ChangeSet.class).entries().get("kind");
        if (kindChange == null) {
            return Optional.empty();
        }
        String token = kindChange.after() != null ? kindChange.after() : kindChange.before();
        return Tokens.find(token, LinkKind.values());
    }

    private static void unreadable(HistoryEntry origin, List<Resolution> parts) {
        parts.add(Resolution.unresolved(HistoryKey.unreadable(origin.entity())));
    }

    private HistoryEntry originRow(HistoryEntry row) {
        HistoryEntry current = row;
        Set<Long> seen = new HashSet<>();
        while (current.op() == HistoryOp.CORRECT && current.correctsId() != null
                && seen.add(Objects.requireNonNull(current.id()))) {
            Optional<HistoryEntry> parent = historyRows.findById(current.correctsId());
            if (parent.isEmpty()) {
                return current;
            }
            current = parent.orElseThrow();
        }
        return current;
    }

    private Optional<IssueId> mergedInto(HistoryEntry origin) {
        if (origin.op() != HistoryOp.TRANSITION || !Objects.equals(IssueStatus.MERGED.name(), origin.toState())) {
            return Optional.empty();
        }
        ChangeSet parsed = json.read(origin.changes(), ChangeSet.class);
        return Optional.ofNullable(parsed.entries().get("merged_into")).map(Change::after).filter(v -> !v.isBlank())
                .flatMap(IssueId::parse);
    }

    private static Resolution combine(List<Resolution> parts) {
        List<Target> targets = new ArrayList<>();
        for (Resolution part : parts) {
            switch (part) {
                case Resolution.Unresolved u -> {
                    return u;
                }
                case Resolution.Resolved r -> targets.addAll(r.targets());
            }
        }
        return new Resolution.Resolved(targets);
    }

    @Override
    protected Prepared<CorrectResult> prepare(CorrectCommand c) {
        long id = c.requireHistoryId();
        CanonicalPayload.Fields payload = CanonicalPayload.Fields.empty().text("history_id", Long.toString(id))
                .text("attachment_id", c.attachmentId());
        return new Prepared<>(payload, ctx -> {
            attachments.requireOwnedBy(c.attachmentId(), ctx.author());
            HistoryEntry row = historyRows.findById(id)
                    .orElseThrow(() -> Rows.notFound("history", Long.toString(id)));
            ResolvedPlan plan = inspect(row);
            if (plan.resolution() instanceof Resolution.Unresolved(LedgerException failure)) {
                throw failure;
            }
            boolean retraction = row.entity() == HistoryEntity.VERIFICATION;
            String primaryProject = pinAndAuthorize(ctx, plan.endpoints(), retraction);
            if (retraction && (verifications.retraction(row.entityId()).isPresent()
                    || (ctx.isBatched() && !Objects.requireNonNull(ctx.batch()).claimRetraction(row.entityId())))) {
                // a retracted record stays retracted: a new check is a new record
                throw new TransitionException(TransitionCode.NOTHING_CHANGES, List.of());
            }
            String projectId = row.projectId() != null ? row.projectId() : primaryProject;
            ChangeSet changes = retraction ? ChangeSet.empty().with("retracted", null, "true") : ChangeSet.empty();
            HistoryWriter.Entry entry = HistoryWriter.Entry.of(row.entity(), row.entityId(),
                    HistoryOp.CORRECT, changes).correcting(id).withAttachment(c.attachmentId())
                    .withOwner(row.ownerKey()).withProject(projectId);
            long newId = ctx.appendHistory(history, withMilestones(entry, plan.endpoints()));
            if (retraction) {
                retract(ctx, row.entityId(), newId);
            }
            return new CorrectResult(WriteStatus.COMMITTED, id, newId, ctx.author().value(), ctx.login());
        });
    }

    /**
     * A correction of a row of a record is of the milestones of that record, and one of a link, a case or a deliverable is of
     * those of the records it names. A verification record has no milestones.
     */
    private static HistoryWriter.Entry withMilestones(HistoryWriter.Entry entry, List<Endpoint> endpoints) {
        return switch (entry.entity()) {
            case ISSUE, SPEC, TASK, CRITERION, ADR, VERIFICATION -> entry;
            case ADR_LINK -> entry.withMilestonesOf(HistoryKey.adrLinkEnds(entry.entityId()));
            default -> entry.withMilestonesOf(endpoints.stream().map(CorrectOperation::item)
                    .toArray(EntryMilestones.Item[]::new));
        };
    }

    private static EntryMilestones.Item item(Endpoint endpoint) {
        HistoryEntity kind = switch (endpoint) {
            case Endpoint.IssueEnd _ -> HistoryEntity.ISSUE;
            case Endpoint.SpecEnd _ -> HistoryEntity.SPEC;
            case Endpoint.TaskEnd _ -> HistoryEntity.TASK;
            case Endpoint.CriterionEnd _ -> HistoryEntity.CRITERION;
            case Endpoint.AdrEnd _ -> HistoryEntity.ADR;
        };
        return new EntryMilestones.Item(kind, entityId(endpoint));
    }

    /** Writes the retraction of a verification record by the correction row {@code historyId} (a slot inside a batch). */
    private void retract(WriteContext ctx, String verificationId, long historyId) {
        String reason = ctx.reason().text();
        String by = ctx.author().value();
        Instant now = clock.instant();
        if (ctx.isBatched()) {
            Objects.requireNonNull(ctx.batch()).afterHistory(historyId, realId -> verifications.insertRetraction(
                    new VerificationRepository.Retraction(verificationId, realId, reason, by, now)));
        } else {
            verifications.insertRetraction(new VerificationRepository.Retraction(verificationId, historyId, reason, by, now));
        }
    }

    /**
     * Pins mutable-project targets in canonical entity order (issue -> spec -> task -> criterion) first, then authorizes
     * every pinned {@code (project, scope)} once in canonical {@code session_grant} order so concurrent project moves
     * cannot slip past authorization or deadlock on {@code session_grant}.
     */
    private @Nullable String pinAndAuthorize(WriteContext ctx, List<Endpoint> endpoints, boolean holdIssues) {
        Endpoint primary = endpoints.isEmpty() ? null : endpoints.getFirst();
        List<Endpoint> ordered = new ArrayList<>(endpoints);
        ordered.sort(Comparator.comparingInt(CorrectOperation::orderRank)
                .thenComparing(CorrectOperation::entityId)
                .thenComparing(CorrectOperation::endpointScope, LockOrder.SCOPE));
        List<Target> targets = new ArrayList<>(ordered.size());
        String primaryProject = null;
        for (Endpoint endpoint : ordered) {
            ProjectId project = switch (endpoint) {
                case Endpoint.IssueEnd e -> {
                    if (holdIssues) {
                        yield ctx.pinIssue(rows, e.id());
                    }
                    ctx.requirePinnedIssue(e.id());
                    yield rows.issue(e.id()).projectId();
                }
                case Endpoint.SpecEnd e -> ctx.pinSpec(rows, e.id());
                case Endpoint.TaskEnd e -> ctx.pinTask(rows, e.id());
                case Endpoint.CriterionEnd e -> ctx.pinCriterion(rows, e.id());
                case Endpoint.AdrEnd e -> {
                    ctx.pinProject(rows, e.project());
                    yield e.project();
                }
            };
            targets.add(new Target(project, endpointScope(endpoint)));
            if (endpoint == primary) {
                primaryProject = project.value();
            }
        }
        // the owner at the admin console holds no grants: the console is the owner's own door, not an agent session
        if (!ctx.session().console()) {
            ctx.authorize(gate, targets);
        }
        return primaryProject;
    }

    private static int orderRank(Endpoint endpoint) {
        return switch (endpoint) {
            case Endpoint.IssueEnd ignored -> 0;
            case Endpoint.SpecEnd ignored -> 1;
            case Endpoint.TaskEnd ignored -> 2;
            case Endpoint.CriterionEnd ignored -> 3;
            // the only endpoint of its correction: the project pin is the first lock of the order
            case Endpoint.AdrEnd ignored -> -1;
        };
    }

    private static String entityId(Endpoint endpoint) {
        return switch (endpoint) {
            case Endpoint.IssueEnd e -> e.id().value();
            case Endpoint.SpecEnd e -> e.id().value();
            case Endpoint.TaskEnd e -> e.id().value();
            case Endpoint.CriterionEnd e -> e.id().value();
            case Endpoint.AdrEnd e -> e.id().value();
        };
    }

    private static Scope endpointScope(Endpoint endpoint) {
        return switch (endpoint) {
            case Endpoint.IssueEnd e -> e.scope();
            case Endpoint.SpecEnd e -> e.scope();
            case Endpoint.TaskEnd e -> e.scope();
            case Endpoint.CriterionEnd e -> e.scope();
            case Endpoint.AdrEnd e -> e.scope();
        };
    }
}
