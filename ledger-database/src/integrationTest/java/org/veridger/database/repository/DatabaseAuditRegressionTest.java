// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.WorkRuleReadRepository.RuleVerRow;
import org.veridger.database.support.LedgerDatabaseExtension;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.Seed;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.model.Deliverable;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.model.Issue;
import org.veridger.domain.model.IssueTaskLink;
import org.veridger.domain.model.Project;
import org.veridger.domain.model.ProjectAttrDef;
import org.veridger.domain.model.ProjectAttrValue;
import org.veridger.domain.model.SessionGrant;
import org.veridger.domain.model.Spec;
import org.veridger.domain.model.Task;
import org.veridger.domain.rule.ActorAssurance;
import org.veridger.domain.rule.AttentionKind;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.rule.SpecStatus;
import org.veridger.domain.rule.TaskState;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.rule.TestRunSource;
import org.veridger.domain.rule.TestRunState;
import org.veridger.domain.rule.TestWaiverKind;
import org.veridger.domain.rule.TestWaiverState;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.JsonDocument;
import org.veridger.domain.value.MaxRows;
import org.veridger.domain.value.OperationKey;
import org.veridger.domain.value.Sha256;
import org.veridger.domain.value.TaskId;
import org.veridger.domain.workrule.RulesRevision;
import org.veridger.domain.workrule.WorkRuleLevel;
import org.veridger.domain.workrule.WorkRulePhase;
import org.veridger.domain.workrule.WorkRuleRole;
import org.veridger.domain.workrule.WorkRuleSetKind;
import org.veridger.domain.workrule.WorkRuleSetState;

/**
 * Regression tests for database layer fixes: {@code AttentionSql} milestone-scoped waivers and non-CI failure preservation,
 * portable numeric reading in {@code OAuthSettingRepository}, batch work-rule/grant lookups, and affected-project code
 * counting.
 */
@VeridgerKind("INT")
@ExtendWith(LedgerDatabaseExtension.class)
class DatabaseAuditRegressionTest {

    private static final Instant T0 = Instant.parse("2026-12-14T00:00:00Z");

    private LedgerTestContext ctx;
    private Seed seed;
    private IdAllocator ids;
    private ProjectAttrRepository attrs;

    // a project with one milestone and one open issue; the test case of the tests has its id, but no row yet
    private Project project;
    private String pid;
    private String code;
    private String msId;
    private String caseId;
    private Issue issue;
    private TestCaseRepository cases;
    private TestScopeRepository scopes;
    private TestRunRepository runs;
    private AttentionQueryRepository attention;

    @BeforeEach
    void setUp(LedgerTestContext ctx) {
        this.ctx = ctx;
        this.seed = new Seed(ctx);
        this.ids = ctx.bean(IdAllocator.class);
        this.attrs = ctx.bean(ProjectAttrRepository.class);

        project = seed.project();
        pid = project.id().value();
        code = project.code().value();
        msId = "ms-" + UUID.randomUUID().toString().substring(0, 8);
        caseId = code + "-TC-UNIT-0001";
        ctx.txVoid(() -> ctx.bean(MilestoneRepository.class).insert(pid, msId, "1.0", "first"));
        issue = seed.issue(project, 1, "completed issue", T0);
        cases = ctx.bean(TestCaseRepository.class);
        scopes = ctx.bean(TestScopeRepository.class);
        runs = ctx.bean(TestRunRepository.class);
        attention = ctx.bean(AttentionQueryRepository.class);
    }

    /** The history row of a change of state ten seconds after {@link #T0}. */
    private void recordTransition(HistoryEntity entity, String entityId, String from, String to, String reason) {
        ctx.bean(HistoryRepository.class).insert(new HistoryEntry(ids.next(Counter.HISTORY), T0.plusSeconds(10), Seed.ALICE,
                Channel.AUTHOR.login(), ActorAssurance.DECLARED, entity, entityId, HistoryOp.TRANSITION, from, to,
                JsonDocument.EMPTY_OBJECT, null, reason, null, null, null,
                OperationKey.parse(UUID.randomUUID().toString()), null, null));
    }

    /** Resolves the issue ten seconds after {@link #T0}, with its history row. */
    private void resolveIssue(String reason) {
        ctx.bean(IssueRepository.class).save(issue.transitioned(IssueStatus.RESOLVED, null, T0.plusSeconds(10)));
        recordTransition(HistoryEntity.ISSUE, issue.id().value(), IssueStatus.OPEN.name(), IssueStatus.RESOLVED.name(), reason);
    }

    /** Inserts the test case, links it to the milestone, puts it into the scope of the issue and answers the summary of the milestone. */
    private TestRunRepository.Summary insertCaseInScope(String title, String purpose, String ref) {
        String refHash = Sha256.ofText(ref).hex();
        cases.insertCases(List.of(new TestCaseRepository.Case(caseId, pid, "UNIT", 1, 1, title,
                purpose, null, null, null, null, null, null, null, ref, refHash, refHash,
                "junit5", null, null, TestCaseState.ACTIVE, 0, Seed.ALICE.value(), T0,
                Seed.ALICE.value(), T0)));
        TestRunRepository.Summary summary = runs.ensureSummary(pid, msId);
        cases.linkCases(List.of(new TestCaseRepository.MilestoneLink(pid, caseId, msId, false, summary.publishSeq(),
                Seed.ALICE.value(), T0)));
        scopes.replaceMembers(new TestScopeRepository.Owner("ISSUE", issue.id().value()), pid, msId, List.of(caseId));
        return summary;
    }

    /** Inserts the run with a failure of the test case and publishes it. */
    private void publishFailure(TestRunRepository.Run run, long seq, String message, Instant at) {
        runs.insertRun(run);
        List<TestRunRepository.Result> results = List.of(
                new TestRunRepository.Result(caseId, 1, TestOutcome.FAIL, false, 1, null, message));
        runs.insertResults(run.id(), results);
        runs.publish(run, seq, 0, 1, 0, 0, 0, at);
        runs.applyResults(pid, msId, run, results, seq, at);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7428")
    @Test
    @DisplayName("AttentionSql enforces linked_seq on relinked cases, honors waivers, and keeps local failures visible after CI runs when test_ci_gate=N")
    void attentionSqlChecksLinkedSeqWaiversAndNonCiLatestOutcome() {
        TestWaiverRepository waivers = ctx.bean(TestWaiverRepository.class);
        long[] seqs = new long[2];

        LedgerTestContext.asVoid(Seed.ALICE, () -> ctx.txVoid(() -> {
            resolveIssue("resolved before failure");
            TestRunRepository.Summary s0 = insertCaseInScope("T1", "Verify T1 failure tracking", "pkg.A.t1()");

            // 1) Local FAIL after completion
            long seq1 = runs.nextPublishSeq(s0);
            seqs[0] = seq1;
            TestRunRepository.Run localFail = new TestRunRepository.Run(code + "-TR-0001", pid, msId, 1,
                    "rk-local-fail", Sha256.ofText("rk1").hex(), "local", TestRunSource.LOCAL, null, null, null, 1,
                    TestRunState.OPEN, null, 0, 0, 0, 0, 0, Seed.ALICE.value(), T0.plusSeconds(20), null, 0);
            publishFailure(localFail, seq1, "failed", T0.plusSeconds(20));

            // 2) Subsequent CI PASS overwrites test_case_state, while test_ci_gate='N' (default)
            TestRunRepository.Summary s1 = runs.summary(pid, msId).orElseThrow();
            long seq2 = runs.nextPublishSeq(s1);
            seqs[1] = seq2;
            TestRunRepository.Run ciPass = new TestRunRepository.Run(code + "-TR-0002", pid, msId, 2,
                    "rk-ci-pass", Sha256.ofText("rk2").hex(), "ci", TestRunSource.CI, "sub", "main", "deadbeef", 1,
                    TestRunState.OPEN, null, 0, 0, 0, 0, 0, "ci:bot", T0.plusSeconds(30), null, 0);
            runs.insertRun(ciPass);
            List<TestRunRepository.Result> passRes = List.of(
                    new TestRunRepository.Result(caseId, 1, TestOutcome.PASS, false, 1, null, null));
            runs.insertResults(ciPass.id(), passRes);
            runs.publish(ciPass, seq2, 1, 0, 0, 0, 0, T0.plusSeconds(30));
            runs.applyResults(pid, msId, ciPass, passRes, seq2, T0.plusSeconds(30));
        }));

        // With test_ci_gate='N', CI PASS does NOT overwrite local FAIL
        assertThat(attention.page(project.id(), AttentionKind.RESOLVED_THEN_FAILED, MaxRows.of(10), null).rows())
                .extracting(AttentionQueryRepository.Item::id)
                .containsExactly(issue.id().value());

        // Switching test_ci_gate='Y' makes CI PASS count -> alert clears
        ctx.txVoid(() -> attrs.replace(pid, ProjectAttrDef.TEST_CI_GATE,
                List.of(ProjectAttrValue.ofText(ProjectAttrDef.TEST_CI_GATE, "Y")), AuthorId.OWNER, T0.plusSeconds(35)));
        assertThat(attention.page(project.id(), AttentionKind.RESOLVED_THEN_FAILED, MaxRows.of(10), null).rows())
                .isEmpty();

        // Back to test_ci_gate='N' -> alert returns; adding APPROVED waiver hides it
        ctx.txVoid(() -> attrs.replace(pid, ProjectAttrDef.TEST_CI_GATE,
                List.of(ProjectAttrValue.ofText(ProjectAttrDef.TEST_CI_GATE, "N")), AuthorId.OWNER, T0.plusSeconds(36)));
        assertThat(attention.page(project.id(), AttentionKind.RESOLVED_THEN_FAILED, MaxRows.of(10), null).rows())
                .extracting(AttentionQueryRepository.Item::id)
                .containsExactly(issue.id().value());

        // Relinking at linked_seq == localFail.publish_seq (> 0) hides the alert under strict non_ci_publish_seq > linked_seq
        assertThat(seqs[0]).isPositive();
        ctx.txVoid(() -> cases.updateMilestoneLink(pid, caseId, msId, false, seqs[0], Seed.ALICE.value(), T0.plusSeconds(37)));
        assertThat(attention.page(project.id(), AttentionKind.RESOLVED_THEN_FAILED, MaxRows.of(10), null).rows())
                .isEmpty();
        ctx.txVoid(() -> cases.updateMilestoneLink(pid, caseId, msId, false, 0L, Seed.ALICE.value(), T0.plusSeconds(38)));
        assertThat(attention.page(project.id(), AttentionKind.RESOLVED_THEN_FAILED, MaxRows.of(10), null).rows())
                .extracting(AttentionQueryRepository.Item::id)
                .containsExactly(issue.id().value());

        ctx.txVoid(() -> {
            String currWaiverId = "w-curr-" + code;
            waivers.insert(new TestWaiverRepository.Waiver(currWaiverId, pid, msId, caseId,
                    TestWaiverKind.FAIL, "current waiver", TestWaiverState.REQUESTED, Seed.ALICE.value(),
                    T0.plusSeconds(40), null, null, null, 0));
            assertThat(waivers.decide(currWaiverId, 0L, new TestWaiverRepository.Decision(TestWaiverState.APPROVED,
                    AuthorId.OWNER.value(), T0.plusSeconds(41), "approved"))).isTrue();
        });
        assertThat(attention.page(project.id(), AttentionKind.RESOLVED_THEN_FAILED, MaxRows.of(10), null).rows())
                .isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0262")
    @Test
    @DisplayName("AttentionSql ignores post-completion CI failures when test_ci_gate=N and surfaces them only when test_ci_gate=Y")
    void attentionSqlIgnoresCiFailuresWhenCiGateIsOff() {
        Task task = seed.task(project, 1, "completed task");
        TaskRepository tasks = ctx.bean(TaskRepository.class);
        long[] seqs = new long[2];

        LedgerTestContext.asVoid(Seed.ALICE, () -> ctx.txVoid(() -> {
            resolveIssue("resolved before CI failure");

            tasks.save(task.transitioned(TaskState.COMPLETED, T0.plusSeconds(10)));
            recordTransition(HistoryEntity.TASK, task.id().value(), TaskState.ACTIVE.name(), TaskState.COMPLETED.name(),
                    "completed before CI failure");

            TestRunRepository.Summary s0 = insertCaseInScope("B1", "Verify B1 CI gate isolation", "pkg.B.t1()");
            scopes.replaceMembers(new TestScopeRepository.Owner("TASK", task.id().value()), pid, msId,
                    List.of(caseId));

            // 1) Local PASS after completion
            long seq1 = runs.nextPublishSeq(s0);
            seqs[0] = seq1;
            TestRunRepository.Run localPass = new TestRunRepository.Run(code + "-TR-0001", pid, msId, 1,
                    "rk-local-pass", Sha256.ofText("rk-lp").hex(), "local", TestRunSource.LOCAL, null, null, null, 1,
                    TestRunState.OPEN, null, 0, 0, 0, 0, 0, Seed.ALICE.value(), T0.plusSeconds(20), null, 0);
            runs.insertRun(localPass);
            List<TestRunRepository.Result> passRes = List.of(
                    new TestRunRepository.Result(caseId, 1, TestOutcome.PASS, false, 1, null, null));
            runs.insertResults(localPass.id(), passRes);
            runs.publish(localPass, seq1, 1, 0, 0, 0, 0, T0.plusSeconds(20));
            runs.applyResults(pid, msId, localPass, passRes, seq1, T0.plusSeconds(20));

            // 2) Subsequent CI FAIL after completion while test_ci_gate='N' (default)
            TestRunRepository.Summary s1 = runs.summary(pid, msId).orElseThrow();
            long seq2 = runs.nextPublishSeq(s1);
            seqs[1] = seq2;
            TestRunRepository.Run ciFail = new TestRunRepository.Run(code + "-TR-0002", pid, msId, 2,
                    "rk-ci-fail", Sha256.ofText("rk-cf").hex(), "ci", TestRunSource.CI, "sub", "main", "cafebabe", 1,
                    TestRunState.OPEN, null, 0, 0, 0, 0, 0, "ci:bot", T0.plusSeconds(30), null, 0);
            publishFailure(ciFail, seq2, "ci failed", T0.plusSeconds(30));
        }));

        // Default test_ci_gate='N': post-completion CI FAIL must NOT trigger false positives
        assertThat(attention.page(project.id(), AttentionKind.RESOLVED_THEN_FAILED, MaxRows.of(10), null).rows())
                .isEmpty();
        assertThat(attention.page(project.id(), AttentionKind.DONE_THEN_FAILED, MaxRows.of(10), null).rows())
                .isEmpty();

        // Enabling test_ci_gate='Y': CI FAIL must surface for both issue and task
        ctx.txVoid(() -> attrs.replace(pid, ProjectAttrDef.TEST_CI_GATE,
                List.of(ProjectAttrValue.ofText(ProjectAttrDef.TEST_CI_GATE, "Y")), AuthorId.OWNER, T0.plusSeconds(35)));
        assertThat(attention.page(project.id(), AttentionKind.RESOLVED_THEN_FAILED, MaxRows.of(10), null).rows())
                .extracting(AttentionQueryRepository.Item::id)
                .containsExactly(issue.id().value());
        assertThat(attention.page(project.id(), AttentionKind.DONE_THEN_FAILED, MaxRows.of(10), null).rows())
                .extracting(AttentionQueryRepository.Item::id)
                .containsExactly(task.id().value());

        // Relinking at linked_seq == ciFail.publish_seq (> 0) hides the CI failure under strict publish_seq > linked_seq
        assertThat(seqs[1]).isPositive();
        ctx.txVoid(() -> cases.updateMilestoneLink(pid, caseId, msId, false, seqs[1], Seed.ALICE.value(), T0.plusSeconds(35)));
        assertThat(attention.page(project.id(), AttentionKind.RESOLVED_THEN_FAILED, MaxRows.of(10), null).rows())
                .isEmpty();
        assertThat(attention.page(project.id(), AttentionKind.DONE_THEN_FAILED, MaxRows.of(10), null).rows())
                .isEmpty();
        ctx.txVoid(() -> cases.updateMilestoneLink(pid, caseId, msId, false, 0L, Seed.ALICE.value(), T0.plusSeconds(35)));

        // Switching back to test_ci_gate='N': CI-only failure alerts disappear again
        ctx.txVoid(() -> attrs.replace(pid, ProjectAttrDef.TEST_CI_GATE,
                List.of(ProjectAttrValue.ofText(ProjectAttrDef.TEST_CI_GATE, "N")), AuthorId.OWNER, T0.plusSeconds(36)));
        assertThat(attention.page(project.id(), AttentionKind.RESOLVED_THEN_FAILED, MaxRows.of(10), null).rows())
                .isEmpty();
        assertThat(attention.page(project.id(), AttentionKind.DONE_THEN_FAILED, MaxRows.of(10), null).rows())
                .isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9845")
    @Test
    @DisplayName("for every kind of an issue, a task and a specification the filtered list, its pages, its count and the attention list have the same rows: those of the kind alone, in the milestone when one is given, and none where the project has none")
    void filteredListsCountsAndTheAttentionListAgreeForEveryKind() {
        String issue1 = issue.id().value();
        String issue2 = seed.issue(project, 2, "resolved with waived tests", T0.plusSeconds(1)).id().value();
        String issue3 = seed.issue(project, 3, "open with a deliverable", T0.plusSeconds(2)).id().value();
        String issue4 = seed.issue(project, 4, "open", T0.plusSeconds(3)).id().value();
        Task unknown = seed.task(project, 1, "unknown");
        Task waived = seed.task(project, 2, "completed with waived tests");
        Task failed = seed.task(project, 3, "completed, then failed");
        Spec completed = seed.spec(project, 1, "completed", T0);
        seed.spec(project, 2, "not completed", T0);
        TaskRepository tasks = ctx.bean(TaskRepository.class);
        MilestoneRepository milestones = ctx.bean(MilestoneRepository.class);
        LedgerTestContext.asVoid(Seed.ALICE, () -> ctx.txVoid(() -> {
            resolveIssue("resolved before the failure");
            IssueRepository issues = ctx.bean(IssueRepository.class);
            issues.save(issues.findById(IssueId.of(issue2)).orElseThrow()
                    .transitioned(IssueStatus.RESOLVED, null, T0.plusSeconds(10)));
            completeWithWaiver(DeliverableTarget.ISSUE, issue2, IssueStatus.OPEN.name(), IssueStatus.RESOLVED.name());
            ctx.bean(DeliverableRepository.class).insert(Deliverable.record(ids.next(Counter.DELIVERABLE),
                    DeliverableTarget.ISSUE, issue3, CodeValue.of("CODE_PATCH"), "d".repeat(40), null, "a deliverable",
                    null, null, null, null, Seed.ALICE, T0));
            tasks.save(unknown.transitioned(TaskState.UNKNOWN, T0.plusSeconds(10)));
            tasks.save(waived.transitioned(TaskState.COMPLETED, T0.plusSeconds(10)));
            completeWithWaiver(DeliverableTarget.TASK, waived.id().value(), TaskState.ACTIVE.name(), TaskState.COMPLETED.name());
            tasks.save(failed.transitioned(TaskState.COMPLETED, T0.plusSeconds(10)));
            recordTransition(HistoryEntity.TASK, failed.id().value(), TaskState.ACTIVE.name(), TaskState.COMPLETED.name(),
                    "completed before the failure");
            ctx.bean(SpecRepository.class).save(completed.transitioned(SpecStatus.COMPLETED, T0.plusSeconds(10)));

            TestRunRepository.Summary summary = insertCaseInScope("C1", "Verify the kinds of attention", "pkg.C.t1()");
            scopes.replaceMembers(new TestScopeRepository.Owner("TASK", failed.id().value()), pid, msId, List.of(caseId));
            long seq = runs.nextPublishSeq(summary);
            TestRunRepository.Run run = new TestRunRepository.Run(code + "-TR-0001", pid, msId, 1, "rk-fail",
                    Sha256.ofText("rk-fail").hex(), "local", TestRunSource.LOCAL, null, null, null, 1, TestRunState.OPEN,
                    null, 0, 0, 0, 0, 0, Seed.ALICE.value(), T0.plusSeconds(20), null, 0);
            publishFailure(run, seq, "failed", T0.plusSeconds(20));

            milestones.linkItem(pid, HistoryEntity.ISSUE, issue2, msId);
            milestones.linkItem(pid, HistoryEntity.ISSUE, issue3, msId);
            milestones.linkItem(pid, HistoryEntity.TASK, failed.id().value(), msId);
        }));

        Map<AttentionKind, List<String>> expected = Map.of(
                AttentionKind.OPEN_WITH_DELIVERABLE, List.of(issue3),
                AttentionKind.RESOLVED_WITHOUT_DELIVERABLE, List.of(issue1, issue2),
                AttentionKind.OPEN_NO_OWNER, List.of(issue3, issue4),
                AttentionKind.RESOLVED_TESTS_WAIVED, List.of(issue2),
                AttentionKind.RESOLVED_THEN_FAILED, List.of(issue1),
                AttentionKind.SPEC_COMPLETED_NOT_VERIFIED, List.of(completed.id().value()),
                AttentionKind.TASK_UNKNOWN, List.of(unknown.id().value()),
                AttentionKind.DONE_NOT_VERIFIED, List.of(waived.id().value(), failed.id().value()),
                AttentionKind.DONE_TESTS_WAIVED, List.of(waived.id().value()),
                AttentionKind.DONE_THEN_FAILED, List.of(failed.id().value()));
        Set<String> inMilestone = Set.of(issue2, issue3, failed.id().value());
        Project empty = seed.project();

        assertThat(expected).allSatisfy((kind, ids) -> {
            assertThat(attention.page(project.id(), kind, MaxRows.of(10), null).rows())
                    .extracting(AttentionQueryRepository.Item::id).containsExactlyElementsOf(ids);
            assertThat(filteredList(project, kind, null)).containsExactlyInAnyOrderElementsOf(ids);
            assertThat(filteredCount(project, kind, null)).isEqualTo(ids.size());
            List<String> linked = ids.stream().filter(inMilestone::contains).toList();
            assertThat(filteredList(project, kind, msId)).containsExactlyInAnyOrderElementsOf(linked);
            assertThat(filteredCount(project, kind, msId)).isEqualTo(linked.size());
            assertThat(filteredList(empty, kind, null)).isEmpty();
            assertThat(filteredCount(empty, kind, null)).isZero();
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9846")
    @Test
    @DisplayName("the list of issues, its pages and its count have the rows that match every given condition: with no condition, with each one, with each two and with all of them")
    void issueListsAndCountsMatchEveryCombinationOfConditions() {
        String owner = Seed.BOB.value();
        TaskId taskId = seed.task(project, 1, "linked task").id();
        TaskId otherTask = seed.task(project, 2, "task of the other issues").id();
        Set<String> linked = new HashSet<>();
        Set<String> inMilestone = new HashSet<>();
        ctx.txVoid(() -> {
            for (int i = 2; i <= 25; i++) {
                String id = seed.issue(project, i, "issue " + i, T0.plusSeconds(i)).id().value();
                ctx.bean(JdbcClient.class).sql("UPDATE issue SET status = :status, severity = :severity, category = :category, "
                        + "owner_actor_id = :owner, updated_at = :updated WHERE id = :id")
                        .param("status", (i % 4 < 3 ? IssueStatus.OPEN : IssueStatus.RESOLVED).name())
                        .param("severity", i % 3 < 2 ? "P1" : "P2").param("category", i % 5 < 3 ? "PROCESS" : "CODE")
                        .param("owner", i % 2 == 0 ? owner : null, Types.VARCHAR)
                        .param("updated", UtcTime.toDb(T0.plusSeconds(100 + i * 7 % 24))).param("id", id).update();
                boolean asked = i % 7 < 4;
                ctx.bean(LinkRepository.class).add(new IssueTaskLink(IssueId.of(id), asked ? taskId : otherTask, Seed.ALICE));
                if (asked) {
                    linked.add(id);
                }
                if (i % 8 < 5) {
                    inMilestone.add(id);
                    ctx.bean(MilestoneRepository.class).linkItem(pid, HistoryEntity.ISSUE, id, msId);
                }
            }
        });
        Map<String, Predicate<IssueSummary>> conditions = new LinkedHashMap<>();
        conditions.put("status", row -> row.status() == IssueStatus.OPEN);
        conditions.put("severity", row -> "P1".equals(row.severity().value()));
        conditions.put("category", row -> "PROCESS".equals(row.category().value()));
        conditions.put("from", row -> !row.createdAt().isBefore(T0.plusSeconds(4)));
        conditions.put("to", row -> !row.createdAt().isAfter(T0.plusSeconds(22)));
        conditions.put("owner", row -> owner.equals(row.owner()));
        conditions.put("attention", row -> row.status() == IssueStatus.OPEN && row.owner() == null);
        conditions.put("task", row -> linked.contains(row.id().value()));
        conditions.put("milestone", row -> inMilestone.contains(row.id().value()));
        conditions.put("created", row -> within(row.createdAt(), 6, 20));
        conditions.put("updated", row -> within(row.updatedAt(), 103, 120));
        IssueQueryRepository issues = ctx.bean(IssueQueryRepository.class);
        List<IssueSummary> all = issues.page(project.id(), IssueQueryRepository.Filter.NONE, MaxRows.of(50),
                IssueQueryRepository.Order.NEWEST_FIRST, null).rows();
        assertThat(all).hasSize(25);

        for (Set<String> given : combinations(conditions.keySet())) {
            IssueQueryRepository.Filter filter = new IssueQueryRepository.Filter(
                    given.contains("status") ? IssueStatus.OPEN : null, given.contains("severity") ? CodeValue.of("P1") : null,
                    given.contains("category") ? CodeValue.of("PROCESS") : null, given.contains("from") ? T0.plusSeconds(4) : null,
                    given.contains("to") ? T0.plusSeconds(22) : null, given.contains("owner") ? owner : null,
                    given.contains("attention") ? AttentionKind.OPEN_NO_OWNER : null, given.contains("task") ? taskId : null);
            String milestone = given.contains("milestone") ? msId : null;
            List<String> expected = all.stream().filter(row -> given.stream().allMatch(name -> conditions.get(name).test(row)))
                    .map(row -> row.id().value()).toList();
            assertThat(issueIds(project, filter, dates(given), milestone)).as("the issues with %s", given)
                    .containsExactlyElementsOf(expected);
            assertThat(issues.count(project.id(), filter, dates(given), milestone)).as("the count with %s", given)
                    .isEqualTo(expected.size());
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9847")
    @Test
    @DisplayName("the list of tasks, its pages and its count have the rows that match every given condition: with no condition, with each one, with each two and with all of them")
    void taskListsAndCountsMatchEveryCombinationOfConditions() {
        String owner = Seed.BOB.value();
        Set<String> inMilestone = new HashSet<>();
        ctx.txVoid(() -> {
            for (int i = 1; i <= 24; i++) {
                String id = seed.task(project, i, "task " + i).id().value();
                ctx.bean(JdbcClient.class).sql("UPDATE task SET state = :state, owner_actor_id = :owner, created_at = :created, "
                        + "updated_at = :updated WHERE id = :id")
                        .param("state", (i % 4 < 3 ? TaskState.COMPLETED : TaskState.ACTIVE).name())
                        .param("owner", i % 2 == 0 ? owner : null, Types.VARCHAR)
                        .param("created", UtcTime.toDb(T0.plusSeconds(i)))
                        .param("updated", UtcTime.toDb(T0.plusSeconds(100 + i * 7 % 24))).param("id", id).update();
                if (i % 8 < 5) {
                    inMilestone.add(id);
                    ctx.bean(MilestoneRepository.class).linkItem(pid, HistoryEntity.TASK, id, msId);
                }
            }
        });
        Map<String, Predicate<TaskQueryRepository.TaskSummary>> conditions = new LinkedHashMap<>();
        conditions.put("state", row -> row.state() == TaskState.COMPLETED);
        conditions.put("owner", row -> owner.equals(row.ownerActorId()));
        conditions.put("attention", row -> row.state() == TaskState.COMPLETED);
        conditions.put("milestone", row -> inMilestone.contains(row.id().value()));
        conditions.put("created", row -> within(row.createdAt(), 6, 20));
        conditions.put("updated", row -> within(row.updatedAt(), 103, 120));
        TaskQueryRepository tasks = ctx.bean(TaskQueryRepository.class);
        List<TaskQueryRepository.TaskSummary> all = tasks.page(project.id(), TaskQueryRepository.Filter.NONE, MaxRows.of(50), null)
                .rows();
        assertThat(all).hasSize(24);

        for (Set<String> given : combinations(conditions.keySet())) {
            TaskQueryRepository.Filter filter = new TaskQueryRepository.Filter(given.contains("state") ? TaskState.COMPLETED : null,
                    given.contains("owner") ? owner : null, given.contains("attention") ? AttentionKind.DONE_NOT_VERIFIED : null);
            String milestone = given.contains("milestone") ? msId : null;
            List<String> expected = all.stream().filter(row -> given.stream().allMatch(name -> conditions.get(name).test(row)))
                    .map(row -> row.id().value()).toList();
            assertThat(taskIds(project, filter, dates(given), milestone)).as("the tasks with %s", given)
                    .containsExactlyElementsOf(expected);
            assertThat(tasks.count(project.id(), filter, dates(given), milestone)).as("the count with %s", given)
                    .isEqualTo(expected.size());
        }
    }

    /** No name, each name, each two names and all of them; a list has one range of dates, so not the two dates together. */
    private static Set<Set<String>> combinations(Set<String> names) {
        Set<Set<String>> all = new LinkedHashSet<>();
        all.add(Set.of());
        for (String one : names) {
            for (String other : names) {
                all.add(new TreeSet<>(List.of(one, other)));
            }
        }
        all.remove(Set.of("created", "updated"));
        for (String date : List.of("created", "updated")) {
            Set<String> most = new TreeSet<>(names);
            most.remove(date);
            all.add(most);
        }
        return all;
    }

    /** The range of dates that the names ask for: from the first second on, before the last. */
    private static DateQuery dates(Set<String> given) {
        if (given.contains("created")) {
            return new DateQuery(DateQuery.Column.CREATED, T0.plusSeconds(6), T0.plusSeconds(20), null, false);
        }
        return given.contains("updated")
                ? new DateQuery(DateQuery.Column.UPDATED, T0.plusSeconds(103), T0.plusSeconds(120), null, false) : DateQuery.NONE;
    }

    private static boolean within(Instant at, int from, int until) {
        return !at.isBefore(T0.plusSeconds(from)) && at.isBefore(T0.plusSeconds(until));
    }

    /** The completion of an issue or a task, with its history row, whose test gate the author waived. */
    private void completeWithWaiver(DeliverableTarget target, String id, String from, String to) {
        recordTransition(target.historyEntity(), id, from, to, "completed with waived tests");
        long completion = ctx.bean(HistoryQueryRepository.class).latestTransition(target.historyEntity(), id).orElseThrow().id();
        ctx.bean(TestCompletionWaiverRepository.class).insert(new TestCompletionWaiverRepository.Waiver(completion, pid,
                target, id, to, msId, 1, 1, 0, 0, 0, 0, "the rig is offline", Seed.ALICE.value(), T0.plusSeconds(10)));
    }

    /** The ids of the list of issues, tasks or specifications filtered by the kind. */
    private List<String> filteredList(Project of, AttentionKind kind, @Nullable String milestone) {
        return switch (kind.entity()) {
            case ISSUE -> issueIds(of, new IssueQueryRepository.Filter(null, null, null, null, null, null, kind), DateQuery.NONE,
                    milestone);
            case TASK -> taskIds(of, new TaskQueryRepository.Filter(null, null, kind), DateQuery.NONE, milestone);
            default -> ctx.bean(SpecQueryRepository.class).page(of.id(),
                    new SpecQueryRepository.Filter(null, null, null, null, kind), MaxRows.of(10), DateQuery.NONE, null, milestone)
                    .rows().stream().map(row -> row.id().value()).toList();
        };
    }

    /** The ids of the whole list of issues, the newest first, read two rows a page. */
    private List<String> issueIds(Project of, IssueQueryRepository.Filter filter, DateQuery dates, @Nullable String milestone) {
        List<String> found = new ArrayList<>();
        IssueQueryRepository.Position after = null;
        KeysetPage<IssueSummary> page;
        do {
            page = ctx.bean(IssueQueryRepository.class).page(of.id(), filter, MaxRows.of(2),
                    IssueQueryRepository.Order.NEWEST_FIRST, dates, after, milestone);
            for (IssueSummary row : page.rows()) {
                found.add(row.id().value());
                after = new IssueQueryRepository.Position(row.createdAt(), row.id());
            }
        } while (page.truncated());
        return found;
    }

    /** The ids of the whole list of tasks, the newest first, read two rows a page. */
    private List<String> taskIds(Project of, TaskQueryRepository.Filter filter, DateQuery dates, @Nullable String milestone) {
        List<String> found = new ArrayList<>();
        TaskQueryRepository.Position after = null;
        KeysetPage<TaskQueryRepository.TaskSummary> page;
        do {
            page = ctx.bean(TaskQueryRepository.class).page(of.id(), filter, MaxRows.of(2), dates, after, milestone);
            for (TaskQueryRepository.TaskSummary row : page.rows()) {
                found.add(row.id().value());
                after = new TaskQueryRepository.Position(row.createdAt(), row.id());
            }
        } while (page.truncated());
        return found;
    }

    private long filteredCount(Project of, AttentionKind kind, @Nullable String milestone) {
        return switch (kind.entity()) {
            case ISSUE -> ctx.bean(IssueQueryRepository.class).count(of.id(),
                    new IssueQueryRepository.Filter(null, null, null, null, null, null, kind), DateQuery.NONE, milestone);
            case TASK -> ctx.bean(TaskQueryRepository.class).count(of.id(), new TaskQueryRepository.Filter(null, null, kind),
                    DateQuery.NONE, milestone);
            default -> ctx.bean(SpecQueryRepository.class).count(of.id(),
                    new SpecQueryRepository.Filter(null, null, null, null, kind), DateQuery.NONE, milestone);
        };
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0261")
    @Test
    @DisplayName("OAuthSettingRepository.readRow handles BigDecimal, Long, Integer, and null JDBC column types")
    void oauthSettingRepositoryReadsPortableNumbers() throws SQLException {
        ResultSet rs = mock(ResultSet.class);
        when(rs.getString("op_state")).thenReturn("ON");
        when(rs.getObject("dcr_enabled")).thenReturn(BigDecimal.ONE);
        when(rs.getObject("dcr_max_clients")).thenReturn(42L);
        when(rs.getObject("prune_retention_sec")).thenReturn(null);
        when(rs.getString("dcr_redirect_hosts")).thenReturn("[\"example.test\"]");
        when(rs.getString("updated_by")).thenReturn("user:owner");
        when(rs.getTimestamp("updated_at")).thenReturn(Timestamp.from(T0));

        OAuthSettingRepository.SettingRow row = OAuthSettingRepository.readRow(rs);
        assertThat(row.dcrEnabledFlag()).isEqualTo(1);
        assertThat(row.dcrMaxClients()).isEqualTo(42);
        assertThat(row.pruneRetentionSec()).isNull();

        ResultSet rsInt = mock(ResultSet.class);
        when(rsInt.getString("op_state")).thenReturn("PAUSED");
        when(rsInt.getObject("dcr_enabled")).thenReturn(0);
        when(rsInt.getObject("dcr_max_clients")).thenReturn(BigDecimal.valueOf(10));
        when(rsInt.getObject("prune_retention_sec")).thenReturn("3600");
        when(rsInt.getInt("prune_retention_sec")).thenReturn(3600);
        when(rsInt.wasNull()).thenReturn(false);
        when(rsInt.getString("dcr_redirect_hosts")).thenReturn(null);
        when(rsInt.getString("updated_by")).thenReturn(null);
        when(rsInt.getTimestamp("updated_at")).thenReturn(null);

        OAuthSettingRepository.SettingRow row2 = OAuthSettingRepository.readRow(rsInt);
        assertThat(row2.dcrEnabledFlag()).isEqualTo(0);
        assertThat(row2.dcrMaxClients()).isEqualTo(10);
        assertThat(row2.pruneRetentionSec()).isEqualTo(3600);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0263")
    @Test
    @DisplayName("WorkRuleReadRepository, GrantStateRepository, and ProjectAttrRepository batch helpers return exact aggregates")
    void batchHelpersReturnExactResults() {
        Project p1 = seed.project();
        Project p2 = seed.project();
        WorkRuleMutationRepository wrWrite = ctx.bean(WorkRuleMutationRepository.class);
        WorkRuleAckRepository wrAck = ctx.bean(WorkRuleAckRepository.class);
        WorkRuleReadRepository wrRead = ctx.bean(WorkRuleReadRepository.class);
        GrantStateRepository grantState = ctx.bean(GrantStateRepository.class);
        SessionGrantRepository grants = ctx.bean(SessionGrantRepository.class);

        String setCode = "SHR" + p1.code().value();
        String ruleId = setCode + "-WR-0001";

        ctx.txVoid(() -> {
            wrWrite.insertNamespace(setCode, WorkRuleSetKind.SHARED);
            wrWrite.insertSharedSet(setCode, "Shared Set");
            wrWrite.insertSetLink(p1.id().value(), setCode, 1);
            wrWrite.insertSetLink(p2.id().value(), setCode, 1);
            wrWrite.insertRule(ruleId, setCode, 1, WorkRuleSetState.ACTIVE);
            wrWrite.insertRuleVer(new RuleVerRow(ruleId, setCode, 1, WorkRuleLevel.MUST, WorkRuleRole.AUTHOR, "PROCESS",
                    null, null, null, 1, List.of(WorkRulePhase.BEFORE_COMPLETE), "Title", "Body", AuthorId.OWNER.value(), T0));
            wrWrite.insertSetRev(setCode, 1, Sha256.ofText("s1").hex(), AuthorId.OWNER.value(), T0, "init", false);
            wrWrite.insertSetRev(setCode, 2, Sha256.ofText("s2").hex(), AuthorId.OWNER.value(), T0.plusSeconds(1),
                    "update", false);
            wrAck.insertAckIfAbsent(p1.id().value(), Seed.ALICE.value(), new RulesRevision(1, Sha256.ofText("h1").hex()), T0);

            grants.insert(SessionGrant.issue(ids.next(Counter.SESSION_GRANT), Seed.ALICE, p1.id(), Scope.READ,
                    AuthorId.OWNER, T0, null, null));
            grants.insert(SessionGrant.issue(ids.next(Counter.SESSION_GRANT), Seed.ALICE, p1.id(), Scope.RULE_PUBLISH,
                    AuthorId.OWNER, T0, null, null));

            attrs.replace(p1.id().value(), ProjectAttrDef.KIND,
                    List.of(ProjectAttrValue.ofCode(ProjectAttrDef.KIND, CodeGroup.PROJECT_KIND,
                            CodeValue.of("software"), true)),
                    AuthorId.OWNER, T0);
            attrs.replace(p2.id().value(), ProjectAttrDef.KIND,
                    List.of(ProjectAttrValue.ofCode(ProjectAttrDef.KIND, CodeGroup.PROJECT_KIND,
                            CodeValue.of("software"), true)),
                    AuthorId.OWNER, T0);
        });

        assertThat(wrRead.findRules(List.of())).isEmpty();
        assertThat(wrRead.findRules(List.of(ruleId))).containsKey(ruleId);
        assertThat(wrRead.findLatestRuleVers(List.of())).isEmpty();
        assertThat(wrRead.findLatestRuleVers(List.of(ruleId)).get(ruleId).verNo()).isEqualTo(1L);
        assertThat(wrRead.findSets(List.of())).isEmpty();
        assertThat(wrRead.findSets(List.of(setCode))).containsKey(setCode);
        assertThat(wrRead.latestSetRevs(List.of())).isEmpty();
        assertThat(wrRead.latestSetRevs(List.of(setCode)).get(setCode).revNo()).isEqualTo(2L);
        assertThat(wrRead.linkedProjectCountsOfSets(List.of())).isEmpty();
        assertThat(wrRead.linkedProjectCountsOfSets(List.of(setCode))).containsEntry(setCode, 2);
        assertThat(wrRead.ackedAuthorsAtRev(p1.id().value(), 1)).containsExactly(Seed.ALICE.value());

        assertThat(grantState.liveAuthorsOfProject(p1.id(), T0.plusSeconds(10))).containsExactly(Seed.ALICE.value());
        assertThat(grantState.hasLiveScopeOnProject(p1.id(), Scope.RULE_PUBLISH, T0.plusSeconds(10))).isTrue();
        assertThat(grantState.hasLiveScopeOnProject(p2.id(), Scope.RULE_PUBLISH, T0.plusSeconds(10))).isFalse();

        assertThat(attrs.countProjectsUsingCode(CodeGroup.PROJECT_KIND, CodeValue.of("software")))
                .isGreaterThanOrEqualTo(2L);
        Map<String, Long> byCode = attrs.countProjectsByCodeInGroup(CodeGroup.PROJECT_KIND);
        assertThat(byCode.get("software")).isGreaterThanOrEqualTo(2L);
    }
}
