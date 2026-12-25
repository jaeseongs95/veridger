// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.veridger.apptest.Refusals.refusal;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.admin.ProjectService;
import org.veridger.application.admin.ProjectService.ProjectCommand;
import org.veridger.application.read.AttentionService;
import org.veridger.application.read.AttentionService.AttentionQuery;
import org.veridger.application.read.AttentionService.HydratedItem;
import org.veridger.application.read.CatalogService;
import org.veridger.application.read.CatalogService.MilestoneView;
import org.veridger.application.read.CatalogService.ProjectsQuery;
import org.veridger.application.read.DetailService;
import org.veridger.application.read.HistoryService.HistoryView;
import org.veridger.application.read.HistoryService;
import org.veridger.application.read.HistoryService.HistoryQuery;
import org.veridger.application.read.SearchService;
import org.veridger.application.read.SearchService.SearchQuery;
import org.veridger.application.read.StatsService;
import org.veridger.application.read.StatsService.Stats;
import org.veridger.application.read.StatsService.StatsQuery;
import org.veridger.application.support.Expect;
import org.veridger.application.support.Fields;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.write.BatchOpInput;
import org.veridger.application.write.BatchService;
import org.veridger.application.write.LinkCommand;
import org.veridger.application.write.LinkService;
import org.veridger.application.write.ReviewService;
import org.veridger.application.write.SaveCommand;
import org.veridger.application.write.SaveService;
import org.veridger.application.write.TransitionService;
import org.veridger.application.write.WriteResult.SaveResult;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.OwnerAuditRepository;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.OwnerAuditEntry;
import org.veridger.domain.rule.AttentionKind;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.MilestoneReadinessState;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.testing.TestOwners;

/**
 * Integration tests covering the unified milestone lifecycle, active enforcement, create-only linking,
 * catalog readiness projections, and milestone-scoped read services.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class MilestoneUnificationTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8377")
    @Test
    @DisplayName("Lifecycle transitions record OwnerAudit, update status idempotently, and rename syncs criterion")
    void lifecycleAndRenameSyncCriterion(Scenario s) {
        MilestoneService milestones = s.bean(MilestoneService.class);
        milestones.add(s.projectId(), "v13.0", "Target release");
        String msId = milestones.list(s.projectId(), true).stream()
                .filter(m -> "v13.0".equals(m.name())).findFirst().orElseThrow().id();
        SaveResult criterion = s.newCriterion("lc-1", "v13.0", "GATE-1");

        Expect.fails(() -> milestones.changeStatus(s.projectId(), s.readMilestone("NO-SUCH"), MilestoneStatus.CLOSED, false, TestOwners.OWNER),
                LookupCode.NOT_FOUND);
        // Criterion is still PLANNED (BLOCKED) -> force=false refuses with MILESTONE_NOT_READY
        Expect.fails(() -> milestones.changeStatus(s.projectId(), s.readMilestone(msId), MilestoneStatus.CLOSED, false, TestOwners.OWNER),
                TransitionCode.MILESTONE_NOT_READY);

        assertThat(milestones.changeStatus(s.projectId(), s.readMilestone(msId), MilestoneStatus.CLOSED, true, TestOwners.OWNER)).isTrue();
        assertThat(milestones.changeStatus(s.projectId(), s.readMilestone(msId), MilestoneStatus.CLOSED, false, TestOwners.OWNER)).isFalse();
        assertThat(milestones.changeStatus(s.projectId(), s.readMilestone(msId), MilestoneStatus.ARCHIVED, true, TestOwners.OWNER)).isTrue();
        assertThat(milestones.changeStatus(s.projectId(), s.readMilestone(msId), MilestoneStatus.ACTIVE, false, TestOwners.OWNER)).isTrue();

        List<OwnerAuditEntry> audits = s.bean(OwnerAuditRepository.class).findBySubjectOrderById(s.projectId());
        assertThat(audits).extracting(OwnerAuditEntry::operation).contains(
                OwnerAction.MILESTONE_CLOSED, OwnerAction.MILESTONE_ARCHIVED, OwnerAction.MILESTONE_RESTORED);

        milestones.update(s.projectId(), s.readMilestone(msId), "v13.1", "Renamed release");
        assertThat(s.criterionMilestone(criterion.id())).isEqualTo("v13.1");
        assertThat(s.bean(DetailService.class).criterion(criterion.id()).milestone()).isEqualTo("v13.1");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8378")
    @Test
    @DisplayName("Closed and archived milestones refuse new work and attaches with MILESTONE_NOT_ACTIVE while allowing detaches")
    void inactiveMilestonesBlockWritesButAllowDetaches(Scenario s) {
        MilestoneService milestones = s.bean(MilestoneService.class);
        SaveService saves = s.bean(SaveService.class);
        BatchService batch = s.bean(BatchService.class);
        LinkService links = s.bean(LinkService.class);
        TransitionService transitions = s.bean(TransitionService.class);
        String actor = s.actorWith("milestone_create", "milestone_update", "issue_update", "spec_update");

        milestones.add(s.projectId(), "M-ACT", "Working milestone");
        milestones.add(s.projectId(), "M-OTHER", "Other active milestone");
        SaveResult issue = saves.save(Scenario.AUTHOR, new SaveCommand(Scenario.uuid(), "issue", null, 0L,
                Fields.of(s.issueFields("created-in-ms")), Scenario.REASON, "M-ACT"));
        SaveResult spec = s.newSpec("detachable-spec");
        milestones.changeItemMilestone(HistoryEntity.SPEC, spec.id(), "M-ACT", true);
        SaveResult criterion = s.newCriterion("act-1", "M-ACT", "C-ACT");

        // Create-only milestone on SaveCommand is rejected on edit
        ValidationException editRejected = (ValidationException) Expect.failure(() -> saves.save(Scenario.AUTHOR,
                new SaveCommand(Scenario.uuid(), "issue", issue.id(), 1L, Fields.of("title", "new-t"),
                        Scenario.REASON, "M-ACT")), ValidationCode.VALIDATION_FAILED);
        assertThat(editRejected).satisfies(refusal("milestone", ValidationReason.EXISTS_ONLY_FOR, "create"));

        String msId = milestones.list(s.projectId()).stream()
                .filter(m -> "M-ACT".equals(m.name())).findFirst().orElseThrow().id();
        for (MilestoneStatus blocked : List.of(MilestoneStatus.CLOSED, MilestoneStatus.ARCHIVED)) {
            milestones.changeStatus(s.projectId(), s.readMilestone(msId), blocked, true, TestOwners.OWNER);

            Expect.fails(() -> saves.save(Scenario.AUTHOR, new SaveCommand(Scenario.uuid(), "issue", null, 0L,
                    Fields.of(s.issueFields("blocked-issue")), Scenario.REASON, "M-ACT")),
                    TransitionCode.MILESTONE_NOT_ACTIVE);
            Expect.fails(() -> saves.save(Scenario.AUTHOR, s.create("criterion", s.criterionId("blk-" + blocked),
                    s.criterionFields("M-ACT", "C-" + blocked))), TransitionCode.MILESTONE_NOT_ACTIVE);
            Expect.fails(() -> saves.save(Scenario.AUTHOR, s.edit("criterion", criterion.id(), 1L,
                    Map.of("code", "C-NEW-" + blocked))), TransitionCode.MILESTONE_NOT_ACTIVE);
            // Moving a criterion out of a CLOSED/ARCHIVED milestone into an ACTIVE milestone is also refused
            Expect.fails(() -> saves.save(Scenario.AUTHOR, s.edit("criterion", criterion.id(), 1L,
                    Map.of("milestone", "M-OTHER"))), TransitionCode.MILESTONE_NOT_ACTIVE);
            // Linking or authoring a transition on a criterion inside a CLOSED/ARCHIVED milestone is refused
            Expect.fails(() -> links.link(Scenario.AUTHOR, new LinkCommand(Scenario.uuid(), "criterion_spec",
                    criterion.id(), spec.id(), Scenario.REASON, false)), TransitionCode.MILESTONE_NOT_ACTIVE);
            Expect.fails(() -> transitions.transition(Scenario.AUTHOR,
                    s.move("criterion", criterion.id(), 1L, "ACTIVE", null)), TransitionCode.MILESTONE_NOT_ACTIVE);
            Expect.fails(() -> milestones.changeItemLink(s.projectId(), msId, HistoryEntity.SPEC, spec.id(), true),
                    TransitionCode.MILESTONE_NOT_ACTIVE);
            Expect.fails(() -> milestones.changeItemMilestone(HistoryEntity.SPEC, spec.id(), "M-ACT", true),
                    TransitionCode.MILESTONE_NOT_ACTIVE);
            Expect.fails(() -> batch.batch(actor, Scenario.uuid(), List.of(new BatchOpInput.Milestone(
                    s.projectId(), "M-ACT", Scenario.REASON, false, null,
                    new BatchOpInput.MilestoneItems(null, List.of(spec.id()), null), null))),
                    TransitionCode.MILESTONE_NOT_ACTIVE);
            // Renaming or editing description of a CLOSED/ARCHIVED milestone via MCP batch is refused
            Expect.fails(() -> batch.batch(actor, Scenario.uuid(), List.of(new BatchOpInput.Milestone(
                    s.projectId(), "M-RENAMED", Scenario.REASON, false, msId, "mutated", null, null, null, null,
                    null, s.readMilestone(msId).version()))),
                    TransitionCode.MILESTONE_NOT_ACTIVE);
        }

        // Detach/unlink remains permitted even while ARCHIVED
        milestones.changeItemLink(s.projectId(), msId, HistoryEntity.SPEC, spec.id(), false);
        assertThat(s.bean(DetailService.class).spec(spec.id()).milestones()).isEmpty();

        batch.batch(actor, Scenario.uuid(), List.of(new BatchOpInput.Milestone(s.projectId(), "M-ACT",
                Scenario.REASON, false, null, null,
                new BatchOpInput.MilestoneItems(List.of(issue.id()), null, null))));
        assertThat(s.bean(DetailService.class).issue(issue.id()).milestones()).isEmpty();

        // Moving a free-form spec or task to another project clears stale milestone_item links in the old project
        String secondProject = s.projectId() + "b";
        s.bean(ProjectService.class).add(new ProjectCommand(secondProject, s.code() + "B", "Second Project"),
                TestOwners.OWNER);
        s.bean(GrantService.class).grant(new GrantCommand(Scenario.AUTHOR, secondProject,
                List.of("spec_create", "spec_update", "task_create", "task_update"), null, null), TestOwners.OWNER);
        milestones.changeStatus(s.projectId(), s.readMilestone(msId), MilestoneStatus.ACTIVE, false, TestOwners.OWNER);
        SaveResult movableSpec = saves.save(Scenario.AUTHOR, new SaveCommand(Scenario.uuid(), "spec",
                "FREE-SPEC-MOVE", 0L, Fields.of(s.specFields("movable")), Scenario.REASON, "M-ACT"));
        SaveResult movableTask = saves.save(Scenario.AUTHOR, new SaveCommand(Scenario.uuid(), "task",
                "FREE-TASK-MOVE", 0L, Fields.of(s.taskFields("movable")), Scenario.REASON, "M-ACT"));
        saves.save(Scenario.AUTHOR, s.edit("spec", movableSpec.id(), 1L, Map.of("project_id", secondProject)));
        saves.save(Scenario.AUTHOR, s.edit("task", movableTask.id(), 1L, Map.of("project_id", secondProject)));
        milestones.changeStatus(s.projectId(), s.readMilestone(msId), MilestoneStatus.CLOSED, true, TestOwners.OWNER);
        saves.save(Scenario.AUTHOR, s.edit("spec", movableSpec.id(), 2L, Map.of("project_id", s.projectId())));
        saves.save(Scenario.AUTHOR, s.edit("task", movableTask.id(), 2L, Map.of("project_id", s.projectId())));
        assertThat(s.bean(DetailService.class).spec(movableSpec.id()).milestones()).isEmpty();
        assertThat(s.bean(DetailService.class).task(movableTask.id()).milestones()).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8379")
    @Test
    @DisplayName("Catalog readiness, StatsService, AttentionService criterion hydration, HistoryService, and SearchService honor milestone filters")
    void catalogReadinessAndScopedReadServices(Scenario s) {
        MilestoneService milestones = s.bean(MilestoneService.class);
        SaveService saves = s.bean(SaveService.class);
        TransitionService transitions = s.bean(TransitionService.class);
        ReviewService reviews = s.bean(ReviewService.class);

        milestones.add(s.projectId(), "REL-1", "Main release");
        milestones.add(s.projectId(), "REL-OLD", "Closed release");
        String rel1Id = milestones.list(s.projectId(), true).stream()
                .filter(m -> "REL-1".equals(m.name())).findFirst().orElseThrow().id();
        String relOldId = milestones.list(s.projectId(), true).stream()
                .filter(m -> "REL-OLD".equals(m.name())).findFirst().orElseThrow().id();
        milestones.changeStatus(s.projectId(), s.readMilestone(relOldId), MilestoneStatus.CLOSED, true, TestOwners.OWNER);

        SaveResult openIssue = saves.save(Scenario.AUTHOR, new SaveCommand(Scenario.uuid(), "issue", null, 0L,
                Fields.of(s.issueFields("open-i")), Scenario.REASON, "REL-1"));
        saves.save(Scenario.AUTHOR, new SaveCommand(Scenario.uuid(), "spec", null, 0L,
                Fields.of(s.specFields("open-s")), Scenario.REASON, "REL-1"));
        saves.save(Scenario.AUTHOR, new SaveCommand(Scenario.uuid(), "task", null, 0L,
                Fields.of(s.taskFields("open-t")), Scenario.REASON, "REL-1"));

        SaveResult cMet = s.newCriterion("rm-1", "REL-1", "G-MET");
        SaveResult cNotMet = s.newCriterion("rm-2", "REL-1", "G-FAIL");
        SaveResult cCompleted = s.newCriterion("rm-3", "REL-1", "G-WAIT");

        transitions.transition(Scenario.AUTHOR, s.withEvidence(Scenario.AUTHOR,
                s.move("criterion", cMet.id(), 1L, "COMPLETED", Scenario.EVIDENCE)));
        reviews.review(Scenario.REVIEWER, s.withEvidence(Scenario.REVIEWER,
                s.move("criterion", cMet.id(), 2L, "MET", Scenario.EVIDENCE)));

        transitions.transition(Scenario.AUTHOR, s.withEvidence(Scenario.AUTHOR,
                s.move("criterion", cNotMet.id(), 1L, "COMPLETED", Scenario.EVIDENCE)));
        reviews.review(Scenario.REVIEWER, s.withEvidence(Scenario.REVIEWER,
                s.move("criterion", cNotMet.id(), 2L, "NOT_MET", Scenario.EVIDENCE)));

        transitions.transition(Scenario.AUTHOR, s.withEvidence(Scenario.AUTHOR,
                s.move("criterion", cCompleted.id(), 1L, "COMPLETED", Scenario.EVIDENCE)));

        CatalogService catalog = s.bean(CatalogService.class);
        ProjectsQuery q = new ProjectsQuery(50, null, s.projectId(), null);
        List<MilestoneView> activeOnly = catalog.projectListing(q, true, false).items().getFirst().milestones();
        assertThat(activeOnly).singleElement().satisfies(v -> {
            assertThat(v.name()).isEqualTo("REL-1");
            assertThat(v.status()).isEqualTo("ACTIVE");
            assertThat(v.openIssues()).isEqualTo(1L);
            assertThat(v.totalIssues()).isEqualTo(1L);
            assertThat(v.openSpecs()).isEqualTo(1L);
            assertThat(v.totalSpecs()).isEqualTo(1L);
            assertThat(v.openTasks()).isEqualTo(1L);
            assertThat(v.totalTasks()).isEqualTo(1L);
            assertThat(v.criteriaTotal()).isEqualTo(3L);
            assertThat(v.criteriaMet()).isEqualTo(1L);
            assertThat(v.criteriaNotMet()).isEqualTo(1L);
            assertThat(v.criteriaAwaitingVerification()).isEqualTo(1L);
        });
        List<MilestoneView> withInactive = catalog.projectListing(q, true, true).items().getFirst().milestones();
        assertThat(withInactive).extracting(MilestoneView::name).containsExactly("REL-1", "REL-OLD");

        // StatsService milestone filter + REQUIRED_WHEN_SET without project
        StatsService statsService = s.bean(StatsService.class);
        ValidationException statsErr = (ValidationException) Expect.failure(
                () -> statsService.stats(new StatsQuery(null, null, "REL-1")), ValidationCode.VALIDATION_FAILED);
        assertThat(statsErr).satisfies(refusal("project", ValidationReason.REQUIRED_WHEN_SET, "milestone"));

        Stats scopedStats = statsService.stats(new StatsQuery(s.projectId(), "day", "REL-1"));
        assertThat(scopedStats.issues()).isEqualTo(1L);
        assertThat(scopedStats.criteria()).isEqualTo(3L);
        assertThat(scopedStats.readiness()).isNotNull();
        assertThat(scopedStats.readiness().criteriaNotMet()).isEqualTo(1L);
        assertThat(scopedStats.createdPerDay()).singleElement().satisfies(day -> {
            assertThat(day.issues()).isEqualTo(1L);
            assertThat(day.specs()).isEqualTo(1L);
            assertThat(day.tasks()).isEqualTo(1L);
        });
        // a milestone the project does not have is NOT_FOUND
        assertThat(Expect.failure(() -> statsService.stats(new StatsQuery(s.projectId(), null, "UNREGISTERED")),
                LookupCode.NOT_FOUND).args()).containsExactly("milestone", "UNREGISTERED");

        // AttentionService criterion hydration + milestone filtering + REQUIRED_WHEN_SET
        AttentionService attentionService = s.bean(AttentionService.class);
        ValidationException attErr = (ValidationException) Expect.failure(
                () -> attentionService.attention(new AttentionQuery(null, null, "REL-1", 50, null)),
                ValidationCode.VALIDATION_FAILED);
        assertThat(attErr).satisfies(refusal("project", ValidationReason.REQUIRED_WHEN_SET, "milestone"));
        assertThat(Expect.failure(() -> attentionService.attention(new AttentionQuery(s.projectId(), null, "UNREGISTERED",
                50, null)), LookupCode.NOT_FOUND).args()).containsExactly("milestone", "UNREGISTERED");

        List<HydratedItem> hydrated = attentionService.attentionPage(
                new AttentionQuery(s.projectId(), null, "REL-1", 50, null), true).items();
        assertThat(hydrated).anySatisfy(h -> {
            assertThat(h.kind()).isEqualTo("CRITERION_NOT_MET");
            assertThat(h.entity()).isEqualTo("criterion");
            assertThat(h.id()).isEqualTo(cNotMet.id());
            assertThat(h.title()).contains("G-FAIL");
        });
        assertThat(hydrated).anySatisfy(h -> {
            assertThat(h.kind()).isEqualTo("CRITERION_COMPLETED_NOT_VERIFIED");
            assertThat(h.entity()).isEqualTo("criterion");
            assertThat(h.id()).isEqualTo(cCompleted.id());
            assertThat(h.title()).contains("G-WAIT");
        });
        Set<AttentionKind> criterionKinds = Set.of(AttentionKind.CRITERION_NOT_MET,
                AttentionKind.CRITERION_COMPLETED_NOT_VERIFIED);
        assertThat(attentionService.counts(s.projectId(), "REL-1", 10, criterionKinds))
                .containsKeys(AttentionKind.CRITERION_NOT_MET, AttentionKind.CRITERION_COMPLETED_NOT_VERIFIED);
        assertThat(attentionService.counts(s.projectId(), "REL-1", 10, Set.of())).isEmpty();
        assertThat(attentionService.counts(s.projectId(), "   ", 10, criterionKinds))
                .containsKeys(AttentionKind.CRITERION_NOT_MET, AttentionKind.CRITERION_COMPLETED_NOT_VERIFIED);
        ValidationException countErr = (ValidationException) Expect.failure(
                () -> attentionService.counts(" ", "REL-1", 10, criterionKinds), ValidationCode.VALIDATION_FAILED);
        assertThat(countErr).satisfies(refusal("project", ValidationReason.REQUIRED_WHEN_SET, "milestone"));
        assertThat(attentionService.counts(s.projectId(), "UNREGISTERED", 10, criterionKinds))
                .allSatisfy((_, v) -> assertThat(v.count()).isZero());

        // HistoryService & SearchService milestone filters
        assertThat(s.bean(HistoryService.class).history(new HistoryQuery(null, null, null, null, null,
                s.projectId(), null, null, null, null, null, 100, null, "REL-1")).items())
                .extracting(HistoryView::entityId).contains(openIssue.id(), cMet.id());
        assertThat(s.bean(SearchService.class).search(new SearchQuery(s.projectId(), List.of("issue", "criterion"),
                null, null, List.of(), null, null, 50, null, "REL-1")).items())
                .extracting(SearchService.Hit::id).contains(openIssue.id(), cMet.id());

        // Archiving REL-1 hides its criteria from unscoped attention, but explicit milestone scope still surfaces them
        milestones.changeStatus(s.projectId(), s.readMilestone(rel1Id), MilestoneStatus.ARCHIVED, true, TestOwners.OWNER);
        assertThat(attentionService.attentionPage(new AttentionQuery(s.projectId(), null, null, 50, null), false)
                .items()).extracting(HydratedItem::id).doesNotContain(cNotMet.id(), cCompleted.id());
        assertThat(attentionService.attentionPage(new AttentionQuery(s.projectId(), null, "REL-1", 50, null), false)
                .items()).extracting(HydratedItem::id).contains(cNotMet.id(), cCompleted.id());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8380")
    @Test
    @DisplayName("Bulk status transitions support composite V32 IDs, readiness guards, idempotent no-ops, atomic rollback, and batched audit")
    void bulkLifecycleReadinessGuardCompositeIdsAndAudit(Scenario s) {
        MilestoneService milestones = s.bean(MilestoneService.class);
        MilestoneRepository repo = s.bean(MilestoneRepository.class);
        TransitionService transitions = s.bean(TransitionService.class);
        ReviewService reviews = s.bean(ReviewService.class);
        OwnerAuditRepository audits = s.bean(OwnerAuditRepository.class);

        String readyId = "ms:" + s.projectId() + ":한글/1.0";
        String readyId2 = "msc:" + s.projectId() + ":release-2";
        String emptyId = "msa:" + s.projectId() + ":empty-3";
        String blockedId = "ms:" + s.projectId() + ":blocked-4";
        repo.insert(s.projectId(), readyId, "한글/1.0", "Composite UTF-8 ID");
        repo.insert(s.projectId(), readyId2, "release-2", null);
        repo.insert(s.projectId(), emptyId, "empty-3", null);
        repo.insert(s.projectId(), blockedId, "blocked-4", null);

        // Make readyId and readyId2 READY_TO_CLOSE via MET criteria; keep blockedId with PLANNED criterion
        for (String name : List.of("한글/1.0", "release-2")) {
            SaveResult c = s.newCriterion("rd-" + name.hashCode(), name, "G-" + name.hashCode());
            transitions.transition(Scenario.AUTHOR, s.withEvidence(Scenario.AUTHOR,
                    s.move("criterion", c.id(), 1L, "COMPLETED", Scenario.EVIDENCE)));
            reviews.review(Scenario.REVIEWER, s.withEvidence(Scenario.REVIEWER,
                    s.move("criterion", c.id(), 2L, "MET", Scenario.EVIDENCE)));
        }
        s.newCriterion("blk-plan", "blocked-4", "G-PLAN");

        Map<String, MilestoneReadinessState> states = milestones.readiness(s.projectId(), true).stream()
                .collect(java.util.stream.Collectors.toMap(MilestoneService.Readiness::id,
                        MilestoneService.Readiness::readinessState));
        assertThat(states)
                .containsEntry(readyId, MilestoneReadinessState.READY_TO_CLOSE)
                .containsEntry(readyId2, MilestoneReadinessState.READY_TO_CLOSE)
                .containsEntry(emptyId, MilestoneReadinessState.EMPTY)
                .containsEntry(blockedId, MilestoneReadinessState.BLOCKED);
        assertThat(milestones.readiness(s.projectId(), true).stream()
                .filter(r -> blockedId.equals(r.id())).findFirst().orElseThrow().criteriaRemaining()).isEqualTo(1L);

        // Mixing READY_TO_CLOSE + EMPTY with force=false fails atomically with MILESTONE_NOT_READY
        int auditsBefore = audits.findBySubjectOrderById(s.projectId()).size();
        Expect.fails(() -> milestones.changeStatuses(s.projectId(), List.of(s.readMilestone(readyId), s.readMilestone(emptyId)),
                MilestoneStatus.CLOSED, false, TestOwners.OWNER), TransitionCode.MILESTONE_NOT_READY);
        assertThat(milestones.list(s.projectId(), false)).extracting(MilestoneService.Milestone::id)
                .contains(readyId, emptyId);
        assertThat(audits.findBySubjectOrderById(s.projectId())).hasSize(auditsBefore);

        // Pure READY_TO_CLOSE bulk close (with duplicate ID) succeeds without force and records 1 audit row each
        var closed = milestones.changeStatuses(s.projectId(), List.of(s.readMilestone(readyId), s.readMilestone(readyId2),
                s.readMilestone(readyId)), MilestoneStatus.CLOSED, false, TestOwners.OWNER);
        assertThat(closed.changed()).containsExactlyInAnyOrder("한글/1.0", "release-2");
        assertThat(closed.unchangedCount()).isZero();
        assertThat(audits.findBySubjectOrderById(s.projectId())).hasSize(auditsBefore + 2);

        // Force-close emptyId, then re-send [emptyId (already CLOSED), readyId (already CLOSED)] -> pure no-op, no audit
        milestones.changeStatus(s.projectId(), s.readMilestone(emptyId), MilestoneStatus.CLOSED, true, TestOwners.OWNER);
        int auditsAfterForce = audits.findBySubjectOrderById(s.projectId()).size();
        var noop = milestones.changeStatuses(s.projectId(), List.of(s.readMilestone(emptyId), s.readMilestone(readyId)),
                MilestoneStatus.CLOSED, false, TestOwners.OWNER);
        assertThat(noop.changed()).isEmpty();
        assertThat(noop.unchangedCount()).isEqualTo(2);
        assertThat(audits.findBySubjectOrderById(s.projectId())).hasSize(auditsAfterForce);

        // Re-activate readyId without force, then send [emptyId (already CLOSED), readyId (ACTIVE READY)] -> no-op excluded before guard!
        milestones.changeStatus(s.projectId(), s.readMilestone(readyId), MilestoneStatus.ACTIVE, false, TestOwners.OWNER);
        var partial = milestones.changeStatuses(s.projectId(), List.of(s.readMilestone(emptyId), s.readMilestone(readyId)),
                MilestoneStatus.CLOSED, false, TestOwners.OWNER);
        assertThat(partial.changed()).containsExactly("한글/1.0");
        assertThat(partial.unchangedCount()).isEqualTo(1);

        // Cross-project / missing ID in bulk request rolls back atomically
        String otherProject = s.projectId() + "x";
        s.bean(ProjectService.class).add(new ProjectCommand(otherProject, s.code() + "X", "Other"), TestOwners.OWNER);
        milestones.add(otherProject, "OTHER-MS", null);
        String otherId = milestones.list(otherProject, true).getFirst().id();
        Expect.fails(() -> milestones.changeStatuses(s.projectId(), List.of(s.readMilestone(blockedId), s.readMilestone(otherId)),
                MilestoneStatus.ARCHIVED, true, TestOwners.OWNER), LookupCode.NOT_FOUND);
        assertThat(milestones.list(s.projectId(), false)).extracting(MilestoneService.Milestone::id).contains(blockedId);

        // Batch criterion transition & criterion link pin Tier-1 project before Tier-3/4/5 and succeed cleanly
        BatchService batch = s.bean(BatchService.class);
        SaveResult spec = s.newSpec("batch-crit-spec");
        SaveResult task = s.newTask("batch-crit-task");
        SaveResult issue = s.newIssue("batch-crit-issue");
        SaveResult crit = s.newCriterion("batch-crit", "blocked-4", "G-BATCH");
        String batchActor = s.actorWith("criterion_update");
        batch.batch(batchActor, Scenario.uuid(), List.of(
                new BatchOpInput.Link("criterion_spec", crit.id(), spec.id(), Scenario.REASON, false),
                new BatchOpInput.Link("criterion_task", crit.id(), task.id(), Scenario.REASON, false),
                new BatchOpInput.Link("criterion_issue", crit.id(), issue.id(), Scenario.REASON, false),
                new BatchOpInput.Transition("criterion", crit.id(), 1L, "ACTIVE", Scenario.REASON, null, null, null, null)));
        assertThat(s.criterion(crit.id()).state().name()).isEqualTo("ACTIVE");
        batch.batch(batchActor, Scenario.uuid(), List.of(
                new BatchOpInput.Link("criterion_spec", crit.id(), spec.id(), Scenario.REASON, true)));
    }
}
