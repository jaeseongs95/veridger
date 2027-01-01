// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.dao.DataIntegrityViolationException;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.WorkRuleReadRepository.RuleVerRow;
import org.veridger.database.support.LedgerDatabaseExtension;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.Seed;
import org.veridger.database.support.StoredResults;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.model.Deliverable;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.model.Issue;
import org.veridger.domain.model.IssueTaskLink;
import org.veridger.domain.model.Project;
import org.veridger.domain.model.ProjectAttrDef;
import org.veridger.domain.model.ProjectAttrValue;
import org.veridger.domain.model.ProjectAttributes;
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
import org.veridger.domain.rule.OAuthOperationalState;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.rule.SpecStatus;
import org.veridger.domain.rule.TaskState;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.rule.TestRunSource;
import org.veridger.domain.rule.TestRunState;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.FilterValues;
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
import org.veridger.testplatform.database.StoredRows;

/**
 * Regression tests for database layer fixes: {@code AttentionSql} milestone-scoped links and non-CI failure preservation,
 * the round trip of the OAuth settings, batch work-rule/grant lookups, and affected-project code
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
        store(ProjectAttrDef.TEST_CASES, "Y");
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

    /** Stores the value of an attribute of the project; null: the project follows the default. */
    private void store(String attribute, @Nullable String value) {
        ctx.txVoid(() -> attrs.replace(pid, attribute,
                value == null ? List.of() : List.of(ProjectAttrValue.ofText(attribute, value)), AuthorId.OWNER, T0));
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
        TestRunRepository.Summary summary = insertCase(caseId, 1, title, purpose, ref);
        scopes.replaceMembers(new TestScopeRepository.Owner("ISSUE", issue.id().value()), pid, msId, List.of(caseId));
        return summary;
    }

    /** Inserts a test case and links it to the milestone, whose summary it answers. */
    private TestRunRepository.Summary insertCase(String id, int no, String title, String purpose, String ref) {
        String refHash = Sha256.ofText(ref).hex();
        cases.insertCases(List.of(new TestCaseRepository.Case(id, pid, "UNIT", no, no, title, null,
                purpose, null, null, null, null, null, null, null, ref, refHash, refHash,
                "junit5", null, null, TestCaseState.ACTIVE, 0, Seed.ALICE.value(), T0,
                Seed.ALICE.value(), T0)));
        TestRunRepository.Summary summary = runs.ensureSummary(pid, msId);
        cases.linkCases(List.of(new TestCaseRepository.MilestoneLink(pid, id, msId, false, summary.publishSeq(),
                Seed.ALICE.value(), T0)));
        return summary;
    }

    /** Inserts the run with a failure of the test case and publishes it. */
    private void publishFailure(TestRunRepository.Run run, long seq, String message, Instant at) {
        runs.insertRun(run);
        List<TestRunRepository.Result> results = List.of(
                new TestRunRepository.Result(caseId, 1, TestOutcome.FAIL, false, 1, null, message));
        StoredResults.insert(ctx, run.id(), results);
        runs.publish(run, seq, 0, 1, 0, 0, 0, at);
        runs.applyRun(pid, msId, run, seq, at);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7428")
    @Test
    @DisplayName("AttentionSql enforces linked_seq on relinked cases and keeps local failures visible after CI runs when test_ci_gate=N")
    void attentionSqlChecksLinkedSeqAndNonCiLatestOutcome() {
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
            StoredResults.insert(ctx, ciPass.id(), passRes);
            runs.publish(ciPass, seq2, 1, 0, 0, 0, 0, T0.plusSeconds(30));
            runs.applyRun(pid, msId, ciPass, seq2, T0.plusSeconds(30));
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

        // Back to test_ci_gate='N' -> alert returns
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
            StoredResults.insert(ctx, localPass.id(), passRes);
            runs.publish(localPass, seq1, 1, 0, 0, 0, 0, T0.plusSeconds(20));
            runs.applyRun(pid, msId, localPass, seq1, T0.plusSeconds(20));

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

    /** Publishes a run in which one case fails and the other passes. */
    private void publishRun(int no, TestRunSource source, String failing, String passing, Instant at) {
        String run = code + "-TR-000" + no;
        TestRunRepository.Run published = new TestRunRepository.Run(run, pid, msId, no, run, Sha256.ofText(run).hex(), null, source,
                null, null, null, 1, TestRunState.OPEN, null, 0, 0, 0, 0, 0, Seed.ALICE.value(), at, null, 0);
        long seq = runs.nextPublishSeq(runs.summary(pid, msId).orElseThrow());
        runs.insertRun(published);
        List<TestRunRepository.Result> results = List.of(
                new TestRunRepository.Result(failing, 1, TestOutcome.FAIL, false, 1, null, "failed"),
                new TestRunRepository.Result(passing, 1, TestOutcome.PASS, false, 1, null, null));
        StoredResults.insert(ctx, published.id(), results);
        runs.publish(published, seq, 1, 1, 0, 0, 0, at);
        runs.applyRun(pid, msId, published, seq, at);
    }

    /** Changes the default of an attribute for every project: only in a database of the test's own. */
    private void changeDefault(String attribute, @Nullable String value) {
        ctx.txVoid(() -> assertThat(ctx.jdbc().sql("UPDATE project_attr_def SET default_val = :value WHERE attr_name = :name")
                .param("value", value, Types.VARCHAR).param("name", attribute).update()).isEqualTo(1));
    }

    private List<String> attentionIds(AttentionKind kind) {
        return attention.page(project.id(), kind, MaxRows.of(10), null).rows().stream().map(AttentionQueryRepository.Item::id).toList();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10301")
    @Test
    @DisplayName("a failure after a completion is looked for by the attributes in effect, the value of the project or else the default: "
            + "among all results with the CI gate on, among those outside CI with it off, and not at all with test cases off")
    void failuresAfterACompletionFollowTheAttributesInEffect() {
        // the defaults of the attributes hold for every project of the database: a database of its own
        try (LedgerTestContext own = LedgerTestContext.create()) {
            setUp(own);
            Task task = seed.task(project, 1, "completed task");
            String ciFails = code + "-TC-UNIT-0002";
            LedgerTestContext.asVoid(Seed.ALICE, () -> ctx.txVoid(() -> {
                resolveIssue("resolved before the failure outside CI");
                ctx.bean(TaskRepository.class).save(task.transitioned(TaskState.COMPLETED, T0.plusSeconds(10)));
                recordTransition(HistoryEntity.TASK, task.id().value(), TaskState.ACTIVE.name(), TaskState.COMPLETED.name(),
                        "completed before the failure in CI");
                insertCaseInScope("D1", "Fails outside CI", "pkg.D.own()");
                insertCase(ciFails, 2, "D2", "Fails in CI", "pkg.D.ci()");
                scopes.replaceMembers(new TestScopeRepository.Owner("TASK", task.id().value()), pid, msId, List.of(ciFails));
                publishRun(1, TestRunSource.LOCAL, caseId, ciFails, T0.plusSeconds(20));
                publishRun(2, TestRunSource.CI, ciFails, caseId, T0.plusSeconds(30));
            }));
            for (String byDefault : List.of("NN", "NY", "YN", "YY")) {
                changeDefault(ProjectAttrDef.TEST_CASES, byDefault.substring(0, 1));
                changeDefault(ProjectAttrDef.TEST_CI_GATE, byDefault.substring(1));
                for (String ofProject : List.of("--", "-N", "-Y", "N-", "NN", "NY", "Y-", "YN", "YY")) {
                    store(ProjectAttrDef.TEST_CASES, ofProject.startsWith("-") ? null : ofProject.substring(0, 1));
                    store(ProjectAttrDef.TEST_CI_GATE, ofProject.endsWith("-") ? null : ofProject.substring(1));

                    ProjectAttributes inEffect = new ProjectAttributes(pid, attrs.definitions(), attrs.values(pid));
                    boolean outsideCi = inEffect.testsEnabled() && !inEffect.testCiGate();
                    assertThat(attentionIds(AttentionKind.RESOLVED_THEN_FAILED))
                            .as("the failure outside CI with the defaults %s and the values %s", byDefault, ofProject)
                            .isEqualTo(outsideCi ? List.of(issue.id().value()) : List.of());
                    assertThat(attentionIds(AttentionKind.DONE_THEN_FAILED))
                            .as("the failure in CI with the defaults %s and the values %s", byDefault, ofProject)
                            .isEqualTo(inEffect.testCiGate() ? List.of(task.id().value()) : List.of());
                }
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10302")
    @Test
    @DisplayName("the largest cap of a count of attention is a cap like any other")
    void theLargestCapCounts() {
        assertThat(attention.counts(project.id(), Integer.MAX_VALUE, Set.of(AttentionKind.OPEN_NO_OWNER)))
                .isEqualTo(Map.of(AttentionKind.OPEN_NO_OWNER, new AttentionQueryRepository.BoundedCount(1, false)));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9845")
    @Test
    @DisplayName("for every kind of an issue, a task and a specification the filtered list, its pages, its count and the attention list "
            + "have the same rows: those of the kind alone, in the milestone when one is given, and none where the project has none")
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
    @DisplayName("the list of issues, its pages and its count have the rows that match every given condition: with no condition, with "
            + "each one, with each two and with all of them")
    void issueListsAndCountsMatchEveryCombinationOfConditions() {
        String owner = Seed.BOB.value();
        TaskId taskId = seed.task(project, 1, "linked task").id();
        TaskId otherTask = seed.task(project, 2, "task of the other issues").id();
        Set<String> linked = new HashSet<>();
        Set<String> inMilestone = new HashSet<>();
        ctx.txVoid(() -> {
            for (int i = 2; i <= 25; i++) {
                String id = seed.issue(project, i, "issue " + i, T0.plusSeconds(i)).id().value();
                ctx.jdbc().sql("UPDATE issue SET status = :status, severity = :severity, category = :category, "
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
            IssueQueryRepository.Filter filter = IssueQueryRepository.Filter.of(
                    FilterValues.one(given.contains("status") ? IssueStatus.OPEN : null),
                            FilterValues.one(given.contains("severity") ? CodeValue.of("P1") : null),
                    FilterValues.one(given.contains("category") ? CodeValue.of("PROCESS") : null),
                            given.contains("from") ? T0.plusSeconds(4) : null,
                    given.contains("to") ? T0.plusSeconds(22) : null, FilterValues.one(given.contains("owner") ? owner : null),
                    FilterValues.one(given.contains("attention") ? AttentionKind.OPEN_NO_OWNER : null),
                            given.contains("task") ? taskId : null);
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
    @DisplayName("the list of tasks, its pages and its count have the rows that match every given condition: with no condition, with each "
            + "one, with each two and with all of them")
    void taskListsAndCountsMatchEveryCombinationOfConditions() {
        String owner = Seed.BOB.value();
        Set<String> inMilestone = new HashSet<>();
        ctx.txVoid(() -> {
            for (int i = 1; i <= 24; i++) {
                String id = seed.task(project, i, "task " + i).id().value();
                ctx.jdbc().sql("UPDATE task SET state = :state, owner_actor_id = :owner, created_at = :created, "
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
            TaskQueryRepository.Filter filter = TaskQueryRepository.Filter.of(
                    FilterValues.one(given.contains("state") ? TaskState.COMPLETED : null),
                    FilterValues.one(given.contains("owner") ? owner : null),
                            FilterValues.one(given.contains("attention") ? AttentionKind.DONE_NOT_VERIFIED : null));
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
            case ISSUE -> issueIds(of, IssueQueryRepository.Filter.of(List.of(), List.of(), List.of(), null, null, List.of(),
                    List.of(kind)), DateQuery.NONE,
                    milestone);
            case TASK -> taskIds(of, TaskQueryRepository.Filter.of(List.of(), List.of(), List.of(kind)), DateQuery.NONE,
                    milestone);
            default -> ctx.bean(SpecQueryRepository.class).page(of.id(),
                    SpecQueryRepository.Filter.of(List.of(), null, List.of(), List.of(), List.of(kind)), MaxRows.of(10),
                            DateQuery.NONE, null, milestone)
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
                    IssueQueryRepository.Filter.of(List.of(), List.of(), List.of(), null, null, List.of(), List.of(kind)),
                            DateQuery.NONE, milestone);
            case TASK -> ctx.bean(TaskQueryRepository.class).count(of.id(), TaskQueryRepository.Filter.of(List.of(), List.of(),
                    List.of(kind)),
                    DateQuery.NONE, milestone);
            default -> ctx.bean(SpecQueryRepository.class).count(of.id(),
                    SpecQueryRepository.Filter.of(List.of(), null, List.of(), List.of(), List.of(kind)), DateQuery.NONE,
                            milestone);
        };
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0261")
    @ResourceLock(value = StoredRows.OAUTH, mode = ResourceAccessMode.READ_WRITE)
    @Test
    @DisplayName("the OAuth settings of a new installation are ON with nothing else set, and they are read back as they were written, "
            + "with an unset number as none")
    void theOAuthSettingsAreReadBackAsWritten() {
        OAuthSettingRepository settings = ctx.bean(OAuthSettingRepository.class);
        OAuthSettingRepository.SettingRow installed = new OAuthSettingRepository.SettingRow(OAuthOperationalState.ON, null, null,
                null, null, null, null);
        assertThat(settings.read()).isEqualTo(installed);
        JsonDocument hosts = JsonDocument.of("[\"example.test\"]");
        try {
            ctx.txVoid(() -> settings.update(OAuthOperationalState.PAUSED, 1, 42, null, hosts, "user:owner", T0));

            assertThat(settings.read()).isEqualTo(new OAuthSettingRepository.SettingRow(OAuthOperationalState.PAUSED, 1, 42, null,
                    hosts, "user:owner", T0));
        } finally {
            // the row is the only one of the shared database
            ctx.txVoid(() -> settings.update(OAuthOperationalState.ON, null, null, null, null, null, null));
        }
        assertThat(settings.read()).isEqualTo(installed);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10675")
    @Test
    @DisplayName("a waived milestone names the project of its waiver: a milestone of another project is refused")
    void aWaivedMilestoneBelongsToTheProjectOfItsWaiver() {
        Project other = seed.project();
        String otherMs = "ms-" + UUID.randomUUID().toString().substring(0, 8);
        ctx.txVoid(() -> ctx.bean(MilestoneRepository.class).insert(other.id().value(), otherMs, "1.0", "first"));
        TestCompletionWaiverRepository waivers = ctx.bean(TestCompletionWaiverRepository.class);
        long historyId = ids.next(Counter.HISTORY);
        LedgerTestContext.asVoid(Seed.ALICE, () -> ctx.txVoid(() -> {
            ctx.bean(HistoryRepository.class).insert(new HistoryEntry(historyId, T0, Seed.ALICE, Channel.AUTHOR.login(),
                    ActorAssurance.DECLARED, HistoryEntity.ISSUE, issue.id().value(), HistoryOp.TRANSITION,
                    IssueStatus.OPEN.name(), IssueStatus.RESOLVED.name(), JsonDocument.EMPTY_OBJECT, null,
                    "resolved with a waiver", null, null, null, OperationKey.parse(UUID.randomUUID().toString()), null, null));
            waivers.insert(new TestCompletionWaiverRepository.Waiver(historyId, pid, DeliverableTarget.ISSUE,
                    issue.id().value(), IssueStatus.RESOLVED.name(), msId, 1, 1, 0, 0, 0, 0, "waived for the test",
                    Seed.ALICE.value(), T0));
        }));

        assertThatThrownBy(() -> ctx.txVoid(() -> waivers.insertMilestones(historyId, other.id().value(), List.of(otherMs))))
                .isInstanceOf(DataIntegrityViolationException.class);
        ctx.txVoid(() -> waivers.insertMilestones(historyId, pid, List.of(msId)));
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

        assertThat(grantState.hasLiveScopeOnProject(p1.id(), Scope.RULE_PUBLISH, T0.plusSeconds(10))).isTrue();
        assertThat(grantState.hasLiveScopeOnProject(p2.id(), Scope.RULE_PUBLISH, T0.plusSeconds(10))).isFalse();

        assertThat(attrs.countProjectsUsingCode(CodeGroup.PROJECT_KIND, CodeValue.of("software")))
                .isGreaterThanOrEqualTo(2L);
        Map<String, Long> byCode = attrs.countProjectsByCodeInGroup(CodeGroup.PROJECT_KIND);
        assertThat(byCode.get("software")).isGreaterThanOrEqualTo(2L);
    }
}
