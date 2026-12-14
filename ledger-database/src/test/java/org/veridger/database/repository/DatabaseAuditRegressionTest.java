// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.veridger.database.support.LedgerDatabaseExtension;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.Seed;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.model.Issue;
import org.veridger.domain.model.Project;
import org.veridger.domain.model.ProjectAttrDef;
import org.veridger.domain.model.ProjectAttrValue;
import org.veridger.domain.model.SessionGrant;
import org.veridger.domain.model.Task;
import org.veridger.domain.rule.ActorAssurance;
import org.veridger.domain.rule.AttentionKind;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.rule.TaskState;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.rule.TestPlanState;
import org.veridger.domain.rule.TestRunSource;
import org.veridger.domain.rule.TestRunState;
import org.veridger.domain.rule.TestWaiverKind;
import org.veridger.domain.rule.TestWaiverState;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.JsonDocument;
import org.veridger.domain.value.MaxRows;
import org.veridger.domain.value.OperationKey;
import org.veridger.domain.value.Sha256;
import org.veridger.domain.workrule.WorkRuleLevel;
import org.veridger.domain.workrule.WorkRulePhase;
import org.veridger.domain.workrule.WorkRuleRole;
import org.veridger.domain.workrule.WorkRuleSetKind;
import org.veridger.domain.workrule.WorkRuleSetState;

/**
 * Regression tests for database layer fixes: {@code AttentionSql} revision-scoped waivers and non-CI failure preservation,
 * {@code TestPlanRepository.revisionToReuse} excluding {@code ABANDONED} held revisions, portable numeric reading in
 * {@code OAuthSettingRepository}, batch work-rule/grant lookups, and affected-project code counting.
 */
@ExtendWith(LedgerDatabaseExtension.class)
class DatabaseAuditRegressionTest {

    private static final Instant T0 = Instant.parse("2026-12-14T00:00:00Z");

    private LedgerTestContext ctx;
    private Seed seed;

    @BeforeEach
    void setUp(LedgerTestContext ctx) {
        this.ctx = ctx;
        this.seed = new Seed(ctx);
    }

    @Test
    @DisplayName("TestPlanRepository.revisionToReuse skips ABANDONED HELD revisions while reusing undecided HELD and published head")
    void revisionToReuseExcludesAbandonedHeldRevisions() {
        Project project = seed.project();
        String pid = project.id().value();
        String code = project.code().value();
        String msId = "ms-" + UUID.randomUUID().toString().substring(0, 8);
        ctx.tx(() -> {
            ctx.bean(MilestoneRepository.class).insert(pid, msId, "1.0", "first");
            return null;
        });
        TestPlanRepository plans = ctx.bean(TestPlanRepository.class);

        String revHead = code + "-TP-0001";
        String revAbandoned = code + "-TP-0002";
        String revPending = code + "-TP-0003";
        String shaHead = Sha256.ofText("head-manifest").hex();
        String shaHeld = Sha256.ofText("held-manifest").hex();

        ctx.tx(() -> {
            // Head revision that was originally HELD and approved to PUBLISHED via decision
            plans.insertRevision(new TestPlanRepository.Revision(revHead, pid, msId, 1, null, shaHead, "r1",
                    1, 1, 0, 0, 0, TestPlanState.HELD, "initial hold", Seed.ALICE.value(), T0));
            plans.insertDecision(new TestPlanRepository.Decision(revHead, TestPlanState.PUBLISHED, "approved",
                    AuthorId.OWNER.value(), T0.plusSeconds(1)));
            TestPlanRepository.Head h0 = plans.headOrCreate(pid, msId);
            plans.moveHead(h0, revHead);

            // Child HELD revision that was ABANDONED
            plans.insertRevision(new TestPlanRepository.Revision(revAbandoned, pid, msId, 2, revHead, shaHeld, "r2",
                    1, 0, 1, 0, 0, TestPlanState.HELD, "dropped case", Seed.ALICE.value(), T0.plusSeconds(2)));
            plans.insertDecision(new TestPlanRepository.Decision(revAbandoned, TestPlanState.ABANDONED, "rejected",
                    AuthorId.OWNER.value(), T0.plusSeconds(3)));
            return null;
        });

        // Published head is still reused even though it has a PUBLISHED decision
        assertThat(plans.revisionToReuse(pid, msId, shaHead, revHead))
                .map(TestPlanRepository.Revision::id).contains(revHead);
        // ABANDONED child HELD revision must NOT be reused
        assertThat(plans.revisionToReuse(pid, msId, shaHeld, revHead)).isEmpty();

        // New undecided HELD revision with the same manifest sha IS reused
        ctx.tx(() -> {
            plans.insertRevision(new TestPlanRepository.Revision(revPending, pid, msId, 3, revHead, shaHeld, "r3",
                    1, 0, 1, 0, 0, TestPlanState.HELD, "dropped case again", Seed.ALICE.value(), T0.plusSeconds(4)));
            return null;
        });
        assertThat(plans.revisionToReuse(pid, msId, shaHeld, revHead))
                .map(TestPlanRepository.Revision::id).contains(revPending);
    }

    @Test
    @DisplayName("AttentionSql enforces head plan_rev_id on waivers and keeps local failures visible after CI runs when test_ci_gate=N")
    void attentionSqlChecksWaiverRevisionAndNonCiLatestOutcome() {
        Project project = seed.project();
        String pid = project.id().value();
        String code = project.code().value();
        String msId = "ms-" + UUID.randomUUID().toString().substring(0, 8);
        ctx.tx(() -> {
            ctx.bean(MilestoneRepository.class).insert(pid, msId, "1.0", "first");
            return null;
        });
        Issue issue = seed.issue(project, 1, "completed issue", T0);

        TestPlanRepository plans = ctx.bean(TestPlanRepository.class);
        TestScopeRepository scopes = ctx.bean(TestScopeRepository.class);
        TestRunRepository runs = ctx.bean(TestRunRepository.class);
        TestWaiverRepository waivers = ctx.bean(TestWaiverRepository.class);
        IssueRepository issues = ctx.bean(IssueRepository.class);
        HistoryRepository history = ctx.bean(HistoryRepository.class);
        IdAllocator ids = ctx.bean(IdAllocator.class);
        ProjectAttrRepository attrs = ctx.bean(ProjectAttrRepository.class);
        AttentionQueryRepository attention = ctx.bean(AttentionQueryRepository.class);

        String caseId = code + "-TC-000001";
        String rev1 = code + "-TP-0001";
        String rev2 = code + "-TP-0002";

        LedgerTestContext.as(Seed.ALICE, () -> ctx.tx(() -> {
            // Resolve the issue at T0 + 10s
            issues.save(issue.transitioned(IssueStatus.RESOLVED, null, T0.plusSeconds(10)));
            history.insert(new HistoryEntry(ids.next(Counter.HISTORY), T0.plusSeconds(10), Seed.ALICE,
                    Channel.AUTHOR.login(), ActorAssurance.DECLARED, HistoryEntity.ISSUE, issue.id().value(),
                    HistoryOp.TRANSITION, IssueStatus.OPEN.name(), IssueStatus.RESOLVED.name(),
                    JsonDocument.EMPTY_OBJECT, null, "resolved before failure", null, null, null,
                    OperationKey.parse(UUID.randomUUID().toString()), null, null));

            plans.insertCases(List.of(new TestPlanRepository.Case(caseId, pid, 1, "pkg.A.t1()",
                    Sha256.ofText("pkg.A.t1()").hex(), "junit5", "T1", null, null, rev1, TestCaseState.ACTIVE,
                    Seed.ALICE.value(), T0)));
            plans.insertRevision(new TestPlanRepository.Revision(rev1, pid, msId, 1, null,
                    Sha256.ofText("m1").hex(), "r1", 1, 1, 0, 0, 0, TestPlanState.PUBLISHED, null,
                    Seed.ALICE.value(), T0));
            plans.insertMembers(rev1, List.of(new TestPlanRepository.Member(caseId, false)));
            plans.insertRevision(new TestPlanRepository.Revision(rev2, pid, msId, 2, rev1,
                    Sha256.ofText("m2").hex(), "r2", 1, 0, 0, 0, 0, TestPlanState.PUBLISHED, null,
                    Seed.ALICE.value(), T0.plusSeconds(5)));
            plans.insertMembers(rev2, List.of(new TestPlanRepository.Member(caseId, false)));

            TestPlanRepository.Head h0 = plans.headOrCreate(pid, msId);
            TestPlanRepository.Head h1 = plans.moveHead(h0, rev1);
            TestPlanRepository.Head h2 = plans.moveHead(h1, rev2);

            // Scope owner points to current head rev2
            scopes.replaceMembers(new TestScopeRepository.Owner("ISSUE", issue.id().value()), pid, msId, rev2,
                    List.of(caseId));

            // Stale APPROVED waiver from rev1 (must NOT hide failure on head rev2)
            String staleWaiverId = "w-stale-" + code;
            waivers.insert(new TestWaiverRepository.Waiver(staleWaiverId, pid, msId, caseId, rev1,
                    TestWaiverKind.FAIL, "old waiver", TestWaiverState.REQUESTED, Seed.ALICE.value(), T0.plusSeconds(1),
                    null, null, null, 0));
            assertThat(waivers.decide(staleWaiverId, 0L, TestWaiverState.APPROVED, AuthorId.OWNER.value(),
                    T0.plusSeconds(2), "approved on rev1")).isTrue();

            // 1) Local FAIL after completion (publish_seq = h2.publishSeq + 1)
            long seq1 = plans.nextPublishSeq(h2);
            TestRunRepository.Run localFail = new TestRunRepository.Run(code + "-TR-0001", pid, msId, 1, rev2,
                    "rk-local-fail", Sha256.ofText("rk1").hex(), "local", TestRunSource.LOCAL, null, null, null, 1,
                    TestRunState.OPEN, null, 0, 0, 0, 0, 0, Seed.ALICE.value(), T0.plusSeconds(20), null, 0);
            runs.insertRun(localFail);
            List<TestRunRepository.Result> failRes = List.of(
                    new TestRunRepository.Result(caseId, 1, TestOutcome.FAIL, false, 1, null, "failed"));
            runs.insertResults(localFail.id(), failRes);
            runs.publish(localFail, seq1, 0, 1, 0, 0, 0, T0.plusSeconds(20));
            runs.applyResults(pid, msId, localFail, failRes, seq1, T0.plusSeconds(20));

            // 2) Subsequent CI PASS overwrites test_case_state, while test_ci_gate='N' (default)
            TestPlanRepository.Head h3 = plans.head(pid, msId).orElseThrow();
            long seq2 = plans.nextPublishSeq(h3);
            TestRunRepository.Run ciPass = new TestRunRepository.Run(code + "-TR-0002", pid, msId, 2, rev2,
                    "rk-ci-pass", Sha256.ofText("rk2").hex(), "ci", TestRunSource.CI, "sub", "main", "deadbeef", 1,
                    TestRunState.OPEN, null, 0, 0, 0, 0, 0, "ci:bot", T0.plusSeconds(30), null, 0);
            runs.insertRun(ciPass);
            List<TestRunRepository.Result> passRes = List.of(
                    new TestRunRepository.Result(caseId, 1, TestOutcome.PASS, false, 1, null, null));
            runs.insertResults(ciPass.id(), passRes);
            runs.publish(ciPass, seq2, 1, 0, 0, 0, 0, T0.plusSeconds(30));
            runs.applyResults(pid, msId, ciPass, passRes, seq2, T0.plusSeconds(30));
            return null;
        }));

        // With test_ci_gate='N', stale rev1 waiver does NOT hide failure AND CI PASS does NOT overwrite local FAIL
        assertThat(attention.page(project.id(), AttentionKind.RESOLVED_THEN_FAILED, MaxRows.of(10), null).rows())
                .extracting(AttentionQueryRepository.Item::id)
                .containsExactly(issue.id().value());

        // Switching test_ci_gate='Y' makes CI PASS count -> alert clears
        ctx.tx(() -> {
            attrs.replace(pid, ProjectAttrDef.TEST_CI_GATE,
                    List.of(ProjectAttrValue.ofText(ProjectAttrDef.TEST_CI_GATE, "Y")), AuthorId.OWNER, T0.plusSeconds(35));
            return null;
        });
        assertThat(attention.page(project.id(), AttentionKind.RESOLVED_THEN_FAILED, MaxRows.of(10), null).rows())
                .isEmpty();

        // Back to test_ci_gate='N' -> alert returns; adding APPROVED waiver on current rev2 hides it
        ctx.tx(() -> {
            attrs.replace(pid, ProjectAttrDef.TEST_CI_GATE,
                    List.of(ProjectAttrValue.ofText(ProjectAttrDef.TEST_CI_GATE, "N")), AuthorId.OWNER, T0.plusSeconds(36));
            return null;
        });
        assertThat(attention.page(project.id(), AttentionKind.RESOLVED_THEN_FAILED, MaxRows.of(10), null).rows())
                .extracting(AttentionQueryRepository.Item::id)
                .containsExactly(issue.id().value());

        ctx.tx(() -> {
            String currWaiverId = "w-curr-" + code;
            waivers.insert(new TestWaiverRepository.Waiver(currWaiverId, pid, msId, caseId, rev2,
                    TestWaiverKind.FAIL, "current rev waiver", TestWaiverState.REQUESTED, Seed.ALICE.value(),
                    T0.plusSeconds(40), null, null, null, 0));
            assertThat(waivers.decide(currWaiverId, 0L, TestWaiverState.APPROVED, AuthorId.OWNER.value(),
                    T0.plusSeconds(41), "approved on rev2")).isTrue();
            return null;
        });
        assertThat(attention.page(project.id(), AttentionKind.RESOLVED_THEN_FAILED, MaxRows.of(10), null).rows())
                .isEmpty();
    }

    @Test
    @DisplayName("AttentionSql ignores post-completion CI failures when test_ci_gate=N and surfaces them only when test_ci_gate=Y")
    void attentionSqlIgnoresCiFailuresWhenCiGateIsOff() {
        Project project = seed.project();
        String pid = project.id().value();
        String code = project.code().value();
        String msId = "ms-" + UUID.randomUUID().toString().substring(0, 8);
        ctx.tx(() -> {
            ctx.bean(MilestoneRepository.class).insert(pid, msId, "1.0", "first");
            return null;
        });
        Issue issue = seed.issue(project, 1, "completed issue", T0);
        Task task = seed.task(project, 1, "completed task");

        TestPlanRepository plans = ctx.bean(TestPlanRepository.class);
        TestScopeRepository scopes = ctx.bean(TestScopeRepository.class);
        TestRunRepository runs = ctx.bean(TestRunRepository.class);
        IssueRepository issues = ctx.bean(IssueRepository.class);
        TaskRepository tasks = ctx.bean(TaskRepository.class);
        HistoryRepository history = ctx.bean(HistoryRepository.class);
        IdAllocator ids = ctx.bean(IdAllocator.class);
        ProjectAttrRepository attrs = ctx.bean(ProjectAttrRepository.class);
        AttentionQueryRepository attention = ctx.bean(AttentionQueryRepository.class);

        String caseId = code + "-TC-000001";
        String rev1 = code + "-TP-0001";

        LedgerTestContext.as(Seed.ALICE, () -> ctx.tx(() -> {
            issues.save(issue.transitioned(IssueStatus.RESOLVED, null, T0.plusSeconds(10)));
            history.insert(new HistoryEntry(ids.next(Counter.HISTORY), T0.plusSeconds(10), Seed.ALICE,
                    Channel.AUTHOR.login(), ActorAssurance.DECLARED, HistoryEntity.ISSUE, issue.id().value(),
                    HistoryOp.TRANSITION, IssueStatus.OPEN.name(), IssueStatus.RESOLVED.name(),
                    JsonDocument.EMPTY_OBJECT, null, "resolved before CI failure", null, null, null,
                    OperationKey.parse(UUID.randomUUID().toString()), null, null));

            tasks.save(task.transitioned(TaskState.COMPLETED, T0.plusSeconds(10)));
            history.insert(new HistoryEntry(ids.next(Counter.HISTORY), T0.plusSeconds(10), Seed.ALICE,
                    Channel.AUTHOR.login(), ActorAssurance.DECLARED, HistoryEntity.TASK, task.id().value(),
                    HistoryOp.TRANSITION, TaskState.ACTIVE.name(), TaskState.COMPLETED.name(),
                    JsonDocument.EMPTY_OBJECT, null, "completed before CI failure", null, null, null,
                    OperationKey.parse(UUID.randomUUID().toString()), null, null));

            plans.insertCases(List.of(new TestPlanRepository.Case(caseId, pid, 1, "pkg.B.t1()",
                    Sha256.ofText("pkg.B.t1()").hex(), "junit5", "B1", null, null, rev1, TestCaseState.ACTIVE,
                    Seed.ALICE.value(), T0)));
            plans.insertRevision(new TestPlanRepository.Revision(rev1, pid, msId, 1, null,
                    Sha256.ofText("ci-gate-m1").hex(), "r1", 1, 1, 0, 0, 0, TestPlanState.PUBLISHED, null,
                    Seed.ALICE.value(), T0));
            plans.insertMembers(rev1, List.of(new TestPlanRepository.Member(caseId, false)));

            TestPlanRepository.Head h0 = plans.headOrCreate(pid, msId);
            TestPlanRepository.Head h1 = plans.moveHead(h0, rev1);

            scopes.replaceMembers(new TestScopeRepository.Owner("ISSUE", issue.id().value()), pid, msId, rev1,
                    List.of(caseId));
            scopes.replaceMembers(new TestScopeRepository.Owner("TASK", task.id().value()), pid, msId, rev1,
                    List.of(caseId));

            // 1) Local PASS after completion
            long seq1 = plans.nextPublishSeq(h1);
            TestRunRepository.Run localPass = new TestRunRepository.Run(code + "-TR-0001", pid, msId, 1, rev1,
                    "rk-local-pass", Sha256.ofText("rk-lp").hex(), "local", TestRunSource.LOCAL, null, null, null, 1,
                    TestRunState.OPEN, null, 0, 0, 0, 0, 0, Seed.ALICE.value(), T0.plusSeconds(20), null, 0);
            runs.insertRun(localPass);
            List<TestRunRepository.Result> passRes = List.of(
                    new TestRunRepository.Result(caseId, 1, TestOutcome.PASS, false, 1, null, null));
            runs.insertResults(localPass.id(), passRes);
            runs.publish(localPass, seq1, 1, 0, 0, 0, 0, T0.plusSeconds(20));
            runs.applyResults(pid, msId, localPass, passRes, seq1, T0.plusSeconds(20));

            // 2) Subsequent CI FAIL after completion while test_ci_gate='N' (default)
            TestPlanRepository.Head h2 = plans.head(pid, msId).orElseThrow();
            long seq2 = plans.nextPublishSeq(h2);
            TestRunRepository.Run ciFail = new TestRunRepository.Run(code + "-TR-0002", pid, msId, 2, rev1,
                    "rk-ci-fail", Sha256.ofText("rk-cf").hex(), "ci", TestRunSource.CI, "sub", "main", "cafebabe", 1,
                    TestRunState.OPEN, null, 0, 0, 0, 0, 0, "ci:bot", T0.plusSeconds(30), null, 0);
            runs.insertRun(ciFail);
            List<TestRunRepository.Result> failRes = List.of(
                    new TestRunRepository.Result(caseId, 1, TestOutcome.FAIL, false, 1, null, "ci failed"));
            runs.insertResults(ciFail.id(), failRes);
            runs.publish(ciFail, seq2, 0, 1, 0, 0, 0, T0.plusSeconds(30));
            runs.applyResults(pid, msId, ciFail, failRes, seq2, T0.plusSeconds(30));
            return null;
        }));

        // Default test_ci_gate='N': post-completion CI FAIL must NOT trigger false positives
        assertThat(attention.page(project.id(), AttentionKind.RESOLVED_THEN_FAILED, MaxRows.of(10), null).rows())
                .isEmpty();
        assertThat(attention.page(project.id(), AttentionKind.DONE_THEN_FAILED, MaxRows.of(10), null).rows())
                .isEmpty();

        // Enabling test_ci_gate='Y': CI FAIL must surface for both issue and task
        ctx.tx(() -> {
            attrs.replace(pid, ProjectAttrDef.TEST_CI_GATE,
                    List.of(ProjectAttrValue.ofText(ProjectAttrDef.TEST_CI_GATE, "Y")), AuthorId.OWNER, T0.plusSeconds(35));
            return null;
        });
        assertThat(attention.page(project.id(), AttentionKind.RESOLVED_THEN_FAILED, MaxRows.of(10), null).rows())
                .extracting(AttentionQueryRepository.Item::id)
                .containsExactly(issue.id().value());
        assertThat(attention.page(project.id(), AttentionKind.DONE_THEN_FAILED, MaxRows.of(10), null).rows())
                .extracting(AttentionQueryRepository.Item::id)
                .containsExactly(task.id().value());

        // Switching back to test_ci_gate='N': CI-only failure alerts disappear again
        ctx.tx(() -> {
            attrs.replace(pid, ProjectAttrDef.TEST_CI_GATE,
                    List.of(ProjectAttrValue.ofText(ProjectAttrDef.TEST_CI_GATE, "N")), AuthorId.OWNER, T0.plusSeconds(36));
            return null;
        });
        assertThat(attention.page(project.id(), AttentionKind.RESOLVED_THEN_FAILED, MaxRows.of(10), null).rows())
                .isEmpty();
        assertThat(attention.page(project.id(), AttentionKind.DONE_THEN_FAILED, MaxRows.of(10), null).rows())
                .isEmpty();
    }

    @Test
    @DisplayName("OAuthSettingRepository.readRow handles BigDecimal, Long, Integer, and null JDBC column types")
    void oauthSettingRepositoryReadsPortableNumbers() throws Exception {
        ResultSet rs = mock(ResultSet.class);
        when(rs.getString("op_state")).thenReturn("ON");
        when(rs.getObject("dcr_enabled")).thenReturn(BigDecimal.ONE);
        when(rs.getObject("dcr_max_clients")).thenReturn(42L);
        when(rs.getObject("prune_retention_sec")).thenReturn(null);
        when(rs.getString("dcr_redirect_hosts")).thenReturn("[\"example.test\"]");
        when(rs.getString("updated_by")).thenReturn("user:owner");
        when(rs.getTimestamp("updated_at")).thenReturn(Timestamp.from(T0));

        OAuthSettingRepository.SettingRow row = OAuthSettingRepository.readRow(rs, 0);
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

        OAuthSettingRepository.SettingRow row2 = OAuthSettingRepository.readRow(rsInt, 0);
        assertThat(row2.dcrEnabledFlag()).isEqualTo(0);
        assertThat(row2.dcrMaxClients()).isEqualTo(10);
        assertThat(row2.pruneRetentionSec()).isEqualTo(3600);
    }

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
        ProjectAttrRepository attrs = ctx.bean(ProjectAttrRepository.class);
        IdAllocator ids = ctx.bean(IdAllocator.class);

        String setCode = "SHR" + p1.code().value();
        String ruleId = setCode + "-WR-0001";

        ctx.tx(() -> {
            wrWrite.insertNamespace(setCode, WorkRuleSetKind.SHARED);
            wrWrite.insertSet(setCode, WorkRuleSetKind.SHARED, null, "Shared Set", false);
            wrWrite.insertSetLink(p1.id().value(), setCode, 1);
            wrWrite.insertSetLink(p2.id().value(), setCode, 1);
            wrWrite.insertRule(ruleId, setCode, 1, WorkRuleSetState.ACTIVE);
            wrWrite.insertRuleVer(ruleId, 1, WorkRuleLevel.MUST, WorkRuleRole.AUTHOR, "PROCESS", null, null, null, 1,
                    List.of(WorkRulePhase.BEFORE_COMPLETE), "Title", "Body", AuthorId.OWNER.value(), T0);
            wrWrite.insertSetRev(setCode, 1, Sha256.ofText("s1").hex(), AuthorId.OWNER.value(), T0, "init", false);
            wrWrite.insertSetRev(setCode, 2, Sha256.ofText("s2").hex(), AuthorId.OWNER.value(), T0.plusSeconds(1),
                    "update", false);
            wrAck.insertAckIfAbsent(p1.id().value(), Seed.ALICE.value(), 1, Sha256.ofText("h1").hex(), T0);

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
            return null;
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
