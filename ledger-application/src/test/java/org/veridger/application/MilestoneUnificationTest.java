// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.read.AttentionService;
import org.veridger.application.read.AttentionService.AttentionQuery;
import org.veridger.application.read.AttentionService.HydratedItem;
import org.veridger.application.read.CatalogService;
import org.veridger.application.read.CatalogService.MilestoneView;
import org.veridger.application.read.CatalogService.ProjectsQuery;
import org.veridger.application.read.DetailService;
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
import org.veridger.application.write.TransitionService;
import org.veridger.application.write.WriteResult.SaveResult;
import org.veridger.database.repository.OwnerAuditRepository;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.OwnerAuditEntry;
import org.veridger.domain.rule.AttentionKind;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.testing.TestOwners;

/**
 * Integration tests covering the unified milestone lifecycle, active enforcement, create-only linking,
 * catalog readiness projections, and milestone-scoped read services.
 */
@LedgerServiceTest
class MilestoneUnificationTest {

    @Test
    @DisplayName("Lifecycle transitions record OwnerAudit, update status idempotently, and rename syncs criterion")
    void lifecycleAndRenameSyncCriterion(Scenario s) {
        MilestoneService milestones = s.bean(MilestoneService.class);
        milestones.add(s.projectId(), "v13.0", "Target release");
        SaveResult criterion = s.newCriterion("lc-1", "v13.0", "GATE-1");

        Expect.failure(() -> milestones.changeStatus(s.projectId(), "NO-SUCH", MilestoneStatus.CLOSED, TestOwners.OWNER),
                LookupCode.NOT_FOUND);

        assertThat(milestones.changeStatus(s.projectId(), "v13.0", MilestoneStatus.CLOSED, TestOwners.OWNER)).isTrue();
        assertThat(milestones.changeStatus(s.projectId(), "v13.0", MilestoneStatus.CLOSED, TestOwners.OWNER)).isFalse();
        assertThat(milestones.changeStatus(s.projectId(), "v13.0", MilestoneStatus.ARCHIVED, TestOwners.OWNER)).isTrue();
        assertThat(milestones.changeStatus(s.projectId(), "v13.0", MilestoneStatus.ACTIVE, TestOwners.OWNER)).isTrue();

        List<OwnerAuditEntry> audits = s.bean(OwnerAuditRepository.class).findBySubjectOrderById(s.projectId());
        assertThat(audits).extracting(OwnerAuditEntry::operation).contains(
                OwnerAction.MILESTONE_CLOSED, OwnerAction.MILESTONE_ARCHIVED, OwnerAction.MILESTONE_RESTORED);

        milestones.update(s.projectId(), "v13.0", "v13.1", "Renamed release");
        assertThat(s.criterion(criterion.id()).milestone()).isEqualTo("v13.1");
        assertThat(s.bean(DetailService.class).criterion(criterion.id()).milestone()).isEqualTo("v13.1");
    }

    @Test
    @DisplayName("Closed and archived milestones refuse new work and attaches with MILESTONE_NOT_ACTIVE while allowing detaches")
    void inactiveMilestonesBlockWritesButAllowDetaches(Scenario s) {
        MilestoneService milestones = s.bean(MilestoneService.class);
        SaveService saves = s.bean(SaveService.class);
        BatchService batch = s.bean(BatchService.class);
        String actor = s.actorWith("milestone_create", "milestone_update", "issue_update", "spec_update");

        milestones.add(s.projectId(), "M-ACT", "Working milestone");
        SaveResult issue = saves.save(Scenario.AUTHOR, new SaveCommand(Scenario.uuid(), "issue", null, 0L,
                Fields.of(s.issueFields("created-in-ms")), Scenario.REASON, "M-ACT"));
        SaveResult spec = s.newSpec("detachable-spec");
        milestones.changeItemMilestone(HistoryEntity.SPEC, spec.id(), "M-ACT", true);
        SaveResult criterion = s.newCriterion("act-1", "M-ACT", "C-ACT");

        // Create-only milestone on SaveCommand is rejected on edit
        ValidationException editRejected = (ValidationException) Expect.failure(() -> saves.save(Scenario.AUTHOR,
                new SaveCommand(Scenario.uuid(), "issue", issue.id(), 1L, Fields.of("title", "new-t"),
                        Scenario.REASON, "M-ACT")), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(editRejected).reason()).isEqualTo(ValidationReason.EXISTS_ONLY_FOR);

        String msId = milestones.list(s.projectId()).getFirst().id();
        for (MilestoneStatus blocked : List.of(MilestoneStatus.CLOSED, MilestoneStatus.ARCHIVED)) {
            milestones.changeStatus(s.projectId(), msId, blocked, TestOwners.OWNER);

            Expect.failure(() -> saves.save(Scenario.AUTHOR, new SaveCommand(Scenario.uuid(), "issue", null, 0L,
                    Fields.of(s.issueFields("blocked-issue")), Scenario.REASON, "M-ACT")),
                    TransitionCode.MILESTONE_NOT_ACTIVE);
            Expect.failure(() -> saves.save(Scenario.AUTHOR, s.create("criterion", s.criterionId("blk-" + blocked),
                    s.criterionFields("M-ACT", "C-" + blocked))), TransitionCode.MILESTONE_NOT_ACTIVE);
            Expect.failure(() -> saves.save(Scenario.AUTHOR, s.edit("criterion", criterion.id(), 1L,
                    Map.of("code", "C-NEW-" + blocked))), TransitionCode.MILESTONE_NOT_ACTIVE);
            Expect.failure(() -> milestones.changeItemLink(s.projectId(), msId, HistoryEntity.SPEC, spec.id(), true),
                    TransitionCode.MILESTONE_NOT_ACTIVE);
            Expect.failure(() -> milestones.changeItemMilestone(HistoryEntity.SPEC, spec.id(), "M-ACT", true),
                    TransitionCode.MILESTONE_NOT_ACTIVE);
            Expect.failure(() -> batch.batch(actor, Scenario.uuid(), List.of(new BatchOpInput.Milestone(
                    s.projectId(), "M-ACT", Scenario.REASON, false, null, null,
                    new BatchOpInput.MilestoneItems(null, List.of(spec.id()), null), null))),
                    TransitionCode.MILESTONE_NOT_ACTIVE);
        }

        // Detach/unlink remains permitted even while ARCHIVED
        milestones.changeItemLink(s.projectId(), msId, HistoryEntity.SPEC, spec.id(), false);
        assertThat(s.bean(DetailService.class).spec(spec.id()).milestones()).isEmpty();

        batch.batch(actor, Scenario.uuid(), List.of(new BatchOpInput.Milestone(s.projectId(), "M-ACT",
                Scenario.REASON, false, null, null, null,
                new BatchOpInput.MilestoneItems(List.of(issue.id()), null, null))));
        assertThat(s.bean(DetailService.class).issue(issue.id()).milestones()).isEmpty();
    }

    @Test
    @DisplayName("Catalog readiness, StatsService, AttentionService criterion hydration, HistoryService, and SearchService honor milestone filters")
    void catalogReadinessAndScopedReadServices(Scenario s) {
        MilestoneService milestones = s.bean(MilestoneService.class);
        SaveService saves = s.bean(SaveService.class);
        TransitionService transitions = s.bean(TransitionService.class);
        ReviewService reviews = s.bean(ReviewService.class);

        milestones.add(s.projectId(), "REL-1", "Main release");
        milestones.add(s.projectId(), "REL-OLD", "Closed release");
        milestones.changeStatus(s.projectId(), "REL-OLD", MilestoneStatus.CLOSED, TestOwners.OWNER);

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
            assertThat(v.openSpecs()).isEqualTo(1L);
            assertThat(v.openTasks()).isEqualTo(1L);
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
        assertThat(Expect.firstIssue(statsErr).reason()).isEqualTo(ValidationReason.REQUIRED_WHEN_SET);

        Stats scopedStats = statsService.stats(new StatsQuery(s.projectId(), null, "REL-1"));
        assertThat(scopedStats.issues()).isEqualTo(1L);
        assertThat(scopedStats.criteria()).isEqualTo(3L);
        assertThat(scopedStats.readiness()).isNotNull();
        assertThat(scopedStats.readiness().criteriaNotMet()).isEqualTo(1L);

        // AttentionService criterion hydration + milestone filtering + REQUIRED_WHEN_SET
        AttentionService attentionService = s.bean(AttentionService.class);
        ValidationException attErr = (ValidationException) Expect.failure(
                () -> attentionService.attention(new AttentionQuery(null, null, "REL-1", 50, null)),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(attErr).reason()).isEqualTo(ValidationReason.REQUIRED_WHEN_SET);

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
        assertThat(attentionService.counts(s.projectId(), "REL-1", 10,
                Set.of(AttentionKind.CRITERION_NOT_MET, AttentionKind.CRITERION_COMPLETED_NOT_VERIFIED)))
                .containsKeys(AttentionKind.CRITERION_NOT_MET, AttentionKind.CRITERION_COMPLETED_NOT_VERIFIED);

        // HistoryService & SearchService milestone filters
        assertThat(s.bean(HistoryService.class).history(new HistoryQuery(null, null, null, null, null,
                s.projectId(), null, null, null, null, null, 100, null, "REL-1")).items())
                .extracting(h -> h.entityId()).contains(openIssue.id(), cMet.id());
        assertThat(s.bean(SearchService.class).search(new SearchQuery(s.projectId(), List.of("issue", "criterion"),
                null, null, List.of(), null, null, 50, null, "REL-1")).items())
                .extracting(SearchService.Hit::id).contains(openIssue.id(), cMet.id());
    }
}
