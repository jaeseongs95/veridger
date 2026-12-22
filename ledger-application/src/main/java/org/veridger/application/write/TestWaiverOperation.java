// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.application.gate.Lookup;
import org.veridger.application.gate.Target;
import org.veridger.application.gate.WriteGate;
import org.veridger.application.history.ChangeSet;
import org.veridger.application.history.HistoryWriter;
import org.veridger.application.receipt.ReceiptService;
import org.veridger.application.write.WriteResult.TestWaiverResult;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestWaiverRepository;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.ReceiptOperation;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestWaiverKind;
import org.veridger.domain.rule.TestWaiverState;
import org.veridger.domain.value.CanonicalPayload;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.TestCaseId;
import org.veridger.domain.value.TestCaseKey;
import org.veridger.domain.value.Token;
import org.veridger.domain.value.Tokens;

/**
 * Asks a reviewer to let one active enabled case linked to a milestone count as met without a met result, or withdraws
 * such a request. A case has at most one standing (REQUESTED or APPROVED) waiver per milestone at a time. A reviewer
 * approves or rejects it via {@code ledger_review(entity="test_waiver")}; a session cannot approve its own request.
 */
@Component
public class TestWaiverOperation extends WriteOperation<TestWaiverCommand, TestWaiverResult> {

    /** The most characters of the reason of a waiver. */
    public static final int MAX_REASON = 1000;

    private final WriteGate gate;
    private final Rows rows;
    private final TestMilestones milestones;
    private final TestCaseRepository caseRepo;
    private final TestWaiverRepository waivers;
    private final HistoryWriter history;
    private final Clock clock;

    public TestWaiverOperation(WriteGate gate, ReceiptService receipts, Rows rows, TestMilestones milestones,
            TestCaseRepository caseRepo, TestWaiverRepository waivers, HistoryWriter history, Clock clock) {
        super(gate, receipts, ReceiptOperation.BATCH, TestWaiverResult.class);
        this.gate = gate;
        this.rows = rows;
        this.milestones = milestones;
        this.caseRepo = caseRepo;
        this.waivers = waivers;
        this.history = history;
        this.clock = clock;
    }

    /** The request as read. */
    record Request(Action action, @Nullable String caseId, @Nullable TestCaseKey testRef, @Nullable TestWaiverKind kind,
            @Nullable String waiverId, @Nullable Long expectedVersion, @Nullable String reason) {
    }

    @Override
    protected Lookup resolve(TestWaiverCommand c) {
        return Lookup.afterActor(() -> List.of(new Target(rows.project(ProjectId.of(c.projectId())).id(), Scope.TEST_SCOPE)));
    }

    @Override
    protected Prepared<TestWaiverResult> prepare(TestWaiverCommand c) {
        ProjectId project = ProjectId.of(c.projectId());
        Request r = request(c);
        CanonicalPayload.Fields payload = CanonicalPayload.Fields.empty().text("project_id", project.value())
                .text("action", r.action().token()).text("milestone_id", c.milestoneId())
                .text("milestone", c.milestone()).text("case_id", r.caseId())
                .text("test_ref", r.testRef() == null ? null : r.testRef().value())
                .text("kind", r.kind() == null ? null : r.kind().name()).text("waiver_id", r.waiverId())
                .text("expected_version", r.expectedVersion() == null ? null : r.expectedVersion().toString())
                .text("reason", r.reason());
        return new Prepared<>(payload, ctx -> switch (r.action()) {
            case REQUEST -> ask(ctx, project, c, r);
            case WITHDRAW -> withdraw(ctx, project, r);
        });
    }

    private TestWaiverResult ask(WriteContext ctx, ProjectId project, TestWaiverCommand c, Request r) {
        ctx.pinProject(rows, project);
        ctx.authorize(gate, List.of(new Target(project, Scope.TEST_SCOPE)));
        milestones.requireEnabled(project.value());
        TestMilestones.Milestone milestone = milestones.activeMilestone(project.value(), c.milestoneId(), c.milestone());
        TestCaseRepository.Case kase = kase(project.value(), r);
        var link = caseRepo.findMilestoneLink(project.value(), kase.id(), milestone.id());
        if (kase.state() != TestCaseState.ACTIVE || link.isEmpty() || link.orElseThrow().disabled()) {
            throw ValidationException.invalid(r.caseId() != null ? "case_id" : "test_ref",
                    ValidationReason.TEST_CASE_NOT_IN_MILESTONE, kase.id());
        }
        var standing = waivers.standing(project.value(), milestone.id(), kase.id());
        if (standing.isPresent()) {
            throw ValidationException.invalid(r.caseId() != null ? "case_id" : "test_ref",
                    ValidationReason.TEST_WAIVER_STANDING, standing.orElseThrow().id());
        }
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        String id = UUID.randomUUID().toString();
        TestWaiverKind kind = Objects.requireNonNull(r.kind());
        String reason = Objects.requireNonNull(r.reason());
        waivers.insert(new TestWaiverRepository.Waiver(id, project.value(), milestone.id(), kase.id(), kind,
                reason, TestWaiverState.REQUESTED, ctx.author().value(), now, null, null, null, 0));
        ChangeSet changes = ChangeSet.empty()
                .with("waiver", null, id)
                .with("waiver_state", null, TestWaiverState.REQUESTED.name())
                .with("waiver_kind", null, kind.name())
                .with("milestone", null, milestone.name())
                .with("reason", null, reason);
        long historyId = ctx.appendHistory(history, HistoryWriter.Entry.of(HistoryEntity.TEST_CASE, kase.id(),
                HistoryOp.EDIT, changes).withOwner(id).withProject(project.value()));
        return new TestWaiverResult(WriteStatus.COMMITTED, project.value(), milestone.id(), id, kase.id(),
                TestWaiverState.REQUESTED.name(), 0, historyId, ctx.author().value(), ctx.login());
    }

    private TestWaiverResult withdraw(WriteContext ctx, ProjectId project, Request r) {
        ctx.pinProject(rows, project);
        ctx.authorize(gate, List.of(new Target(project, Scope.TEST_SCOPE)));
        milestones.requireEnabled(project.value());
        String waiverId = Objects.requireNonNull(r.waiverId());
        long expectedVersion = Objects.requireNonNull(r.expectedVersion());
        TestWaiverRepository.Waiver w = waivers.find(waiverId)
                .filter(x -> Objects.equals(x.projectId(), project.value()))
                .orElseThrow(() -> Rows.notFound("test_waiver", waiverId));
        if (w.state() != TestWaiverState.REQUESTED) {
            throw ValidationException.invalid("waiver_id", ValidationReason.TEST_WAIVER_NOT_REQUESTED, w.state().name());
        }
        if (w.version() != expectedVersion) {
            throw Rows.versionConflict("test_waiver", w.id(), expectedVersion, w.version());
        }
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        if (!waivers.decide(w.id(), w.version(), TestWaiverState.WITHDRAWN, ctx.author().value(), now,
                Objects.requireNonNull(r.reason()))) {
            long current = waivers.find(w.id()).map(TestWaiverRepository.Waiver::version).orElse(-1L);
            throw Rows.versionConflict("test_waiver", w.id(), expectedVersion, current);
        }
        ChangeSet changes = ChangeSet.empty()
                .with("waiver", null, w.id())
                .with("waiver_state", TestWaiverState.REQUESTED.name(), TestWaiverState.WITHDRAWN.name())
                .with("reason", null, r.reason());
        long historyId = ctx.appendHistory(history, HistoryWriter.Entry.of(HistoryEntity.TEST_CASE, w.caseId(),
                HistoryOp.TRANSITION, changes)
                .withStates(TestWaiverState.REQUESTED.name(), TestWaiverState.WITHDRAWN.name()).withOwner(w.id())
                .withProject(project.value()));
        return new TestWaiverResult(WriteStatus.COMMITTED, project.value(), w.milestoneId(), w.id(), w.caseId(),
                TestWaiverState.WITHDRAWN.name(), w.version() + 1, historyId, ctx.author().value(), ctx.login());
    }

    private TestCaseRepository.Case kase(String project, Request r) {
        String caseId = r.caseId();
        if (caseId != null) {
            return caseRepo.findCase(project, caseId).orElseThrow(() -> Rows.notFound("test_case", caseId));
        }
        TestCaseKey testRef = Objects.requireNonNull(r.testRef());
        var found = caseRepo.casesByRefHash(project, Set.of(testRef.hash()));
        return found.values().stream()
                .filter(c -> Objects.equals(c.testRef(), testRef.value()))
                .findFirst().orElseThrow(() -> Rows.notFound("test_case", testRef.value()));
    }

    /** What a waiver op does. */
    enum Action implements Token {
        REQUEST, WITHDRAW;

        @Override
        public String token() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    private static Request request(TestWaiverCommand c) {
        return switch (Tokens.parse("action", c.action() == null ? null : c.action().strip().toLowerCase(Locale.ROOT),
                Action.values())) {
            case REQUEST -> {
                boolean byId = c.caseId() != null && !c.caseId().isBlank();
                boolean byRef = c.testRef() != null && !c.testRef().isBlank();
                if (byId == byRef) {
                    throw ValidationException.invalid("case_id", ValidationReason.MUST_BE_EXACTLY_ONE_OF, "case_id",
                            "test_ref");
                }
                if (c.waiverId() != null || c.expectedVersion() != null) {
                    throw ValidationException.invalid(c.waiverId() != null ? "waiver_id" : "expected_version",
                            ValidationReason.EXISTS_ONLY_FOR, Action.WITHDRAW.token());
                }
                if (c.kind() == null || c.kind().isBlank()) {
                    throw ValidationException.invalid("kind", ValidationReason.REQUIRED);
                }
                TestWaiverKind kind = Tokens.parse("kind", c.kind(), TestWaiverKind.values());
                String reason = reason(c.reason());
                String caseId = byId ? TestCaseId.of(c.caseId().strip()).value() : null;
                TestCaseKey ref = byRef ? TestCaseKey.of(c.testRef(), "test_ref") : null;
                yield new Request(Action.REQUEST, caseId, ref, kind, null, null, reason);
            }
            case WITHDRAW -> {
                if (c.waiverId() == null || c.waiverId().isBlank()) {
                    throw ValidationException.invalid("waiver_id", ValidationReason.REQUIRED);
                }
                String waiverId = c.waiverId().strip();
                try {
                    UUID.fromString(waiverId);
                } catch (IllegalArgumentException e) {
                    throw ValidationException.invalid("waiver_id", ValidationReason.MUST_BE_UUID, e);
                }
                if (c.expectedVersion() == null) {
                    throw ValidationException.invalid("expected_version", ValidationReason.REQUIRED);
                }
                if (c.caseId() != null || c.testRef() != null || c.kind() != null) {
                    throw ValidationException.invalid(
                            c.caseId() != null ? "case_id" : c.testRef() != null ? "test_ref" : "kind",
                            ValidationReason.EXISTS_ONLY_FOR, Action.REQUEST.token());
                }
                yield new Request(Action.WITHDRAW, null, null, null, waiverId.toLowerCase(Locale.ROOT),
                        c.expectedVersion(), TestSyncOperation.limited("reason", c.reason(), MAX_REASON));
            }
        };
    }

    /** The reason of a request: required, at most {@value #MAX_REASON} characters. */
    static String reason(@Nullable String raw) {
        String value = TestSyncOperation.limited("reason", raw, MAX_REASON);
        if (value == null) {
            throw ValidationException.invalid("reason", ValidationReason.REQUIRED);
        }
        return value;
    }
}
