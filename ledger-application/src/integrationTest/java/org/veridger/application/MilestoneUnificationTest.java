// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.veridger.testing.Refusals.refusal;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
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
import org.veridger.application.read.DetailService.MilestoneRef;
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
import org.veridger.application.write.ReviewService;
import org.veridger.application.write.SaveCommand;
import org.veridger.application.write.SaveService;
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
    @DisplayName("Lifecycle transitions record OwnerAudit, update status idempotently, and the items of a renamed milestone read its new name")
    void lifecycleAndRename(Scenario s) {
        MilestoneService milestones = s.bean(MilestoneService.class);
        milestones.add(s.projectId(), "v13.0", "Target release");
        String msId = milestones.list(s.projectId(), true).stream()
                .filter(m -> "v13.0".equals(m.name())).findFirst().orElseThrow().id();
        String issue = s.bean(SaveService.class).save(Scenario.AUTHOR, new SaveCommand(Scenario.uuid(), "issue", null, 0L,
                Fields.of(s.issueFields("open work")), Scenario.REASON, "v13.0")).id();

        Expect.fails(() -> milestones.changeStatus(s.projectId(), s.readMilestone("NO-SUCH"), MilestoneStatus.CLOSED, TestOwners.OWNER),
                LookupCode.NOT_FOUND);
        // The issue is still open (BLOCKED) -> refused with MILESTONE_NOT_READY
        Expect.fails(() -> milestones.changeStatus(s.projectId(), s.readMilestone(msId), MilestoneStatus.CLOSED, TestOwners.OWNER),
                TransitionCode.MILESTONE_NOT_READY);
        verify(s, issue);

        assertThat(milestones.changeStatus(s.projectId(), s.readMilestone(msId), MilestoneStatus.CLOSED, TestOwners.OWNER)).isTrue();
        assertThat(milestones.changeStatus(s.projectId(), s.readMilestone(msId), MilestoneStatus.CLOSED, TestOwners.OWNER)).isFalse();
        assertThat(milestones.changeStatus(s.projectId(), s.readMilestone(msId), MilestoneStatus.ARCHIVED, TestOwners.OWNER)).isTrue();
        assertThat(milestones.changeStatus(s.projectId(), s.readMilestone(msId), MilestoneStatus.ACTIVE, TestOwners.OWNER)).isTrue();

        List<OwnerAuditEntry> audits = s.bean(OwnerAuditRepository.class).findBySubjectOrderById(s.projectId());
        assertThat(audits).extracting(OwnerAuditEntry::operation).contains(
                OwnerAction.MILESTONE_CLOSED, OwnerAction.MILESTONE_ARCHIVED, OwnerAction.MILESTONE_RESTORED);

        milestones.update(s.projectId(), s.readMilestone(msId), "v13.1", "Renamed release");
        assertThat(s.bean(DetailService.class).issue(issue).milestones()).extracting(MilestoneRef::name)
                .containsExactly("v13.1");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8378")
    @Test
    @DisplayName("Closed and archived milestones refuse new work and attaches with MILESTONE_NOT_ACTIVE while allowing detaches")
    void inactiveMilestonesBlockWritesButAllowDetaches(Scenario s) {
        MilestoneService milestones = s.bean(MilestoneService.class);
        SaveService saves = s.bean(SaveService.class);
        BatchService batch = s.bean(BatchService.class);
        String actor = s.actorWith("milestone_create", "milestone_update", "issue_update", "spec_update");

        milestones.add(s.projectId(), "M-ACT", "Working milestone");
        milestones.add(s.projectId(), "M-OTHER", "Other active milestone");
        SaveResult issue = saves.save(Scenario.AUTHOR, new SaveCommand(Scenario.uuid(), "issue", null, 0L,
                Fields.of(s.issueFields("created-in-ms")), Scenario.REASON, "M-ACT"));
        SaveResult spec = s.newSpec("detachable-spec");
        milestones.changeItemMilestone(HistoryEntity.SPEC, spec.id(), "M-ACT", true);

        // Create-only milestone on SaveCommand is rejected on edit
        ValidationException editRejected = (ValidationException) Expect.failure(() -> saves.save(Scenario.AUTHOR,
                new SaveCommand(Scenario.uuid(), "issue", issue.id(), 1L, Fields.of("title", "new-t"),
                        Scenario.REASON, "M-ACT")), ValidationCode.VALIDATION_FAILED);
        assertThat(editRejected).satisfies(refusal("milestone", ValidationReason.EXISTS_ONLY_FOR, "create"));

        String msId = milestones.list(s.projectId()).stream()
                .filter(m -> "M-ACT".equals(m.name())).findFirst().orElseThrow().id();
        for (MilestoneStatus blocked : List.of(MilestoneStatus.CLOSED, MilestoneStatus.ARCHIVED)) {
            s.storeMilestoneStatus(msId, blocked);

            Expect.fails(() -> saves.save(Scenario.AUTHOR, new SaveCommand(Scenario.uuid(), "issue", null, 0L,
                    Fields.of(s.issueFields("blocked-issue")), Scenario.REASON, "M-ACT")),
                    TransitionCode.MILESTONE_NOT_ACTIVE);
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
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8379")
    @Test
    @DisplayName("Catalog readiness, StatsService, AttentionService hydration, HistoryService, and SearchService honor milestone filters")
    void catalogReadinessAndScopedReadServices(Scenario s) {
        MilestoneService milestones = s.bean(MilestoneService.class);
        SaveService saves = s.bean(SaveService.class);
        milestones.add(s.projectId(), "REL-1", "Main release");
        milestones.add(s.projectId(), "REL-OLD", "Closed release");
        String rel1Id = milestones.list(s.projectId(), true).stream()
                .filter(m -> "REL-1".equals(m.name())).findFirst().orElseThrow().id();
        String relOldId = milestones.list(s.projectId(), true).stream()
                .filter(m -> "REL-OLD".equals(m.name())).findFirst().orElseThrow().id();
        milestones.changeStatus(s.projectId(), s.readMilestone(relOldId), MilestoneStatus.CLOSED, TestOwners.OWNER);

        SaveResult openIssue = saves.save(Scenario.AUTHOR, new SaveCommand(Scenario.uuid(), "issue", null, 0L,
                Fields.of(s.issueFields("open-i")), Scenario.REASON, "REL-1"));
        SaveResult elsewhere = s.newIssue("open outside the milestone");
        saves.save(Scenario.AUTHOR, new SaveCommand(Scenario.uuid(), "spec", null, 0L,
                Fields.of(s.specFields("open-s")), Scenario.REASON, "REL-1"));
        saves.save(Scenario.AUTHOR, new SaveCommand(Scenario.uuid(), "task", null, 0L,
                Fields.of(s.taskFields("open-t")), Scenario.REASON, "REL-1"));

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
        assertThat(scopedStats.readiness()).isNotNull();
        assertThat(scopedStats.createdPerDay()).singleElement().satisfies(day -> {
            assertThat(day.issues()).isEqualTo(1L);
            assertThat(day.specs()).isEqualTo(1L);
            assertThat(day.tasks()).isEqualTo(1L);
        });
        // a milestone the project does not have is NOT_FOUND
        assertThat(Expect.failure(() -> statsService.stats(new StatsQuery(s.projectId(), null, "UNREGISTERED")),
                LookupCode.NOT_FOUND).args()).containsExactly("milestone", "UNREGISTERED");

        // AttentionService hydration + milestone filtering + REQUIRED_WHEN_SET
        AttentionService attentionService = s.bean(AttentionService.class);
        ValidationException attErr = (ValidationException) Expect.failure(
                () -> attentionService.attention(new AttentionQuery(null, null, "REL-1", 50, null)),
                ValidationCode.VALIDATION_FAILED);
        assertThat(attErr).satisfies(refusal("project", ValidationReason.REQUIRED_WHEN_SET, "milestone"));
        assertThat(Expect.failure(() -> attentionService.attention(new AttentionQuery(s.projectId(), null, "UNREGISTERED",
                50, null)), LookupCode.NOT_FOUND).args()).containsExactly("milestone", "UNREGISTERED");

        List<HydratedItem> hydrated = attentionService.attentionPage(
                new AttentionQuery(s.projectId(), null, "REL-1", 50, null), true).items();
        assertThat(hydrated).singleElement().satisfies(h -> {
            assertThat(h.kind()).isEqualTo("OPEN_NO_OWNER");
            assertThat(h.entity()).isEqualTo("issue");
            assertThat(h.id()).isEqualTo(openIssue.id());
            assertThat(h.title()).contains("open-i");
        });
        Set<AttentionKind> noOwner = Set.of(AttentionKind.OPEN_NO_OWNER);
        assertThat(attentionService.counts(s.projectId(), "REL-1", 10, Set.of())).isEmpty();
        assertThat(attentionService.counts(s.projectId(), "REL-1", 10, noOwner).get(AttentionKind.OPEN_NO_OWNER).count())
                .isEqualTo(1);
        assertThat(attentionService.counts(s.projectId(), "   ", 10, noOwner).get(AttentionKind.OPEN_NO_OWNER).count())
                .isEqualTo(2);
        assertThat(attentionService.counts(s.projectId(), "UNREGISTERED", 10, noOwner))
                .allSatisfy((_, v) -> assertThat(v.count()).isZero());
        ValidationException countErr = (ValidationException) Expect.failure(
                () -> attentionService.counts(" ", "REL-1", 10, noOwner), ValidationCode.VALIDATION_FAILED);
        assertThat(countErr).satisfies(refusal("project", ValidationReason.REQUIRED_WHEN_SET, "milestone"));

        // HistoryService & SearchService milestone filters
        assertThat(s.bean(HistoryService.class).history(new HistoryQuery(null, null, null, null, null,
                s.projectId(), null, null, null, null, null, 100, null, "REL-1", null)).items())
                .extracting(HistoryView::entityId).contains(openIssue.id()).doesNotContain(elsewhere.id());
        assertThat(s.bean(SearchService.class).search(new SearchQuery(s.projectId(), List.of("issue"),
                null, null, List.of(), null, null, 50, null, "REL-1")).items())
                .extracting(SearchService.Hit::id).containsExactly(openIssue.id());

        // an explicit milestone is read also when it is archived
        s.storeMilestoneStatus(rel1Id, MilestoneStatus.ARCHIVED);
        assertThat(attentionService.attentionPage(new AttentionQuery(s.projectId(), null, "REL-1", 50, null), false)
                .items()).extracting(HydratedItem::id).containsExactly(openIssue.id());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8380")
    @Test
    @DisplayName("Bulk status transitions support composite V32 IDs, readiness guards, idempotent no-ops, atomic rollback, and batched audit")
    void bulkLifecycleReadinessGuardCompositeIdsAndAudit(Scenario s) {
        MilestoneService milestones = s.bean(MilestoneService.class);
        MilestoneRepository repo = s.bean(MilestoneRepository.class);
        OwnerAuditRepository audits = s.bean(OwnerAuditRepository.class);

        String readyId = "ms:" + s.projectId() + ":한글/1.0";
        String readyId2 = "msc:" + s.projectId() + ":release-2";
        String emptyId = "msa:" + s.projectId() + ":empty-3";
        String blockedId = "ms:" + s.projectId() + ":blocked-4";
        s.ctx().txVoid(() -> repo.insert(s.projectId(), readyId, "한글/1.0", "Composite UTF-8 ID"));
        s.ctx().txVoid(() -> repo.insert(s.projectId(), readyId2, "release-2", null));
        s.ctx().txVoid(() -> repo.insert(s.projectId(), emptyId, "empty-3", null));
        s.ctx().txVoid(() -> repo.insert(s.projectId(), blockedId, "blocked-4", null));

        // readyId and readyId2 hold work that is closed (READY_TO_CLOSE); blockedId holds an open issue
        SaveService saves = s.bean(SaveService.class);
        for (String name : List.of("한글/1.0", "release-2")) {
            SaveResult closed = saves.save(Scenario.AUTHOR, new SaveCommand(Scenario.uuid(), "issue", null, 0L,
                    Fields.of(s.issueFields("closed in " + name)), Scenario.REASON, name));
            verify(s, closed.id());
        }
        saves.save(Scenario.AUTHOR, new SaveCommand(Scenario.uuid(), "issue", null, 0L,
                Fields.of(s.issueFields("open in blocked-4")), Scenario.REASON, "blocked-4"));

        Map<String, MilestoneReadinessState> states = milestones.readiness(s.projectId(), true).stream()
                .collect(java.util.stream.Collectors.toMap(MilestoneService.Readiness::id,
                        MilestoneService.Readiness::readinessState));
        assertThat(states)
                .containsEntry(readyId, MilestoneReadinessState.READY_TO_CLOSE)
                .containsEntry(readyId2, MilestoneReadinessState.READY_TO_CLOSE)
                .containsEntry(emptyId, MilestoneReadinessState.EMPTY)
                .containsEntry(blockedId, MilestoneReadinessState.BLOCKED);

        // Mixing READY_TO_CLOSE + BLOCKED fails atomically with MILESTONE_NOT_READY
        int auditsBefore = audits.findBySubjectOrderById(s.projectId()).size();
        Expect.fails(() -> milestones.changeStatuses(s.projectId(), List.of(s.readMilestone(readyId), s.readMilestone(blockedId)),
                MilestoneStatus.CLOSED, TestOwners.OWNER), TransitionCode.MILESTONE_NOT_READY);
        assertThat(milestones.list(s.projectId(), false)).extracting(MilestoneService.Milestone::id)
                .contains(readyId, blockedId);
        assertThat(audits.findBySubjectOrderById(s.projectId())).hasSize(auditsBefore);

        // Pure READY_TO_CLOSE bulk close (with duplicate ID) succeeds and records 1 audit row each
        var closed = milestones.changeStatuses(s.projectId(), List.of(s.readMilestone(readyId), s.readMilestone(readyId2),
                s.readMilestone(readyId)), MilestoneStatus.CLOSED, TestOwners.OWNER);
        assertThat(closed.changed()).containsExactlyInAnyOrder("한글/1.0", "release-2");
        assertThat(closed.unchangedCount()).isZero();
        assertThat(audits.findBySubjectOrderById(s.projectId())).hasSize(auditsBefore + 2);

        // Close the empty emptyId, then re-send [emptyId (already CLOSED), readyId (already CLOSED)] -> pure no-op, no audit
        milestones.changeStatus(s.projectId(), s.readMilestone(emptyId), MilestoneStatus.CLOSED, TestOwners.OWNER);
        int auditsAfterEmpty = audits.findBySubjectOrderById(s.projectId()).size();
        var noop = milestones.changeStatuses(s.projectId(), List.of(s.readMilestone(emptyId), s.readMilestone(readyId)),
                MilestoneStatus.CLOSED, TestOwners.OWNER);
        assertThat(noop.changed()).isEmpty();
        assertThat(noop.unchangedCount()).isEqualTo(2);
        assertThat(audits.findBySubjectOrderById(s.projectId())).hasSize(auditsAfterEmpty);

        // Re-activate readyId, then send [emptyId (already CLOSED), readyId (ACTIVE READY)] -> no-op excluded before guard!
        milestones.changeStatus(s.projectId(), s.readMilestone(readyId), MilestoneStatus.ACTIVE, TestOwners.OWNER);
        var partial = milestones.changeStatuses(s.projectId(), List.of(s.readMilestone(emptyId), s.readMilestone(readyId)),
                MilestoneStatus.CLOSED, TestOwners.OWNER);
        assertThat(partial.changed()).containsExactly("한글/1.0");
        assertThat(partial.unchangedCount()).isEqualTo(1);

        // Cross-project / missing ID in bulk request rolls back atomically
        String otherProject = s.projectId() + "x";
        s.bean(ProjectService.class).add(new ProjectCommand(otherProject, s.code() + "X", "Other"), TestOwners.OWNER);
        milestones.add(otherProject, "OTHER-MS", null);
        String otherId = milestones.list(otherProject, true).getFirst().id();
        Expect.fails(() -> milestones.changeStatuses(s.projectId(), List.of(s.readMilestone(blockedId), s.readMilestone(otherId)),
                MilestoneStatus.ARCHIVED, TestOwners.OWNER), LookupCode.NOT_FOUND);
        assertThat(milestones.list(s.projectId(), false)).extracting(MilestoneService.Milestone::id).contains(blockedId);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10485")
    @Test
    @DisplayName("A milestone with an open item is neither closed nor archived (MILESTONE_NOT_READY), alone or with others, and nothing changes; an empty milestone is closed and archived")
    void onlyFinishedOrEmptyMilestonesLeaveWork(Scenario s) {
        MilestoneService milestones = s.bean(MilestoneService.class);
        milestones.add(s.projectId(), "OPEN-WORK", null);
        milestones.add(s.projectId(), "EMPTY", null);
        MilestoneRepository repo = s.bean(MilestoneRepository.class);
        String openWork = repo.find(s.projectId(), "OPEN-WORK").orElseThrow().id();
        String empty = repo.find(s.projectId(), "EMPTY").orElseThrow().id();
        s.bean(SaveService.class).save(Scenario.AUTHOR, new SaveCommand(Scenario.uuid(), "task", null, 0L,
                Fields.of(s.taskFields("not done")), Scenario.REASON, "OPEN-WORK"));

        for (MilestoneStatus target : List.of(MilestoneStatus.CLOSED, MilestoneStatus.ARCHIVED)) {
            Expect.fails(() -> milestones.changeStatus(s.projectId(), s.readMilestone(openWork), target, TestOwners.OWNER),
                    TransitionCode.MILESTONE_NOT_READY);
            Expect.fails(() -> milestones.changeStatuses(s.projectId(),
                    List.of(s.readMilestone(empty), s.readMilestone(openWork)), target, TestOwners.OWNER),
                    TransitionCode.MILESTONE_NOT_READY);
            assertThat(repo.findById(s.projectId(), openWork).orElseThrow().status()).isEqualTo(MilestoneStatus.ACTIVE);
            assertThat(repo.findById(s.projectId(), empty).orElseThrow().status()).isEqualTo(MilestoneStatus.ACTIVE);
        }
        for (MilestoneStatus target : List.of(MilestoneStatus.CLOSED, MilestoneStatus.ARCHIVED)) {
            assertThat(milestones.changeStatus(s.projectId(), s.readMilestone(empty), target, TestOwners.OWNER)).isTrue();
            assertThat(repo.findById(s.projectId(), empty).orElseThrow().status()).isEqualTo(target);
        }
    }

    /** Completes the issue that was just created and has it verified, so that it keeps no milestone open. */
    private static void verify(Scenario s, String issueId) {
        s.deliver(Scenario.AUTHOR, issueId, Scenario.ref('a'));
        s.bean(ReviewService.class).review(Scenario.REVIEWER, s.withEvidence(Scenario.REVIEWER,
                s.move("issue", issueId, 2, "VERIFIED", Scenario.EVIDENCE)));
    }
}
