// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.tests.MilestoneItemTests;
import org.veridger.application.write.BatchOpInput;
import org.veridger.application.write.BatchService;
import org.veridger.application.write.TestResultsCommand;
import org.veridger.application.write.TestResultsCommand.ResultInput;
import org.veridger.application.write.TestSyncService;
import org.veridger.application.write.WriteResult.SaveResult;
import org.veridger.domain.model.ProjectAttrInput;
import org.veridger.testing.TestOwners;
import org.veridger.testplatform.database.TestSql;

/** How far a milestone is: its items by what was done with them, and apart from them the tests that the items ask for. */
@VeridgerKind("INT")
@AdminTest
@RequiredArgsConstructor
class MilestoneProgressTest {

    private static final String MILESTONE = "Measured";

    private final Seeds seeds;
    private final ProjectAttributeService attributes;
    private final BatchService batches;
    private final GrantService grants;
    private final MilestoneService milestones;
    private final MilestoneItemTests itemTests;
    private final TestSyncService tests;
    private final TestSql jdbc;

    private Seeded project(String gate) {
        Seeded project = seeds.project();
        attributes.set(project.project(), List.of(new ProjectAttrInput("test_cases", List.of("Y"), null),
                new ProjectAttrInput("test_gate", List.of(gate), null)), null, TestOwners.OWNER);
        grants.grant(new GrantCommand(Seeds.AUTHOR, project.project(), List.of("test_sync", "test_scope", "test_upload"), null, null),
                TestOwners.OWNER);
        seeds.milestone(project, MILESTONE);
        return project;
    }

    /** Saves one record of the kind in the milestone and returns its id. */
    private String item(Seeded project, String milestone, String kind, String title) {
        Map<String, String> fields = switch (kind) {
            case "issue" -> Map.of("project_id", project.project(), "title", title, "category", "ARC", "severity", "P2",
                    "symptom", "s", "root_cause", "c");
            case "spec" -> Map.of("project_id", project.project(), "title", title, "summary", "s", "acceptance_criteria", "Works");
            default -> Map.of("project_id", project.project(), "title", title, "purpose", "p", "success_condition", "Works");
        };
        return ((SaveResult) batches.batch(Seeds.AUTHOR, UUID.randomUUID().toString(), List.of(
                new BatchOpInput.Save(kind, Seeds.fieldsOf(fields), Seeds.REASON, null, 0L, milestone, null))).results()
                .getFirst()).id();
    }

    private void ask(Seeded project, String kind, String id, String caseId) {
        batches.batch(Seeds.AUTHOR, UUID.randomUUID().toString(), List.of(new BatchOpInput.TestLink(project.project(), kind, id,
                "add", null, null, null, "CASE", caseId, null, null, Seeds.REASON)));
    }

    private MilestoneService.Readiness readiness(Seeded project) {
        return milestones.readiness(project.project(), true).stream().filter(one -> MILESTONE.equals(one.name())).findFirst()
                .orElseThrow();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10783")
    @Test
    @DisplayName("every item of a milestone is verified, waiting for verification, still to be worked on or left out, and the four "
            + "add up to the items")
    void theItemsAreOfFourSorts() {
        Seeded project = project("Y");
        Map<String, List<String>> states = Map.of(
                "issue", List.of("OPEN", "ACTIVE", "RESOLVED", "VERIFIED", "NOT_AN_ISSUE", "DISPUTED", "MERGED"),
                "spec", List.of("DRAFT", "PLANNED", "ACTIVE", "BLOCKED", "COMPLETED", "VERIFIED", "CANCELLED"),
                "task", List.of("PLANNED", "ACTIVE", "BLOCKED", "COMPLETED", "VERIFIED", "CANCELLED"));
        states.forEach((kind, ofKind) -> ofKind.forEach(state -> {
            String id = item(project, MILESTONE, kind, kind + " " + state);
            // the state alone is what is counted, so it is set without the way that leads to it
            jdbc.sql("UPDATE " + kind + " SET " + ("task".equals(kind) ? "state" : "status")
                    + " = :state WHERE project_id = :project AND id = :id")
                    .param("state", state).param("project", project.project()).param("id", id).update();
        }));

        MilestoneService.Readiness found = readiness(project);

        assertThat(List.of(found.items(), found.verifiedItems(), found.reportedItems(), found.unworkedItems(),
                found.closedUnverified())).containsExactly(20L, 3L, 3L, 10L, 4L);
        assertThat(List.of(found.reportedIssues(), found.reportedSpecs(), found.reportedTasks())).containsExactly(1L, 1L, 1L);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10784")
    @Test
    @DisplayName("the tests that the items of a milestone ask for count each case once, without those of another milestone or "
            + "project, and none where the test gate is off")
    void theTestsOfTheItemsCountEachCaseOnce() {
        Seeded project = project("Y");
        String other = "Elsewhere";
        seeds.milestone(project, other);
        List<String> cases = new ArrayList<>();
        for (String title : List.of("shared and passed", "failed", "not run", "asked by no item")) {
            cases.add(seeds.testCase(project, "UNIT", title, MILESTONE));
        }
        ask(project, "issue", item(project, MILESTONE, "issue", "first"), cases.get(0));
        ask(project, "issue", item(project, MILESTONE, "issue", "second"), cases.get(0));
        ask(project, "issue", item(project, MILESTONE, "issue", "third"), cases.get(1));
        ask(project, "task", item(project, MILESTONE, "task", "fourth"), cases.get(2));
        ask(project, "issue", item(project, other, "issue", "of another milestone"),
                seeds.testCase(project, "UNIT", "of another milestone", other));
        Seeded second = project("Y");
        ask(second, "issue", item(second, MILESTONE, "issue", "of another project"),
                seeds.testCase(second, "UNIT", "of another project", MILESTONE));
        tests.results(Seeds.AUTHOR, TestResultsCommand.of(UUID.randomUUID().toString(), project.project(), null, MILESTONE,
                "progress-" + project.code(), "ubuntu-24.04", List.of(
                        new ResultInput(cases.get(0), "PASS", false, 1, 5L, null, null),
                        new ResultInput(cases.get(1), "FAIL", false, 1, 5L, "broken", null),
                        new ResultInput(cases.get(3), "PASS", false, 1, 5L, null, null)), Seeds.REASON));

        MilestoneService.Readiness found = readiness(project);

        assertThat(itemTests.of(project.project(), found.id())).isEqualTo(new MilestoneItemTests.Count(3, 1));
        assertThat(List.of(found.testsTotal(), found.testsPassed())).containsExactly(4L, 2L);

        Seeded ungated = project("N");
        ask(ungated, "issue", item(ungated, MILESTONE, "issue", "no gate"),
                seeds.testCase(ungated, "UNIT", "no gate", MILESTONE));
        MilestoneService.Readiness without = readiness(ungated);
        assertThat(itemTests.of(ungated.project(), without.id())).isEqualTo(MilestoneItemTests.Count.NONE);
        assertThat(without.testsTotal()).isZero();
    }
}
