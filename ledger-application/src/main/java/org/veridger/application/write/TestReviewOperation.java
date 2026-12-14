// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import org.veridger.application.gate.Lookup;
import org.veridger.application.gate.Target;
import org.veridger.application.gate.WriteGate;
import org.veridger.application.history.ChangeSet;
import org.veridger.application.history.HistoryWriter;
import org.veridger.application.receipt.ReceiptService;
import org.veridger.application.tests.TestStandings;
import org.veridger.application.write.WriteResult.TransitionResult;
import org.veridger.database.repository.TestPlanRepository;
import org.veridger.database.repository.TestWaiverRepository;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.TrustException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.ReceiptOperation;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.rule.TestPlanState;
import org.veridger.domain.rule.TestWaiverState;
import org.veridger.domain.value.CanonicalPayload;
import org.veridger.domain.value.Evidence;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.TestPlanRevId;
import org.springframework.stereotype.Component;

/**
 * The decisions of a reviewer on test cases, through {@code ledger_review}: a held revision of a plan is published (it becomes
 * the head, the scopes are counted again and the waivers of the cases that left it end) or abandoned, and a requested waiver
 * of a case is approved (the case counts as met while it stays in the plan) or rejected. The session that made the revision
 * or asked for the waiver cannot decide it. A held revision is published only while the head it was made from is still the
 * head; {@code expected_version} is the version of the head of the plan for a revision and of the waiver for a waiver.
 *
 * <p>Locks: the row of the project, then the grant {@code test_review} of the project. One history row records the decision:
 * entity {@code test_plan} on the revision, or {@code test_case} on the case of the waiver.
 */
@Component
public class TestReviewOperation extends WriteOperation<TransitionCommand, TransitionResult> {

    /** The entity of a held revision of a plan as {@code ledger_review} names it. */
    public static final String PLAN = "test_plan";
    /** The entity of a waiver of a case as {@code ledger_review} names it. */
    public static final String WAIVER = "test_waiver";
    /** The most characters of the reason of a decision. */
    public static final int MAX_REASON = 1000;

    private final WriteGate gate;
    private final Rows rows;
    private final TestMilestones milestones;
    private final TestPlanRepository plans;
    private final TestWaiverRepository waivers;
    private final TestScopes scopes;
    private final TestStandings standings;
    private final HistoryWriter history;
    private final Clock clock;

    public TestReviewOperation(WriteGate gate, ReceiptService receipts, Rows rows, TestMilestones milestones,
            TestPlanRepository plans, TestWaiverRepository waivers, TestScopes scopes, TestStandings standings,
            HistoryWriter history, Clock clock) {
        super(gate, receipts, ReceiptOperation.TRANSITION, TransitionResult.class);
        this.gate = gate;
        this.rows = rows;
        this.milestones = milestones;
        this.plans = plans;
        this.waivers = waivers;
        this.scopes = scopes;
        this.standings = standings;
        this.history = history;
        this.clock = clock;
    }

    /** Whether {@code entity} names a decision of this operation rather than of a record of the ledger. */
    public static boolean handles(String entity) {
        if (entity == null) {
            return false;
        }
        String token = entity.strip().toLowerCase(Locale.ROOT);
        return PLAN.equals(token) || WAIVER.equals(token);
    }

    /** The decision as read. */
    record Decision(boolean plan, String id, String to, long expectedVersion, String reason, String evidenceUri) {
    }

    @Override
    protected Lookup resolve(TransitionCommand c) {
        Decision d = decision(c);
        return Lookup.afterActor(() -> List.of(new Target(project(d), Scope.TEST_REVIEW)));
    }

    @Override
    protected Prepared<TransitionResult> prepare(TransitionCommand c) {
        Decision d = decision(c);
        CanonicalPayload.Fields payload = CanonicalPayload.Fields.empty().text("entity", d.plan() ? PLAN : WAIVER)
                .text("id", d.id()).text("expected_version", Long.toString(d.expectedVersion())).text("to", d.to())
                .text("reason", d.reason());
        return new Prepared<>(payload, ctx -> d.plan() ? plan(ctx, d) : waiver(ctx, d));
    }

    private ProjectId project(Decision d) {
        String project = d.plan()
                ? plans.revision(d.id()).orElseThrow(() -> Rows.notFound(PLAN, d.id())).projectId()
                : waivers.find(d.id()).orElseThrow(() -> Rows.notFound(WAIVER, d.id())).projectId();
        return ProjectId.of(project);
    }

    private TransitionResult plan(WriteContext ctx, Decision d) {
        if (!ctx.session().channel().mayVerify()) {
            throw new TrustException(TrustCode.VERIFY_NEEDS_REVIEWER_LOGIN, List.of());
        }
        ProjectId project = project(d);
        ctx.pinProject(rows, project);
        if (!ctx.session().console()) {
            ctx.authorize(gate, List.of(new Target(project, Scope.TEST_REVIEW)));
        }
        milestones.requireEnabled(project.value());
        TestPlanRepository.Revision rev = plans.revision(d.id()).orElseThrow(() -> Rows.notFound(PLAN, d.id()));
        TestPlanState to = Objects.equals(TestPlanState.PUBLISHED.name(), d.to()) ? TestPlanState.PUBLISHED
                : Objects.equals(TestPlanState.ABANDONED.name(), d.to()) ? TestPlanState.ABANDONED : null;
        if (to == null) {
            throw new TransitionException(TransitionCode.TRANSITION_INVALID, List.of(TestPlanState.HELD.name(), d.to()));
        }
        TestPlanRepository.Head head = plans.headOrCreate(project.value(), rev.milestoneId());
        if (rev.state() != TestPlanState.HELD || plans.decision(rev.id()).isPresent()) {
            throw ValidationException.invalid("id", ValidationReason.TEST_PLAN_NOT_HELD,
                    Objects.toString(head.headRevId(), "-"));
        }
        if (head.version() != d.expectedVersion()) {
            throw Rows.versionConflict(PLAN, rev.id(), d.expectedVersion(), head.version());
        }
        if (!ctx.session().console() && Objects.equals(rev.createdBy(), ctx.author().value())) {
            throw new TransitionException(TransitionCode.SAME_SESSION, List.of());
        }
        if (to == TestPlanState.PUBLISHED) {
            milestones.activeMilestone(project.value(), rev.milestoneId(), null);
            if (!Objects.equals(rev.parentRevId(), head.headRevId())) {
                throw ValidationException.invalid("id", ValidationReason.TEST_PLAN_STALE,
                        Objects.toString(head.headRevId(), "-"));
            }
        }
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        plans.insertDecision(new TestPlanRepository.Decision(rev.id(), to, d.reason(), ctx.author().value(), now));
        TestPlanRepository.Head after = head;
        int ended = 0;
        if (to == TestPlanState.PUBLISHED) {
            after = plans.moveHead(head, rev.id());
            ended = scopes.followHead(project.value(), rev.milestoneId(), rev.id(), ctx.author().value(), now);
            standings.refreshSummary(project.value(), rev.milestoneId());
        }
        ChangeSet changes = ChangeSet.empty()
                .with("state", TestPlanState.HELD.name(), to.name())
                .with("head", head.headRevId(), after.headRevId())
                .withIfChanged("waivers_ended", null, ended == 0 ? null : Integer.toString(ended))
                .with("reason", null, d.reason());
        HistoryWriter.Entry entry = HistoryWriter.Entry.of(HistoryEntity.TEST_PLAN, rev.id(), HistoryOp.TRANSITION, changes)
                .withStates(TestPlanState.HELD.name(), to.name()).withOwner(rev.id()).withProject(project.value());
        if (ctx.session().console() && d.evidenceUri() != null) {
            entry = entry.withEvidence(Evidence.of(d.evidenceUri(), null, null));
        }
        long historyId = ctx.appendHistory(history, entry);
        return new TransitionResult(WriteStatus.COMMITTED, PLAN, rev.id(), TestPlanState.HELD.name(), to.name(),
                after.version(), historyId, ctx.author().value(), ctx.login(), null, null);
    }

    private TransitionResult waiver(WriteContext ctx, Decision d) {
        if (!ctx.session().channel().mayVerify()) {
            throw new TrustException(TrustCode.VERIFY_NEEDS_REVIEWER_LOGIN, List.of());
        }
        ProjectId project = project(d);
        ctx.pinProject(rows, project);
        if (!ctx.session().console()) {
            ctx.authorize(gate, List.of(new Target(project, Scope.TEST_REVIEW)));
        }
        milestones.requireEnabled(project.value());
        TestWaiverRepository.Waiver w = waivers.find(d.id()).orElseThrow(() -> Rows.notFound(WAIVER, d.id()));
        TestWaiverState to = Objects.equals(TestWaiverState.APPROVED.name(), d.to()) ? TestWaiverState.APPROVED
                : Objects.equals(TestWaiverState.REJECTED.name(), d.to()) ? TestWaiverState.REJECTED : null;
        if (to == null) {
            throw new TransitionException(TransitionCode.TRANSITION_INVALID, List.of(w.state().name(), d.to()));
        }
        if (w.state() != TestWaiverState.REQUESTED) {
            throw ValidationException.invalid("id", ValidationReason.TEST_WAIVER_NOT_REQUESTED, w.state().name());
        }
        if (w.version() != d.expectedVersion()) {
            throw Rows.versionConflict(WAIVER, w.id(), d.expectedVersion(), w.version());
        }
        if (!ctx.session().console() && Objects.equals(w.requestedBy(), ctx.author().value())) {
            throw new TransitionException(TransitionCode.SAME_SESSION, List.of());
        }
        if (to == TestWaiverState.APPROVED) {
            // a waiver holds for the revision it was asked on: one asked on an earlier head is not approved for this one
            String headRevId = plans.head(project.value(), w.milestoneId()).map(TestPlanRepository.Head::headRevId)
                    .orElse("");
            if (!Objects.equals(w.planRevId(), headRevId)) {
                throw ValidationException.invalid("id", ValidationReason.TEST_WAIVER_STALE, headRevId.isEmpty() ? "-" : headRevId);
            }
        }
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        if (!waivers.decide(w.id(), w.version(), to, ctx.author().value(), now, d.reason())) {
            long current = waivers.find(w.id()).map(TestWaiverRepository.Waiver::version).orElse(-1L);
            throw Rows.versionConflict(WAIVER, w.id(), d.expectedVersion(), current);
        }
        standings.refreshSummary(project.value(), w.milestoneId());
        ChangeSet changes = ChangeSet.empty()
                .with("waiver", null, w.id())
                .with("waiver_state", TestWaiverState.REQUESTED.name(), to.name())
                .with("reason", null, d.reason());
        HistoryWriter.Entry entry = HistoryWriter.Entry.of(HistoryEntity.TEST_CASE, w.caseId(), HistoryOp.TRANSITION,
                changes).withStates(TestWaiverState.REQUESTED.name(), to.name()).withOwner(w.id())
                .withProject(project.value());
        if (ctx.session().console() && d.evidenceUri() != null) {
            entry = entry.withEvidence(Evidence.of(d.evidenceUri(), null, null));
        }
        long historyId = ctx.appendHistory(history, entry);
        return new TransitionResult(WriteStatus.COMMITTED, WAIVER, w.id(), TestWaiverState.REQUESTED.name(), to.name(),
                w.version() + 1, historyId, ctx.author().value(), ctx.login(), null, null);
    }

    private static Decision decision(TransitionCommand c) {
        String entity = c.entity() == null ? "" : c.entity().strip().toLowerCase(Locale.ROOT);
        boolean plan = PLAN.equals(entity);
        if (!plan && !WAIVER.equals(entity)) {
            throw ValidationException.invalid("entity", ValidationReason.UNKNOWN_VALUE, entity);
        }
        if (c.id() == null || c.id().isBlank()) {
            throw ValidationException.invalid("id", ValidationReason.REQUIRED);
        }
        String id = c.id().strip();
        if (plan) {
            id = TestPlanRevId.of(id).value();
        } else {
            try {
                id = UUID.fromString(id).toString();
            } catch (IllegalArgumentException e) {
                throw ValidationException.invalid("id", ValidationReason.MUST_BE_UUID, e);
            }
        }
        if (c.expectedVersion() == null) {
            throw ValidationException.invalid("expected_version", ValidationReason.REQUIRED);
        }
        if (c.to() == null || c.to().isBlank()) {
            throw ValidationException.invalid("to", ValidationReason.REQUIRED);
        }
        if (c.mergedInto() != null || c.verificationWaivedReason() != null) {
            throw ValidationException.invalid(c.mergedInto() != null ? "merged_into" : "verification_waived_reason",
                    ValidationReason.EXISTS_ONLY_FOR, "issue, spec, task, criterion");
        }
        String reason = TestWaiverOperation.reason(c.reason());
        String evidenceUri = c.evidenceUri() == null || c.evidenceUri().isBlank() ? null : c.evidenceUri().strip();
        return new Decision(plan, id, c.to().strip().toUpperCase(Locale.ROOT), c.expectedVersion(), reason, evidenceUri);
    }
}
