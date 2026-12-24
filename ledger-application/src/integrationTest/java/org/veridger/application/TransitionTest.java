// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.veridger.apptest.Refusals.refusal;

import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.history.Change;
import org.veridger.application.json.LedgerJson;
import org.veridger.application.support.Expect;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.MergeFixture;
import org.veridger.application.support.Scenario;
import org.veridger.application.write.CorrectCommand;
import org.veridger.application.write.CorrectService;
import org.veridger.application.write.ReviewService;
import org.veridger.application.write.SaveService;
import org.veridger.application.write.TransitionCommand;
import org.veridger.application.write.TransitionService;
import org.veridger.application.write.WriteResult.SaveResult;
import org.veridger.application.write.WriteResult.TransitionResult;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.rule.SpecStatus;
import org.veridger.domain.rule.TaskState;
import tools.jackson.databind.json.JsonMapper;

/** SVC-TRN-01 to SVC-TRN-18: transitions and review across issues, specs, tasks and criteria. */
@VeridgerKind("INT")
@LedgerServiceTest
class TransitionTest {

    private TransitionResult author(Scenario s, String entity, String id, long version, String to,
            @Nullable String evidence) {
        return s.bean(TransitionService.class).transition(Scenario.AUTHOR, s.withEvidence(Scenario.AUTHOR, s.move(entity, id, version, to, evidence)));
    }

    private TransitionResult review(Scenario s, String actor, String entity, String id, long version, String to,
            @Nullable String evidence) {
        return s.bean(ReviewService.class).review(actor, s.withEvidence(actor, s.move(entity, id, version, to, evidence)));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8754")
    @Test
    @DisplayName("SVC-TRN-01: an unknown entity lists the entities")
    void trn01_unknownEntity(Scenario s) {
        ValidationException e = (ValidationException) Expect.failure(() -> author(s, "ticket", s.issueId(1), 1,
                "OPEN", null), ValidationCode.VALIDATION_FAILED);
        assertThat(e).satisfies(refusal("entity", ValidationReason.UNKNOWN_VALUE, "ticket"));
        assertThat(e.issues().getFirst().allowed()).containsExactly("issue", "spec", "task", "criterion");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8755")
    @Test
    @DisplayName("SVC-TRN-01: an unknown state lists the states")
    void trn01_unknownState(Scenario s) {
        SaveResult i = s.newIssue("i");
        ValidationException e = (ValidationException) Expect.failure(() -> author(s, "issue", i.id(), 1, "FIXED",
                null), ValidationCode.VALIDATION_FAILED);
        assertThat(e).satisfies(refusal("to", ValidationReason.UNKNOWN_VALUE, "FIXED"));
        assertThat(e.issues().getFirst().allowed()).containsExactly("OPEN", "RESOLVED", "VERIFIED", "NOT_AN_ISSUE",
                "DISPUTED", "MERGED");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8756")
    @Test
    @DisplayName("E-15 / SVC-TRN-02: RESOLVED needs a recorded deliverable")
    void trn02_deliverableRequired(Scenario s) {
        SaveResult i = s.newIssue("i");
        Expect.fails(() -> author(s, "issue", i.id(), 1, "RESOLVED", null), TransitionCode.DELIVERABLE_REQUIRED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8757")
    @ParameterizedTest
    @EnumSource(value = HistoryEntity.class, names = {"ISSUE", "SPEC", "TASK", "CRITERION"})
    @DisplayName("SVC-TRN-03: a transition from the version before another session's edit is refused and the state stays")
    void trn03_versionConflict(HistoryEntity kind, Scenario s) {
        String id = s.created(kind).id();
        String before = s.stateOf(kind, id);
        s.reword(s.actorWith("issue", "spec", "task"), kind, id, 1, "of the other session");

        Expect.fails(() -> author(s, kind.token(), id, 1, kind == HistoryEntity.ISSUE ? "DISPUTED" : "COMPLETED",
                Scenario.EVIDENCE), ConflictCode.VERSION_CONFLICT);

        assertThat(s.stateOf(kind, id)).isEqualTo(before);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8758")
    @Test
    @DisplayName("SVC-TRN-04: an issue already in the target state")
    void trn04_sameState(Scenario s) {
        SaveResult i = s.newIssue("i");
        Expect.fails(() -> author(s, "issue", i.id(), 1, "OPEN", null), TransitionCode.TRANSITION_INVALID);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8759")
    @Test
    @DisplayName("SVC-TRN-05: VERIFIED without evidence is refused by the service itself")
    void trn05_evidenceGuard(Scenario s) {
        SaveResult i = s.resolvedIssue("i");
        Expect.fails(() -> review(s, Scenario.REVIEWER, "issue", i.id(), 2, "VERIFIED", null),
                TransitionCode.EVIDENCE_REQUIRED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8760")
    @Test
    @DisplayName("SVC-TRN-05: VERIFIED without a recorded deliverable is refused by the service itself")
    void trn05_deliverableGuard(Scenario s) {
        SaveResult i = s.newIssue("i");
        // SQL, not a service: an issue enters RESOLVED only with its deliverable, so no service makes RESOLVED without one
        s.ctx().jdbc().sql("UPDATE issue SET status = 'RESOLVED' WHERE id = ?").param(i.id()).update();
        Expect.fails(() -> review(s, Scenario.REVIEWER, "issue", i.id(), 1, "VERIFIED", Scenario.EVIDENCE),
                TransitionCode.DELIVERABLE_REQUIRED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8761")
    @Test
    @DisplayName("SVC-TRN-06: the session that recorded the deliverable cannot verify")
    void trn06_sameSession(Scenario s) {
        SaveResult i = s.resolvedIssue("i");
        Expect.fails(() -> review(s, Scenario.AUTHOR, "issue", i.id(), 2, "VERIFIED", Scenario.EVIDENCE),
                TransitionCode.SAME_SESSION);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8762")
    @Test
    @DisplayName("SVC-TRN-07: a session without grants cannot verify, and is not told that the issue exists")
    void trn07_noGrant(Scenario s) {
        SaveResult i = s.resolvedIssue("i");
        Expect.fails(() -> review(s, Scenario.NOGRANT, "issue", i.id(), 2, "VERIFIED", Scenario.EVIDENCE),
                LookupCode.NOT_FOUND);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8763")
    @Test
    @DisplayName("SVC-TRN-08: the reviewer verifies, the history keeps the evidence and the reviewer login")
    void trn08_verify(Scenario s) {
        SaveResult i = s.resolvedIssue("i");
        String operationKey = Scenario.uuid();
        TransitionResult result = s.bean(ReviewService.class).review(Scenario.REVIEWER, s.withEvidence(Scenario.REVIEWER, new TransitionCommand(
                operationKey, "issue", i.id(), 2L, "VERIFIED", Scenario.REASON, Scenario.EVIDENCE, null, null)));
        assertThat(result.from()).isEqualTo("RESOLVED");
        assertThat(result.to()).isEqualTo("VERIFIED");
        assertThat(result.version()).isEqualTo(3);
        assertThat(result.author()).isEqualTo(Scenario.REVIEWER);
        assertThat(result.login()).isEqualTo("ledger_reviewer");
        HistoryEntry row = s.historyRow(result.historyId());
        assertThat(row.op()).isEqualTo(HistoryOp.TRANSITION);
        assertThat(row.fromState()).isEqualTo("RESOLVED");
        assertThat(row.toState()).isEqualTo("VERIFIED");
        assertThat(row.evidenceUri()).isEqualTo(Scenario.EVIDENCE);
        assertThat(Objects.requireNonNull(row.operationKey()).toString()).isEqualTo(operationKey);
        assertThat(row.login()).isEqualTo("ledger_reviewer");
        assertThat(s.issue(i.id()).status()).isEqualTo(IssueStatus.VERIFIED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8764")
    @Test
    @DisplayName("SVC-TRN-09: leaving VERIFIED needs evidence, with it the reviewer may do it")
    void trn09_leavingVerified(Scenario s) {
        SaveResult i = s.verifiedIssue("i");
        Expect.fails(() -> review(s, Scenario.REVIEWER, "issue", i.id(), 3, "OPEN", null),
                TransitionCode.EVIDENCE_REQUIRED);
        assertThat(review(s, Scenario.REVIEWER, "issue", i.id(), 3, "OPEN", Scenario.EVIDENCE).to())
                .isEqualTo("OPEN");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8765")
    @ParameterizedTest
    @ValueSource(strings = {"NOT_AN_ISSUE", "DISPUTED"})
    @DisplayName("SVC-TRN-10: NOT_AN_ISSUE and DISPUTED need evidence")
    void trn10_evidence(String to, Scenario s) {
        SaveResult i = s.newIssue("i");
        Expect.fails(() -> author(s, "issue", i.id(), 1, to, null), TransitionCode.EVIDENCE_REQUIRED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8766")
    @Test
    @DisplayName("SVC-TRN-11: merging into a live issue stores the target and records it")
    void trn11_merge(Scenario s) {
        SaveResult source = s.newIssue("source");
        SaveResult target = s.newIssue("target");
        TransitionResult result = MergeFixture.merge(s, source.id(), 1, target.id());
        assertThat(Objects.requireNonNull(s.issue(source.id()).mergedInto()).value()).isEqualTo(target.id());
        assertThat(s.changes(result.historyId()).entries()).containsExactly(Map.entry("merged_into",
                new Change(null, target.id())));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8767")
    @Test
    @DisplayName("SVC-TRN-11: an issue cannot be merged into itself")
    void trn11_self(Scenario s) {
        SaveResult i = s.newIssue("i");
        Expect.fails(() -> MergeFixture.merge(s, i.id(), 1, i.id()), TransitionCode.MERGE_TARGET_INVALID);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8768")
    @Test
    @DisplayName("SVC-TRN-11: a merged issue is no merge target")
    void trn11_mergedTarget(Scenario s) {
        SaveResult a = s.newIssue("a");
        SaveResult b = s.newIssue("b");
        SaveResult c = s.newIssue("c");
        MergeFixture.merge(s, b.id(), 1, a.id());
        Expect.fails(() -> MergeFixture.merge(s, c.id(), 1, b.id()), TransitionCode.MERGE_TARGET_INVALID);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8769")
    @Test
    @DisplayName("SVC-TRN-11: an unknown merge target")
    void trn11_unknownTarget(Scenario s) {
        SaveResult i = s.newIssue("i");
        Expect.fails(() -> MergeFixture.merge(s, i.id(), 1, s.issueId(77)), LookupCode.NOT_FOUND);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8770")
    @Test
    @DisplayName("SVC-TRN-11: MERGED without a target")
    void trn11_noTarget(Scenario s) {
        SaveResult i = s.newIssue("i");
        Expect.fails(() -> author(s, "issue", i.id(), 1, "MERGED", null), TransitionCode.MERGE_TARGET_INVALID);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8771")
    @Test
    @DisplayName("SVC-TRN-12: leaving MERGED clears the target")
    void trn12_unmerge(Scenario s) {
        SaveResult source = s.newIssue("source");
        SaveResult target = s.newIssue("target");
        MergeFixture.merge(s, source.id(), 1, target.id());
        author(s, "issue", source.id(), 2, "OPEN", null);
        assertThat(s.issue(source.id()).mergedInto()).isNull();
        assertThat(s.issue(source.id()).status()).isEqualTo(IssueStatus.OPEN);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8772")
    @Test
    @DisplayName("SVC-TRN-13: the task and spec flows of completing, verifying and sending back")
    void trn13_taskAndSpecFlows(Scenario s) {
        SaveResult t = s.newTask("t");
        TransitionResult completed = author(s, "task", t.id(), 1, "COMPLETED", Scenario.EVIDENCE);
        assertThat(completed.version()).isEqualTo(2);
        Expect.fails(() -> review(s, Scenario.AUTHOR, "task", t.id(), 2, "VERIFIED", Scenario.EVIDENCE),
                TransitionCode.SAME_SESSION);
        assertThat(review(s, Scenario.REVIEWER, "task", t.id(), 2, "VERIFIED", Scenario.EVIDENCE).version())
                .isEqualTo(3);
        assertThat(review(s, Scenario.REVIEWER, "task", t.id(), 3, "COMPLETED", Scenario.EVIDENCE).version())
                .isEqualTo(4);
        Expect.fails(() -> review(s, Scenario.AUTHOR, "task", t.id(), 4, "VERIFIED", Scenario.EVIDENCE),
                TransitionCode.SAME_SESSION);
        assertThat(review(s, Scenario.REVIEWER, "task", t.id(), 4, "VERIFIED", Scenario.EVIDENCE).version())
                .isEqualTo(5);
        assertThat(s.task(t.id()).state()).isEqualTo(TaskState.VERIFIED);

        SaveResult sp = s.newSpec("sp");
        author(s, "spec", sp.id(), 1, "COMPLETED", Scenario.EVIDENCE);
        Expect.fails(() -> review(s, Scenario.AUTHOR, "spec", sp.id(), 2, "VERIFIED", Scenario.EVIDENCE),
                TransitionCode.SAME_SESSION);
        assertThat(review(s, Scenario.REVIEWER, "spec", sp.id(), 2, "VERIFIED", Scenario.EVIDENCE).to())
                .isEqualTo("VERIFIED");
        assertThat(s.spec(sp.id()).status()).isEqualTo(SpecStatus.VERIFIED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8773")
    @Test
    @DisplayName("SVC-TRN-14: the task owner cannot verify")
    void trn14_ownerCannotVerify(Scenario s) {
        var fields = s.taskFields("t");
        fields.put("owner_actor_id", Scenario.REVIEWER);
        SaveResult t = s.bean(SaveService.class).save(Scenario.AUTHOR, s.create("task", null, fields));
        author(s, "task", t.id(), 1, "COMPLETED", Scenario.EVIDENCE);
        Expect.fails(() -> review(s, Scenario.REVIEWER, "task", t.id(), 2, "VERIFIED", Scenario.EVIDENCE),
                TransitionCode.SAME_SESSION);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8774")
    @ParameterizedTest
    @EnumSource(value = HistoryEntity.class, names = {"ISSUE", "SPEC", "TASK", "CRITERION"})
    void independentReviewerCanReturnReportedWork(HistoryEntity kind, Scenario s) {
        SaveResult reported = s.reported(kind);
        String entity = kind.token();
        boolean issue = kind == HistoryEntity.ISSUE;
        String reviewer = s.actorWith("verify");
        String target = issue ? "OPEN" : "ACTIVE";
        String from = issue ? "RESOLVED" : "COMPLETED";
        var command = s.move(entity, reported.id(), 2, target, Scenario.EVIDENCE);
        var reviewService = s.bean(ReviewService.class);
        Expect.fails(() -> s.bean(TransitionService.class).transition(reviewer, s.withEvidence(reviewer, command)),
                TrustCode.SESSION_NOT_GRANTED);
        Expect.fails(() -> review(s, reviewer, entity, reported.id(), 2, target, null),
                TransitionCode.EVIDENCE_REQUIRED);
        s.grant(Scenario.AUTHOR, s.projectId(), "verify");
        Expect.fails(() -> reviewService.review(Scenario.AUTHOR, s.withEvidence(Scenario.AUTHOR, command)), TransitionCode.SAME_SESSION);

        TransitionResult returned = reviewService.review(reviewer, s.withEvidence(reviewer, command));
        assertThat(returned.from()).isEqualTo(from);
        assertThat(returned.to()).isEqualTo(target);
        assertThat(returned.version()).isEqualTo(3);
        assertThat(s.historyRow(returned.historyId()).involvesVerification()).isTrue();
        assertThat(reviewService.review(reviewer, s.withEvidence(reviewer, command))).isEqualTo(returned);
        var correction = new CorrectCommand(Scenario.uuid(), returned.historyId(), Scenario.REASON);
        Expect.fails(() -> s.bean(CorrectService.class).correct(Scenario.AUTHOR, correction),
                TrustCode.VERIFY_NEEDS_REVIEWER_LOGIN);
        assertThat(reviewService.reviewCorrect(reviewer, correction).corrects()).isEqualTo(returned.historyId());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8775")
    @Test
    void authorMayWithdrawCompletionWithoutReviewPrivileges(Scenario s) {
        SaveResult task = s.newTask("task");
        author(s, "task", task.id(), 1, "COMPLETED", Scenario.EVIDENCE);
        var command = s.move("task", task.id(), 2, "ACTIVE", null);
        String editOnly = s.actorWith("task_update");
        Expect.fails(() -> s.bean(ReviewService.class).review(editOnly, s.withEvidence(editOnly, command)), TrustCode.SESSION_NOT_GRANTED);
        var result = s.bean(TransitionService.class).transition(editOnly, s.withEvidence(editOnly, command));
        assertThat(result.to()).isEqualTo("ACTIVE");
        assertThat(s.historyRow(result.historyId()).involvesVerification()).isFalse();
        String verifyOnly = s.actorWith("verify");
        Expect.fails(() -> review(s, verifyOnly, "task", task.id(), 3, "BLOCKED", Scenario.EVIDENCE),
                TrustCode.SESSION_NOT_GRANTED);
    }

    /** The reviewer is refused {@code command} without {@code scope} on the project, and makes it once that is granted. */
    private static void needsScopeOfTheProject(Scenario s, String reviewer, String scope, TransitionCommand command) {
        var reviews = s.bean(ReviewService.class);
        var refused = Expect.failure(() -> reviews.review(reviewer, s.withEvidence(reviewer, command)),
                TrustCode.SESSION_NOT_GRANTED);
        assertThat(refused.args()).containsExactly(reviewer, scope, s.projectId());
        s.grant(reviewer, s.projectId(), scope);
        assertThat(reviews.review(reviewer, s.withEvidence(reviewer, command)).to()).isEqualTo(command.to());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8776")
    @Test
    void mergingVerifiedIssueStillRequiresUpdatePermissionOnBothProjects(Scenario s) {
        SaveResult source = s.verifiedIssue("source");
        String destinationProject = s.otherProject();
        s.grant(Scenario.AUTHOR, destinationProject, "issue_create");
        var fields = s.issueFields("destination");
        fields.put("project_id", destinationProject);
        SaveResult destination = s.bean(SaveService.class).save(Scenario.AUTHOR, s.create("issue", null, fields));
        String reviewer = s.actorWith("verify");
        s.grant(reviewer, destinationProject, "issue_update");
        var merge = new TransitionCommand(Scenario.uuid(), "issue", source.id(), 3L, "MERGED", Scenario.REASON,
                Scenario.EVIDENCE, null, destination.id());
        needsScopeOfTheProject(s, reviewer, "issue_update", merge);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8777")
    @ParameterizedTest
    @ValueSource(strings = {"spec", "task"})
    void withdrawingVerdictAndCancellingRequiresRecordUpdate(String entity, Scenario s) {
        boolean spec = "spec".equals(entity);
        SaveResult record = spec ? s.newSpec(entity) : s.newTask(entity);
        author(s, entity, record.id(), 1, "COMPLETED", Scenario.EVIDENCE);
        String reviewer = s.actorWith("verify");
        review(s, reviewer, entity, record.id(), 2, "VERIFIED", Scenario.EVIDENCE);
        needsScopeOfTheProject(s, reviewer, entity + "_update",
                s.move(entity, record.id(), 3, "CANCELLED", Scenario.EVIDENCE));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8778")
    @EnumSource(value = IssueStatus.class, names = {"NOT_AN_ISSUE", "DISPUTED"})
    @ParameterizedTest
    void withdrawingIssueVerdictAndChangingDispositionRequiresIssueUpdate(IssueStatus to, Scenario s) {
        SaveResult issue = s.verifiedIssue("issue");
        String reviewer = s.actorWith("verify");
        needsScopeOfTheProject(s, reviewer, "issue_update",
                s.move("issue", issue.id(), 3, to.name(), Scenario.EVIDENCE));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8779")
    @Test
    @DisplayName("SVC-TRN-15: a task cannot return to UNKNOWN")
    void trn15_toUnknown(Scenario s) {
        SaveResult t = s.newTask("t");
        Expect.fails(() -> author(s, "task", t.id(), 1, "UNKNOWN", null), TransitionCode.TRANSITION_INVALID);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8780")
    @Test
    @DisplayName("SVC-TRN-15: COMPLETED needs evidence")
    void trn15_doneNeedsEvidence(Scenario s) {
        SaveResult t = s.newTask("t");
        Expect.fails(() -> author(s, "task", t.id(), 1, "COMPLETED", null), TransitionCode.EVIDENCE_REQUIRED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8781")
    @Test
    @DisplayName("SVC-TRN-16: criterion completion and MET/NOT_MET verification")
    void trn16_criterion(Scenario s) {
        SaveResult c = s.newCriterion("1", "r", "c");
        Expect.fails(() -> author(s, "criterion", c.id(), 1, "COMPLETED", null), TransitionCode.EVIDENCE_REQUIRED);
        assertThat(author(s, "criterion", c.id(), 1, "COMPLETED", Scenario.EVIDENCE).to()).isEqualTo("COMPLETED");
        Expect.fails(() -> review(s, Scenario.REVIEWER, "criterion", c.id(), 2, "MET", null),
                TransitionCode.EVIDENCE_REQUIRED);
        assertThat(review(s, Scenario.REVIEWER, "criterion", c.id(), 2, "MET", Scenario.EVIDENCE).to())
                .isEqualTo("MET");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8782")
    @Test
    @DisplayName("SVC-TRN-16 / MET back to UNKNOWN needs the verify scope and evidence")
    void trn16_backToUnknownNeedsEvidence(Scenario s) {
        SaveResult c = s.newCriterion("1", "r", "c");
        review(s, Scenario.REVIEWER, "criterion", c.id(), 1, "MET", Scenario.EVIDENCE);
        Expect.fails(() -> review(s, Scenario.REVIEWER, "criterion", c.id(), 2, "UNKNOWN", null),
                TransitionCode.EVIDENCE_REQUIRED);
        assertThat(review(s, Scenario.REVIEWER, "criterion", c.id(), 2, "UNKNOWN", Scenario.EVIDENCE).to())
                .isEqualTo("UNKNOWN");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8783")
    @Test
    @DisplayName("SVC-TRN-17: the result carries exactly the contract keys")
    void trn17_resultKeys(Scenario s) {
        SaveResult i = s.newIssue("i");
        TransitionResult result = author(s, "issue", i.id(), 1, "DISPUTED", Scenario.EVIDENCE);
        Map<?, ?> keys = new JsonMapper().readValue(s.bean(LedgerJson.class).write(result).text(), Map.class);
        assertThat(keys.keySet()).isEqualTo(Set.of("status", "entity", "id", "from", "to", "version", "history_id",
                "author", "login"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8784")
    @Test
    @DisplayName("SVC-TRN-18: a malformed evidence_sha256")
    void trn18_sha(Scenario s) {
        SaveResult i = s.newIssue("i");
        Expect.refused(() -> s.bean(TransitionService.class).transition(Scenario.AUTHOR, s.withEvidence(Scenario.AUTHOR, new TransitionCommand(
                Scenario.uuid(), "issue", i.id(), 1L, "DISPUTED", Scenario.REASON, Scenario.EVIDENCE, "xyz", null))),
                "sha256", ValidationReason.MUST_BE_LOWER_CASE_HEX, "64");
    }
}
