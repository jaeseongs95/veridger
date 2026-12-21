// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.veridger.application.attachment.AttachmentLinks;
import org.veridger.application.gate.Lookup;
import org.veridger.application.gate.Resolution;
import org.veridger.application.gate.Target;
import org.veridger.application.gate.WriteGate;
import org.veridger.application.history.ChangeSet;
import org.veridger.application.history.CriterionHistory;
import org.veridger.application.history.HistoryKey;
import org.veridger.application.history.HistoryWriter;
import org.veridger.application.history.Snapshot;
import org.veridger.application.history.SpecHistory;
import org.veridger.application.history.TaskHistory;
import org.veridger.application.json.LedgerJson;
import org.veridger.application.receipt.ReceiptService;
import org.veridger.application.write.WriteResult.TransitionResult;
import org.veridger.database.repository.DeliverableRepository;
import org.veridger.database.repository.HistoryQueryRepository;
import org.veridger.database.repository.HistoryRepository;
import org.veridger.database.repository.IssueCaseRepository;
import org.veridger.database.repository.MergeChainRepository;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.TrustException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.Criterion;
import org.veridger.domain.model.Deliverable;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.model.Issue;
import org.veridger.domain.model.ReceiptOperation;
import org.veridger.domain.model.Spec;
import org.veridger.domain.model.Task;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.CriterionReports;
import org.veridger.domain.rule.CriterionState;
import org.veridger.domain.rule.DeliverableHistory;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.rule.LifecycleState;
import org.veridger.domain.rule.MergeTarget;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.rule.SpecReports;
import org.veridger.domain.rule.SpecStatus;
import org.veridger.domain.rule.TaskReports;
import org.veridger.domain.rule.TaskState;
import org.veridger.domain.value.ActorId;
import org.veridger.domain.value.CanonicalPayload;
import org.veridger.domain.value.CriterionId;
import org.veridger.domain.value.EntityId;
import org.veridger.domain.value.Evidence;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.SessionKey;
import org.veridger.domain.value.SpecId;
import org.veridger.domain.value.TaskId;
import org.veridger.domain.value.TextRule;
import org.veridger.domain.value.Tokens;
import org.springframework.stereotype.Component;

/**
 * Transitions an issue, specification, task, or milestone criterion with one {@code TRANSITION} history row.
 * Entering or leaving verification states ({@code VERIFIED}, {@code MET}, {@code NOT_MET}) requires {@code Scope.VERIFY}
 * and the reviewer channel, plus independent-verifier separation from the participants in the work.
 */
@Component
public class TransitionOperation extends WriteOperation<TransitionCommand, TransitionResult> {

    /** The key of the change that a completion without a passing verification record carries: the waiver reason. */
    static final String VERIFICATION_WAIVED = "verification_waived";

    /** The key of the change that a completion without a met test scope carries: the waiver reason. */
    static final String TESTS_WAIVED = "tests_waived";

    /** The key of the change that a completion without checked work rules carries: the waiver reason. */
    static final String RULES_WAIVED = "rules_waived";

    /** The three waiver reasons of a call, each null when not given. */
    private record Waivers(@Nullable String verification, @Nullable String tests, @Nullable String rules) {
    }

    private static final HistoryEntity[] STATEFUL = {
        HistoryEntity.ISSUE, HistoryEntity.SPEC, HistoryEntity.TASK, HistoryEntity.CRITERION
    };

    /**
     * What the independence of the work is judged for at the console: a session key that no author has (the owner at
     * the console is the exception of the rule, so it is no participant of the work and never the one who reported it).
     */
    private static final SessionKey CONSOLE_ACTOR = new SessionKey("console:owner");

    private final WriteGate gate;
    private final Rows rows;
    private final DeliverableRepository deliverables;
    private final IssueCaseRepository cases;
    private final MergeChainRepository mergeChain;
    private final MilestoneRepository milestones;
    private final HistoryRepository historyRows;
    private final HistoryQueryRepository historyQueries;
    private final HistoryWriter history;
    private final LedgerJson json;
    private final AttachmentLinks attachments;
    private final ReviewReversals reversals;
    private final VerificationGate verificationGate;
    private final TestGate testGate;
    private final WorkRuleCheckGate workRuleCheckGate;
    private final Clock clock;

    TransitionOperation(WriteGate gate, ReceiptService receipts, Rows rows,
            DeliverableRepository deliverables, IssueCaseRepository cases, MergeChainRepository mergeChain,
            MilestoneRepository milestones, HistoryRepository historyRows, HistoryQueryRepository historyQueries,
            HistoryWriter history, LedgerJson json, AttachmentLinks attachments, ReviewReversals reversals,
            VerificationGate verificationGate, TestGate testGate, WorkRuleCheckGate workRuleCheckGate, Clock clock) {
        super(gate, receipts, ReceiptOperation.TRANSITION, TransitionResult.class);
        this.gate = gate;
        this.rows = rows;
        this.deliverables = deliverables;
        this.cases = cases;
        this.mergeChain = mergeChain;
        this.milestones = milestones;
        this.historyRows = historyRows;
        this.historyQueries = historyQueries;
        this.history = history;
        this.json = json;
        this.attachments = attachments;
        this.reversals = reversals;
        this.verificationGate = verificationGate;
        this.testGate = testGate;
        this.workRuleCheckGate = workRuleCheckGate;
        this.clock = clock;
    }

    @Override
    protected Lookup resolve(TransitionCommand c) {
        return resolve(c, Channel.AUTHOR);
    }

    @Override
    protected Lookup resolve(TransitionCommand c, Channel channel) {
        return Lookup.verifiable(() -> Tokens.find(c.entity(), STATEFUL).map(entity -> switch (entity) {
            case ISSUE -> IssueId.parse(c.id()).map(id -> rows.findIssue(id)
                    .map(row -> issueTarget(row, c, channel))
                    .orElseGet(() -> Resolution.unresolved(Rows.notFound("issue", id.value()))))
                    .orElseGet(() -> Resolution.unresolved(IssueId.malformed()));
            case SPEC -> SpecId.parse(c.id()).map(id -> rows.findSpec(id)
                    .map(row -> target(entity, id.value(), row.projectId(), row.status(), c, SpecStatus.values(),
                            channel))
                    .orElseGet(() -> Resolution.unresolved(Rows.notFound("spec", id.value()))))
                    .orElseGet(() -> Resolution.unresolved(SpecId.malformed()));
            case TASK -> TaskId.parse(c.id()).map(id -> rows.findTask(id)
                    .map(row -> target(entity, id.value(), row.projectId(), row.state(), c, TaskState.values(),
                            channel))
                    .orElseGet(() -> Resolution.unresolved(Rows.notFound("task", id.value()))))
                    .orElseGet(() -> Resolution.unresolved(TaskId.malformed()));
            case CRITERION -> CriterionId.parse(c.id()).map(id -> rows.findCriterion(id)
                    .map(row -> target(entity, id.value(), row.projectId(), row.state(), c, CriterionState.values(),
                            channel))
                    .orElseGet(() -> Resolution.unresolved(Rows.notFound("criterion", id.value()))))
                    .orElseGet(() -> Resolution.unresolved(CriterionId.malformed()));
            case DELIVERABLE, ISSUE_TASK, ISSUE_SPEC, SPEC_TASK, ISSUE_RELATION, CRITERION_LINK, ISSUE_CASE, MILESTONE,
                    ADR, ADR_LINK,
                    VERIFICATION, TEST_CASE, TEST_PLAN, TEST_RUN, TEST_SCOPE,
                    RULE, RULE_PROPOSAL, RULE_ACK, ISSUE_RULE_LINK ->
                throw new IllegalStateException("STATEFUL has no such entity");
        }).orElseGet(() -> Resolution.unresolved(Tokens.unknown("entity", c.entity(), STATEFUL))));
    }

    private Resolution issueTarget(Issue row, TransitionCommand c, Channel channel) {
        return Tokens.find(c.to(), IssueStatus.values()).<Resolution>map(to -> {
            List<Target> own = authorizationTargets(HistoryEntity.ISSUE, row.projectId(), row.status(), to, channel,
                    isReversal(channel, HistoryEntity.ISSUE, row.id().value(), row.status(), to));
            return new Resolution.Resolved(withMergeTarget(own, to, c));
        }).orElseGet(() -> Resolution.unresolved(Tokens.unknown("to", c.to(), IssueStatus.values())));
    }

    private List<Target> withMergeTarget(List<Target> own, LifecycleState to, TransitionCommand c) {
        if (to != IssueStatus.MERGED) {
            return own;
        }
        List<Target> targets = new ArrayList<>(own);
        mergeTargetProject(c).ifPresent(project -> targets.add(new Target(project, Scope.ISSUE_UPDATE)));
        return targets;
    }

    private Optional<ProjectId> mergeTargetProject(TransitionCommand c) {
        return Optional.ofNullable(c.mergedInto()).filter(text -> !text.isBlank()).flatMap(IssueId::parse)
                .flatMap(rows::findIssue).map(Issue::projectId);
    }

    private <S extends Enum<S> & LifecycleState> Resolution target(HistoryEntity entity, String entityId,
            ProjectId project, S from, TransitionCommand c, S[] states, Channel channel) {
        return Tokens.find(c.to(), states)
                .<Resolution>map(to -> new Resolution.Resolved(authorizationTargets(entity, project, from, to, channel,
                        isReversal(channel, entity, entityId, from, to))))
                .orElseGet(() -> Resolution.unresolved(Tokens.unknown("to", c.to(), states)));
    }

    /**
     * The first target of a transition (the one of the entity itself; a merge adds the target issue after it) needs
     * the scope of the state change that was answered, from and to as the stored response has them: the scope of the
     * state the entity has now says nothing about it (an entity that has been verified since would ask for
     * {@code verify} and the reviewer channel for the replay of a transition that was none).
     */
    @Override
    protected List<Target> targetsAnswered(TransitionCommand c, TransitionResult stored, List<Target> now) {
        HistoryEntity entity = Tokens.parse("entity", stored.entity(), STATEFUL);
        LifecycleState from = LifecycleState.of(entity, stored.from()).orElseThrow();
        LifecycleState to = LifecycleState.of(entity, stored.to()).orElseThrow();
        // Older receipts lack the flag and retain the original author-update grant for a report withdrawal.
        boolean reversal = Boolean.TRUE.equals(stored.reviewReversal());
        Channel channel = Boolean.TRUE.equals(stored.reviewReturn()) || reversal ? Channel.REVIEWER : Channel.AUTHOR;
        return withMergeTarget(authorizationTargets(entity, now.getFirst().project(), from, to, channel, reversal),
                to, c);
    }

    @Override
    protected Prepared<TransitionResult> prepare(TransitionCommand c) {
        HistoryEntity entity = Tokens.parse("entity", c.entity(), STATEFUL);
        if (c.expectedVersion() == null) {
            throw ValidationException.invalid("expected_version", ValidationReason.REQUIRED);
        }
        String id = EntityId.of(c.id()).value();
        Evidence evidence = Evidence.of(c.evidenceUri(), c.evidenceSha256(), c.attachmentId());
        Waivers waiver = new Waivers(TextRule.VERIFICATION_WAIVED_REASON.optional(c.verificationWaivedReason()),
                TextRule.TESTS_WAIVED_REASON.optional(c.testsWaivedReason()),
                TextRule.RULES_WAIVED_REASON.optional(c.rulesWaivedReason()));
        IssueId mergedInto = c.mergedInto() == null || c.mergedInto().isBlank() ? null
                : IssueId.of(c.mergedInto());
        CanonicalPayload.Fields payload = CanonicalPayload.Fields.empty().text("entity", entity.token())
                .text("id", c.id()).text("v", Long.toString(c.expectedVersion())).text("to", c.to())
                .text("evidence_uri", evidence.uri())
                .text("evidence_sha256", evidence.sha256() == null ? null : evidence.sha256().hex())
                .text("merged_into", mergedInto == null ? null : mergedInto.value())
                .text("attachment_id", c.attachmentId())
                .text("verification_waived_reason", waiver.verification())
                .text("tests_waived_reason", waiver.tests())
                .text("rules_waived_reason", waiver.rules());
        long version = c.expectedVersion();
        String attachment = c.attachmentId();
        return new Prepared<>(payload, ctx -> {
            attachments.requireOwnedBy(attachment, ctx.author());
            return switch (entity) {
                case ISSUE -> issue(ctx, IssueId.of(id), version,
                        Tokens.parse("to", c.to(), IssueStatus.values()), evidence, mergedInto, attachment, waiver);
                case SPEC -> spec(ctx, SpecId.of(id), version,
                        Tokens.parse("to", c.to(), SpecStatus.values()), evidence, attachment);
                case TASK -> task(ctx, TaskId.of(id), version,
                        Tokens.parse("to", c.to(), TaskState.values()), evidence, attachment, waiver);
                case CRITERION -> criterion(ctx, CriterionId.of(id), version,
                        Tokens.parse("to", c.to(), CriterionState.values()), evidence, attachment);
                case DELIVERABLE, ISSUE_TASK, ISSUE_SPEC, SPEC_TASK, ISSUE_RELATION, CRITERION_LINK, ISSUE_CASE,
                        MILESTONE, ADR, ADR_LINK, VERIFICATION, TEST_CASE, TEST_PLAN, TEST_RUN, TEST_SCOPE,
                        RULE, RULE_PROPOSAL, RULE_ACK, ISSUE_RULE_LINK ->
                    throw new IllegalStateException("Tokens.parse refused it");
            };
        });
    }

    /**
     * Whether the move is the undoing of a reviewer's return: by the reviewer channel, out of the working
     * state, while that return still stands. The check reads the history, so it is made only for the moves that can
     * be one.
     */
    private boolean isReversal(Channel channel, HistoryEntity entity, String id, LifecycleState from,
            LifecycleState to) {
        return channel == Channel.REVIEWER && LifecycleState.isReviewReversal(from.name(), to.name())
                && reversals.standingReturn(entity, id, from).isPresent();
    }

    private static List<Target> requireChannel(WriteContext ctx, HistoryEntity entity, ProjectId project,
            LifecycleState from, LifecycleState to, boolean reversal) {
        Channel channel = ctx.session().channel();
        List<Target> targets = authorizationTargets(entity, project, from, to, channel, reversal);
        if (targets.getFirst().scope() == Scope.VERIFY && !channel.mayVerify()) {
            throw new TrustException(TrustCode.VERIFY_NEEDS_REVIEWER_LOGIN, List.of());
        }
        return targets;
    }

    private static List<Target> authorizationTargets(HistoryEntity entity, ProjectId project,
            LifecycleState from, LifecycleState to, Channel channel, boolean reversal) {
        Scope scope = reversal || isReviewReturn(channel, from, to) ? Scope.VERIFY
                : Scope.forTransition(entity, from, to);
        Target primary = new Target(project, scope);
        if (from.verification() && switch (to) {
            case IssueStatus state -> state == IssueStatus.MERGED || state == IssueStatus.NOT_AN_ISSUE
                    || state == IssueStatus.DISPUTED;
            case SpecStatus state -> state == SpecStatus.CANCELLED;
            case TaskState state -> state == TaskState.CANCELLED;
            case CriterionState ignored -> false;
        }) {
            return List.of(primary, new Target(project, entity.updateScope()));
        }
        return List.of(primary);
    }

    private static boolean isReviewReturn(Channel channel, LifecycleState from, LifecycleState to) {
        return channel == Channel.REVIEWER && LifecycleState.isReviewReturn(from.name(), to.name());
    }

    private static void requireIndependentReturn(boolean reviewReturn, LifecycleState to, Evidence evidence,
            boolean contributor) {
        if (reviewReturn && !evidence.provided()) {
            throw new TransitionException(TransitionCode.EVIDENCE_REQUIRED, List.of(to.name()));
        }
        if (reviewReturn && contributor) {
            throw new TransitionException(TransitionCode.SAME_SESSION, List.of());
        }
    }

    private void recheck(WriteContext ctx, HistoryEntity entity, ProjectId project, LifecycleState from,
            LifecycleState to, boolean reversal) {
        authorize(ctx, requireChannel(ctx, entity, project, from, to, reversal));
    }

    /** The owner at the admin console holds no grants: the console is the owner's own door, not an agent session. */
    private void authorize(WriteContext ctx, List<Target> targets) {
        if (!ctx.session().console()) {
            ctx.authorize(gate, targets);
        }
    }

    /** The session the independence of the work is judged for: nobody is the owner at the console (the exception). */
    private static SessionKey actorOf(WriteContext ctx) {
        return ctx.session().console() ? CONSOLE_ACTOR : ctx.author().sessionKey();
    }

    private TransitionResult issue(WriteContext ctx, IssueId id, long expected, IssueStatus to, Evidence evidence,
            @Nullable IssueId mergedInto, @Nullable String attachment, Waivers waiver) {
        Instant now = clock.instant();
        ctx.requirePinnedIssue(id);
        if (to == IssueStatus.MERGED && mergedInto != null) {
            ctx.requirePinnedIssue(mergedInto);
        }
        boolean locked = false;
        boolean sourceReady = true;
        boolean targetReady = true;
        boolean verifyReady = true;
        boolean reviewer = ctx.session().channel() == Channel.REVIEWER;
        if (to == IssueStatus.MERGED && mergedInto != null && !Objects.equals(id, mergedInto)) {
            if (id.value().compareTo(mergedInto.value()) <= 0) {
                sourceReady = rows.guardMergeSource(id);
                targetReady = rows.guardMergeTarget(mergedInto);
            } else {
                targetReady = rows.guardMergeTarget(mergedInto);
                sourceReady = rows.guardMergeSource(id);
            }
            locked = sourceReady && targetReady;
        } else if (to == IssueStatus.VERIFIED || (reviewer && to == IssueStatus.OPEN)) {
            verifyReady = rows.guardVerifyCandidate(id);
            locked = verifyReady;
        }
        if (!locked && reviewer && (to == IssueStatus.VERIFIED || to == IssueStatus.RESOLVED)
                && rows.guardReturnedCandidate(id)) {
            // a reviewer undoing its return: the issue is OPEN and is pinned as the verification pins a RESOLVED one
            verifyReady = true;
            locked = true;
        }
        if (to == IssueStatus.RESOLVED && !locked && !ctx.isBatched()) {
            // a completion is decided on the verification records of the issue, which their writers write holding its row
            rows.pinIssue(id);
        }
        Issue row = rows.issueForWrite(id, expected);
        boolean reviewReturn = isReviewReturn(ctx.session().channel(), row.status(), to);
        Optional<String> reported = reportedBy(ctx, HistoryEntity.ISSUE, id.value(), row.status(), to, null);
        boolean reversal = reported.isPresent();
        boolean reviewScoped = reviewReturn || reversal;
        List<Target> authTargets = new ArrayList<>(requireChannel(ctx, HistoryEntity.ISSUE, row.projectId(),
                row.status(), to, reversal));
        MergeTarget target = null;
        if (to == IssueStatus.MERGED && mergedInto != null) {
            Issue targetRow = rows.issue(mergedInto);
            authTargets.add(new Target(targetRow.projectId(), HistoryEntity.ISSUE.updateScope()));
            target = new MergeTarget(targetRow.id(), targetRow.status());
        }
        if (locked) {
            authorize(ctx, authTargets);
        } else if (!ctx.session().console()) {
            authTargets.forEach(t -> gate.requireLive(ctx.author(), t));
        }
        List<SessionKey> contributors = reviewScoped || (sourceReady && targetReady && verifyReady)
                ? deliverableContributors(DeliverableTarget.ISSUE, id.value())
                : List.of();
        DeliverableHistory delivHistory = new DeliverableHistory(contributors,
                reviewScoped || (verifyReady && to == IssueStatus.VERIFIED) ? issueContributors(row) : List.of());
        SessionKey actor = actorOf(ctx);
        requireIndependentReturn(reviewScoped, to, evidence, delivHistory.involves(actor));
        IssueStatus rulesFrom = to == IssueStatus.VERIFIED && reversal ? IssueStatus.valueOf(reported.orElseThrow())
                : row.status();
        rulesFrom.requireTransitionTo(to, evidence, delivHistory, actor, id, target);
        // the rule refuses MERGED without a target, so from here on a merge has one
        IssueId mergedTo = to == IssueStatus.MERGED ? Objects.requireNonNull(target, "merge target").id() : null;
        requireEvidenceAttachment(ctx, evidence, row.status(), to, reviewScoped);
        Optional<String> waived = reversal ? Optional.empty()
                : verificationGate.requireForCompletion(ctx, HistoryEntity.ISSUE, id.value(), row.projectId(), to,
                        waiver.verification());
        TestGate.Status testsWaived = reversal ? null
                : testGate.waiverOf(HistoryEntity.ISSUE, id.value(), row.projectId(), to, waiver.tests());
        Issue saved = rows.saveIssue(row.transitioned(to, mergedTo, now));
        if (!locked) {
            authorize(ctx, authTargets);
        }
        WorkRuleCheckGate.WaiverPlan rulesWaived = reversal ? null
                : workRuleCheckGate.waiverOf(ctx, HistoryEntity.ISSUE, id.value(), row.projectId(), to, waiver.rules());
        ChangeSet changes = mergedTo != null
                ? ChangeSet.empty().with("merged_into", null, mergedTo.value()) : ChangeSet.empty();
        if (waived.isPresent()) {
            changes = changes.with(VERIFICATION_WAIVED, null, waived.orElseThrow());
        }
        if (testsWaived != null) {
            changes = changes.with(TESTS_WAIVED, null, waiver.tests());
        }
        if (rulesWaived != null) {
            changes = changes.with(RULES_WAIVED, null, rulesWaived.reason());
        }
        long historyId = ctx.appendHistory(history, HistoryWriter.Entry.of(HistoryEntity.ISSUE, id.value(),
                HistoryOp.TRANSITION, changes).withStates(row.status().name(), to.name()).withEvidence(evidence)
                .withBefore(Snapshot.IssueRow.of(row)).withAttachment(attachment)
                .withProject(row.projectId().value()));
        waived.ifPresent(reason -> verificationGate.recordWaiver(ctx, historyId, HistoryEntity.ISSUE, id.value(),
                row.projectId(), to.name(), reason));
        if (testsWaived != null) {
            testGate.recordWaiver(ctx, historyId, HistoryEntity.ISSUE, id.value(), row.projectId(), to.name(),
                    Objects.requireNonNull(waiver.tests()), testsWaived);
        }
        if (rulesWaived != null) {
            workRuleCheckGate.recordWaiver(ctx, historyId, HistoryEntity.ISSUE, id.value(), row.projectId(), to.name(),
                    rulesWaived);
        }
        return result(ctx, HistoryEntity.ISSUE, id.value(), row.status().name(), to.name(), saved.version(),
                historyId, reviewReturn, reversal);
    }

    /**
     * Collects every session that recorded or amended a deliverable on the target entity.
     */
    private List<SessionKey> deliverableContributors(DeliverableTarget target, String targetId) {
        List<Deliverable> rowsOfTarget = deliverables.findByTargetEntityAndTargetIdOrderById(target, targetId);
        List<SessionKey> contributors = new ArrayList<>();
        List<String> delivHistoryIds = new ArrayList<>(rowsOfTarget.size());
        for (Deliverable d : rowsOfTarget) {
            contributors.add(d.recordedBy().sessionKey());
            delivHistoryIds.add(HistoryKey.deliverableEntityId(target.token(), targetId, d.kind().value(),
                    d.deliverableRef()));
        }
        historyQueries.authorsOfEntities(HistoryEntity.DELIVERABLE, delivHistoryIds)
                .forEach(author -> contributors.add(author.sessionKey()));
        return contributors;
    }

    /** The session that created the entity (when known) and every session that edited it, from its loaded history. */
    private static List<SessionKey> creatorAndEditors(@Nullable ActorId createdBy, List<HistoryEntry> entries) {
        List<SessionKey> sessions = new ArrayList<>();
        if (createdBy != null) {
            sessions.add(createdBy.sessionKey());
        }
        for (HistoryEntry entry : entries) {
            if (entry.op() == HistoryOp.EDIT) {
                sessions.add(entry.authorId().sessionKey());
            }
        }
        return sessions;
    }

    /**
     * Collects every session that ever owned the entity across its current row and historical before-snapshots so
     * deliverable ownership changes cannot erase an earlier owner from self-verification checks. Reuses the already
     * loaded {@code entries} to avoid a second full-CLOB {@code history} query.
     */
    private List<SessionKey> ownerContributors(HistoryEntity entity, @Nullable ActorId currentOwner,
            List<HistoryEntry> entries) {
        List<SessionKey> owners = new ArrayList<>();
        if (currentOwner != null) {
            owners.add(currentOwner.sessionKey());
        }
        for (HistoryEntry entry : entries) {
            if (entry.beforeData() != null) {
                String beforeOwner = switch (entity) {
                    case ISSUE -> json.read(entry.beforeData(), Snapshot.IssueRow.class).ownerActorId();
                    case SPEC -> json.read(entry.beforeData(), Snapshot.SpecRow.class).ownerActorId();
                    case TASK -> json.read(entry.beforeData(), Snapshot.TaskRow.class).ownerActorId();
                    default -> null;
                };
                if (beforeOwner != null && !beforeOwner.isBlank()) {
                    owners.add(ActorId.ofStored(beforeOwner).sessionKey());
                }
            }
        }
        return owners;
    }

    /** Opening an issue is independent of the work that resolves it. */
    private List<SessionKey> issueContributors(Issue row) {
        List<Issue> sources = new ArrayList<>(List.of(row));
        mergeChain.mergedInto(row.id()).forEach(merged -> sources.add(rows.issue(merged)));
        List<SessionKey> reporters = new ArrayList<>();
        for (Issue source : sources) {
            if (!Objects.equals(source.id(), row.id())) {
                reporters.addAll(deliverableContributors(DeliverableTarget.ISSUE, source.id().value()));
            }
            List<HistoryEntry> entries = historyRows.findByEntityAndEntityIdOrderById(HistoryEntity.ISSUE,
                    source.id().value());
            reporters.addAll(ownerContributors(HistoryEntity.ISSUE, source.ownerActorId(), entries));
            for (HistoryEntry entry : entries) {
                if (entry.op() == HistoryOp.EDIT) {
                    reporters.add(entry.authorId().sessionKey());
                } else if (entry.op() == HistoryOp.TRANSITION && !ReviewReversals.isReversalRow(entry)
                        && Objects.equals(IssueStatus.RESOLVED.name(), entry.toState())) {
                    reporters.add(entry.authorId().sessionKey());
                }
            }
            cases.findByIssueIdOrderById(source.id()).forEach(c -> reporters.add(c.recordedBy().sessionKey()));
        }
        return reporters;
    }

    private TransitionResult spec(WriteContext ctx, SpecId id, long expected, SpecStatus to, Evidence evidence,
            @Nullable String attachment) {
        Instant now = clock.instant();
        ProjectId pinnedProject = ctx.pinSpec(rows, id);
        Spec row = rows.spec(id);
        List<HistoryEntry> entries = historyRows.findByEntityAndEntityIdOrderById(HistoryEntity.SPEC, id.value());
        Optional<String> reported = reportedBy(ctx, HistoryEntity.SPEC, id.value(), row.status(), to, entries);
        boolean reversal = reported.isPresent();
        recheck(ctx, HistoryEntity.SPEC, pinnedProject, row.status(), to, reversal);
        Rows.requireVersion(HistoryEntity.SPEC.token(), id.value(), expected, row.version());
        SpecReports reports = new SpecHistory(entries.stream().filter(e -> !ReviewReversals.isReversalRow(e)).toList())
                .reports();
        List<SessionKey> contributors = new ArrayList<>(deliverableContributors(DeliverableTarget.SPEC, id.value()));
        contributors.addAll(ownerContributors(HistoryEntity.SPEC, row.ownerActorId(), entries));
        contributors.addAll(creatorAndEditors(row.createdBy(), entries));
        SessionKey actor = actorOf(ctx);
        boolean reviewReturn = isReviewReturn(ctx.session().channel(), row.status(), to);
        requireIndependentReturn(reviewReturn || reversal, to, evidence,
                contributors.contains(actor) || reports.completedBy(actor));
        SpecStatus rulesFrom = to == SpecStatus.VERIFIED && reversal ? SpecStatus.valueOf(reported.orElseThrow())
                : row.status();
        rulesFrom.requireTransitionTo(to, evidence, actor, contributors, reports);
        requireEvidenceAttachment(ctx, evidence, row.status(), to, reviewReturn || reversal);
        Spec saved = rows.saveSpec(row.transitioned(to, now));
        long historyId = ctx.appendHistory(history, HistoryWriter.Entry.of(HistoryEntity.SPEC, id.value(),
                HistoryOp.TRANSITION, ChangeSet.empty()).withStates(row.status().name(), to.name())
                .withEvidence(evidence).withBefore(Snapshot.SpecRow.of(row)).withAttachment(attachment)
                .withProject(row.projectId().value()));
        return result(ctx, HistoryEntity.SPEC, id.value(), row.status().name(), to.name(), saved.version(), historyId,
                reviewReturn, reversal);
    }

    private TransitionResult task(WriteContext ctx, TaskId id, long expected, TaskState to, Evidence evidence,
            @Nullable String attachment, Waivers waiver) {
        Instant now = clock.instant();
        ProjectId pinnedProject = ctx.pinTask(rows, id);
        Task row = rows.task(id);
        List<HistoryEntry> entries = historyRows.findByEntityAndEntityIdOrderById(HistoryEntity.TASK, id.value());
        Optional<String> reported = reportedBy(ctx, HistoryEntity.TASK, id.value(), row.state(), to, entries);
        boolean reversal = reported.isPresent();
        recheck(ctx, HistoryEntity.TASK, pinnedProject, row.state(), to, reversal);
        Rows.requireVersion(HistoryEntity.TASK.token(), id.value(), expected, row.version());
        TaskReports reports = new TaskHistory(entries.stream().filter(e -> !ReviewReversals.isReversalRow(e)).toList())
                .reports();
        List<SessionKey> registrants = new ArrayList<>(deliverableContributors(DeliverableTarget.TASK, id.value()));
        registrants.addAll(ownerContributors(HistoryEntity.TASK, row.ownerActorId(), entries));
        registrants.addAll(creatorAndEditors(row.createdBy(), entries));
        SessionKey actor = actorOf(ctx);
        boolean reviewReturn = isReviewReturn(ctx.session().channel(), row.state(), to);
        requireIndependentReturn(reviewReturn || reversal, to, evidence,
                registrants.contains(actor) || reports.reportedBy(actor));
        TaskState rulesFrom = to == TaskState.VERIFIED && reversal ? TaskState.valueOf(reported.orElseThrow()) : row.state();
        rulesFrom.requireTransitionTo(to, evidence, actor, registrants, reports);
        requireEvidenceAttachment(ctx, evidence, row.state(), to, reviewReturn || reversal);
        Optional<String> waived = reversal ? Optional.empty()
                : verificationGate.requireForCompletion(ctx, HistoryEntity.TASK, id.value(), pinnedProject, to,
                        waiver.verification());
        TestGate.Status testsWaived = reversal ? null
                : testGate.waiverOf(HistoryEntity.TASK, id.value(), pinnedProject, to, waiver.tests());
        WorkRuleCheckGate.WaiverPlan rulesWaived = reversal ? null
                : workRuleCheckGate.waiverOf(ctx, HistoryEntity.TASK, id.value(), pinnedProject, to, waiver.rules());
        Task saved = rows.saveTask(row.transitioned(to, now));
        ChangeSet changes = waived.map(reason -> ChangeSet.empty().with(VERIFICATION_WAIVED, null, reason))
                .orElse(ChangeSet.empty());
        if (testsWaived != null) {
            changes = changes.with(TESTS_WAIVED, null, waiver.tests());
        }
        if (rulesWaived != null) {
            changes = changes.with(RULES_WAIVED, null, rulesWaived.reason());
        }
        long historyId = ctx.appendHistory(history, HistoryWriter.Entry.of(HistoryEntity.TASK, id.value(),
                HistoryOp.TRANSITION, changes).withStates(row.state().name(), to.name())
                .withEvidence(evidence).withBefore(Snapshot.TaskRow.of(row)).withAttachment(attachment)
                .withProject(row.projectId().value()));
        waived.ifPresent(reason -> verificationGate.recordWaiver(ctx, historyId, HistoryEntity.TASK, id.value(),
                pinnedProject, to.name(), reason));
        if (testsWaived != null) {
            testGate.recordWaiver(ctx, historyId, HistoryEntity.TASK, id.value(), pinnedProject, to.name(),
                    Objects.requireNonNull(waiver.tests()), testsWaived);
        }
        if (rulesWaived != null) {
            workRuleCheckGate.recordWaiver(ctx, historyId, HistoryEntity.TASK, id.value(), pinnedProject, to.name(),
                    rulesWaived);
        }
        return result(ctx, HistoryEntity.TASK, id.value(), row.state().name(), to.name(), saved.version(),
                historyId, reviewReturn, reversal);
    }

    private TransitionResult criterion(WriteContext ctx, CriterionId id, long expected, CriterionState to,
            Evidence evidence, @Nullable String attachment) {
        ProjectId projectHint = rows.criterion(id).projectId();
        if (!ctx.isBatched()) {
            ctx.pinProject(rows, projectHint);
        }
        ProjectId pinnedProject = ctx.pinCriterion(rows, id);
        if (ctx.isBatched()) {
            ctx.pinProject(rows, pinnedProject);
        } else if (!Objects.equals(pinnedProject, projectHint)) {
            throw new ConflictException(ConflictCode.CONCURRENT_MODIFICATION,
                    List.of(HistoryEntity.CRITERION.token(), id.value()));
        }
        Criterion row = rows.criterion(id);
        List<HistoryEntry> entries = historyRows.findByEntityAndEntityIdOrderById(HistoryEntity.CRITERION, id.value());
        Optional<String> reported = reportedBy(ctx, HistoryEntity.CRITERION, id.value(), row.state(), to, entries);
        boolean reversal = reported.isPresent();
        recheck(ctx, HistoryEntity.CRITERION, pinnedProject, row.state(), to, reversal);
        Rows.requireVersion(HistoryEntity.CRITERION.token(), id.value(), expected, row.version());
        MilestoneRepository.Stored stored = milestones.findById(row.projectId().value(), row.milestoneId())
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("milestone", row.milestoneId())));
        if (ctx.session().channel() == Channel.AUTHOR) {
            if (!stored.status().acceptsWork()) {
                throw new TransitionException(TransitionCode.MILESTONE_NOT_ACTIVE,
                        List.of(stored.name(), stored.status().name()));
            }
        }
        CriterionReports reports = new CriterionHistory(
                entries.stream().filter(e -> !ReviewReversals.isReversalRow(e)).toList()).reports();
        List<SessionKey> contributors = creatorAndEditors(row.createdBy(), entries);
        SessionKey actor = actorOf(ctx);
        boolean reviewReturn = isReviewReturn(ctx.session().channel(), row.state(), to);
        requireIndependentReturn(reviewReturn || reversal, to, evidence,
                contributors.contains(actor) || reports.completedBy(actor));
        row.state().requireTransitionTo(to, evidence, actor, contributors, reports);
        requireEvidenceAttachment(ctx, evidence, row.state(), to, reviewReturn || reversal);
        Criterion saved = rows.saveCriterion(row.transitioned(to));
        long historyId = ctx.appendHistory(history, HistoryWriter.Entry.of(HistoryEntity.CRITERION, id.value(),
                HistoryOp.TRANSITION, ChangeSet.empty()).withStates(row.state().name(), to.name())
                .withEvidence(evidence).withBefore(Snapshot.CriterionRow.of(row, stored.name())).withAttachment(attachment)
                .withProject(row.projectId().value()));
        return result(ctx, HistoryEntity.CRITERION, id.value(), row.state().name(), to.name(), saved.version(),
                historyId, reviewReturn, reversal);
    }

    /**
     * The reported state that the standing return of this move left, when the move undoes a reviewer's return;
     * {@code entries} is the history of the record when the caller has read it, otherwise it is read here.
     */
    private Optional<String> reportedBy(WriteContext ctx, HistoryEntity entity, String id, LifecycleState from,
            LifecycleState to, @Nullable List<HistoryEntry> entries) {
        if (ctx.session().channel() != Channel.REVIEWER || !LifecycleState.isReviewReversal(from.name(), to.name())) {
            return Optional.empty();
        }
        return entries == null ? reversals.standingReturn(entity, id, from)
                : reversals.standingReturn(entity, id, from, entries);
    }

    /** The console holds no upload: its evidence is the owner's own sign-in, recorded as the evidence address. */
    private static void requireEvidenceAttachment(WriteContext ctx, Evidence evidence, LifecycleState from,
            LifecycleState to, boolean reviewReturn) {
        if (ctx.session().console()) {
            return;
        }
        if (reviewReturn || from.verification() || to.verification() || evidence.uri() != null || evidence.sha256() != null) {
            AttachmentLinks.requireId(evidence.attachmentId());
        }
    }

    private static TransitionResult result(WriteContext ctx, HistoryEntity entity, String id, String from,
            String to, long version, long historyId, boolean reviewReturn, boolean reversal) {
        return new TransitionResult(WriteStatus.COMMITTED, entity.token(), id, from, to, version, historyId,
                ctx.author().value(), ctx.login(), reviewReturn ? Boolean.TRUE : null, reversal ? Boolean.TRUE : null);
    }
}
