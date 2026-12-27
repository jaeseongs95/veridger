// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.veridger.application.attachment.AttachmentLinks;
import org.veridger.application.gate.Resolution;
import org.veridger.application.gate.Target;
import org.veridger.application.history.ChangeSet;
import org.veridger.application.history.HistoryWriter;
import org.veridger.application.history.Snapshot;
import org.veridger.application.history.SpecHistory;
import org.veridger.application.history.TaskHistory;
import org.veridger.application.write.WriteResult.TransitionResult;
import org.veridger.database.repository.HistoryRepository;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.TrustException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.model.Issue;
import org.veridger.domain.model.ReceiptOperation;
import org.veridger.domain.model.Spec;
import org.veridger.domain.model.Task;
import org.veridger.domain.rule.Channel;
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
import org.veridger.domain.value.CanonicalPayload;
import org.veridger.domain.value.EntityId;
import org.veridger.domain.value.Evidence;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.SessionKey;
import org.veridger.domain.value.SpecId;
import org.veridger.domain.value.TaskId;
import org.veridger.domain.value.TextRule;
import org.veridger.domain.value.Tokens;
import org.veridger.domain.value.VisibleText;
import org.springframework.stereotype.Component;

/**
 * Transitions an issue, specification, or task with one {@code TRANSITION} history row.
 * Entering or leaving the verification state ({@code VERIFIED}) requires {@code Scope.VERIFY}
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

    /** The key of the change that a return carries: the test cases that the reviewer asks back. */
    static final String CASES_TO_RETURN = "cases_to_return";

    /** The three waiver reasons of a call, each null when not given. */
    private record Waivers(@Nullable String verification, @Nullable String tests, @Nullable String rules) {
    }

    private static final HistoryEntity[] STATEFUL = {
        HistoryEntity.ISSUE, HistoryEntity.SPEC, HistoryEntity.TASK
    };

    /**
     * What the independence of the work is judged for at the console: a session key that no author has (the owner at
     * the console is the exception of the rule, so it is no participant of the work and never the one who reported it).
     */
    private static final SessionKey CONSOLE_ACTOR = new SessionKey("console:owner");

    private final HistoryRepository historyRows;
    private final AttachmentLinks attachments;
    private final ReviewReversals reversals;
    private final WorkParticipants participants;
    private final VerificationGate verificationGate;
    private final TestGate testGate;
    private final WorkRuleCheckGate workRuleCheckGate;
    private final CaseDemands demands;
    private final ItemChecks itemChecks;
    private final CoverageGate coverageGate;

    TransitionOperation(WriteTools tools, HistoryRepository historyRows, AttachmentLinks attachments, ReviewReversals reversals,
            WorkParticipants participants, VerificationGate verificationGate, TestGate testGate,
            WorkRuleCheckGate workRuleCheckGate, CaseDemands demands, ItemChecks itemChecks, CoverageGate coverageGate) {
        super(tools, ReceiptOperation.TRANSITION, TransitionResult.class);
        this.historyRows = historyRows;
        this.attachments = attachments;
        this.reversals = reversals;
        this.participants = participants;
        this.verificationGate = verificationGate;
        this.testGate = testGate;
        this.workRuleCheckGate = workRuleCheckGate;
        this.demands = demands;
        this.itemChecks = itemChecks;
        this.coverageGate = coverageGate;
    }

    @Override
    protected Resolution resolve(TransitionCommand c) {
        return resolve(c, Channel.AUTHOR);
    }

    @Override
    protected Resolution resolve(TransitionCommand c, Channel channel) {
        return switch (Tokens.parse("entity", c.entity(), STATEFUL)) {
            case ISSUE -> {
                IssueId id = IssueId.of(c.id());
                IssueStatus to = Tokens.parse("to", c.to(), IssueStatus.values());
                Resolution issue = rows().findIssue(id).map(row -> target(HistoryEntity.ISSUE, id.value(), row.projectId(),
                        row.status(), to, channel)).orElseGet(() -> missing(HistoryEntity.ISSUE, id.value()));
                yield mergeTarget(to, c).map(target -> issue.and(rows().issueTarget(target, Scope.ISSUE_UPDATE))).orElse(issue);
            }
            case SPEC -> {
                SpecId id = SpecId.of(c.id());
                SpecStatus to = Tokens.parse("to", c.to(), SpecStatus.values());
                yield rows().findSpec(id).map(row -> target(HistoryEntity.SPEC, id.value(), row.projectId(), row.status(), to,
                        channel)).orElseGet(() -> missing(HistoryEntity.SPEC, id.value()));
            }
            case TASK -> {
                TaskId id = TaskId.of(c.id());
                TaskState to = Tokens.parse("to", c.to(), TaskState.values());
                yield rows().findTask(id).map(row -> target(HistoryEntity.TASK, id.value(), row.projectId(), row.state(), to,
                        channel)).orElseGet(() -> missing(HistoryEntity.TASK, id.value()));
            }
            case DELIVERABLE, ISSUE_TASK, ISSUE_SPEC, SPEC_TASK, ISSUE_RELATION, CRITERION, CRITERION_LINK, ISSUE_CASE, MILESTONE,
                    ADR, ADR_LINK,
                    VERIFICATION, TEST_CASE, TEST_PLAN, TEST_RUN, TEST_SCOPE, TEST_TAG,
                    RULE, RULE_PROPOSAL, RULE_ACK, ISSUE_RULE_LINK, PURPOSE ->
                throw new IllegalStateException("STATEFUL has no such entity");
        };
    }

    private static Resolution missing(HistoryEntity entity, String id) {
        return Resolution.failed(Rows.notFound(entity.token(), id));
    }

    private Resolution target(HistoryEntity entity, String id, ProjectId project, LifecycleState from, LifecycleState to,
            Channel channel) {
        return Resolution.found(project, entity.token(), id, authorizationTargets(entity, project, from, to, channel,
                isReversal(channel, entity, id, from, to)).stream().map(Target::scope).toArray(Scope[]::new));
    }

    /** The issue that a merge names; none for any other move, whose rules refuse the field. */
    private static Optional<IssueId> mergeTarget(LifecycleState to, TransitionCommand c) {
        return Optional.ofNullable(c.mergedInto())
                .filter(text -> to == IssueStatus.MERGED && !VisibleText.isBlank("merged_into", text)).map(IssueId::of);
    }

    private List<Target> withMergeTarget(List<Target> own, LifecycleState to, TransitionCommand c) {
        List<Target> targets = new ArrayList<>(own);
        mergeTarget(to, c).flatMap(rows()::findIssue)
                .ifPresent(issue -> targets.add(new Target(issue.projectId(), Scope.ISSUE_UPDATE)));
        return targets;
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
        IssueId mergedInto = VisibleText.isBlank("merged_into", c.mergedInto()) ? null
                : IssueId.of(c.mergedInto());
        List<String> asked = CaseDemands.named(CASES_TO_RETURN, c.casesToReturn());
        List<String> items = ItemChecks.named(c.itemsToReturn());
        CanonicalPayload.Fields payload = CanonicalPayload.Fields.empty().text("entity", entity.token())
                .text("id", c.id()).text("v", Long.toString(c.expectedVersion())).text("to", c.to())
                .text("evidence_uri", evidence.uri())
                .text("evidence_sha256", evidence.sha256() == null ? null : evidence.sha256().hex())
                .text("merged_into", mergedInto == null ? null : mergedInto.value())
                .text("attachment_id", c.attachmentId())
                .text("verification_waived_reason", waiver.verification())
                .text("tests_waived_reason", waiver.tests())
                .text("rules_waived_reason", waiver.rules())
                .text(CASES_TO_RETURN, asked == null ? null : String.join(",", asked))
                .text(ItemChecks.ITEMS_TO_RETURN, items == null ? null : String.join(",", items));
        long version = c.expectedVersion();
        String attachment = c.attachmentId();
        return new Prepared<>(payload, ctx -> {
            attachments.requireOwnedBy(attachment, ctx.author());
            return switch (entity) {
                case ISSUE -> {
                    requireNoItems(items);
                    yield issue(ctx, IssueId.of(id), version,
                            Tokens.parse("to", c.to(), IssueStatus.values()), evidence, mergedInto, attachment, waiver, asked);
                }
                case SPEC -> {
                    requireNoneAsked(asked);
                    yield spec(ctx, SpecId.of(id), version,
                            Tokens.parse("to", c.to(), SpecStatus.values()), evidence, attachment, waiver, items);
                }
                case TASK -> task(ctx, TaskId.of(id), version,
                        Tokens.parse("to", c.to(), TaskState.values()), evidence, attachment, waiver, asked, items);
                case DELIVERABLE, ISSUE_TASK, ISSUE_SPEC, SPEC_TASK, ISSUE_RELATION, CRITERION, CRITERION_LINK, ISSUE_CASE,
                        MILESTONE, ADR, ADR_LINK, VERIFICATION, TEST_CASE, TEST_PLAN, TEST_RUN, TEST_SCOPE, TEST_TAG,
                        RULE, RULE_PROPOSAL, RULE_ACK, ISSUE_RULE_LINK, PURPOSE ->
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
        authorizeAgent(ctx, requireChannel(ctx, entity, project, from, to, reversal));
    }

    /** The owner at the admin console holds no grants: the console is the owner's own door, not an agent session. */
    private void authorizeAgent(WriteContext ctx, List<Target> targets) {
        if (!ctx.session().console()) {
            authorize(ctx, targets);
        }
    }

    /** The session the independence of the work is judged for: nobody is the owner at the console (the exception). */
    private static SessionKey actorOf(WriteContext ctx) {
        return ctx.session().console() ? CONSOLE_ACTOR : ctx.author().sessionKey();
    }

    private TransitionResult issue(WriteContext ctx, IssueId id, long expected, IssueStatus to, Evidence evidence,
            @Nullable IssueId mergedInto, @Nullable String attachment, Waivers waiver, @Nullable List<String> asked) {
        Instant now = now();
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
                sourceReady = rows().guardMergeSource(id);
                targetReady = rows().guardMergeTarget(mergedInto);
            } else {
                targetReady = rows().guardMergeTarget(mergedInto);
                sourceReady = rows().guardMergeSource(id);
            }
            locked = sourceReady && targetReady;
        } else if (to == IssueStatus.VERIFIED || (reviewer && to == IssueStatus.OPEN)) {
            verifyReady = rows().guardVerifyCandidate(id);
            locked = verifyReady;
        }
        if (!locked && reviewer && (to == IssueStatus.VERIFIED || to == IssueStatus.RESOLVED)
                && rows().guardReturnedCandidate(id)) {
            // a reviewer undoing its return: the issue is OPEN and is pinned as the verification pins a RESOLVED one
            verifyReady = true;
            locked = true;
        }
        if (to == IssueStatus.RESOLVED && !locked && !ctx.isBatched()) {
            // a completion is decided on the verification records of the issue, which their writers write holding its row; held
            // here, the grants are locked before the summaries of the milestones that the test gate reads
            locked = rows().pinIssue(id);
        }
        Issue row = rows().issueForWrite(id, expected);
        boolean reviewReturn = isReviewReturn(ctx.session().channel(), row.status(), to);
        Optional<String> reported = reportedBy(ctx, HistoryEntity.ISSUE, id.value(), row.status(), to, null);
        boolean reversal = reported.isPresent();
        boolean reviewScoped = reviewReturn || reversal;
        requireReturn(reviewReturn, asked);
        List<Target> authTargets = new ArrayList<>(requireChannel(ctx, HistoryEntity.ISSUE, row.projectId(),
                row.status(), to, reversal));
        MergeTarget target = null;
        if (to == IssueStatus.MERGED && mergedInto != null) {
            Issue targetRow = rows().issue(mergedInto);
            authTargets.add(new Target(targetRow.projectId(), HistoryEntity.ISSUE.updateScope()));
            target = new MergeTarget(targetRow.id(), targetRow.status());
        }
        if (locked) {
            authorizeAgent(ctx, authTargets);
        } else if (!ctx.session().console()) {
            authTargets.forEach(t -> gate().requireLive(ctx.author(), t));
        }
        List<SessionKey> contributors = reviewScoped || (sourceReady && targetReady && verifyReady)
                ? participants.deliverableContributors(DeliverableTarget.ISSUE, id.value())
                : List.of();
        DeliverableHistory delivHistory = new DeliverableHistory(contributors,
                reviewScoped || (verifyReady && to == IssueStatus.VERIFIED) ? participants.ofIssueWork(row) : List.of());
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
                : testGate.waiverOf(ctx, HistoryEntity.ISSUE, id.value(), row.projectId(), to, waiver.tests());
        CoverageGate.Waived coverageWaived = !reversal && to == IssueStatus.RESOLVED
                ? coverageGate.waiverOf(ctx, HistoryEntity.ISSUE, id.value(), row.projectId(), waiver.tests()) : null;
        requireDropped(HistoryEntity.ISSUE, id.value(), row.projectId(), asked);
        List<String> lifted = liftedBy(reversal, HistoryEntity.ISSUE, id.value());
        Issue saved = rows().saveIssue(row.transitioned(to, mergedTo, now));
        if (!locked) {
            authorizeAgent(ctx, authTargets);
        }
        WorkRuleCheckGate.WaiverPlan rulesWaived = reversal ? null
                : workRuleCheckGate.waiverOf(ctx, HistoryEntity.ISSUE, id.value(), row.projectId(), to, waiver.rules());
        ChangeSet changes = mergedTo != null
                ? ChangeSet.empty().with("merged_into", null, mergedTo.value()) : ChangeSet.empty();
        if (waived.isPresent()) {
            changes = changes.with(VERIFICATION_WAIVED, null, waived.orElseThrow());
        }
        if (testsWaived != null || coverageWaived != null) {
            changes = changes.with(TESTS_WAIVED, null, waiver.tests());
        }
        if (rulesWaived != null) {
            changes = changes.with(RULES_WAIVED, null, rulesWaived.reason());
        }
        changes = withCases(changes, asked, lifted);
        long historyId = append(ctx, HistoryWriter.Entry.of(HistoryEntity.ISSUE, id.value(),
                HistoryOp.TRANSITION, changes).withStates(row.status().name(), to.name()).withEvidence(evidence)
                .withBefore(Snapshot.IssueRow.of(row)).withAttachment(attachment)
                .withProject(row.projectId().value()));
        recordCases(HistoryEntity.ISSUE, id.value(), row.projectId(), asked, lifted, historyId);
        waived.ifPresent(reason -> verificationGate.recordWaiver(ctx, historyId, HistoryEntity.ISSUE, id.value(),
                row.projectId(), to.name(), reason));
        if (testsWaived != null) {
            testGate.recordWaiver(ctx, historyId, HistoryEntity.ISSUE, id.value(), row.projectId(), to.name(),
                    Objects.requireNonNull(waiver.tests()), testsWaived);
        } else if (coverageWaived != null) {
            coverageGate.recordWaiver(ctx, historyId, HistoryEntity.ISSUE, id.value(), row.projectId(), to.name(),
                    Objects.requireNonNull(waiver.tests()), coverageWaived);
        }
        if (rulesWaived != null) {
            workRuleCheckGate.recordWaiver(ctx, historyId, HistoryEntity.ISSUE, id.value(), row.projectId(), to.name(),
                    rulesWaived);
        }
        return result(ctx, HistoryEntity.ISSUE, id.value(), row.status().name(), to.name(), saved.version(),
                historyId, reviewReturn, reversal);
    }

    private TransitionResult spec(WriteContext ctx, SpecId id, long expected, SpecStatus to, Evidence evidence,
            @Nullable String attachment, Waivers waiver, @Nullable List<String> items) {
        Instant now = now();
        ProjectId pinnedProject = ctx.pinSpec(rows(), id);
        Spec row = rows().spec(id);
        List<HistoryEntry> entries = historyRows.findByEntityAndEntityIdOrderById(HistoryEntity.SPEC, id.value());
        Optional<String> reported = reportedBy(ctx, HistoryEntity.SPEC, id.value(), row.status(), to, entries);
        boolean reversal = reported.isPresent();
        recheck(ctx, HistoryEntity.SPEC, pinnedProject, row.status(), to, reversal);
        Rows.requireVersion(HistoryEntity.SPEC.token(), id.value(), expected, row.version());
        SpecReports reports = new SpecHistory(reversals.workRows(HistoryEntity.SPEC, id.value(), entries)).reports();
        List<SessionKey> contributors = participants.ofSpec(row, entries);
        SessionKey actor = actorOf(ctx);
        boolean reviewReturn = isReviewReturn(ctx.session().channel(), row.status(), to);
        requireItemsWithReturn(reviewReturn, items);
        requireIndependentReturn(reviewReturn || reversal, to, evidence,
                contributors.contains(actor) || reports.completedBy(actor));
        SpecStatus rulesFrom = to == SpecStatus.VERIFIED && reversal ? SpecStatus.valueOf(reported.orElseThrow())
                : row.status();
        rulesFrom.requireTransitionTo(to, evidence, actor, contributors, reports);
        requireEvidenceAttachment(ctx, evidence, row.status(), to, reviewReturn || reversal);
        CoverageGate.Waived coverageWaived = null;
        if (!reversal && to == SpecStatus.COMPLETED) {
            itemChecks.requireReturned(ctx, HistoryEntity.SPEC, id.value(), pinnedProject.value(), row.acceptanceCriteria(),
                    waiver.tests());
            coverageWaived = coverageGate.waiverOf(ctx, HistoryEntity.SPEC, id.value(), pinnedProject, waiver.tests());
        }
        List<String> liftedItems = reversal ? liftedItems(HistoryEntity.SPEC, id.value()) : List.of();
        Spec saved = rows().saveSpec(row.transitioned(to, now));
        ChangeSet specChanges = coverageWaived == null ? ChangeSet.empty()
                : ChangeSet.empty().with(TESTS_WAIVED, null, waiver.tests());
        long historyId = append(ctx, HistoryWriter.Entry.of(HistoryEntity.SPEC, id.value(),
                HistoryOp.TRANSITION, withItems(specChanges, items, liftedItems))
                .withStates(row.status().name(), to.name())
                .withEvidence(evidence).withBefore(Snapshot.SpecRow.of(row)).withAttachment(attachment)
                .withProject(row.projectId().value()));
        if (items != null) {
            itemChecks.demand(HistoryEntity.SPEC, id.value(), pinnedProject.value(), items, historyId);
        }
        if (coverageWaived != null) {
            coverageGate.recordWaiver(ctx, historyId, HistoryEntity.SPEC, id.value(), pinnedProject, to.name(),
                    Objects.requireNonNull(waiver.tests()), coverageWaived);
        }
        return result(ctx, HistoryEntity.SPEC, id.value(), row.status().name(), to.name(), saved.version(), historyId,
                reviewReturn, reversal);
    }

    private TransitionResult task(WriteContext ctx, TaskId id, long expected, TaskState to, Evidence evidence,
            @Nullable String attachment, Waivers waiver, @Nullable List<String> asked, @Nullable List<String> items) {
        Instant now = now();
        ProjectId pinnedProject = ctx.pinTask(rows(), id);
        Task row = rows().task(id);
        List<HistoryEntry> entries = historyRows.findByEntityAndEntityIdOrderById(HistoryEntity.TASK, id.value());
        Optional<String> reported = reportedBy(ctx, HistoryEntity.TASK, id.value(), row.state(), to, entries);
        boolean reversal = reported.isPresent();
        recheck(ctx, HistoryEntity.TASK, pinnedProject, row.state(), to, reversal);
        Rows.requireVersion(HistoryEntity.TASK.token(), id.value(), expected, row.version());
        TaskReports reports = new TaskHistory(reversals.workRows(HistoryEntity.TASK, id.value(), entries)).reports();
        List<SessionKey> registrants = participants.ofTask(row, entries);
        SessionKey actor = actorOf(ctx);
        boolean reviewReturn = isReviewReturn(ctx.session().channel(), row.state(), to);
        requireReturn(reviewReturn, asked);
        requireItemsWithReturn(reviewReturn, items);
        requireIndependentReturn(reviewReturn || reversal, to, evidence,
                registrants.contains(actor) || reports.reportedBy(actor));
        TaskState rulesFrom = to == TaskState.VERIFIED && reversal ? TaskState.valueOf(reported.orElseThrow()) : row.state();
        rulesFrom.requireTransitionTo(to, evidence, actor, registrants, reports);
        requireEvidenceAttachment(ctx, evidence, row.state(), to, reviewReturn || reversal);
        Optional<String> waived = reversal ? Optional.empty()
                : verificationGate.requireForCompletion(ctx, HistoryEntity.TASK, id.value(), pinnedProject, to,
                        waiver.verification());
        TestGate.Status testsWaived = reversal ? null
                : testGate.waiverOf(ctx, HistoryEntity.TASK, id.value(), pinnedProject, to, waiver.tests());
        WorkRuleCheckGate.WaiverPlan rulesWaived = reversal ? null
                : workRuleCheckGate.waiverOf(ctx, HistoryEntity.TASK, id.value(), pinnedProject, to, waiver.rules());
        requireDropped(HistoryEntity.TASK, id.value(), pinnedProject, asked);
        CoverageGate.Waived coverageWaived = null;
        if (!reversal && to == TaskState.COMPLETED) {
            itemChecks.requireReturned(ctx, HistoryEntity.TASK, id.value(), pinnedProject.value(), row.successCondition(),
                    waiver.tests());
            coverageWaived = coverageGate.waiverOf(ctx, HistoryEntity.TASK, id.value(), pinnedProject, waiver.tests());
        }
        List<String> lifted = liftedBy(reversal, HistoryEntity.TASK, id.value());
        List<String> liftedItems = reversal ? liftedItems(HistoryEntity.TASK, id.value()) : List.of();
        Task saved = rows().saveTask(row.transitioned(to, now));
        ChangeSet changes = waived.map(reason -> ChangeSet.empty().with(VERIFICATION_WAIVED, null, reason))
                .orElse(ChangeSet.empty());
        if (testsWaived != null || coverageWaived != null) {
            changes = changes.with(TESTS_WAIVED, null, waiver.tests());
        }
        if (rulesWaived != null) {
            changes = changes.with(RULES_WAIVED, null, rulesWaived.reason());
        }
        changes = withItems(withCases(changes, asked, lifted), items, liftedItems);
        long historyId = append(ctx, HistoryWriter.Entry.of(HistoryEntity.TASK, id.value(),
                HistoryOp.TRANSITION, changes).withStates(row.state().name(), to.name())
                .withEvidence(evidence).withBefore(Snapshot.TaskRow.of(row)).withAttachment(attachment)
                .withProject(row.projectId().value()));
        recordCases(HistoryEntity.TASK, id.value(), pinnedProject, asked, lifted, historyId);
        if (items != null) {
            itemChecks.demand(HistoryEntity.TASK, id.value(), pinnedProject.value(), items, historyId);
        }
        waived.ifPresent(reason -> verificationGate.recordWaiver(ctx, historyId, HistoryEntity.TASK, id.value(),
                pinnedProject, to.name(), reason));
        if (testsWaived != null) {
            testGate.recordWaiver(ctx, historyId, HistoryEntity.TASK, id.value(), pinnedProject, to.name(),
                    Objects.requireNonNull(waiver.tests()), testsWaived);
        } else if (coverageWaived != null) {
            coverageGate.recordWaiver(ctx, historyId, HistoryEntity.TASK, id.value(), pinnedProject, to.name(),
                    Objects.requireNonNull(waiver.tests()), coverageWaived);
        }
        if (rulesWaived != null) {
            workRuleCheckGate.recordWaiver(ctx, historyId, HistoryEntity.TASK, id.value(), pinnedProject, to.name(),
                    rulesWaived);
        }
        return result(ctx, HistoryEntity.TASK, id.value(), row.state().name(), to.name(), saved.version(),
                historyId, reviewReturn, reversal);
    }

    /** Test cases are asked back only of an issue or a task: a specification has no test scope. */
    private static void requireNoneAsked(@Nullable List<String> asked) {
        if (asked != null) {
            throw ValidationException.invalid(CASES_TO_RETURN, ValidationReason.EXISTS_ONLY_FOR,
                    HistoryEntity.ISSUE.token() + ", " + HistoryEntity.TASK.token());
        }
    }

    /** Items are asked back only of a specification or a task: an issue has no items. */
    private static void requireNoItems(@Nullable List<String> items) {
        if (items != null) {
            throw ValidationException.invalid(ItemChecks.ITEMS_TO_RETURN, ValidationReason.EXISTS_ONLY_FOR,
                    HistoryEntity.SPEC.token() + ", " + HistoryEntity.TASK.token());
        }
    }

    /** Items are asked back only with the return of reported work by a reviewer. */
    private static void requireItemsWithReturn(boolean reviewReturn, @Nullable List<String> items) {
        if (items != null && !reviewReturn) {
            throw ValidationException.invalid(ItemChecks.ITEMS_TO_RETURN, ValidationReason.ONLY_WITH_A_RETURN);
        }
    }

    /** The items that the return which this move undoes had asked back, which are asked for no more. */
    private List<String> liftedItems(HistoryEntity entity, String id) {
        return reversals.lastReturn(entity, id).map(row -> itemChecks.lift(entity, id, Objects.requireNonNull(row.id())))
                .orElse(List.of());
    }

    private static ChangeSet withItems(ChangeSet changes, @Nullable List<String> asked, List<String> lifted) {
        if (asked != null) {
            return changes.with(ItemChecks.ITEMS_TO_RETURN, null, String.join(", ", asked));
        }
        return lifted.isEmpty() ? changes : changes.with(ItemChecks.ITEMS_TO_RETURN, String.join(", ", lifted), null);
    }

    /** Test cases are asked back only with the return of reported work by a reviewer. */
    private static void requireReturn(boolean reviewReturn, @Nullable List<String> asked) {
        if (asked != null && !reviewReturn) {
            throw ValidationException.invalid(CASES_TO_RETURN, ValidationReason.ONLY_WITH_A_RETURN);
        }
    }

    private void requireDropped(HistoryEntity entity, String id, ProjectId project, @Nullable List<String> asked) {
        if (asked != null) {
            demands.requireDropped(CaseDemands.owner(entity, id), project.value(), asked);
        }
    }

    /** The cases that the return which this move undoes had asked back; none for any other move. */
    private List<String> liftedBy(boolean reversal, HistoryEntity entity, String id) {
        return reversal ? reversals.lastReturn(entity, id).map(row -> demands.ofReturn(CaseDemands.owner(entity, id),
                Objects.requireNonNull(row.id()), null)).orElse(List.of()) : List.of();
    }

    private static ChangeSet withCases(ChangeSet changes, @Nullable List<String> asked, List<String> lifted) {
        if (asked != null) {
            return changes.with(CASES_TO_RETURN, null, String.join(", ", asked));
        }
        return lifted.isEmpty() ? changes : changes.with(CASES_TO_RETURN, String.join(", ", lifted), null);
    }

    /** Keeps what a return asked back, or forgets what the undone return had: a reviewer's move is never part of a batch. */
    private void recordCases(HistoryEntity entity, String id, ProjectId project, @Nullable List<String> asked,
            List<String> lifted, long historyId) {
        if (asked != null) {
            demands.demand(CaseDemands.owner(entity, id), project.value(), asked, historyId);
        } else if (!lifted.isEmpty()) {
            demands.withdraw(CaseDemands.owner(entity, id), lifted);
        }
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
