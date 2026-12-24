// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.application.gate.Resolution;
import org.veridger.application.gate.Target;
import org.veridger.application.gate.WriteGate;
import org.veridger.application.history.ChangeSet;
import org.veridger.application.history.HistoryWriter;
import org.veridger.application.receipt.ReceiptService;
import org.veridger.application.tests.TestStandings;
import org.veridger.application.write.WriteResult.TransitionResult;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestMilestonePin;
import org.veridger.database.repository.TestRunRepository;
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
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestStanding;
import org.veridger.domain.rule.TestWaiverState;
import org.veridger.domain.value.CanonicalPayload;
import org.veridger.domain.value.Evidence;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.TextRule;

/**
 * Reviewer decisions on requested test case waivers via {@code ledger_review(entity="test_waiver")}. Approving a waiver
 * re-verifies that the target case is still {@code ACTIVE} and enabled in {@code test_case_milestone} for that
 * milestone; a session cannot approve its own waiver request.
 */
@Component
public class TestReviewOperation extends WriteOperation<TransitionCommand, TransitionResult> {

    /** The entity of a waiver of a case as {@code ledger_review} names it. */
    public static final String WAIVER = "test_waiver";

    private final WriteGate gate;
    private final Rows rows;
    private final TestMilestones milestones;
    private final TestCaseRepository caseRepo;
    private final TestWaiverRepository waivers;
    private final TestRunRepository runs;
    private final TestMilestonePin milestonePin;
    private final TestStandings standings;
    private final HistoryWriter history;
    private final Clock clock;

    public TestReviewOperation(WriteGate gate, ReceiptService receipts, Rows rows, TestMilestones milestones,
            TestCaseRepository caseRepo, TestWaiverRepository waivers, TestRunRepository runs,
            TestMilestonePin milestonePin, TestStandings standings, HistoryWriter history, Clock clock) {
        super(gate, receipts, ReceiptOperation.TRANSITION, TransitionResult.class);
        this.gate = gate;
        this.rows = rows;
        this.milestones = milestones;
        this.caseRepo = caseRepo;
        this.waivers = waivers;
        this.runs = runs;
        this.milestonePin = milestonePin;
        this.standings = standings;
        this.history = history;
        this.clock = clock;
    }

    /** Whether {@code entity} names a test waiver decision handled by this operation. */
    public static boolean handles(@Nullable String entity) {
        if (entity == null) {
            return false;
        }
        return WAIVER.equals(entity.strip().toLowerCase(Locale.ROOT));
    }

    /** The decision as read. */
    record Decision(String id, String to, long expectedVersion, String reason, @Nullable String evidenceUri) {
    }

    @Override
    protected Resolution resolve(TransitionCommand c) {
        Decision d = decision(c);
        return waivers.find(d.id())
                .map(waiver -> Resolution.found(ProjectId.of(waiver.projectId()), WAIVER, d.id(), Scope.TEST_REVIEW))
                .orElseGet(() -> Resolution.failed(Rows.notFound(WAIVER, d.id())));
    }

    @Override
    protected Prepared<TransitionResult> prepare(TransitionCommand c) {
        Decision d = decision(c);
        CanonicalPayload.Fields payload = CanonicalPayload.Fields.empty().text("entity", WAIVER)
                .text("id", d.id()).text("expected_version", Long.toString(d.expectedVersion())).text("to", d.to())
                .text("reason", d.reason());
        return new Prepared<>(payload, ctx -> waiver(ctx, d));
    }

    private ProjectId project(Decision d) {
        return ProjectId.of(waivers.find(d.id()).orElseThrow(() -> Rows.notFound(WAIVER, d.id())).projectId());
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
        if (!ctx.session().console()) {
            milestones.requireAccepting(project.value(), List.of(w.milestoneId()));
        }
        runs.ensureSummary(project.value(), w.milestoneId());
        milestonePin.pin(project.value(), w.milestoneId());
        if (to == TestWaiverState.APPROVED) {
            var kase = caseRepo.findCase(project.value(), w.caseId());
            var link = caseRepo.findMilestoneLink(project.value(), w.caseId(), w.milestoneId());
            if (kase.isEmpty() || kase.orElseThrow().state() != TestCaseState.ACTIVE
                    || link.isEmpty() || link.orElseThrow().disabled()) {
                throw ValidationException.invalid("id", ValidationReason.TEST_WAIVER_CASE_INACTIVE, w.caseId());
            }
        }
        Map<String, TestStanding> countedBefore = standings.ofScope(project.value(), w.milestoneId(), List.of(w.caseId()), null);
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        if (!waivers.decide(w.id(), w.version(), new TestWaiverRepository.Decision(to, ctx.author().value(), now, d.reason()))) {
            long current = waivers.find(w.id()).map(TestWaiverRepository.Waiver::version).orElse(-1L);
            throw Rows.versionConflict(WAIVER, w.id(), d.expectedVersion(), current);
        }
        standings.recountCase(project.value(), w.milestoneId(), w.caseId(), countedBefore);
        ChangeSet changes = ChangeSet.empty()
                .with("waiver", null, w.id())
                .with("waiver_state", TestWaiverState.REQUESTED.name(), to.name())
                .with("reason", null, d.reason());
        HistoryWriter.Entry entry = HistoryWriter.Entry.of(HistoryEntity.TEST_CASE, w.caseId(), HistoryOp.TRANSITION,
                changes).withStates(TestWaiverState.REQUESTED.name(), to.name()).withOwner(w.id())
                .withProject(project.value()).ofMilestone(w.milestoneId());
        if (ctx.session().console() && d.evidenceUri() != null) {
            entry = entry.withEvidence(Evidence.of(d.evidenceUri(), null, null));
        }
        long historyId = ctx.appendHistory(history, entry);
        return new TransitionResult(WriteStatus.COMMITTED, WAIVER, w.id(), TestWaiverState.REQUESTED.name(), to.name(),
                w.version() + 1, historyId, ctx.author().value(), ctx.login(), null, null);
    }

    private static Decision decision(TransitionCommand c) {
        String entity = c.entity() == null ? "" : c.entity().strip().toLowerCase(Locale.ROOT);
        if (!WAIVER.equals(entity)) {
            throw ValidationException.invalid("entity", ValidationReason.UNKNOWN_VALUE, entity);
        }
        if (c.id() == null || c.id().isBlank()) {
            throw ValidationException.invalid("id", ValidationReason.REQUIRED);
        }
        String id = c.id().strip();
        try {
            id = UUID.fromString(id).toString();
        } catch (IllegalArgumentException e) {
            throw ValidationException.invalid("id", ValidationReason.MUST_BE_UUID, e);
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
        String evidenceUri = TextRule.EVIDENCE_URI.optional(c.evidenceUri());
        return new Decision(id, c.to().strip().toUpperCase(Locale.ROOT), c.expectedVersion(), reason, evidenceUri);
    }
}
