// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.veridger.testing.Refusals.refusal;

import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.history.HistoryKey;
import org.veridger.application.json.LedgerJson;
import org.veridger.application.support.Expect;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.write.RecordDeliverableCommand;
import org.veridger.application.write.RecordDeliverableService;
import org.veridger.application.write.ReviewService;
import org.veridger.application.write.WriteResult.RecordDeliverableResult;
import org.veridger.application.write.WriteResult.SaveResult;
import org.veridger.database.repository.DeliverableRepository;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.rule.CheckResult;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.rule.TaskState;
import org.veridger.domain.value.CodeValue;
import tools.jackson.databind.json.JsonMapper;

/**
 * Universal deliverable recording and check amendments across issues, specifications, and tasks.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class DeliverableTest {

    private static RecordDeliverableCommand cmd(String targetEntity, String targetId, String ref,
            @Nullable String checkRef, @Nullable String checkResult, @Nullable String checkedAt,
            @Nullable Boolean mark) {
        return new RecordDeliverableCommand(Scenario.uuid(), targetEntity, targetId, "code_change", ref,
                Scenario.REASON, "repo/e2e", "Deliverable summary", checkRef, checkResult, checkedAt, mark);
    }

    private RecordDeliverableResult record(Scenario s, String actor, RecordDeliverableCommand command) {
        return s.bean(RecordDeliverableService.class).recordDeliverable(actor, s.withEvidence(actor, command));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8205")
    @Test
    @DisplayName("DLV-01: recording a deliverable on an OPEN issue moves it to RESOLVED and assigns owner")
    void dlv01_firstIssueDeliverable(Scenario s) {
        SaveResult i = s.newIssue("i");
        RecordDeliverableResult result = record(s, Scenario.AUTHOR,
                s.justRead(cmd("issue", i.id(), Scenario.ref('a'), null, null, null, true)));
        assertThat(result.targetState()).isEqualTo("RESOLVED");
        assertThat(result.ownerActorId()).isEqualTo(Scenario.AUTHOR);
        assertThat(result.version()).isEqualTo(2);
        assertThat(result.transitionHistoryId()).isNotNull().isGreaterThan(result.historyId());
        assertThat(s.issue(i.id()).status()).isEqualTo(IssueStatus.RESOLVED);
        Map<?, ?> keys = new JsonMapper().readValue(s.bean(LedgerJson.class).write(result).text(), Map.class);
        assertThat(keys.keySet()).isEqualTo(Set.of("status", "target_entity", "target_id", "deliverable_id",
                "target_state", "owner_actor_id", "version", "history_id", "transition_history_id", "author",
                "login"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8206")
    @ParameterizedTest
    @EnumSource(DeliverableTarget.class)
    @DisplayName("a recorded deliverable that is sent again with new check facts and mark_done=true is amended and completes its target")
    void anAmendedDeliverableCompletesItsTarget(DeliverableTarget kind, Scenario s) {
        SaveResult target = open(s, kind);
        String entity = kind.token();
        String creator = s.actorWith("deliverable_create");
        String updater = s.actorWith("deliverable_update", kind.historyEntity().updateScope().token());
        var reference = Scenario.ref('a');
        var added = record(s, creator, cmd(entity, target.id(), reference, "check", "failed", null, false));
        var amended = record(s, updater, s.justRead(cmd(entity, target.id(), reference, "check", "passed", null, true)));
        assertThat(amended.deliverableId()).isEqualTo(added.deliverableId());
        assertThat(amended.targetState()).isEqualTo(done(kind));
        assertThat(amended.ownerActorId()).isEqualTo(updater);
        assertThat(s.historyRow(amended.historyId()).op()).isEqualTo(HistoryOp.EDIT);
        assertThat(s.historyRow(Objects.requireNonNull(amended.transitionHistoryId())).toState()).isEqualTo(done(kind));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10068")
    @ParameterizedTest
    @EnumSource(DeliverableTarget.class)
    @DisplayName("a recorded deliverable that is sent again with mark_done=true and nothing new completes its target once")
    void aRecordedDeliverableCompletesItsTarget(DeliverableTarget kind, Scenario s) {
        SaveResult target = open(s, kind);
        var reference = Scenario.ref('a');
        var added = record(s, Scenario.AUTHOR, cmd(kind.token(), target.id(), reference, null, null, null, false));

        var completed = record(s, Scenario.AUTHOR, s.justRead(cmd(kind.token(), target.id(), reference, null, null, null, true)));

        assertThat(completed.deliverableId()).isEqualTo(added.deliverableId());
        assertThat(completed.targetState()).isEqualTo(done(kind));
        assertThat(completed.transitionHistoryId()).isNotNull().isEqualTo(completed.historyId());
        assertThat(s.historyRow(completed.historyId()).toState()).isEqualTo(done(kind));
        assertThat(s.bean(DeliverableRepository.class).findByTargetEntityAndTargetIdOrderById(kind, target.id())).hasSize(1);
        Expect.fails(() -> record(s, Scenario.AUTHOR, s.justRead(cmd(kind.token(), target.id(), reference, null, null, null, true))),
                TransitionCode.DELIVERABLE_ALREADY_RECORDED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10069")
    @ParameterizedTest
    @EnumSource(value = DeliverableTarget.class, names = {"ISSUE", "TASK"})
    @DisplayName("a deliverable that was recorded before is no way around the verification record")
    void aRecordedDeliverableNeedsTheVerificationToo(DeliverableTarget kind, Scenario s) {
        s.requireVerification();
        SaveResult target = open(s, kind);
        var reference = Scenario.ref('a');
        long version = record(s, Scenario.AUTHOR, cmd(kind.token(), target.id(), reference, null, null, null, false)).version();

        Expect.fails(() -> record(s, Scenario.AUTHOR, s.justRead(cmd(kind.token(), target.id(), reference, null, null, null, true))),
                TransitionCode.VERIFICATION_REQUIRED);
        assertThat(VerificationRuleTest.version(s, kind.historyEntity(), target.id())).isEqualTo(version);

        VerificationRuleTest.verify(s, "PASS", kind.historyEntity(), target.id());
        assertThat(record(s, Scenario.AUTHOR, s.justRead(cmd(kind.token(), target.id(), reference, null, null, null, true))).targetState())
                .isEqualTo(done(kind));
    }

    private static SaveResult open(Scenario s, DeliverableTarget kind) {
        return switch (kind) {
            case ISSUE -> s.newIssue("issue");
            case SPEC -> s.newSpec("spec");
            case TASK -> s.newTask("task");
        };
    }

    private static String done(DeliverableTarget kind) {
        return kind == DeliverableTarget.ISSUE ? "RESOLVED" : "COMPLETED";
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8207")
    @Test
    @DisplayName("DLV-02: check_result must be passed, failed, or cancelled, and requires check_ref")
    void dlv02_checkResultValidation(Scenario s) {
        SaveResult i = s.newIssue("i");
        ValidationException e = (ValidationException) Expect.failure(() -> record(s, Scenario.AUTHOR,
                cmd("issue", i.id(), Scenario.ref('a'), "check-1", "green", null, null)),
                ValidationCode.VALIDATION_FAILED);
        assertThat(e).satisfies(refusal("check_result", ValidationReason.UNKNOWN_VALUE, "green"));
        assertThat(e.issues().getFirst().allowed()).containsExactly("passed", "failed", "cancelled");

        for (String blank : new String[] {"", "   "}) {
            Expect.refused(() -> record(s, Scenario.AUTHOR,
                    cmd("issue", i.id(), Scenario.ref('a'), blank, "passed", null, null)), "check_ref",
                    ValidationReason.REQUIRED_WHEN_SET, "check_result");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8208")
    @Test
    @DisplayName("DLV-03: unknown DELIVERABLE_KIND code is refused with CODE_INVALID")
    void dlv03_unknownDeliverableKind(Scenario s) {
        SaveResult i = s.newIssue("i");
        Expect.fails(() -> record(s, Scenario.AUTHOR, new RecordDeliverableCommand(Scenario.uuid(), "issue", i.id(),
                "UNKNOWN_KIND", "ref-1", Scenario.REASON, null, "Summary", null, null, null, null)),
                ValidationCode.CODE_INVALID);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-NEW-k2-3")
    @Test
    @DisplayName("a blank kind is refused under its own name, and a kind longer than a code by the form of a code")
    void theKindIsCheckedAsACode(Scenario s) {
        SaveResult i = s.newIssue("i");
        Expect.refused(() -> record(s, Scenario.AUTHOR, new RecordDeliverableCommand(Scenario.uuid(), "issue", i.id(),
                " ", "ref-1", Scenario.REASON, null, "Summary", null, null, null, null)),
                "kind", ValidationReason.REQUIRED);
        Expect.refused(() -> record(s, Scenario.AUTHOR, new RecordDeliverableCommand(Scenario.uuid(), "issue", i.id(),
                "k".repeat(201), "ref-1", Scenario.REASON, null, "Summary", null, null, null, null)),
                "code", ValidationReason.MUST_MATCH, CodeValue.FORMAT.pattern());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8209")
    @Test
    @DisplayName("DLV-05: duplicate deliverable without check_ref is DELIVERABLE_ALREADY_RECORDED; amending check facts writes EDIT, leaves owner, status and issue history, and blocks amender from self-verifying (VRF-052)")
    void dlv05_amendAndSelfVerifyGuard(Scenario s) {
        SaveResult i = s.newIssue("i");
        record(s, Scenario.AUTHOR, s.justRead(cmd("issue", i.id(), Scenario.ref('a'), "chk-1", "failed", null, true)));
        int issueHistory = s.history(HistoryEntity.ISSUE, i.id()).size();
        Expect.fails(() -> record(s, Scenario.AUTHOR,
                cmd("issue", i.id(), Scenario.ref('a'), null, null, null, null)),
                TransitionCode.DELIVERABLE_ALREADY_RECORDED);

        String amender = s.actorWith("deliverable", "verify");
        RecordDeliverableResult update = record(s, amender, s.justRead(cmd("issue", i.id(), Scenario.ref('a'), "chk-1",
                "passed", "2026-11-05T09:00:00Z", null)));
        HistoryEntry row = s.historyRow(update.historyId());
        assertThat(row.entity()).isEqualTo(HistoryEntity.DELIVERABLE);
        assertThat(row.op()).isEqualTo(HistoryOp.EDIT);
        assertThat(s.changes(Objects.requireNonNull(row.id())).entries()).containsOnlyKeys("check_result", "checked_at");
        assertThat(update.transitionHistoryId()).isNull();
        assertThat(update.version()).isEqualTo(3);
        assertThat(Objects.requireNonNull(s.issue(i.id()).ownerActorId()).value()).isEqualTo(Scenario.AUTHOR);
        assertThat(s.issue(i.id()).status()).isEqualTo(IssueStatus.RESOLVED);
        String key = HistoryKey.deliverableEntityId("issue", i.id(), "code_change", Scenario.ref('a'));
        int deliverableHistory = s.history(HistoryEntity.DELIVERABLE, key).size();

        // Identical check facts change nothing
        Expect.fails(() -> record(s, amender, cmd("issue", i.id(), Scenario.ref('a'), "chk-1", "passed",
                "2026-11-05T09:00:00Z", null)), TransitionCode.NOTHING_CHANGES);
        assertThat(s.history(HistoryEntity.DELIVERABLE, key)).hasSize(deliverableHistory);
        assertThat(s.bean(DeliverableRepository.class).findByTargetEntityAndTargetIdOrderById(DeliverableTarget.ISSUE, i.id())).hasSize(1);
        assertThat(s.history(HistoryEntity.ISSUE, i.id())).hasSize(issueHistory);

        // VRF-052: amender cannot self-verify
        Expect.fails(() -> s.bean(ReviewService.class).review(amender,
                s.withEvidence(amender, s.move("issue", i.id(), 3, "VERIFIED", Scenario.EVIDENCE))), TransitionCode.SAME_SESSION);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8210")
    @Test
    @DisplayName("DLV-06: mark_completed=false keeps OPEN status; task deliverable moves PLANNED task to COMPLETED")
    void dlv06_noMarkAndTaskDeliverable(Scenario s) {
        SaveResult i = s.newIssue("i");
        RecordDeliverableResult noMark = record(s, Scenario.AUTHOR,
                cmd("issue", i.id(), Scenario.ref('a'), null, null, null, false));
        assertThat(noMark.targetState()).isEqualTo("OPEN");
        assertThat(s.issue(i.id()).ownerActorId()).isNull();
        assertThat(s.issue(i.id()).status()).isEqualTo(IssueStatus.OPEN);
        assertThat(noMark.version()).isEqualTo(2);
        assertThat(s.issue(i.id()).version()).isEqualTo(2);
        assertThat(noMark.transitionHistoryId()).isNull();

        SaveResult t = s.newTask("render reel");
        RecordDeliverableResult taskDeliv = record(s, Scenario.AUTHOR, s.justRead(new RecordDeliverableCommand(Scenario.uuid(),
                "task", t.id(), "media", "renders/reel-v1.mp4", Scenario.REASON, "s3://reels/v1", "Final cut", null,
                null, null, true)));
        assertThat(taskDeliv.targetState()).isEqualTo("COMPLETED");
        assertThat(s.task(t.id()).state()).isEqualTo(TaskState.COMPLETED);
    }

    record CheckCase(String name, @Nullable String result) {
        @Override
        public String toString() {
            return name;
        }
    }

    static Stream<CheckCase> checkCases() {
        return Stream.of(new CheckCase("failed", "failed"), new CheckCase("cancelled", "cancelled"),
                new CheckCase("none", null));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8211")
    @ParameterizedTest
    @MethodSource("checkCases")
    @DisplayName("DLV-07: external check metadata is optional; independent reviewer can verify")
    void dlv07_checkIsOptional(CheckCase checkCase, Scenario s) {
        SaveResult i = s.newIssue("i");
        String res = checkCase.result();
        record(s, Scenario.AUTHOR, s.justRead(cmd("issue", i.id(), Scenario.ref('a'), res == null ? null : "chk-1", res, null,
                true)));
        s.bean(ReviewService.class).review(Scenario.REVIEWER, s.withEvidence(Scenario.REVIEWER, s.move("issue", i.id(), 2, "VERIFIED",
                Scenario.EVIDENCE)));
        assertThat(s.issue(i.id()).status()).isEqualTo(IssueStatus.VERIFIED);
        CheckResult stored = s.bean(DeliverableRepository.class)
                .findByTargetEntityAndTargetIdAndKindAndDeliverableRefAndLocationKey(DeliverableTarget.ISSUE, i.id(),
                        CodeValue.of("code_change"), Scenario.ref('a'),
                        org.veridger.domain.model.Deliverable.locationKeyOf("repo/e2e"))
                .orElseThrow().checkResult();
        assertThat(stored == null ? null : stored.token()).isEqualTo(res);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8212")
    @Test
    @DisplayName("DLV-08: a recorded deliverable has its history row and names its author; an unknown target is NOT_FOUND")
    void dlv08_historyAndUnknownTarget(Scenario s) {
        SaveResult i = s.newIssue("i");
        RecordDeliverableResult result = record(s, Scenario.AUTHOR, cmd("issue", i.id(), Scenario.ref('a'),
                "https://check.example/1", "passed", "2026-11-05T19:00:00+09:00", false));
        HistoryEntry row = s.historyRow(result.historyId());
        assertThat(row.entity()).isEqualTo(HistoryEntity.DELIVERABLE);
        assertThat(row.entityId()).isEqualTo(HistoryKey.deliverableEntityId("issue", i.id(), "code_change",
                Scenario.ref('a')));
        assertThat(row.evidenceUri()).isEqualTo("https://check.example/1");
        assertThat(row.op()).isEqualTo(HistoryOp.CREATE);
        assertThat(row.authorId().value()).isEqualTo(Scenario.AUTHOR);
        assertThat(s.bean(DeliverableRepository.class).findByTargetEntityAndTargetIdOrderById(DeliverableTarget.ISSUE, i.id()))
                .singleElement().satisfies(stored -> {
                    assertThat(stored.recordedBy().value()).isEqualTo(Scenario.AUTHOR);
                    assertThat(stored.checkRef()).isEqualTo("https://check.example/1");
                });

        Expect.fails(() -> record(s, Scenario.AUTHOR, cmd("issue", s.issueId(99), Scenario.ref('a'), null, null,
                null, null)), LookupCode.NOT_FOUND);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8213")
    @Test
    @DisplayName("DLV-09: same deliverable_ref at distinct locations records separate deliverables, while same location amends")
    void dlv09_distinctLocationsAreDistinctDeliverables(Scenario s) {
        SaveResult i = s.newIssue("multi-repo");
        String sha = Scenario.ref('d');
        RecordDeliverableResult first = record(s, Scenario.AUTHOR, s.justRead(new RecordDeliverableCommand(Scenario.uuid(),
                "issue", i.id(), "code_change", sha, Scenario.REASON, "org/repo-old", "First repo", null, null, null,
                true)));
        RecordDeliverableResult second = record(s, Scenario.AUTHOR, s.justRead(new RecordDeliverableCommand(Scenario.uuid(),
                "issue", i.id(), "code_change", sha, Scenario.REASON, "org/repo-new", "Renamed repo", null, null, null,
                true)));
        assertThat(second.deliverableId()).isNotEqualTo(first.deliverableId());

        RecordDeliverableResult amended = record(s, Scenario.AUTHOR, s.justRead(new RecordDeliverableCommand(Scenario.uuid(),
                "issue", i.id(), "code_change", sha, Scenario.REASON, "org/repo-new", "Renamed repo", "ci/1", "passed",
                null, true)));
        assertThat(amended.deliverableId()).isEqualTo(second.deliverableId());
        assertThat(s.bean(DeliverableRepository.class).findByTargetEntityAndTargetIdOrderById(DeliverableTarget.ISSUE,
                i.id())).hasSize(2);
    }
}
