// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.ProjectService;
import org.veridger.application.read.VerificationReadService;
import org.veridger.application.support.Expect;
import org.veridger.application.support.HeldTransaction;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.write.BatchOpInput;
import org.veridger.application.write.BatchService;
import org.veridger.application.write.ConsoleTransitionService;
import org.veridger.application.write.CorrectCommand;
import org.veridger.application.write.CorrectService;
import org.veridger.application.write.RecordDeliverableCommand;
import org.veridger.application.write.RecordDeliverableService;
import org.veridger.application.write.RecordVerificationCommand;
import org.veridger.application.write.RecordVerificationCommand.ItemInput;
import org.veridger.application.write.RecordVerificationCommand.TargetInput;
import org.veridger.application.write.RecordVerificationService;
import org.veridger.application.write.ReviewService;
import org.veridger.application.write.TransitionCommand;
import org.veridger.application.write.TransitionService;
import org.veridger.application.write.WriteResult.RecordVerificationResult;
import org.veridger.application.write.WriteResult.TransitionResult;
import org.veridger.database.repository.AttachmentRepository;
import org.veridger.database.repository.ProjectRepository;
import org.veridger.database.repository.VerificationRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.ProjectId;
import org.veridger.testing.TestOwners;
import org.veridger.testing.database.ArchivedAttachment;

/**
 * VER: the completion of an issue (RESOLVED) or a task (COMPLETED) in a project that requires verification records needs a
 * passing latest standing record, the same on every completion path: the transition tool, a deliverable recorded with
 * {@code mark_done}, both inside a batch, and the owner at the admin console. Only the owner can go without one, for a reason
 * that stays with the completion.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class VerificationRuleTest {

    private static final OwnerIdentity PERSON = OwnerIdentity.of("passkey:owner");
    private static final String WAIVER = "The check needs the production printer, which is not reachable from here.";

    /** The completion paths of acceptance 2. */
    enum Path {
        TRANSITION, DELIVERABLE, BATCH_TRANSITION, BATCH_DELIVERABLE, CONSOLE
    }

    static Stream<Arguments> pathsAndKinds() {
        List<Arguments> out = new ArrayList<>();
        for (Path path : Path.values()) {
            out.add(Arguments.of(path, HistoryEntity.ISSUE));
            out.add(Arguments.of(path, HistoryEntity.TASK));
        }
        return out.stream();
    }

    // ---- fixtures ----

    /** An open issue or task; the deliverable paths record a further deliverable, which completes it. */
    static String target(Scenario s, HistoryEntity kind) {
        return s.completable(kind);
    }

    static RecordDeliverableCommand deliverable(String entity, String id, char ref, @Nullable Boolean markDone) {
        return new RecordDeliverableCommand(Scenario.uuid(), entity, id, "code_change", Scenario.ref(ref), Scenario.REASON,
                "repo/e2e", "Deliverable for " + id, null, null, null, markDone);
    }

    static long version(Scenario s, HistoryEntity kind, String id) {
        return kind == HistoryEntity.ISSUE ? s.issue(id).version() : s.task(id).version();
    }

    static String state(Scenario s, HistoryEntity kind, String id) {
        return kind == HistoryEntity.ISSUE ? s.issue(id).status().name() : s.task(id).state().name();
    }

    static String done(HistoryEntity kind) {
        return kind == HistoryEntity.ISSUE ? "RESOLVED" : "COMPLETED";
    }

    /** Completes the target through {@code path}; answers the history id of the completion. */
    static long complete(Scenario s, Path path, HistoryEntity kind, String id) {
        String attachment = s.archivedAttachment(Scenario.AUTHOR);
        return switch (path) {
            case TRANSITION -> s.bean(TransitionService.class).transition(Scenario.AUTHOR,
                    new TransitionCommand(Scenario.uuid(), kind.token(), id, version(s, kind, id), done(kind),
                            Scenario.REASON, Scenario.EVIDENCE, null, null, attachment, null, null, null, null, null)).historyId();
            case DELIVERABLE -> s.bean(RecordDeliverableService.class).recordDeliverable(Scenario.AUTHOR,
                    s.withEvidence(Scenario.AUTHOR, s.justRead(deliverable(kind.token(), id, 'b', true))))
                    .transitionHistoryId();
            case BATCH_TRANSITION -> ((TransitionResult) s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(),
                    List.of(new BatchOpInput.Transition(kind.token(), id, version(s, kind, id), done(kind),
                            Scenario.REASON, Scenario.EVIDENCE, null, null, attachment)))
                    .results().getFirst()).historyId();
            case BATCH_DELIVERABLE -> ((org.veridger.application.write.WriteResult.RecordDeliverableResult) s
                    .bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(),
                            List.of(new BatchOpInput.RecordDeliverable(kind.token(), id, "code_change", Scenario.ref('b'),
                                    Scenario.REASON, "repo/e2e", "Deliverable for " + id, null, null, null, true,
                                    attachment, null, version(s, kind, id))))
                    .results().getFirst()).transitionHistoryId();
            case CONSOLE -> completeAsOwner(s, kind, id, null);
        };
    }

    /** Completes the target as the owner at the admin console; answers the history id of the completion. */
    static long completeAsOwner(Scenario s, HistoryEntity kind, String id, @Nullable String waiver) {
        return s.bean(ConsoleTransitionService.class).change(PERSON, Scenario.uuid(), kind.token(), id,
                version(s, kind, id), done(kind), Scenario.REASON, waiver).historyId();
    }

    static ItemInput item(String what, String outcome) {
        return new ItemInput(what, "ran it", "it works", "it works", outcome);
    }

    static RecordVerificationCommand verification(Scenario s, String result, @Nullable List<@Nullable TargetInput> targets,
            @Nullable List<@Nullable ItemInput> items) {
        return new RecordVerificationCommand(Scenario.uuid(), s.projectId(), targets, "Ran the checks of the change.", items,
                result, Scenario.REASON, null, "local workstation", null);
    }

    static RecordVerificationResult verify(Scenario s, String result, HistoryEntity kind, String id) {
        return verify(s, Scenario.AUTHOR, result, kind, id);
    }

    static RecordVerificationResult verify(Scenario s, String actor, String result, HistoryEntity kind, String id) {
        String outcome = "PASS".equals(result) ? "PASS" : "FAIL";
        return s.bean(RecordVerificationService.class).recordVerification(actor, verification(s, result,
                List.of(new TargetInput(kind.token(), id)), List.of(item("the change", outcome))));
    }

    static long waivers(Scenario s, String id) {
        return s.ctx().jdbc().sql("SELECT COUNT(*) FROM verification_waiver WHERE target_id = ?").param(id).query(Long.class).single();
    }

    static VerificationRepository repo(Scenario s) {
        return s.bean(VerificationRepository.class);
    }

    // ---- the rule on every path ----

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8792")
    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("pathsAndKinds")
    @DisplayName("VER-01: without a verification record every completion path refuses with VERIFICATION_REQUIRED (gap NONE), changes nothing, and writes nothing")
    void noRecordIsRefusedEverywhere(Path path, HistoryEntity kind, Scenario s) {
        s.requireVerification();
        String id = target(s, kind);
        long version = version(s, kind, id);
        long deliverables = s.ctx().jdbc().sql("SELECT COUNT(*) FROM deliverable WHERE target_id = ?").param(id).query(Long.class).single();
        long history = s.ctx().jdbc().sql("SELECT COUNT(*) FROM history WHERE entity_id = ?").param(id).query(Long.class).single();

        LedgerException failure = Expect.failure(() -> complete(s, path, kind, id),
                TransitionCode.VERIFICATION_REQUIRED);

        assertThat(failure.args()).containsExactly(kind.token(), id, "NONE", "-");
        assertThat(failure.details()).doesNotContainKey("latest_verification").containsEntry("gap", List.of("NONE"))
                .containsEntry("target", List.of(kind.token(), id));
        assertThat(Expect.message(failure)).contains("ledger_record_verification").contains("admin web")
                .contains("mark_done=false");
        assertThat(version(s, kind, id)).isEqualTo(version);
        assertThat(state(s, kind, id)).isNotEqualTo(done(kind));
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM deliverable WHERE target_id = ?").param(id).query(Long.class).single()).isEqualTo(deliverables);
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM history WHERE entity_id = ?").param(id).query(Long.class).single()).isEqualTo(history);
        assertThat(waivers(s, id)).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8793")
    @ParameterizedTest
    @EnumSource(value = HistoryEntity.class, names = {"ISSUE", "TASK"})
    @DisplayName("VER-02: the owner completes without a passing record by giving a reason; the transition row carries it and a waiver row names that row and the owner")
    void theOwnerCompletesForAReason(HistoryEntity kind, Scenario s) {
        s.requireVerification();
        String id = target(s, kind);

        long historyId = completeAsOwner(s, kind, id, "  " + WAIVER + "  ");

        assertThat(state(s, kind, id)).isEqualTo(done(kind));
        HistoryEntry row = s.historyRow(historyId);
        assertThat(row.op()).isEqualTo(HistoryOp.TRANSITION);
        assertThat(row.toState()).isEqualTo(done(kind));
        assertThat(s.changes(historyId).entries().get("verification_waived").after()).isEqualTo(WAIVER);
        VerificationRepository.Waiver waiver = repo(s).waiver(historyId).orElseThrow();
        assertThat(waiver.reason()).isEqualTo(WAIVER);
        assertThat(waiver.targetEntity()).isEqualTo(DeliverableTarget.of(kind));
        assertThat(waiver.targetId()).isEqualTo(id);
        assertThat(waiver.toState()).isEqualTo(done(kind));
        assertThat(waiver.projectId()).isEqualTo(s.projectId());
        assertThat(waiver.waivedBy()).isEqualTo("user:owner");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10065")
    @ParameterizedTest
    @EnumSource(value = HistoryEntity.class, names = {"ISSUE", "TASK"})
    @DisplayName("the reason of an agent does not stand in for a passing record: the completion is refused and nothing changes")
    void theReasonOfAnAgentIsNoRecord(HistoryEntity kind, Scenario s) {
        s.requireVerification();
        String id = target(s, kind);
        String before = state(s, kind, id);
        long version = version(s, kind, id);
        TransitionCommand reasoned = new TransitionCommand(Scenario.uuid(), kind.token(), id, version, done(kind),
                Scenario.REASON, Scenario.EVIDENCE, null, null, s.archivedAttachment(Scenario.AUTHOR), WAIVER,
                null, null, null, null);

        Expect.fails(() -> s.bean(TransitionService.class).transition(Scenario.AUTHOR, reasoned),
                TransitionCode.VERIFICATION_REQUIRED);

        assertThat(state(s, kind, id)).isEqualTo(before);
        assertThat(version(s, kind, id)).isEqualTo(version);
        assertThat(waivers(s, id)).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8794")
    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("pathsAndKinds")
    @DisplayName("VER-03: with a passing latest record every path completes and no waiver is recorded; a failed record after that leaves the completion")
    void passingRecordCompletesEverywhere(Path path, HistoryEntity kind, Scenario s) {
        s.requireVerification();
        String id = target(s, kind);
        verify(s, "PASS", kind, id);

        long historyId = complete(s, path, kind, id);

        assertThat(state(s, kind, id)).isEqualTo(done(kind));
        assertThat(s.changes(historyId).entries()).doesNotContainKey("verification_waived");
        assertThat(waivers(s, id)).isZero();

        verify(s, "FAIL", kind, id);
        assertThat(state(s, kind, id)).isEqualTo(done(kind));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8795")
    @ParameterizedTest
    @EnumSource(value = HistoryEntity.class, names = {"ISSUE", "TASK"})
    @DisplayName("VER-04: a latest record that failed is refused with gap LATEST_FAILED and its id")
    void aFailedLatestRecordIsRefused(HistoryEntity kind, Scenario s) {
        s.requireVerification();
        String id = target(s, kind);
        verify(s, "PASS", kind, id);
        String failed = verify(s, "FAIL", kind, id).id();

        LedgerException failure = Expect.failure(() -> complete(s, Path.TRANSITION, kind, id),
                TransitionCode.VERIFICATION_REQUIRED);

        assertThat(failure.args()).containsExactly(kind.token(), id, "LATEST_FAILED", failed);
        assertThat(failure.details()).containsEntry("gap", List.of("LATEST_FAILED"))
                .containsEntry("latest_verification", List.of(failed));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8796")
    @ParameterizedTest
    @EnumSource(value = HistoryEntity.class, names = {"ISSUE", "TASK"})
    @DisplayName("VER-05: with the rule turned off for the project the work completes without a record or a waiver")
    void ruleOffNeedsNoRecord(HistoryEntity kind, Scenario s) {
        String id = target(s, kind);

        complete(s, Path.TRANSITION, kind, id);

        assertThat(state(s, kind, id)).isEqualTo(done(kind));
        assertThat(waivers(s, id)).isZero();
    }

    // ---- what "latest" is ----

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8797")
    @Test
    @DisplayName("VER-06: a later passing record after a failed one completes; the latest is decided by the number, not by the result")
    void laterPassAfterFail(Scenario s) {
        s.requireVerification();
        String id = target(s, HistoryEntity.TASK);
        verify(s, "FAIL", HistoryEntity.TASK, id);
        verify(s, "PASS", HistoryEntity.TASK, id);

        complete(s, Path.TRANSITION, HistoryEntity.TASK, id);

        assertThat(s.task(id).state().name()).isEqualTo("COMPLETED");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8798")
    @Test
    @DisplayName("VER-07: a retracted pass does not count: the record before it becomes the latest, and with none left the gap is NONE")
    void retractedRecordsDoNotCount(Scenario s) {
        s.requireVerification();
        String id = target(s, HistoryEntity.ISSUE);
        String failed = verify(s, "FAIL", HistoryEntity.ISSUE, id).id();
        RecordVerificationResult passed = verify(s, "PASS", HistoryEntity.ISSUE, id);
        retract(s, Scenario.AUTHOR, passed.historyId());

        LedgerException failure = Expect.failure(() -> complete(s, Path.TRANSITION, HistoryEntity.ISSUE, id),
                TransitionCode.VERIFICATION_REQUIRED);
        assertThat(failure.args()).containsExactly("issue", id, "LATEST_FAILED", failed);

        String other = target(s, HistoryEntity.ISSUE);
        retract(s, Scenario.AUTHOR, verify(s, "PASS", HistoryEntity.ISSUE, other).historyId());
        assertThat(Expect.failure(() -> complete(s, Path.TRANSITION, HistoryEntity.ISSUE, other),
                TransitionCode.VERIFICATION_REQUIRED).args()).containsExactly("issue", other, "NONE", "-");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8799")
    @Test
    @DisplayName("VER-08: after a reviewer returns the work, the passing record from before the return is stale (STALE_AFTER_RETURN) until a new record passes; undoing the return is no completion")
    void staleAfterReturn(Scenario s) {
        s.requireVerification();
        String id = target(s, HistoryEntity.ISSUE);
        String before = verify(s, "PASS", HistoryEntity.ISSUE, id).id();
        complete(s, Path.TRANSITION, HistoryEntity.ISSUE, id);
        String reviewer = s.actorWith("verify");
        TransitionResult returned = s.bean(ReviewService.class).review(reviewer, s.withEvidence(reviewer,
                s.move("issue", id, s.issue(id).version(), "OPEN", Scenario.EVIDENCE)));
        assertThat(returned.reviewReturn()).isTrue();

        // the reviewer may undo the return without a new record: it restores the reported state, it completes no new work
        TransitionResult undone = s.bean(ReviewService.class).review(reviewer, s.withEvidence(reviewer,
                s.move("issue", id, s.issue(id).version(), "RESOLVED", Scenario.EVIDENCE)));
        assertThat(undone.reviewReversal()).isTrue();
        // an undone return makes no record stale: the worker takes the issue up again and reports it on the record from before
        s.bean(TransitionService.class).transition(Scenario.AUTHOR,
                s.move("issue", id, s.issue(id).version(), "OPEN", null));
        complete(s, Path.TRANSITION, HistoryEntity.ISSUE, id);
        s.bean(ReviewService.class).review(reviewer, s.withEvidence(reviewer,
                s.move("issue", id, s.issue(id).version(), "OPEN", Scenario.EVIDENCE)));

        LedgerException failure = Expect.failure(() -> complete(s, Path.TRANSITION, HistoryEntity.ISSUE, id),
                TransitionCode.VERIFICATION_REQUIRED);
        assertThat(failure.args()).containsExactly("issue", id, "STALE_AFTER_RETURN", before);

        verify(s, "PASS", HistoryEntity.ISSUE, id);
        complete(s, Path.TRANSITION, HistoryEntity.ISSUE, id);
        assertThat(s.issue(id).status().name()).isEqualTo("RESOLVED");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8800")
    @Test
    @DisplayName("VER-09: a specification is not checked (D19): it completes without a record in a project that requires them, and it can still be a target")
    void specificationIsNotChecked(Scenario s) {
        s.requireVerification();
        String spec = s.newSpec("spec").id();
        verify(s, "FAIL", HistoryEntity.SPEC, spec);

        s.bean(TransitionService.class).transition(Scenario.AUTHOR, s.withEvidence(Scenario.AUTHOR,
                s.move("spec", spec, 1, "COMPLETED", Scenario.EVIDENCE)));

        assertThat(s.spec(spec).status().name()).isEqualTo("COMPLETED");
        VerificationReadService.ForTarget state = s.bean(VerificationReadService.class)
                .forTarget(HistoryEntity.SPEC, spec, s.projectId(), 5);
        assertThat(state.enforced()).isFalse();
        assertThat(state.status()).isEqualTo("LATEST_FAILED");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10263")
    @Test
    @DisplayName("the owner turns the verification rule of a project off only from the version that the page showed: a change of the "
            + "project that commits meanwhile refuses it, and turning the rule off raises the version")
    void theRuleIsTurnedOffFromTheVersionShown(Scenario s) throws Exception {
        String project = s.otherProject();
        s.setVerificationRequired(project, true);
        ProjectService projects = s.bean(ProjectService.class);
        long shown = projectVersion(s, project);
        HeldTransaction<Boolean> renaming = HeldTransaction.start(s.ctx(), () -> {
            projects.rename(new ProjectService.RenameCommand(project, "Another name", shown), TestOwners.OWNER);
            return Boolean.TRUE;
        });
        renaming.commitBefore(() -> {
            Expect.fails(() -> projects.setVerificationRequired(
                    new ProjectService.VerificationCommand(project, false, shown), TestOwners.OWNER), ConflictCode.CONCURRENT_MODIFICATION);
            return Boolean.TRUE;
        });
        assertThat(projects.verificationRequired(project)).isTrue();

        long now = projectVersion(s, project);
        projects.setVerificationRequired(new ProjectService.VerificationCommand(project, false, now), TestOwners.OWNER);
        assertThat(projects.verificationRequired(project)).isFalse();
        assertThat(projectVersion(s, project)).isEqualTo(now + 1);
    }

    private static long projectVersion(Scenario s, String project) {
        return s.bean(ProjectRepository.class).findById(ProjectId.of(project)).orElseThrow().version();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8801")
    @Test
    @DisplayName("VER-10: a new project requires verification records (default on); the owner turns the rule off and on, recorded in the owner audit, and a call that changes nothing writes nothing")
    void defaultOnAndOwnerSetting(Scenario s) {
        String project = s.otherProject();
        ProjectService projects = s.bean(ProjectService.class);
        s.setVerificationRequired(project, true);
        assertThat(projects.verificationRequired(project)).isTrue();
        long audits = s.ownerAuditCountForSubject(project);

        s.setVerificationRequired(project, true);
        assertThat(s.ownerAuditCountForSubject(project)).isEqualTo(audits);
        s.setVerificationRequired(project, false);
        assertThat(projects.verificationRequired(project)).isFalse();
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM owner_audit WHERE subject = ? AND operation = 'PROJECT_EDITED' "
                + "AND detail = 'verification_required=false'").param(project).query(Long.class).single()).isEqualTo(1);
        Expect.fails(() -> projects.setVerificationRequired(
                new ProjectService.VerificationCommand("no-such-project", true, 0L), TestOwners.OWNER),
                LookupCode.NOT_FOUND);

        String suffix = Long.toString(Math.abs(java.util.UUID.randomUUID().getMostSignificantBits() % 1_000_000L));
        projects.add(new ProjectService.ProjectCommand("fresh" + suffix, "FRESH" + suffix, "Fresh"), TestOwners.OWNER);
        assertThat(projects.verificationRequired("fresh" + suffix)).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8802")
    @Test
    @DisplayName("VER-11: a deliverable recorded with mark_done=false is recorded without a check; mark_done=true is refused as a completion (D21)")
    void markDoneFalseRecordsOnly(Scenario s) {
        s.requireVerification();
        String id = s.newIssue("deliverable only").id();

        Expect.fails(() -> s.bean(RecordDeliverableService.class).recordDeliverable(Scenario.AUTHOR,
                s.withEvidence(Scenario.AUTHOR, s.justRead(deliverable("issue", id, 'c', true)))),
                TransitionCode.VERIFICATION_REQUIRED);
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM deliverable WHERE target_id = ?").param(id).query(Long.class).single()).isZero();

        var recorded = s.bean(RecordDeliverableService.class).recordDeliverable(Scenario.AUTHOR,
                s.withEvidence(Scenario.AUTHOR, deliverable("issue", id, 'c', false)));
        assertThat(recorded.targetState()).isEqualTo("OPEN");
        assertThat(s.issue(id).status().name()).isEqualTo("OPEN");
        assertThat(s.history(HistoryEntity.ISSUE, id)).noneMatch(row -> row.op() == HistoryOp.TRANSITION);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8803")
    @Test
    @DisplayName("VER-12: a verification record and the completion in one batch complete together; the record in the batch is the latest the completion reads")
    void recordAndCompleteInOneBatch(Scenario s) {
        s.requireVerification();
        String task = target(s, HistoryEntity.TASK);
        String issue = target(s, HistoryEntity.ISSUE);
        String attachment = s.archivedAttachment(Scenario.AUTHOR);

        var result = s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), List.of(
                new BatchOpInput.RecordVerification(s.projectId(), List.of(new TargetInput("task", task),
                        new TargetInput("issue", issue)), "Checked both in one go.", List.of(item("both", "PASS")), "PASS",
                        Scenario.REASON, null, null, null),
                new BatchOpInput.Transition("task", task, 1L, "COMPLETED", Scenario.REASON, Scenario.EVIDENCE, null, null,
                        attachment),
                new BatchOpInput.Transition("issue", issue, s.issue(issue).version(), "RESOLVED", Scenario.REASON, null,
                        null, null, null)));

        RecordVerificationResult recorded = (RecordVerificationResult) result.results().getFirst();
        assertThat(recorded.historyId()).isPositive();
        assertThat(recorded.targets()).containsExactly(task, issue);
        assertThat(s.historyRow(recorded.historyId()).entity()).isEqualTo(HistoryEntity.VERIFICATION);
        assertThat(s.task(task).state().name()).isEqualTo("COMPLETED");
        assertThat(s.issue(issue).status().name()).isEqualTo("RESOLVED");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8804")
    @Test
    @DisplayName("VER-13: a failed record in the same batch before the completion makes the whole batch fail; nothing of it stays")
    void failedRecordInTheSameBatchRefuses(Scenario s) {
        s.requireVerification();
        String task = target(s, HistoryEntity.TASK);
        verify(s, "PASS", HistoryEntity.TASK, task);
        long records = s.verificationCountInProject();

        LedgerException failure = Expect.failure(() -> s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(),
                List.of(new BatchOpInput.RecordVerification(s.projectId(), List.of(new TargetInput("task", task)),
                        "Found a regression.", List.of(item("regression", "FAIL")), "FAIL", Scenario.REASON, null, null,
                        null),
                        new BatchOpInput.Transition("task", task, 1L, "COMPLETED", Scenario.REASON, Scenario.EVIDENCE,
                                null, null, s.archivedAttachment(Scenario.AUTHOR)))),
                TransitionCode.VERIFICATION_REQUIRED);

        assertThat(failure.args().get(2)).isEqualTo("LATEST_FAILED");
        assertThat(s.verificationCountInProject()).isEqualTo(records);
        assertThat(s.task(task).state().name()).isEqualTo("PLANNED");
    }

    // ---- the record itself ----

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8805")
    @Test
    @DisplayName("VER-13: a record in a batch without its target list, or with a missing target or item, is refused and nothing of the batch stays")
    void incompleteRecordInABatchRefuses(Scenario s) {
        s.requireVerification();
        String task = target(s, HistoryEntity.TASK);
        BatchService batches = s.bean(BatchService.class);

        Expect.refused(() -> batches.batch(Scenario.AUTHOR, Scenario.uuid(), List.of(new BatchOpInput.RecordVerification(
                s.projectId(), null, "Checked it.", List.of(item("a", "PASS")), "PASS", Scenario.REASON, null, null, null))),
                "ops[0].targets", ValidationReason.REQUIRED);
        Expect.refused(() -> batches.batch(Scenario.AUTHOR, Scenario.uuid(), List.of(new BatchOpInput.RecordVerification(
                s.projectId(), Arrays.asList(new TargetInput("task", task), null), "Checked it.", List.of(item("a", "PASS")),
                "PASS", Scenario.REASON, null, null, null))), "ops[0].targets[1]", ValidationReason.REQUIRED);
        Expect.refused(() -> batches.batch(Scenario.AUTHOR, Scenario.uuid(), List.of(new BatchOpInput.RecordVerification(
                s.projectId(), List.of(new TargetInput("task", task)), "Checked it.", Arrays.asList(item("a", "PASS"), null),
                "PASS", Scenario.REASON, null, null, null))), "ops[0].items[1]", ValidationReason.REQUIRED);

        assertThat(s.verificationCountInProject()).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8806")
    @Test
    @DisplayName("VER-14: a record is written with its targets, numbered items, evidence and one CREATE history row; ids count per project")
    void recordIsWritten(Scenario s) {
        String issue = s.newIssue("i").id();
        String spec = s.newSpec("s").id();
        String task = s.newTask("t").id();
        String attachment = s.archivedAttachment(Scenario.AUTHOR);

        RecordVerificationResult first = s.bean(RecordVerificationService.class).recordVerification(Scenario.AUTHOR,
                new RecordVerificationCommand(Scenario.uuid(), s.projectId(), List.of(new TargetInput("task", task),
                        new TargetInput("issue", issue), new TargetInput("spec", spec)), "  Ran the suite.  ",
                        List.of(new ItemInput(" unit tests ", " gradle test ", "0 failures", "0 failures", "PASS"),
                                new ItemInput("lint", null, null, null, "NA")),
                        "PASS", Scenario.REASON, "2026-11-01T09:00:00+09:00", "  Windows 11, JDK 25  ", List.of(attachment)));
        RecordVerificationResult second = verify(s, "FAIL", HistoryEntity.TASK, task);

        assertThat(first.id()).isEqualTo(s.code() + "-VER-0001");
        assertThat(second.id()).isEqualTo(s.code() + "-VER-0002");
        VerificationReadService.Detail detail = s.bean(VerificationReadService.class).detail(first.id());
        assertThat(detail.result()).isEqualTo("PASS");
        assertThat(detail.methodSummary()).isEqualTo("  Ran the suite.  ");
        assertThat(detail.environment()).isEqualTo("Windows 11, JDK 25");
        assertThat(detail.performedAt()).isEqualTo(java.time.Instant.parse("2026-11-01T00:00:00Z"));
        assertThat(detail.performedBy()).isEqualTo(Scenario.AUTHOR);
        assertThat(detail.targets()).extracting(VerificationReadService.TargetView::id)
                .containsExactlyInAnyOrder(issue, spec, task);
        assertThat(detail.targets()).allMatch(VerificationReadService.TargetView::found);
        assertThat(detail.items()).extracting(VerificationReadService.ItemView::no).containsExactly(1, 2);
        assertThat(detail.items().getFirst().what()).isEqualTo("unit tests");
        assertThat(detail.items().getFirst().how()).isEqualTo(" gradle test ");
        assertThat(detail.items().get(1).how()).isNull();
        assertThat(detail.attachmentIds()).containsExactly(attachment);
        assertThat(detail.retraction()).isNull();
        HistoryEntry created = s.historyRow(first.historyId());
        assertThat(created.entity()).isEqualTo(HistoryEntity.VERIFICATION);
        assertThat(created.op()).isEqualTo(HistoryOp.CREATE);
        assertThat(created.projectId()).isEqualTo(s.projectId());
        assertThat(detail.historyId()).isEqualTo(first.historyId());
        assertThat(s.changes(first.historyId()).entries().get("result").after()).isEqualTo("PASS");
        Expect.fails(() -> s.bean(VerificationReadService.class).detail(s.code() + "-VER-0099"), LookupCode.NOT_FOUND);
    }

    static Stream<Arguments> invalidRecords() {
        return Stream.of(
                Arguments.of("a failed item with a passing result", "PASS", null, List.of(item("a", "PASS"),
                        item("b", "FAIL")), "result", ValidationReason.VERDICT_CONTRADICTS_ITEMS),
                Arguments.of("no item", "PASS", null, List.of(), "items", ValidationReason.REQUIRED),
                Arguments.of("no target", "PASS", List.of(), List.of(item("a", "PASS")), "targets",
                        ValidationReason.REQUIRED),
                Arguments.of("an unknown kind", "PASS", List.of(new TargetInput("milestone", "X-M-1")),
                        List.of(item("a", "PASS")), "targets[0].entity", ValidationReason.UNKNOWN_VALUE),
                Arguments.of("an unknown outcome", "PASS", null, List.of(item("a", "MAYBE")), "items[0].outcome",
                        ValidationReason.UNKNOWN_VALUE),
                Arguments.of("an item without what", "PASS", null, List.of(new ItemInput(" ", null, null, null, "PASS")),
                        "items[0].what", ValidationReason.REQUIRED),
                Arguments.of("an unknown result", "MAYBE", null, List.of(item("a", "PASS")), "result",
                        ValidationReason.UNKNOWN_VALUE));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8807")
    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidRecords")
    @DisplayName("VER-15: a record that contradicts itself or has no item or no target is refused before anything is written")
    void invalidRecordsAreRefused(String name, String result, @Nullable List<@Nullable TargetInput> targets,
            @Nullable List<@Nullable ItemInput> items, String path, ValidationReason reason, Scenario s) {
        String issue = s.newIssue("i").id();
        List<@Nullable TargetInput> given = targets == null ? List.of(new TargetInput("issue", issue)) : targets;

        LedgerException failure = Expect.failure(() -> s.bean(RecordVerificationService.class)
                .recordVerification(Scenario.AUTHOR, verification(s, result, given, items)), ValidationCode.VALIDATION_FAILED);

        assertThat(Expect.firstIssue(failure).path()).isEqualTo(path);
        assertThat(Expect.firstIssue(failure).reason()).isEqualTo(reason);
        assertThat(s.verificationCountInProject()).isZero();
    }

    static Stream<Arguments> malformedParts() {
        return Stream.of(
                part("no target list", _ -> null, "targets", ValidationReason.REQUIRED),
                part("an empty target", _ -> Collections.singletonList(null), "targets[0]",
                        ValidationReason.REQUIRED),
                part("a target with a blank id", _ -> List.of(new TargetInput("issue", " ")), "targets[0].id",
                        ValidationReason.REQUIRED),
                part("a target without an id", _ -> List.of(new TargetInput("task", null)), "targets[0].id",
                        ValidationReason.REQUIRED),
                part("a malformed issue id", _ -> List.of(new TargetInput("issue", "not-an-id")),
                        "targets[0].id", ValidationReason.MUST_MATCH),
                part("a malformed specification id", _ -> List.of(new TargetInput("spec", "not an id")),
                        "targets[0].id", ValidationReason.MUST_MATCH),
                part("a malformed task id", _ -> List.of(new TargetInput("task", "not an id")),
                        "targets[0].id", ValidationReason.MUST_MATCH),
                part("no item list", null, null, "items", ValidationReason.REQUIRED),
                part("an empty item", Collections.singletonList(null), null, "items[0]", ValidationReason.REQUIRED),
                part("a too long item", List.of(new ItemInput("w".repeat(2001), null, null, null, "PASS")), null,
                        "items[0].what", ValidationReason.MUST_BE_AT_MOST_CHARS),
                part("a blank attachment", List.of(item("a", "PASS")), List.of(" "), "attachment_ids[0]",
                        ValidationReason.REQUIRED),
                part("an empty attachment", List.of(item("a", "PASS")), Collections.singletonList(null),
                        "attachment_ids[0]", ValidationReason.REQUIRED),
                part("an attachment listed twice", List.of(item("a", "PASS")), List.of("same", "same"), "attachment_ids",
                        ValidationReason.LISTED_TWICE));
    }

    private static Arguments part(String name,
            java.util.function.Function<String, @Nullable List<@Nullable TargetInput>> targets,
            String path, ValidationReason reason) {
        return Arguments.of(name, targets, List.of(item("a", "PASS")), null, path, reason);
    }

    private static Arguments part(String name, @Nullable List<@Nullable ItemInput> items,
            @Nullable List<@Nullable String> attachments, String path, ValidationReason reason) {
        java.util.function.Function<String, @Nullable List<@Nullable TargetInput>> onIssue = issue -> List.of(
                new TargetInput("issue", issue));
        return Arguments.of(name, onIssue, items, attachments, path, reason);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8808")
    @ParameterizedTest(name = "{0}")
    @MethodSource("malformedParts")
    @DisplayName("VER-15: a missing, blank, malformed, too long or repeated part of a record (target, item, evidence) is refused under its own path before anything is written")
    void malformedPartsAreRefused(String name,
            java.util.function.Function<String, @Nullable List<@Nullable TargetInput>> targets,
            @Nullable List<@Nullable ItemInput> items, @Nullable List<@Nullable String> attachments, String path,
            ValidationReason reason, Scenario s) {
        String issue = s.newIssue("i").id();

        LedgerException failure = Expect.failure(() -> s.bean(RecordVerificationService.class).recordVerification(
                Scenario.AUTHOR, new RecordVerificationCommand(Scenario.uuid(), s.projectId(), targets.apply(issue),
                        "Ran the checks of the change.", items, "PASS", Scenario.REASON, null, null, attachments)),
                ValidationCode.VALIDATION_FAILED);

        assertThat(Expect.firstIssue(failure).path()).isEqualTo(path);
        assertThat(Expect.firstIssue(failure).reason()).isEqualTo(reason);
        assertThat(s.verificationCountInProject()).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10349")
    @Test
    @DisplayName("VER-15: one record holds 51 targets, 201 items and 21 pieces of evidence")
    void aRecordOfManyThings(Scenario s) {
        List<TargetInput> targets = IntStream.rangeClosed(1, 51)
                .mapToObj(i -> new TargetInput("issue", s.newIssue("issue " + i).id())).toList();
        List<ItemInput> items = IntStream.rangeClosed(1, 201).mapToObj(i -> item("item " + i, "PASS")).toList();
        List<String> evidence = Stream.generate(() -> s.ctx().tx(() -> ArchivedAttachment.seed(
                s.bean(AttachmentRepository.class), Scenario.AUTHOR))).limit(21).toList();

        RecordVerificationResult recorded = s.bean(RecordVerificationService.class).recordVerification(Scenario.AUTHOR,
                new RecordVerificationCommand(Scenario.uuid(), s.projectId(), List.copyOf(targets), "Ran the whole suite once.",
                        List.copyOf(items), "PASS", Scenario.REASON, null, null, List.copyOf(evidence)));

        var detail = s.bean(VerificationReadService.class).detail(recorded.id());
        assertThat(detail.targets()).hasSize(51);
        assertThat(detail.items()).hasSize(201);
        assertThat(detail.attachmentIds()).containsExactlyInAnyOrderElementsOf(evidence);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8809")
    @Test
    @DisplayName("VER-16: a blank time of the check reads as the time of the record, and an empty evidence list as no evidence")
    void blankTimeAndNoEvidence(Scenario s) {
        String issue = s.newIssue("i").id();

        RecordVerificationResult recorded = s.bean(RecordVerificationService.class).recordVerification(Scenario.AUTHOR,
                new RecordVerificationCommand(Scenario.uuid(), s.projectId(), List.of(new TargetInput("issue", issue)),
                        "Read the proof against the manuscript.", List.of(item("the proof", "PASS")), "PASS",
                        Scenario.REASON, " ", null, List.of()));

        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM verification WHERE id = ? AND performed_at = recorded_at").param(recorded.id()).query(Long.class).single()).isOne();
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM verification_evidence WHERE verification_id = ?").param(recorded.id()).query(Long.class).single()).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8810")
    @Test
    @DisplayName("VER-16: a passing result over passing and not-applicable items, and a failing result over passing items, are accepted (D17)")
    void consistentResults(Scenario s) {
        String issue = s.newIssue("i").id();
        RecordVerificationService service = s.bean(RecordVerificationService.class);
        List<TargetInput> target = List.of(new TargetInput("issue", issue));

        assertThat(service.recordVerification(Scenario.AUTHOR, verification(s, "PASS", target,
                List.of(item("a", "PASS"), item("b", "NA")))).result()).isEqualTo("PASS");
        assertThat(service.recordVerification(Scenario.AUTHOR, verification(s, "FAIL", target,
                List.of(item("a", "PASS")))).result()).isEqualTo("FAIL");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8811")
    @Test
    @DisplayName("VER-17: a target of another project, a missing target, a target listed twice, another author's attachment and a time in the future are refused")
    void refusals(Scenario s) {
        RecordVerificationService service = s.bean(RecordVerificationService.class);
        String issue = s.newIssue("i").id();
        String other = s.otherProject();
        s.grant(Scenario.AUTHOR, other, "issue");
        String foreign = s.bean(org.veridger.application.write.SaveService.class).save(Scenario.AUTHOR,
                s.create("issue", null, withProject(s.issueFields("x"), other))).id();

        LedgerException otherProject = Expect.failure(() -> service.recordVerification(Scenario.AUTHOR, verification(s,
                "PASS", List.of(new TargetInput("issue", issue), new TargetInput("issue", foreign)),
                List.of(item("a", "PASS")))), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(otherProject).reason()).isEqualTo(ValidationReason.TARGET_IN_OTHER_PROJECT);
        assertThat(Expect.firstIssue(otherProject).path()).isEqualTo("targets[1].id");
        Expect.fails(() -> service.recordVerification(Scenario.AUTHOR, verification(s, "PASS",
                List.of(new TargetInput("task", s.code() + "-T-9999")), List.of(item("a", "PASS")))), LookupCode.NOT_FOUND);
        assertThat(Expect.firstIssue(Expect.failure(() -> service.recordVerification(Scenario.AUTHOR, verification(s,
                "PASS", List.of(new TargetInput("issue", issue), new TargetInput("issue", issue)),
                List.of(item("a", "PASS")))), ValidationCode.VALIDATION_FAILED)).reason())
                .isEqualTo(ValidationReason.LISTED_TWICE);
        String theirs = s.archivedAttachment(Scenario.REVIEWER);
        Expect.fails(() -> service.recordVerification(Scenario.AUTHOR, new RecordVerificationCommand(Scenario.uuid(),
                s.projectId(), List.of(new TargetInput("issue", issue)), "m", List.of(item("a", "PASS")), "PASS",
                Scenario.REASON, null, null, List.of(theirs))), LookupCode.ARTIFACT_NOT_FOUND);
        assertThat(Expect.firstIssue(Expect.failure(() -> service.recordVerification(Scenario.AUTHOR,
                new RecordVerificationCommand(Scenario.uuid(), s.projectId(), List.of(new TargetInput("issue", issue)), "m",
                        List.of(item("a", "PASS")), "PASS", Scenario.REASON, "2999-01-01T00:00:00Z", null, null)),
                ValidationCode.VALIDATION_FAILED)).reason()).isEqualTo(ValidationReason.MUST_NOT_BE_IN_FUTURE);
        assertThat(s.verificationCountInProject()).isZero();
    }

    private static java.util.Map<String, String> withProject(java.util.Map<String, String> fields, String project) {
        java.util.Map<String, String> copy = new java.util.LinkedHashMap<>(fields);
        copy.put("project_id", project);
        return copy;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8812")
    @Test
    @DisplayName("VER-18: the same operation key with another item is a conflict and writes nothing")
    void anotherItemUnderTheSameKeyIsAConflict(Scenario s) {
        String issue = s.newIssue("i").id();
        RecordVerificationService service = s.bean(RecordVerificationService.class);
        RecordVerificationCommand command = verification(s, "PASS", List.of(new TargetInput("issue", issue)),
                List.of(item("a", "PASS")));

        service.recordVerification(Scenario.AUTHOR, command);
        Expect.fails(() -> service.recordVerification(Scenario.AUTHOR, new RecordVerificationCommand(
                command.operationKey(), command.projectId(), command.targets(), command.methodSummary(),
                List.of(new ItemInput("a", "ran it", "it works", "it fails", "PASS")), command.result(), command.reason(),
                null, command.environment(), null)), ConflictCode.OPERATION_CONFLICT);
        assertThat(s.verificationCountInProject()).isEqualTo(1);
    }

    // ---- retraction ----

    static void retract(Scenario s, String actor, long historyId) {
        s.bean(CorrectService.class).correct(actor, new CorrectCommand(Scenario.uuid(), historyId,
                "Recorded against the wrong issue by mistake."));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8813")
    @Test
    @DisplayName("VER-19: a correction of the CREATE row retracts the record (reason, who, the correction row); it cannot be retracted twice nor by a caller without the grant")
    void retraction(Scenario s) {
        String issue = s.newIssue("i").id();
        RecordVerificationResult record = verify(s, "PASS", HistoryEntity.ISSUE, issue);
        Expect.fails(() -> retract(s, Scenario.ISSUE_ONLY, record.historyId()), TrustCode.SESSION_NOT_GRANTED);

        var correction = s.bean(CorrectService.class).correct(Scenario.AUTHOR, new CorrectCommand(Scenario.uuid(),
                record.historyId(), "Recorded against the wrong issue by mistake."));

        VerificationReadService.Detail detail = s.bean(VerificationReadService.class).detail(record.id());
        VerificationReadService.RetractionView retraction = Objects.requireNonNull(detail.retraction());
        assertThat(retraction.historyId()).isEqualTo(correction.historyId());
        assertThat(retraction.reason()).isEqualTo("Recorded against the wrong issue by mistake.");
        assertThat(retraction.retractedBy()).isEqualTo(Scenario.AUTHOR);
        assertThat(s.historyRow(correction.historyId()).op()).isEqualTo(HistoryOp.CORRECT);
        assertThat(s.changes(correction.historyId()).entries().get("retracted").after()).isEqualTo("true");
        Expect.fails(() -> retract(s, Scenario.AUTHOR, record.historyId()), TransitionCode.NOTHING_CHANGES);
        Expect.fails(() -> s.bean(CorrectService.class).correct(Scenario.AUTHOR, new CorrectCommand(Scenario.uuid(),
                correction.historyId(), Scenario.REASON)), TransitionCode.NOTHING_CHANGES);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8814")
    @Test
    @DisplayName("VER-20: a batch retracts a record once (its retraction row names the correction row of the batch); twice in one batch is refused")
    void retractionInABatch(Scenario s) {
        String issue = s.newIssue("i").id();
        RecordVerificationResult record = verify(s, "PASS", HistoryEntity.ISSUE, issue);

        Expect.fails(() -> s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), List.of(
                new BatchOpInput.Correct(record.historyId(), Scenario.REASON, null),
                new BatchOpInput.Correct(record.historyId(), Scenario.REASON, null))), TransitionCode.NOTHING_CHANGES);
        var result = s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), List.of(
                new BatchOpInput.Correct(record.historyId(), Scenario.REASON, null)));

        long correction = ((org.veridger.application.write.WriteResult.CorrectResult) result.results().getFirst())
                .historyId();
        assertThat(repo(s).retraction(record.id()).orElseThrow().historyId()).isEqualTo(correction);
    }

    // ---- domain-neutral examples (acceptance 4) ----

    static Stream<Arguments> domains() {
        return Stream.of(
                Arguments.of("code", "Ran the unit and integration tests of the module on a local database.",
                        "Windows 11, JDK 25, PostgreSQL 18", List.of(
                                new ItemInput("unit tests", "gradle test", "0 failed of 412", "0 failed of 412", "PASS"),
                                new ItemInput("static analysis", "local scan", "0 new issues", "0 new issues", "PASS"))),
                Arguments.of("publishing", "Proofread chapter 3 against the house style guide, second pass.",
                        "printed proof, style guide 2026 edition", List.of(
                                new ItemInput("spelling", "read aloud", "no errors", "2 found, fixed", "PASS"),
                                new ItemInput("citations", "checked each against the bibliography", "all resolve",
                                        "all resolve", "PASS"),
                                new ItemInput("index", null, null, null, "NA"))),
                Arguments.of("video", "Reviewed the final cut on the reference monitor.",
                        "editing suite B, calibrated monitor", List.of(
                                new ItemInput("audio levels", "loudness meter", "-23 LUFS", "-22.8 LUFS", "PASS"),
                                new ItemInput("subtitles in sync", "watched every cue", "within 2 frames",
                                        "cue 41 late by 6 frames", "FAIL"))));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8815")
    @ParameterizedTest(name = "{0}")
    @MethodSource("domains")
    @DisplayName("VER-21: records of any field (code, publishing, video) are written and read back as they were given")
    void anyField(String field, String method, String environment, List<ItemInput> items, Scenario s) {
        String task = s.newTask(field + " deliverable").id();
        boolean failed = items.stream().anyMatch(i -> "FAIL".equals(i.outcome()));

        RecordVerificationResult recorded = s.bean(RecordVerificationService.class).recordVerification(Scenario.AUTHOR,
                new RecordVerificationCommand(Scenario.uuid(), s.projectId(), List.of(new TargetInput("task", task)),
                        method, items, failed ? "FAIL" : "PASS", Scenario.REASON, null, environment, null));

        VerificationReadService reads = s.bean(VerificationReadService.class);
        VerificationReadService.Detail detail = reads.detail(recorded.id());
        assertThat(detail.methodSummary()).isEqualTo(method);
        assertThat(detail.environment()).isEqualTo(environment);
        assertThat(detail.items().stream().map(VerificationReadService.ItemView::what).toList())
                .containsExactlyElementsOf(items.stream().<String>map(i -> Objects.requireNonNull(i.what())).toList());
        assertThat(detail.items()).extracting(VerificationReadService.ItemView::actual)
                .containsExactlyElementsOf(items.stream().map(ItemInput::actual).toList());
        VerificationReadService.ForTarget state = reads.forTarget(HistoryEntity.TASK, task, s.projectId(), 5);
        VerificationReadService.Summary latest = Objects.requireNonNull(state.latest());
        assertThat(latest.id()).isEqualTo(recorded.id());
        assertThat(state.status()).isEqualTo(failed ? "LATEST_FAILED" : "PASSED");
        assertThat(latest.items()).isEqualTo(items.size());
        assertThat(latest.failed()).isEqualTo(failed ? 1 : 0);
    }

    // ---- reads ----

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8816")
    @Test
    @DisplayName("VER-22: the list merges records and waived completions newest first, filters by result, kind, target, actor and time, counts each kind, and pages with a cursor of its filters")
    void listAndFilters(Scenario s) {
        s.requireVerification();
        VerificationReadService reads = s.bean(VerificationReadService.class);
        String a = target(s, HistoryEntity.TASK);
        String b = target(s, HistoryEntity.ISSUE);
        RecordVerificationResult passed = verify(s, "PASS", HistoryEntity.TASK, a);
        s.ctx().clock().set(s.ctx().clock().instant().plusSeconds(60));
        RecordVerificationResult failed = verify(s, "FAIL", HistoryEntity.ISSUE, b);
        s.ctx().clock().set(s.ctx().clock().instant().plusSeconds(60));
        RecordVerificationResult retracted = verify(s, "PASS", HistoryEntity.ISSUE, b);
        retract(s, Scenario.AUTHOR, retracted.historyId());
        s.ctx().clock().set(s.ctx().clock().instant().plusSeconds(60));
        long waived = completeAsOwner(s, HistoryEntity.ISSUE, b, WAIVER);

        VerificationReadService.ListPage all = reads.list(query(s.projectId(), null, null, null, null));
        assertThat(all.rows()).extracting(r -> r.id() == null ? "W" + r.historyId() : r.id())
                .containsExactly("W" + waived, retracted.id(), failed.id(), passed.id());
        assertThat(all.passed()).isEqualTo(1);
        assertThat(all.failed()).isEqualTo(1);
        assertThat(all.retracted()).isEqualTo(1);
        assertThat(all.waived()).isEqualTo(1);
        assertThat(all.rows().getFirst().reason()).isEqualTo(WAIVER);
        assertThat(all.rows().getFirst().kind()).isEqualTo("waiver");
        assertThat(all.rows().get(1).retracted()).isTrue();
        assertThat(all.rows().get(3).targets()).extracting(VerificationReadService.TargetView::id).containsExactly(a);

        assertThat(ids(reads.list(query(s.projectId(), null, null, "PASS", null)))).containsExactly(passed.id());
        assertThat(ids(reads.list(query(s.projectId(), null, null, "FAIL", null)))).containsExactly(failed.id());
        assertThat(ids(reads.list(query(s.projectId(), null, null, "RETRACTED", null))))
                .containsExactly(retracted.id());
        assertThat(reads.list(query(s.projectId(), null, null, "WAIVED", null)).rows()).hasSize(1);
        assertThat(ids(reads.list(query(s.projectId(), a, null, null, null)))).containsExactly(passed.id());
        assertThat(reads.list(query(s.projectId(), null, "issue", null, null)).rows()).hasSize(3);
        assertThat(reads.list(query(s.projectId(), null, "task", null, Scenario.AUTHOR)).rows()).hasSize(1);
        assertThat(reads.list(new VerificationReadService.Query(s.projectId(), null, null, null, null,
                "2999-01-01T00:00:00Z", null, null, null)).rows()).isEmpty();
        assertThat(reads.list(new VerificationReadService.Query(s.projectId(), null, null, null, null, null,
                "2000-01-01T00:00:00Z", null, null)).rows()).isEmpty();

        List<String> paged = new ArrayList<>();
        String cursor = null;
        do {
            VerificationReadService.ListPage page = reads.list(new VerificationReadService.Query(s.projectId(), null, null,
                    null, null, null, null, 1, cursor));
            page.rows().forEach(r -> paged.add(r.id() == null ? "W" + r.historyId() : r.id()));
            cursor = page.nextCursor();
        } while (cursor != null);
        assertThat(paged).containsExactly("W" + waived, retracted.id(), failed.id(), passed.id());
        String firstCursor = reads.list(new VerificationReadService.Query(s.projectId(), null, null, null, null, null, null,
                1, null)).nextCursor();
        Expect.refused(() -> reads.list(new VerificationReadService.Query(s.projectId(), null, null, "PASS", null, null,
                null, 1, firstCursor)), "cursor", ValidationReason.CURSOR_OTHER_FILTERS);
        Expect.fails(() -> reads.list(query("no-such-project", null, null, null, null)), LookupCode.NOT_FOUND);
        // a blank project reads every project: the target narrows the list
        assertThat(ids(reads.list(query(" ", a, null, null, null)))).containsExactly(passed.id());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8817")
    @ParameterizedTest(name = "position {0} / {1}")
    @MethodSource("damagedPositions")
    @DisplayName("VER-22: a cursor of the right filters whose position is not a time with a kind (V or W), or a waiver position without a row number, is refused as damaged")
    void damagedCursors(String sortKey, String id, Scenario s) {
        VerificationReadService reads = s.bean(VerificationReadService.class);
        String cursor = s.bean(org.veridger.application.read.Cursors.class).encode(
                org.veridger.domain.value.PageCursor.Kind.VERIFICATIONS,
                new org.veridger.database.repository.VerificationQueryRepository.Filter(s.projectId(), null, List.of(), null,
                        List.of(),
                        null, null, false), sortKey, id);

        LedgerException failure = Expect.failure(() -> reads.list(new VerificationReadService.Query(s.projectId(), null,
                null, null, null, null, null, 1, cursor)), ValidationCode.VALIDATION_FAILED);

        assertThat(Expect.firstIssue(failure).reason()).isEqualTo(ValidationReason.CURSOR_DAMAGED);
    }

    static Stream<Arguments> damagedPositions() {
        return Stream.of(Arguments.of(null, "X-VER-0001"), Arguments.of("V", "X-VER-0001"), Arguments.of("12X", "X-VER-0001"),
                Arguments.of("tenV", "X-VER-0001"), Arguments.of("12W", "not-a-number"),
                Arguments.of("9999999999999999999V", "X-VER-0001"),
                Arguments.of("-9999999999999999999V", "X-VER-0001"),
                Arguments.of("-9223372036854775808V", "X-VER-0001"),
                Arguments.of("9223372036854775807V", "X-VER-0001"),
                Arguments.of("-62135596800000001V", "X-VER-0001"),
                Arguments.of("253402300800000000V", "X-VER-0001"));
    }

    private static VerificationReadService.Query query(@Nullable String project, @Nullable String target,
            @Nullable String kind, @Nullable String show, @Nullable String actor) {
        return new VerificationReadService.Query(project, target, kind, show, actor, null, null, null, null);
    }

    private static List<@Nullable String> ids(VerificationReadService.ListPage page) {
        return page.rows().stream().map(VerificationReadService.Row::id).toList();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8818")
    @Test
    @DisplayName("VER-23: the state of a target reads its latest standing record, its newest records with retracted ones, its count and its waivers")
    void stateOfATarget(Scenario s) {
        s.requireVerification();
        String task = target(s, HistoryEntity.TASK);
        VerificationReadService reads = s.bean(VerificationReadService.class);
        VerificationReadService.ForTarget none = reads.forTarget(HistoryEntity.TASK, task, s.projectId(), 4);
        assertThat(none.required()).isTrue();
        assertThat(none.enforced()).isTrue();
        assertThat(none.status()).isEqualTo("NONE");
        assertThat(none.latest()).isNull();
        assertThat(none.total()).isZero();

        List<String> ids = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            ids.add(verify(s, "PASS", HistoryEntity.TASK, task).id());
        }
        retract(s, Scenario.AUTHOR,
                Objects.requireNonNull(s.history(HistoryEntity.VERIFICATION, ids.getLast()).getFirst().id()));
        complete(s, Path.TRANSITION, HistoryEntity.TASK, task);

        VerificationReadService.ForTarget state = reads.forTarget(HistoryEntity.TASK, task, s.projectId(), 4);
        assertThat(state.status()).isEqualTo("PASSED");
        assertThat(Objects.requireNonNull(state.latest()).id()).isEqualTo(ids.get(3));
        List<String> newest = new ArrayList<>(ids.subList(1, 5));
        Collections.reverse(newest);
        assertThat(state.recent()).extracting(VerificationReadService.Summary::id).containsExactlyElementsOf(newest);
        assertThat(state.recent().getFirst().retracted()).isTrue();
        assertThat(state.total()).isEqualTo(5);
        assertThat(state.waivers()).isEmpty();
        String waivedTask = target(s, HistoryEntity.TASK);
        long waivedRow = completeAsOwner(s, HistoryEntity.TASK, waivedTask, WAIVER);
        assertThat(reads.forTarget(HistoryEntity.TASK, waivedTask, s.projectId(), 4).waivers())
                .extracting(VerificationReadService.WaiverView::historyId, VerificationReadService.WaiverView::reason,
                        VerificationReadService.WaiverView::toState)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(waivedRow, WAIVER, "COMPLETED"));

        VerificationReadService.ForTarget older = reads.forTarget(HistoryEntity.TASK, task, s.projectId(), 1);
        assertThat(Objects.requireNonNull(older.latest()).id()).isEqualTo(ids.get(3));
        assertThat(older.recent()).extracting(VerificationReadService.Summary::id).containsExactly(ids.get(4));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8819")
    @Test
    @DisplayName("VER-44: a batch that retracts the sole PASS record before transition or record_deliverable(mark_done=true) is refused with VERIFICATION_REQUIRED (NONE) and rolls back; retracting a latest FAIL does not bring the earlier PASS back (LATEST_FAILED), and with a new PASS in the batch the completion goes through")
    void sameBatchRetractionUpdatesVerificationGate(Scenario s) {
        s.requireVerification();
        BatchService batches = s.bean(BatchService.class);

        // 1. Retracting the sole PASS record before transition(RESOLVED) fails with NONE and rolls back the retraction
        String issueForTransition = target(s, HistoryEntity.ISSUE);
        RecordVerificationResult onlyPass = verify(s, "PASS", HistoryEntity.ISSUE, issueForTransition);
        LedgerException transitionFailure = Expect.failure(() -> batches.batch(Scenario.AUTHOR, Scenario.uuid(), List.of(
                new BatchOpInput.Correct(onlyPass.historyId(), "Retracting the sole passing record in batch.", null),
                new BatchOpInput.Transition("issue", issueForTransition, s.issue(issueForTransition).version(), "RESOLVED",
                        Scenario.REASON, Scenario.EVIDENCE, null, null, s.archivedAttachment(Scenario.AUTHOR)))),
                TransitionCode.VERIFICATION_REQUIRED);
        assertThat(transitionFailure.args()).containsExactly("issue", issueForTransition, "NONE", "-");
        assertThat(s.issue(issueForTransition).status().name()).isEqualTo("OPEN");
        assertThat(repo(s).retraction(onlyPass.id())).as("rolled-back batch leaves no retraction").isEmpty();

        // 2. Retracting the sole PASS record before record_deliverable(mark_done=true) also fails with NONE
        String taskForDeliverable = target(s, HistoryEntity.TASK);
        RecordVerificationResult taskPass = verify(s, "PASS", HistoryEntity.TASK, taskForDeliverable);
        LedgerException deliverableFailure = Expect.failure(() -> batches.batch(Scenario.AUTHOR, Scenario.uuid(), List.of(
                new BatchOpInput.Correct(taskPass.historyId(), "Retracting the sole task pass in batch.", null),
                new BatchOpInput.RecordDeliverable("task", taskForDeliverable, "code_change", Scenario.ref('d'),
                        Scenario.REASON, "repo/e2e", "Deliverable after same-batch retraction", null, null, null, true,
                        s.archivedAttachment(Scenario.AUTHOR), null, s.task(taskForDeliverable).version()))),
                TransitionCode.VERIFICATION_REQUIRED);
        assertThat(deliverableFailure.args()).containsExactly("task", taskForDeliverable, "NONE", "-");
        assertThat(s.task(taskForDeliverable).state().name()).isEqualTo("PLANNED");
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM deliverable WHERE target_id = ?").param(taskForDeliverable).query(Long.class).single()).isZero();
        assertThat(repo(s).retraction(taskPass.id())).isEmpty();

        // 3. Retracting the latest FAIL record does not bring the earlier PASS back: the work has to pass again
        String failedLast = target(s, HistoryEntity.ISSUE);
        verify(s, "PASS", HistoryEntity.ISSUE, failedLast);
        RecordVerificationResult latestFail = verify(s, "FAIL", HistoryEntity.ISSUE, failedLast);
        BatchOpInput retracting = new BatchOpInput.Correct(latestFail.historyId(), "Retracting mistaken failure in batch.", null);
        BatchOpInput completing = new BatchOpInput.Transition("issue", failedLast, s.issue(failedLast).version(), "RESOLVED",
                Scenario.REASON, Scenario.EVIDENCE, null, null, s.archivedAttachment(Scenario.AUTHOR));
        LedgerException withoutNewPass = Expect.failure(() -> batches.batch(Scenario.AUTHOR, Scenario.uuid(),
                List.of(retracting, completing)), TransitionCode.VERIFICATION_REQUIRED);
        assertThat(withoutNewPass.args()).containsExactly("issue", failedLast, "LATEST_FAILED", latestFail.id());
        assertThat(repo(s).retraction(latestFail.id())).isEmpty();

        batches.batch(Scenario.AUTHOR, Scenario.uuid(), List.of(retracting,
                new BatchOpInput.RecordVerification(s.projectId(), List.of(new TargetInput("issue", failedLast)),
                        "Checked again.", List.of(item("the check that failed", "PASS")), "PASS", Scenario.REASON, null, null,
                        null), completing));
        assertThat(s.issue(failedLast).status().name()).isEqualTo("RESOLVED");
        assertThat(repo(s).retraction(latestFail.id())).isPresent();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8820")
    @Test
    @DisplayName("VER-45: moving a free-text task from a project with higher ver_no (PASS) to a project with lower ver_no (FAIL) never hides the newer FAIL on completion, forTarget, recent, or latest_only, also once the FAIL is retracted, until a new record passes")
    void crossProjectTaskMoveUsesGlobalRecordingOrder(Scenario s) {
        s.requireVerification();
        String other = s.otherProject();
        s.setVerificationRequired(other, true);
        s.grant(Scenario.AUTHOR, other, "task");
        s.grant(Scenario.AUTHOR, other, "deliverable");
        s.grant(Scenario.AUTHOR, other, "verification_record");

        // Advance source project's ver_no above 1 so its PASS gets ver_no = 2 while destination project starts at ver_no = 1
        String dummy = s.newTask("advance source ver_no").id();
        verify(s, "PASS", HistoryEntity.TASK, dummy);

        String movedTask = "move-task-" + Scenario.uuid().substring(0, 8);
        s.bean(org.veridger.application.write.SaveService.class).save(Scenario.AUTHOR,
                s.create("task", movedTask, s.taskFields("moved task")));
        RecordVerificationResult oldPass = verify(s, "PASS", HistoryEntity.TASK, movedTask);
        assertThat(oldPass.id()).endsWith("-VER-0002");

        // Move task to destination project and record FAIL (ver_no = 1) at the exact same clock instant
        s.bean(org.veridger.application.write.SaveService.class).save(Scenario.AUTHOR,
                s.edit("task", movedTask, 1L, java.util.Map.of("project_id", other)));
        RecordVerificationResult newerFail = s.bean(RecordVerificationService.class).recordVerification(Scenario.AUTHOR,
                new RecordVerificationCommand(Scenario.uuid(), other, List.of(new TargetInput("task", movedTask)),
                        "Checked after moving to destination project.", List.of(item("post-move check", "FAIL")),
                        "FAIL", Scenario.REASON, null, "local workstation", null));
        assertThat(newerFail.id()).endsWith("-VER-0001");

        // 1. Completion via transition and deliverable must fail with LATEST_FAILED naming newerFail
        LedgerException transFail = Expect.failure(() -> s.bean(TransitionService.class).transition(Scenario.AUTHOR,
                new TransitionCommand(Scenario.uuid(), "task", movedTask, s.task(movedTask).version(), "COMPLETED",
                        Scenario.REASON, Scenario.EVIDENCE, null, null, s.archivedAttachment(Scenario.AUTHOR), null,
                        null, null, null, null)),
                TransitionCode.VERIFICATION_REQUIRED);
        assertThat(transFail.args()).containsExactly("task", movedTask, "LATEST_FAILED", newerFail.id());

        LedgerException delivFail = Expect.failure(() -> s.bean(RecordDeliverableService.class).recordDeliverable(
                Scenario.AUTHOR, s.withEvidence(Scenario.AUTHOR, s.justRead(deliverable("task", movedTask, 'm', true)))),
                TransitionCode.VERIFICATION_REQUIRED);
        assertThat(delivFail.args()).containsExactly("task", movedTask, "LATEST_FAILED", newerFail.id());

        // 2. forTarget and recent order newerFail first despite lower ver_no
        VerificationReadService reads = s.bean(VerificationReadService.class);
        VerificationReadService.ForTarget state = reads.forTarget(HistoryEntity.TASK, movedTask, other, 5);
        assertThat(state.status()).isEqualTo("LATEST_FAILED");
        assertThat(Objects.requireNonNull(state.latest()).id()).isEqualTo(newerFail.id());
        assertThat(state.recent()).extracting(VerificationReadService.Summary::id)
                .containsExactly(newerFail.id(), oldPass.id());

        // 3. list(latest_only=true) returns ONLY newerFail across all projects and excludes stale oldPass in source project
        VerificationReadService.ListPage latestAll = reads.list(new VerificationReadService.Query(
                null, movedTask, null, null, null, null, null, 20, null, true));
        assertThat(ids(latestAll)).containsExactly(newerFail.id());
        VerificationReadService.ListPage latestSource = reads.list(new VerificationReadService.Query(
                s.projectId(), movedTask, null, null, null, null, null, 20, null, true));
        assertThat(latestSource.rows()).isEmpty();

        // 4. Retracting newerFail does not bring oldPass back, for the completion and for what the reads say of it
        retract(s, Scenario.AUTHOR, newerFail.historyId());
        assertThat(Expect.failure(() -> complete(s, Path.TRANSITION, HistoryEntity.TASK, movedTask),
                TransitionCode.VERIFICATION_REQUIRED).args())
                .containsExactly("task", movedTask, "LATEST_FAILED", newerFail.id());
        VerificationReadService.ForTarget retracted = reads.forTarget(HistoryEntity.TASK, movedTask, other, 5);
        assertThat(retracted.status()).isEqualTo("LATEST_FAILED");
        VerificationReadService.Summary standing = Objects.requireNonNull(retracted.latest());
        assertThat(standing.id()).isEqualTo(newerFail.id());
        assertThat(standing.retracted()).isTrue();
        assertThat(ids(reads.list(new VerificationReadService.Query(null, movedTask, null, null, null, null, null, 20, null,
                true)))).containsExactly(newerFail.id());

        s.bean(RecordVerificationService.class).recordVerification(Scenario.AUTHOR,
                new RecordVerificationCommand(Scenario.uuid(), other, List.of(new TargetInput("task", movedTask)),
                        "Checked again after the retraction.", List.of(item("post-move check", "PASS")),
                        "PASS", Scenario.REASON, null, "local workstation", null));
        assertThat(reads.forTarget(HistoryEntity.TASK, movedTask, other, 5).status()).isEqualTo("PASSED");
        complete(s, Path.TRANSITION, HistoryEntity.TASK, movedTask);
        assertThat(s.task(movedTask).state().name()).isEqualTo("COMPLETED");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8821")
    @Test
    @DisplayName("VER-46: moving a free-text specification across projects preserves global recording order in forTarget and latest_only, and a batch with records across a project move honors exact in-batch sequence")
    void crossProjectSpecMoveAndSameBatchSequence(Scenario s) {
        s.requireVerification();
        String other = s.otherProject();
        s.setVerificationRequired(other, true);
        s.grant(Scenario.AUTHOR, other, "spec");
        s.grant(Scenario.AUTHOR, other, "task");
        s.grant(Scenario.AUTHOR, other, "verification_record");

        // Advance source project ver_no so source PASS > destination FAIL ver_no
        verify(s, "PASS", HistoryEntity.TASK, s.newTask("bump ver_no").id());

        String movedSpec = "move-spec-" + Scenario.uuid().substring(0, 8);
        s.bean(org.veridger.application.write.SaveService.class).save(Scenario.AUTHOR,
                s.create("spec", movedSpec, s.specFields("moved spec")));
        RecordVerificationResult specPass = verify(s, "PASS", HistoryEntity.SPEC, movedSpec);
        s.bean(org.veridger.application.write.SaveService.class).save(Scenario.AUTHOR,
                s.edit("spec", movedSpec, 1L, java.util.Map.of("project_id", other)));
        RecordVerificationResult specFail = s.bean(RecordVerificationService.class).recordVerification(Scenario.AUTHOR,
                new RecordVerificationCommand(Scenario.uuid(), other, List.of(new TargetInput("spec", movedSpec)),
                        "Spec check after move.", List.of(item("spec check", "FAIL")),
                        "FAIL", Scenario.REASON, null, null, null));

        VerificationReadService reads = s.bean(VerificationReadService.class);
        VerificationReadService.ForTarget specState = reads.forTarget(HistoryEntity.SPEC, movedSpec, other, 5);
        assertThat(specState.status()).isEqualTo("LATEST_FAILED");
        assertThat(Objects.requireNonNull(specState.latest()).id()).isEqualTo(specFail.id());
        assertThat(specState.recent()).extracting(VerificationReadService.Summary::id)
                .containsExactly(specFail.id(), specPass.id());
        assertThat(ids(reads.list(new VerificationReadService.Query(
                null, movedSpec, "spec", null, null, null, null, 20, null, true))))
                .containsExactly(specFail.id());

        // In one batch: PASS in source (higher ver_no), then move to other, then FAIL in other (lower ver_no), then COMPLETED -> must refuse!
        String batchTask = "batch-move-" + Scenario.uuid().substring(0, 8);
        s.bean(org.veridger.application.write.SaveService.class).save(Scenario.AUTHOR,
                s.create("task", batchTask, s.taskFields("batch moved task")));
        LedgerException batchFail = Expect.failure(() -> s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(),
                List.of(
                        new BatchOpInput.RecordVerification(s.projectId(), List.of(new TargetInput("task", batchTask)),
                                "Pass before move.", List.of(item("pre-move", "PASS")), "PASS", Scenario.REASON, null, null, null),
                        new BatchOpInput.Save("task",
                                org.veridger.application.support.Fields.of(java.util.Map.of("project_id", other)),
                                Scenario.REASON, batchTask, 1L),
                        new BatchOpInput.RecordVerification(other, List.of(new TargetInput("task", batchTask)),
                                "Fail after move.", List.of(item("post-move", "FAIL")), "FAIL", Scenario.REASON, null, null, null),
                        new BatchOpInput.Transition("task", batchTask, 2L, "COMPLETED", Scenario.REASON, Scenario.EVIDENCE,
                                null, null, s.archivedAttachment(Scenario.AUTHOR)))),
                TransitionCode.VERIFICATION_REQUIRED);
        assertThat(batchFail.args().get(2)).isEqualTo("LATEST_FAILED");
        assertThat(s.task(batchTask).state().name()).isEqualTo("PLANNED");
    }
}
