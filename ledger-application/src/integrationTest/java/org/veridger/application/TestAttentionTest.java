// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.read.AttentionService;
import org.veridger.application.read.AttentionService.AttentionQuery;
import org.veridger.application.read.HistoryService;
import org.veridger.application.read.HistoryService.HistoryQuery;
import org.veridger.application.read.ListService;
import org.veridger.application.support.Fields;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.write.BatchOpInput;
import org.veridger.application.write.BatchService;
import org.veridger.application.write.RecordDeliverableCommand;
import org.veridger.application.write.RecordDeliverableService;
import org.veridger.application.write.ReviewService;
import org.veridger.application.write.SaveCommand;
import org.veridger.application.write.SaveService;
import org.veridger.application.write.TestCaseSaveCommand;
import org.veridger.application.write.TestResultsCommand;
import org.veridger.application.write.TestResultsCommand.ResultInput;
import org.veridger.application.write.TestSyncCommand;
import org.veridger.application.write.TestSyncCommand.CaseInput;
import org.veridger.application.write.TestSyncService;
import org.veridger.application.write.TransitionCommand;
import org.veridger.application.write.TransitionService;
import org.veridger.application.write.WriteResult.TestWaiverResult;
import org.veridger.domain.model.ProjectAttrInput;
import org.veridger.testing.TestOwners;

/**
 * The attention queue of the test gate: an issue or task completed with {@code tests_waived_reason} stays in the queue until a
 * reviewer verifies it or it moves again, and one whose scope has a case that failed in a result published after the completion
 * stays there until a later result meets the case or a reviewer waives it. The history of a milestone holds the rows of its
 * test cases.
 */
@LedgerServiceTest
class TestAttentionTest {

    private static final String MILESTONE = "15.1.0";
    private static final String OTHER = "15.2.0";
    private static final String WAIVER = "The two cases need the hardware rig, which is offline this week.";

    private static void enable(Scenario s) {
        s.bean(ProjectAttributeService.class).set(s.projectId(),
                List.of(new ProjectAttrInput("test_cases", List.of("Y"), null)), null, TestOwners.OWNER);
        s.ensureMilestone(MILESTONE);
        s.grant(Scenario.AUTHOR, s.projectId(), "test_sync", "test_upload", "test_scope");
        s.grant(Scenario.REVIEWER, s.projectId(), "test_review");
    }

    private static String itemIn(Scenario s, String kind, String milestone) {
        var fields = "issue".equals(kind) ? s.issueFields("gated work") : s.taskFields("gated work");
        return s.bean(SaveService.class).save(Scenario.AUTHOR, new SaveCommand(Scenario.uuid(), kind, null, 0L,
                Fields.of(fields), Scenario.REASON, milestone)).id();
    }

    private static void sync(Scenario s, String milestone, String... keys) {
        s.bean(TestSyncService.class).sync(Scenario.AUTHOR, new TestSyncCommand(UUID.randomUUID().toString(),
                s.projectId(), null, milestone, null, null, null, Stream.of(keys)
                        .map(k -> new CaseInput("UNIT", k, k, "Verify " + k, null, null, null, null, "junit", null,
                                null, null))
                        .toList(),
                List.of(), "commit abc", Scenario.REASON));
    }

    private static void publish(Scenario s, String outcome, String... keys) {
        later(s);
        List<ResultInput> results = Stream.of(keys)
                .map(k -> new ResultInput(null, k, outcome, null, null, 5L, null)).toList();
        s.bean(TestSyncService.class).results(Scenario.AUTHOR, new TestResultsCommand(UUID.randomUUID().toString(),
                s.projectId(), null, MILESTONE, null, "linux", results, Scenario.REASON));
    }

    private static void scope(Scenario s, String kind, String id, String prefix) {
        s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), List.of(new BatchOpInput.TestScope(
                s.projectId(), kind, id, "add", null, null, null, "PREFIX", prefix, null, Scenario.REASON)));
    }

    private static void complete(Scenario s, String kind, String id, String testsWaiver) {
        later(s);
        if ("issue".equals(kind)) {
            s.bean(RecordDeliverableService.class).recordDeliverable(Scenario.AUTHOR, s.withEvidence(Scenario.AUTHOR,
                    new RecordDeliverableCommand(Scenario.uuid(), "issue", id, "code_change", Scenario.ref('g'),
                            Scenario.REASON, "repo/e2e", "Deliverable for " + id, null, null, null, true, null, null,
                            testsWaiver)));
            return;
        }
        s.bean(TransitionService.class).transition(Scenario.AUTHOR, new TransitionCommand(Scenario.uuid(), kind, id,
                s.task(id).version(), "COMPLETED", Scenario.REASON, Scenario.EVIDENCE, null, null,
                s.archivedAttachment(Scenario.AUTHOR), null, testsWaiver));
    }

    private static void verify(Scenario s, String id) {
        s.bean(ReviewService.class).review(Scenario.REVIEWER, s.withEvidence(Scenario.REVIEWER,
                s.move("task", id, s.task(id).version(), "VERIFIED", Scenario.EVIDENCE)));
    }

    private static List<String> queue(Scenario s, String kind) {
        return queue(s, kind, null);
    }

    private static List<String> queue(Scenario s, String kind, String milestone) {
        return s.bean(AttentionService.class).attention(new AttentionQuery(s.projectId(), kind, milestone, 100, null))
                .items().stream().map(AttentionService.Item::id).toList();
    }

    /** Moves the clock of the test a minute on, so the next write is later than the last. */
    private static void later(Scenario s) {
        s.ctx().clock().set(s.ctx().clock().instant().plusSeconds(60));
    }

    @Test
    @DisplayName("TCM-APP-13: an issue or task completed with tests_waived_reason is in the queue until a reviewer verifies it or it moves again; one completed with its scope met is not, and failures known at the completion are not a failure after it")
    void waivedCompletions(Scenario s) {
        enable(s);
        sync(s, MILESTONE, "a::one", "a::two");
        publish(s, "PASS", "a::one");
        publish(s, "FAIL", "a::two");

        String waivedTask = itemIn(s, "task", MILESTONE);
        scope(s, "task", waivedTask, "a::");
        complete(s, "task", waivedTask, WAIVER);
        String waivedIssue = itemIn(s, "issue", MILESTONE);
        scope(s, "issue", waivedIssue, "a::");
        complete(s, "issue", waivedIssue, WAIVER);
        String metTask = itemIn(s, "task", MILESTONE);
        scope(s, "task", metTask, "a::one");
        complete(s, "task", metTask, null);

        assertThat(queue(s, "DONE_TESTS_WAIVED")).containsExactly(waivedTask);
        assertThat(queue(s, "RESOLVED_TESTS_WAIVED")).containsExactly(waivedIssue);
        assertThat(queue(s, "DONE_TESTS_WAIVED", MILESTONE)).containsExactly(waivedTask);
        assertThat(queue(s, "DONE_THEN_FAILED")).isEmpty();
        assertThat(queue(s, "RESOLVED_THEN_FAILED")).isEmpty();
        assertThat(s.bean(ListService.class).tasks(new ListService.TasksQuery(s.projectId(), null, null,
                "DONE_TESTS_WAIVED", 100, null)).items()).extracting(ListService.TaskItem::id).containsExactly(waivedTask);

        verify(s, waivedTask);
        assertThat(queue(s, "DONE_TESTS_WAIVED")).isEmpty();
        assertThat(queue(s, "RESOLVED_TESTS_WAIVED")).containsExactly(waivedIssue);
    }

    @Test
    @DisplayName("TCM-APP-14: a case of the scope that fails or errors in a result published after the completion puts the task in the queue, also once verified; a later pass or a waiver approved by a reviewer takes it out, and a task without the case is not listed")
    void failuresAfterCompletion(Scenario s) {
        enable(s);
        sync(s, MILESTONE, "a::one", "b::one");
        publish(s, "PASS", "a::one", "b::one");

        String task = itemIn(s, "task", MILESTONE);
        scope(s, "task", task, "a::");
        complete(s, "task", task, null);
        String other = itemIn(s, "task", MILESTONE);
        scope(s, "task", other, "b::");
        complete(s, "task", other, null);
        assertThat(queue(s, "DONE_THEN_FAILED")).isEmpty();

        publish(s, "FAIL", "a::one");
        assertThat(queue(s, "DONE_THEN_FAILED")).containsExactly(task);
        assertThat(queue(s, "DONE_THEN_FAILED", MILESTONE)).containsExactly(task);
        verify(s, task);
        assertThat(queue(s, "DONE_THEN_FAILED")).containsExactly(task);

        publish(s, "PASS", "a::one");
        assertThat(queue(s, "DONE_THEN_FAILED")).isEmpty();

        publish(s, "ERROR", "b::one");
        assertThat(queue(s, "DONE_THEN_FAILED")).containsExactly(other);
        TestWaiverResult asked = (TestWaiverResult) s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(),
                List.of(new BatchOpInput.TestWaiver(s.projectId(), "request", null, MILESTONE, null, "b::one", "FAIL",
                        null, null, "the rig is offline"))).results().getFirst();
        s.bean(ReviewService.class).review(Scenario.REVIEWER, new TransitionCommand(Scenario.uuid(), "test_waiver",
                asked.waiverId(), asked.version(), "APPROVED", Scenario.REASON, null, null, null));
        assertThat(queue(s, "DONE_THEN_FAILED")).isEmpty();
    }

    @Test
    @DisplayName("TCM-APP-15: the history of a milestone holds its linked test cases, its runs, its case waivers and the scope changes of its items, and not those of another milestone")
    void milestoneHistory(Scenario s) {
        enable(s);
        s.ensureMilestone(OTHER);
        sync(s, MILESTONE, "a::one");
        sync(s, OTHER, "z::one");
        String otherManual = s.bean(TestSyncService.class).saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(
                Scenario.uuid(), s.projectId(), null, null, "MANUAL", "Other manual case", "Verify other milestone",
                null, null, null, null, null, null, null, null, null, null, List.of(OTHER), Scenario.REASON)).id();
        publish(s, "PASS", "a::one");
        String task = itemIn(s, "task", MILESTONE);
        scope(s, "task", task, "a::");
        String elsewhere = itemIn(s, "task", OTHER);
        scope(s, "task", elsewhere, "z::");
        s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), List.of(new BatchOpInput.TestWaiver(
                s.projectId(), "request", null, MILESTONE, null, "a::one", "NOT_RUN", null, null, "the rig is offline")));

        List<HistoryService.HistoryView> rows = s.bean(HistoryService.class).history(new HistoryQuery(null, null, null,
                null, null, s.projectId(), null, null, null, null, null, 200, null, MILESTONE)).items();
        assertThat(rows).extracting(HistoryService.HistoryView::entity)
                .contains("test_run", "test_case", "test_scope");
        assertThat(rows).filteredOn(r -> "test_scope".equals(r.entity()))
                .extracting(HistoryService.HistoryView::entityId).containsOnly(task);
        assertThat(rows).filteredOn(r -> "test_case".equals(r.entity()))
                .extracting(HistoryService.HistoryView::entityId).doesNotContain(otherManual);
        List<HistoryService.HistoryView> other = s.bean(HistoryService.class).history(new HistoryQuery(null, null,
                null, null, null, s.projectId(), null, null, null, null, null, 200, null, OTHER)).items();
        assertThat(other).filteredOn(r -> r.entity().startsWith("test_"))
                .extracting(HistoryService.HistoryView::entity).containsOnly("test_case", "test_scope");
        assertThat(other).filteredOn(r -> "test_case".equals(r.entity()))
                .extracting(HistoryService.HistoryView::entityId).containsOnly(otherManual, s.projectId());
        assertThat(other).filteredOn(r -> "test_scope".equals(r.entity()))
                .extracting(HistoryService.HistoryView::entityId).containsOnly(elsewhere);
    }

    @Test
    @DisplayName("TCM-APP-16: milestone history isolates multi-milestone link/unlink/waiver/sync/bulk-link events and prior_id history lookup merges bidirectionally with exact count")
    void milestoneHistoryIsolationAndBidirectionalPriorIdMerge(Scenario s) {
        enable(s);
        s.ensureMilestone(OTHER);
        String ms1Id = s.bean(org.veridger.application.admin.MilestoneService.class).list(s.projectId(), true).stream()
                .filter(m -> MILESTONE.equals(m.name())).findFirst().orElseThrow().id();
        String ms2Id = s.bean(org.veridger.application.admin.MilestoneService.class).list(s.projectId(), true).stream()
                .filter(m -> OTHER.equals(m.name())).findFirst().orElseThrow().id();
        TestSyncService syncSvc = s.bean(TestSyncService.class);
        org.veridger.application.write.ConsoleTestService console =
                s.bean(org.veridger.application.write.ConsoleTestService.class);
        HistoryService history = s.bean(HistoryService.class);

        // Case A linked to both M1 and M2; Case B linked to M1 then unlinked
        String caseA = syncSvc.saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(Scenario.uuid(), s.projectId(), null,
                null, "UNIT", "Shared case A", "Linked to M1 and M2", null, null, null, null, "hist::a", "junit",
                null, null, null, List.of(ms1Id), null, Scenario.REASON)).id();
        String caseB = syncSvc.saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(Scenario.uuid(), s.projectId(), null,
                null, "UNIT", "Unlinked case B", "Unlinked from M1", null, null, null, null, "hist::b", "junit",
                null, null, null, List.of(ms1Id), null, Scenario.REASON)).id();
        console.changeCaseMilestone(TestOwners.OWNER, caseA, ms2Id, false, Scenario.uuid());
        s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), List.of(new BatchOpInput.TestWaiver(
                s.projectId(), "request", ms2Id, null, null, "hist::a", "NOT_RUN", null, null, "M2 only waiver")));
        console.changeCaseMilestone(TestOwners.OWNER, caseB, ms1Id, true, Scenario.uuid());
        // Bulk link active cases to M2 writes per-case LINK history (entity_id = caseId, not projectId)
        console.bulkLinkActiveCases(TestOwners.OWNER, s.projectId(), ms2Id);
        // Sync into M1 writes M1-attributed sync history
        sync(s, MILESTONE, "hist::synced");

        List<HistoryService.HistoryView> m1Rows = history.history(new HistoryQuery(null, null, null, null, null,
                s.projectId(), null, null, null, null, null, 200, null, MILESTONE)).items();
        // M1 includes UNLINK of caseB and sync into M1, and excludes M2-only LINK and M2-only waiver of caseA
        assertThat(m1Rows).anySatisfy(r -> {
            assertThat(r.entity()).isEqualTo("test_case");
            assertThat(r.entityId()).isEqualTo(caseB);
            assertThat(r.op()).isEqualTo("UNLINK");
        });
        assertThat(m1Rows).anySatisfy(r -> {
            assertThat(r.entity()).isEqualTo("test_case");
            assertThat(r.entityId()).isEqualTo(s.projectId());
            assertThat(r.op()).isEqualTo("EDIT");
        });
        assertThat(m1Rows).noneSatisfy(r -> {
            assertThat(r.entity()).isEqualTo("test_case");
            assertThat(r.entityId()).isEqualTo(caseA);
            assertThat(r.op()).isEqualTo("LINK");
        });
        assertThat(m1Rows).noneSatisfy(r -> assertThat(r.reason()).contains("M2 only waiver"));

        // Bulk-linked caseB appears in caseB's own entity history (entity_id = caseB)
        List<HistoryService.HistoryView> caseBHistory = history.history(new HistoryQuery(null, null, null, "test_case",
                caseB, s.projectId(), null, null, null, null, null, 200, null)).items();
        assertThat(caseBHistory).extracting(HistoryService.HistoryView::op).contains("CREATE", "UNLINK", "LINK");

        // Bidirectional prior_id history merge: query by new ID and by legacy prior_id return identical merged set & count
        String legacyId = s.code() + "-TC-000777";
        s.ctx().jdbc().sql("UPDATE test_case SET prior_id = ? WHERE project_id = ? AND id = ?")
                .params(legacyId, s.projectId(), caseA).update();
        long nextHistId = 900_000L;
        s.ctx().jdbc().sql("""
                INSERT INTO history (id, entity, entity_id, op, changes, reason, author_id, login, actor_assurance,
                  operation_key, occurred_at, owner_key, project_id)
                VALUES (?, 'TEST_CASE', ?, 'CREATE', '{}', 'Pre-v17 history row', ?, 'author', 'DECLARED',
                  'pre-v17-op', CURRENT_TIMESTAMP, ?, ?)
                """).params(nextHistId, legacyId, Scenario.AUTHOR, legacyId, s.projectId()).update();

        var byNew = history.history(new HistoryQuery(null, null, null, "test_case", caseA, s.projectId(), null, null,
                null, null, null, 200, null), org.veridger.application.read.DateRange.NONE, true, null, null);
        var byOld = history.history(new HistoryQuery(null, null, null, "test_case", legacyId, s.projectId(), null, null,
                null, null, null, 200, null), org.veridger.application.read.DateRange.NONE, true, null, null);
        assertThat(byNew.items()).extracting(HistoryService.HistoryView::entityId).contains(caseA, legacyId);
        assertThat(byNew.matchingCount()).isEqualTo(byNew.items().size());
        assertThat(byOld.items()).extracting(HistoryService.HistoryView::id)
                .containsExactlyElementsOf(byNew.items().stream().map(HistoryService.HistoryView::id).toList());
        assertThat(byOld.matchingCount()).isEqualTo(byOld.items().size());
    }
}
