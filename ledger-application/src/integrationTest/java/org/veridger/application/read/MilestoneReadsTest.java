// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.read;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.ChoiceLists;
import org.veridger.application.admin.ListScreens;
import org.veridger.application.admin.ListScreens.IssueRequest;
import org.veridger.application.admin.MilestoneScreens;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.read.AttentionService.AttentionQuery;
import org.veridger.application.read.DetailService.MilestoneRef;
import org.veridger.application.read.HistoryService.HistoryQuery;
import org.veridger.application.read.ListService.CriteriaQuery;
import org.veridger.application.read.ListService.IssuesQuery;
import org.veridger.application.read.ListService.SpecsQuery;
import org.veridger.application.read.ListService.TasksQuery;
import org.veridger.application.read.SearchService.SearchQuery;
import org.veridger.application.read.StatsService.StatsQuery;
import org.veridger.application.support.Expect;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.HistoryEntity;

/**
 * The reads that narrow to a milestone take it by its id ({@code milestone_id}), by its current name or by both, and a milestone
 * the project does not have is {@code NOT_FOUND} in each of them; the reads that list the milestones of a project give each its
 * id and its place in the order of the project.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class MilestoneReadsTest {

    private static String id(Scenario s, String name) {
        return s.bean(MilestoneRepository.class).find(s.projectId(), name).orElseThrow().id();
    }

    /** Each read narrowed to the milestone named by {@code milestoneId} and {@code name}. */
    private static List<Consumer<Scenario>> reads(@Nullable String milestoneId, @Nullable String name) {
        return List.of(
                s -> s.bean(ListService.class).issues(new IssuesQuery(s.projectId(), null, null, null, null, null,
                        null, null, null, null, null, null, name, milestoneId)),
                s -> s.bean(ListService.class).specs(new SpecsQuery(s.projectId(), null, null, null, null, null, null,
                        null, name, milestoneId)),
                s -> s.bean(ListService.class).tasks(new TasksQuery(s.projectId(), null, null, null, null, null, name,
                        milestoneId)),
                s -> s.bean(ListService.class).criteria(new CriteriaQuery(s.projectId(), null, name, null, null,
                        false, milestoneId)),
                s -> s.bean(SearchService.class).search(new SearchQuery(s.projectId(), null, null, null, null, null,
                        null, null, null, name, milestoneId)),
                s -> s.bean(StatsService.class).stats(new StatsQuery(s.projectId(), null, name, milestoneId)),
                s -> s.bean(HistoryService.class).history(new HistoryQuery(null, null, null, null, null,
                        s.projectId(), null, null, null, null, null, null, null, name, milestoneId)),
                s -> s.bean(AttentionService.class).attention(new AttentionQuery(s.projectId(), null, name, null, null,
                        milestoneId)));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8871")
    @Test
    @DisplayName("MSO-17: each of the eight reads narrowed to a milestone finds it by its id after a rename, is NOT_FOUND for an unknown name and an unknown id, VALIDATION_FAILED (MUST_MATCH, the current name) for an id with another name, and REQUIRED_WHEN_SET without a project")
    void theReadsNarrowedToAMilestoneTakeItsIdAndRefuseAnUnknownOne(Scenario s) {
        s.ensureMilestone("r-1.0");
        String milestoneId = id(s, "r-1.0");
        String issue = s.newIssue("in the milestone").id();
        s.ctx().txVoid(() -> s.bean(MilestoneRepository.class).linkItem(s.projectId(), HistoryEntity.ISSUE, issue, milestoneId));
        s.bean(MilestoneService.class).update(s.projectId(), s.readMilestone(milestoneId), "r-1.0-renamed", null);

        var byId = s.bean(ListService.class).issues(new IssuesQuery(s.projectId(), null, null, null, null, null, null,
                null, null, null, null, null, null, milestoneId));
        assertThat(byId.items()).extracting(ListService.IssueItem::id).containsExactly(issue);
        var both = s.bean(ListService.class).issues(new IssuesQuery(s.projectId(), null, null, null, null, null, null,
                null, null, null, null, null, "r-1.0-renamed", milestoneId));
        assertThat(both.items()).extracting(ListService.IssueItem::id).containsExactly(issue);
        for (Consumer<Scenario> read : reads(milestoneId, null)) {
            read.accept(s);
        }
        for (Consumer<Scenario> read : reads(null, "r-1.0")) {
            assertThat(Expect.failure(() -> read.accept(s), LookupCode.NOT_FOUND).args())
                    .containsExactly("milestone", "r-1.0");
        }
        for (Consumer<Scenario> read : reads("no-such-id", null)) {
            assertThat(Expect.failure(() -> read.accept(s), LookupCode.NOT_FOUND).args())
                    .containsExactly("milestone", "no-such-id");
        }
        for (Consumer<Scenario> read : reads(milestoneId, "r-1.0")) {
            ValidationIssue mismatch = Expect.firstIssue(Expect.failure(() -> read.accept(s),
                    ValidationCode.VALIDATION_FAILED));
            assertThat(mismatch.path()).isEqualTo("milestone_id");
            assertThat(mismatch.reason()).isEqualTo(ValidationReason.MUST_MATCH);
            assertThat(mismatch.reasonArgs()).containsExactly("r-1.0-renamed");
        }
        ValidationIssue noProject = Expect.firstIssue(Expect.failure(() -> s.bean(SearchService.class)
                .search(new SearchQuery(null, null, null, null, null, null, null, null, null, null, milestoneId)),
                ValidationCode.VALIDATION_FAILED));
        assertThat(noProject.path()).isEqualTo("project");
        assertThat(noProject.reason()).isEqualTo(ValidationReason.REQUIRED_WHEN_SET);
        assertThat(noProject.reasonArgs()).containsExactly("milestone_id");
        ValidationIssue historyNoProject = Expect.firstIssue(Expect.failure(() -> s.bean(HistoryService.class)
                .history(new HistoryQuery(null, null, null, null, null, null, null, null, null, null, null, null, null,
                        null, milestoneId)), ValidationCode.VALIDATION_FAILED));
        assertThat(historyNoProject.reasonArgs()).containsExactly("milestone_id");
        ValidationIssue attentionIdNoProject = Expect.firstIssue(Expect.failure(() -> s.bean(AttentionService.class)
                .attention(new AttentionQuery(null, null, null, null, null, milestoneId)), ValidationCode.VALIDATION_FAILED));
        assertThat(attentionIdNoProject.path()).isEqualTo("project");
        assertThat(attentionIdNoProject.reason()).isEqualTo(ValidationReason.REQUIRED_WHEN_SET);
        assertThat(attentionIdNoProject.reasonArgs()).containsExactly("milestone_id");
        ValidationIssue statsNoProject = Expect.firstIssue(Expect.failure(() -> s.bean(StatsService.class)
                .stats(new StatsQuery(null, null, null, milestoneId)), ValidationCode.VALIDATION_FAILED));
        assertThat(statsNoProject.path()).isEqualTo("project");
        assertThat(statsNoProject.reason()).isEqualTo(ValidationReason.REQUIRED_WHEN_SET);
        assertThat(statsNoProject.reasonArgs()).containsExactly("milestone_id");
        ValidationIssue attentionNoProject = Expect.firstIssue(Expect.failure(() -> s.bean(AttentionService.class)
                .attention(new AttentionQuery(null, null, "r-1.0", null, null)), ValidationCode.VALIDATION_FAILED));
        assertThat(attentionNoProject.path()).isEqualTo("project");
        assertThat(attentionNoProject.reason()).isEqualTo(ValidationReason.REQUIRED_WHEN_SET);
        assertThat(attentionNoProject.reasonArgs()).containsExactly("milestone");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8872")
    @Test
    @DisplayName("MSO-18: a project listing gives the milestones in their order with their ids; an issue detail gives its milestones as id and name; the console list shows the newest first and its selectors by name; a console list narrowed to a milestone the project does not have is an empty page, not an error")
    void theListingsGiveTheOrderAndTheIds(Scenario s) {
        s.ensureMilestone("b-first");
        s.ensureMilestone("a-second");
        String first = id(s, "b-first");
        String second = id(s, "a-second");
        String issue = s.newIssue("in both").id();
        s.ctx().txVoid(() -> s.bean(MilestoneRepository.class).linkItem(s.projectId(), HistoryEntity.ISSUE, issue, first));
        s.ctx().txVoid(() -> s.bean(MilestoneRepository.class).linkItem(s.projectId(), HistoryEntity.ISSUE, issue, second));

        CatalogService catalog = s.bean(CatalogService.class);
        var project = catalog.projects(new CatalogService.ProjectsQuery(null, null, s.projectId(), null)).items();
        var listed = catalog.milestonesByProject(project, true).get(s.projectId());
        assertThat(listed).extracting(CatalogService.MilestoneView::milestoneId).containsExactly(first, second);
        assertThat(listed).extracting(CatalogService.MilestoneView::sortOrder).containsExactly(1L, 2L);

        assertThat(s.bean(DetailService.class).issue(issue).milestones())
                .containsExactly(new MilestoneRef(second, "a-second"), new MilestoneRef(first, "b-first"));

        List<?> shown = (List<?>) s.bean(MilestoneScreens.class).page(s.projectId(), "ALL").attributes().get("milestones");
        assertThat(shown).extracting(m -> ((MilestoneService.Readiness) m).name()).containsExactly("a-second", "b-first");
        assertThat(s.bean(ChoiceLists.class).milestoneNames(s.projectId())).containsExactly("a-second", "b-first");

        var screen = s.bean(ListScreens.class).issues(new IssueRequest(s.projectId(), null, null, null, null, null,
                null, "gone", 50, null), DateRange.NONE);
        var screenPage = Objects.requireNonNull(screen.page());
        assertThat(screenPage.items()).isEmpty();
        assertThat(screenPage.matchingCount()).isZero();
        assertThat(screen.data().get("milestoneListed")).isEqualTo(false);
        ListScreens lists = s.bean(ListScreens.class);
        assertThat(Objects.requireNonNull(lists.specs(new ListScreens.SpecRequest(s.projectId(), null, null, null, null,
                "gone", 50, null), DateRange.NONE).page()).items()).isEmpty();
        assertThat(Objects.requireNonNull(lists.tasks(new ListScreens.TaskRequest(s.projectId(), null, null, null,
                "gone", 50, null), DateRange.NONE).page()).items()).isEmpty();
        var criteria = lists.criteria(new ListScreens.CriterionRequest(s.projectId(), null, "gone", 50, null, false),
                DateRange.NONE);
        assertThat(Objects.requireNonNull(criteria.page()).items()).isEmpty();
        assertThat(criteria.data().get("customMilestone")).isEqualTo(true);
        var history = lists.history(new ListScreens.HistoryRequest(s.projectId(), null, null, null, null, "gone", 50,
                null), DateRange.NONE);
        assertThat(Objects.requireNonNull(history.page()).items()).isEmpty();
        assertThat(history.data().get("milestoneListed")).isEqualTo(false);
        // the history of a known milestone lists the rows of the milestone itself
        assertThat(Objects.requireNonNull(lists.history(new ListScreens.HistoryRequest(s.projectId(), "milestone", null,
                null, null, "a-second", 50, null), DateRange.NONE).page()).items())
                .extracting(HistoryService.HistoryView::entityId)
                .containsExactly(second);
        // the page of the history names the project of a milestone row and the name the milestone had then; a row that was
        // written by hand without its milestone names the project alone
        long row = Objects.requireNonNull(s.history(HistoryEntity.MILESTONE, second).getFirst().id());
        long orphan = s.historyIssuedNo() + 1;
        s.ctx().jdbc().sql("INSERT INTO history (id, occurred_at, author_id, login, actor_assurance, entity, entity_id, op, "
                + "changes, reason, operation_key, project_id) SELECT ?, occurred_at, author_id, login, actor_assurance, "
                + "entity, 'no-such-milestone', op, changes, reason, ?, project_id FROM history WHERE id = ?")
                .param(orphan).param(Scenario.uuid()).param(row).update();
        s.ctx().jdbc().sql("UPDATE id_counter SET issued_no = issued_no + 1 WHERE name = 'HISTORY'").update();
        var meta = s.bean(org.veridger.database.repository.HistoryQueryRepository.class).pageMeta(List.of(row, orphan));
        assertThat(meta.projects()).containsOnly(java.util.Map.entry(row, s.projectId()), java.util.Map.entry(orphan, s.projectId()));
        assertThat(meta.milestones()).containsExactly(java.util.Map.entry(row, List.of("a-second")));
        // without a project, a milestone is refused as before (the filter needs the project)
        Expect.refused(() -> lists.history(new ListScreens.HistoryRequest(null, null, null, null, null, "gone", 50,
                null), DateRange.NONE), "project", ValidationReason.REQUIRED_WHEN_SET, "milestone");
        Expect.refused(() -> lists.history(new ListScreens.HistoryRequest(" ", null, null, null, null, "gone", 50,
                null), DateRange.NONE), "project", ValidationReason.REQUIRED_WHEN_SET, "milestone");
    }
}
