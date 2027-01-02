// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.MilestoneScreens;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.admin.MilestoneWorkspaceScreens;
import org.veridger.application.read.CatalogService;
import org.veridger.application.read.StatsService;
import org.veridger.application.support.Fields;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.support.TestRuns;
import org.veridger.application.tests.MilestoneVerdicts;
import org.veridger.application.tests.RecordChecks;
import org.veridger.application.write.BatchOpInput;
import org.veridger.application.write.BatchService;
import org.veridger.application.write.ReviewService;
import org.veridger.application.write.SaveCommand;
import org.veridger.application.write.SaveService;
import org.veridger.application.write.TransitionService;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.rule.MilestoneReadinessState;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.testing.TestOwners;

/**
 * A milestone whose items are all verified but whose records are not checked, under the coverage gate: the screens, the tools and
 * the change of its status have to say the same.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class MilestoneVerdictTest {

    /**
     * A verified task of the milestone that has a test case which was never run. The test gate is off, so that the items and
     * tests leave the milestone ready and only the coverage of its records decides.
     */
    private static String verifiedTask(Scenario s, String milestone, String test) {
        TestRuns.enable(s, milestone);
        TestRuns.attribute(s, "coverage_gate", "N");
        TestRuns.attribute(s, "test_gate", "N");
        TestRuns.sync(s, milestone, test);
        String task = s.bean(SaveService.class).save(Scenario.AUTHOR, SaveCommand.of(Scenario.uuid(), "task", null, 0L,
                Fields.of(s.taskFields("task of " + milestone)), Scenario.REASON, milestone)).id();
        s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), List.of(new BatchOpInput.TestLink(s.projectId(),
                "task", task, "add", null, milestone, null, "CASE", TestRuns.caseId(s, test), null, null, Scenario.REASON)));
        s.bean(TransitionService.class).transition(Scenario.AUTHOR, s.withEvidence(Scenario.AUTHOR,
                s.move("task", task, s.task(task).version(), "COMPLETED", Scenario.EVIDENCE)));
        s.bean(ReviewService.class).review(Scenario.REVIEWER, s.withEvidence(Scenario.REVIEWER,
                s.move("task", task, s.task(task).version(), "VERIFIED", Scenario.EVIDENCE)));
        TestRuns.attribute(s, "coverage_gate", "Y");
        return task;
    }

    private static MilestoneRepository.Stored stored(Scenario s, String milestone) {
        return s.bean(MilestoneRepository.class).find(s.projectId(), milestone).orElseThrow();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10679")
    @Test
    @DisplayName("a milestone with an unchecked record is blocked by the same verdict on the screens, in ledger_projects, in "
            + "ledger_stats and at the close, which names the record and why")
    void oneVerdictEverywhere(Scenario s) {
        String task = verifiedTask(s, "18.9.0", "i::one");
        String id = stored(s, "18.9.0").id();

        assertThat(s.bean(MilestoneService.class).readiness(s.projectId(), true)).singleElement().satisfies(m -> {
            assertThat(m.readinessState()).isEqualTo(MilestoneReadinessState.BLOCKED);
            assertThat(m.uncheckedRecords()).isEqualTo(1);
            assertThat(m.remaining()).isZero();
        });

        CatalogService catalog = s.bean(CatalogService.class);
        var project = catalog.projects(new CatalogService.ProjectsQuery(null, null, s.projectId(), null)).items();
        assertThat(catalog.milestonesByProject(project, true).get(s.projectId())).singleElement().satisfies(m -> {
            assertThat(m.readinessState()).isEqualTo(MilestoneReadinessState.BLOCKED);
            assertThat(m.uncheckedRecords()).isEqualTo(1);
        });

        var readiness = Objects.requireNonNull(s.bean(StatsService.class)
                .stats(StatsService.StatsQuery.of(s.projectId(), null, "18.9.0")).readiness());
        assertThat(readiness.readinessState()).isEqualTo(MilestoneReadinessState.BLOCKED);
        assertThat(readiness.uncheckedRecords()).containsExactly(new MilestoneVerdicts.Unchecked(
                org.veridger.domain.rule.HistoryEntity.TASK, task, RecordChecks.Standing.NOT_RUN));

        assertThatThrownBy(() -> s.bean(MilestoneService.class).changeStatus(s.projectId(), s.readMilestone(id),
                MilestoneStatus.CLOSED, TestOwners.OWNER)).isInstanceOfSatisfying(TransitionException.class, e -> {
                    assertThat(e.code()).isEqualTo(TransitionCode.MILESTONE_NOT_READY);
                    assertThat(e.args().get(2)).isEqualTo("18.9.0: " + task + " has a test case that has not passed");
                    assertThat(e.details()).isEqualTo(Map.of("project", List.of(s.projectId()), "milestone", List.of(id),
                            "records", List.of("task:" + task + ":NOT_RUN"), "unchecked_milestone", List.of("18.9.0")));
                });

        TestRuns.publish(s, "18.9.0", "PASS", "i::one");
        assertThat(s.bean(MilestoneService.class).readiness(s.projectId(), true)).singleElement()
                .extracting(MilestoneService.Readiness::readinessState).isEqualTo(MilestoneReadinessState.READY_TO_CLOSE);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10680")
    @Test
    @DisplayName("the verdicts on several milestones take as many statements as the verdict on one")
    void statementsDoNotFollowTheMilestones(Scenario s) {
        verifiedTask(s, "18.7.0", "i::one");
        verifiedTask(s, "18.8.0", "i::two");
        verifiedTask(s, "18.9.0", "i::three");
        List<MilestoneRepository.Readiness> all = s.bean(MilestoneRepository.class).readiness(s.projectId(), true);

        int one = statements(s, all.subList(0, 1));

        assertThat(statements(s, all)).isEqualTo(one);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10732")
    @Test
    @DisplayName("a milestone that has test cases only and not met is blocked everywhere and is not closed, and closes when the test "
            + "gate is off")
    void casesAloneBlockTheClose(Scenario s) {
        TestRuns.enable(s, "18.9.0");
        TestRuns.attribute(s, "test_gate", "Y");
        TestRuns.newCase(s, "o::only", "18.9.0");
        String id = stored(s, "18.9.0").id();

        assertThat(s.bean(MilestoneService.class).readiness(s.projectId(), true)).singleElement()
                .extracting(MilestoneService.Readiness::readinessState).isEqualTo(MilestoneReadinessState.BLOCKED);
        CatalogService catalog = s.bean(CatalogService.class);
        var project = catalog.projects(new CatalogService.ProjectsQuery(null, null, s.projectId(), null)).items();
        assertThat(catalog.milestonesByProject(project, true).get(s.projectId())).singleElement()
                .extracting(CatalogService.MilestoneView::readinessState).isEqualTo(MilestoneReadinessState.BLOCKED);
        assertThat(Objects.requireNonNull(s.bean(StatsService.class)
                .stats(StatsService.StatsQuery.of(s.projectId(), null, "18.9.0")).readiness()).readinessState())
                .isEqualTo(MilestoneReadinessState.BLOCKED);
        for (MilestoneStatus target : List.of(MilestoneStatus.CLOSED, MilestoneStatus.ARCHIVED)) {
            assertThatThrownBy(() -> s.bean(MilestoneService.class).changeStatus(s.projectId(), s.readMilestone(id),
                    target, TestOwners.OWNER)).isInstanceOfSatisfying(TransitionException.class,
                            e -> assertThat(e.code()).isEqualTo(TransitionCode.MILESTONE_NOT_READY));
        }

        TestRuns.attribute(s, "test_gate", "N");
        s.bean(MilestoneService.class).changeStatus(s.projectId(), s.readMilestone(id), MilestoneStatus.CLOSED,
                TestOwners.OWNER);
        assertThat(stored(s, "18.9.0").status()).isEqualTo(MilestoneStatus.CLOSED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10734")
    @Test
    @DisplayName("the page of one milestone and the list of the active ones read the records of no milestone that they do not show")
    void aPageReadsTheRecordsOfWhatItShows(Scenario s) {
        TestRuns.enable(s, "18.9.0");
        TestRuns.attribute(s, "test_gate", "Y");
        TestRuns.attribute(s, "coverage_gate", "Y");
        s.bean(SaveService.class).save(Scenario.AUTHOR, SaveCommand.of(Scenario.uuid(), "task", null, 0L,
                Fields.of(s.taskFields("open work")), Scenario.REASON, "18.9.0"));
        String open = stored(s, "18.9.0").id();
        List<String> workspace = workspaceStatements(s, open);
        List<String> list = listStatements(s);

        verifiedTask(s, "18.7.0", "i::one");
        TestRuns.publish(s, "18.7.0", "PASS", "i::one");
        s.bean(MilestoneService.class).changeStatus(s.projectId(), s.readMilestone(stored(s, "18.7.0").id()),
                MilestoneStatus.CLOSED, TestOwners.OWNER);
        // the work of the closed milestone was made with the gate off, and both readings are of the same settings
        TestRuns.attribute(s, "test_gate", "Y");

        assertThat(workspaceStatements(s, open)).isEqualTo(workspace);
        assertThat(listStatements(s)).isEqualTo(list);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-NEWB12")
    @Test
    @DisplayName("a listing that picks no milestone reads the milestones and no counts of any")
    void aListingOfNoneReadsNoCounts(Scenario s) {
        TestRuns.enable(s, "18.9.0");
        MilestoneService milestones = s.bean(MilestoneService.class);
        s.ctx().spy().clear();
        milestones.list(s.projectId(), true);
        List<String> list = List.copyOf(s.ctx().spy().statements());
        s.ctx().spy().clear();

        MilestoneService.Listing listing = milestones.listing(s.projectId(), _ -> false);

        assertThat(listing.readiness()).isEmpty();
        assertThat(s.ctx().spy().statements()).isEqualTo(list);
    }

    private static List<String> workspaceStatements(Scenario s, String milestoneId) {
        s.ctx().spy().clear();
        s.bean(MilestoneWorkspaceScreens.class).page(new MilestoneWorkspaceScreens.WorkspaceRequest(s.projectId(),
                milestoneId, "task", null, null, null, null, null, 25));
        return List.copyOf(s.ctx().spy().statements());
    }

    private static List<String> listStatements(Scenario s) {
        s.ctx().spy().clear();
        s.bean(MilestoneScreens.class).page(s.projectId(), "ACTIVE");
        return List.copyOf(s.ctx().spy().statements());
    }

    private static int statements(Scenario s, List<MilestoneRepository.Readiness> rows) {
        s.ctx().spy().clear();
        List<MilestoneVerdicts.Verdict> verdicts = s.ctx().tx(() -> s.bean(MilestoneVerdicts.class).of(s.projectId(), rows));
        assertThat(verdicts).hasSameSizeAs(rows).allSatisfy(v -> assertThat(v.unchecked()).hasSize(1));
        return s.ctx().spy().statements().size();
    }
}
