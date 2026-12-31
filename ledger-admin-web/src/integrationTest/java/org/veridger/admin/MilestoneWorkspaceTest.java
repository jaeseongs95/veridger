// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.hamcrest.Matchers.contains;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Browser.Form;
import org.veridger.admin.support.Page;
import org.veridger.admin.support.Seeds;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.admin.ProjectService;
import org.veridger.application.admin.ProjectService.ProjectCommand;
import org.veridger.application.write.RecordDeliverableCommand;
import org.veridger.application.write.RecordDeliverableService;
import org.veridger.application.write.TestResultsCommand;
import org.veridger.application.write.TestResultsCommand.ResultInput;
import org.veridger.application.write.TestSyncService;
import org.veridger.database.repository.HistoryQueryRepository;
import org.veridger.database.repository.OwnerAuditRepository;
import org.veridger.database.repository.TestRunCoverageRepository;
import org.veridger.domain.model.OwnerAuditEntry;
import org.veridger.domain.model.ProjectAttrInput;
import org.veridger.domain.rule.CodeCoverage;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.MilestoneItemView;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.testing.TestOwners;
import org.veridger.testplatform.database.TestSql;
import tools.jackson.databind.JsonNode;

@VeridgerKind("INT")
@AdminTest
@RequiredArgsConstructor
class MilestoneWorkspaceTest {
    private static final String MILESTONE = "6.0.0";
    private static final String TITLE = "Milestone workspace evidence";

    private final MockMvc mvc;
    private final Seeds seeds;
    private final MilestoneService milestones;
    private final RecordDeliverableService deliverables;
    private final HistoryQueryRepository history;
    private final OwnerAuditRepository audits;
    private final TestSql jdbc;
    private final ProjectService projects;
    private final ProjectAttributeService attributes;
    private final TestSyncService testSync;
    private final GrantService grants;
    private final TestRunCoverageRepository coverages;

    static Stream<Arguments> itemForms() {
        return Stream.of(
                Arguments.of(HistoryEntity.SPEC, TITLE, new String[] {
                    "title", TITLE, "summary", "Observe the published state", "acceptanceCriteria", "Confirm the result"
                }),
                Arguments.of(HistoryEntity.ISSUE, TITLE, new String[] {
                    "title", TITLE, "category", "ARC", "severity", "P2", "symptom", "The state is unavailable",
                    "rootCause", "The source record cannot be found"
                }),
                Arguments.of(HistoryEntity.TASK, TITLE, new String[] {
                    "title", TITLE, "purpose", "Verify the state", "successCondition", "The record is available"
                }));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7754")
    @ParameterizedTest
    @MethodSource("itemForms")
    void createsAnItemWithAVisibleMilestoneLink(HistoryEntity kind, String title, String[] fields) throws Exception {
        var project = seeds.project();
        var milestone = milestone(project);
        var browser = Browser.signedIn(mvc);
        String page = "/milestones/workspace?milestoneId=" + milestone.id() + "&project=" + project.project() + "&kind=" + kind.token();
        var form = Form.of(fields);
        form.add("milestoneId", milestone.id());
        form.add("project", project.project());
        form.add("kind", kind.token());
        form.add("operationKey", UUID.randomUUID().toString());
        form.add("reason", Seeds.REASON);

        browser.perform(browser.form("/milestones/workspace/items", form, browser.csrfOf(page)))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl(page))
                .andExpect(flash().attribute("flashKey", "milestones.itemSaved"));

        var items = milestones.items(project.project(), milestone.id(), kind, MilestoneItemView.ALL, null, 0, 25).items();
        assertThat(items).singleElement().satisfies(item -> assertThat(item.title()).isEqualTo(title));
        Page shown = browser.page(page);
        assertThat(shown.entry("/items", "/id", items.getFirst().id()).path("title").asString()).isEqualTo(title);
        assertThat(shown.text("/milestone/description")).isEqualTo("Release review evidence");
        String id = items.getFirst().id();
        String details = switch (kind) {
            case SPEC -> "/specs/detail?id=" + id;
            case ISSUE -> "/issues/" + id;
            case TASK -> "/tasks/detail?id=" + id;
            default -> throw new AssertionError("Unexpected milestone item kind");
        };
        Page detail = browser.page(details);
        assertThat(detail.texts("/linkedMilestones", "/id")).contains(milestone.id());
        assertThat(detail.text("/" + kind.token() + "/projectId")).isEqualTo(project.project());

        String listing = switch (kind) {
            case SPEC -> "/specs";
            case ISSUE -> "/issues";
            case TASK -> "/tasks";
            default -> throw new AssertionError("Unexpected milestone item kind");
        };
        milestones.add(project.project(), "6.1.0 pilot", "A second milestone");
        var second = milestones.list(project.project(), true).getLast();
        milestones.changeItemLink(project.project(), second.id(), kind, id, true);
        String filter = "?project=" + project.project() + "&milestone=" + MILESTONE;
        Page list = browser.page(listing + filter);
        assertThat(list.texts("/milestoneOptions", "")).contains(MILESTONE, "6.1.0 pilot");
        assertThat(list.texts("/page/items", "/id")).containsExactly(id);
        assertThat(list.at("/page/matchingCount").asLong()).isEqualTo(1);
        Page records = browser.page("/history" + filter + "&entity=" + kind.token());
        assertThat(records.texts("/page/items", "/entityId")).contains(id);
        assertThat(records.at("/itemMilestones").valueStream().flatMap(JsonNode::valueStream).map(JsonNode::asString))
                .contains(MILESTONE, "6.1.0 pilot");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7755")
    @Test
    void linksOnlyAnItemOfTheSelectedKindAndProjectAndCanUnlinkIt() throws Exception {
        var project = seeds.project();
        var milestone = milestone(project);
        String task = seeds.task(project, TITLE);
        String outsideTask = seeds.task(seeds.project(), "Task from another project");
        String spec = seeds.spec(project, "A specification");
        var browser = Browser.signedIn(mvc);
        String page = "/milestones/workspace?milestoneId=" + milestone.id() + "&project=" + project.project() + "&kind=task";
        String csrf = browser.csrfOf(page);
        var form = Form.of("milestoneId", milestone.id(), "project", project.project(), "kind", "task", "itemId", outsideTask);

        for (String unavailable : new String[] {outsideTask, spec}) {
            form.set("itemId", unavailable);
            Page refused = Page.of(browser.perform(browser.form("/milestones/workspace/relationships", form, csrf))
                    .andExpect(status().isNotFound()));
            assertThat(refused.component()).isEqualTo("milestone-workspace");
            assertThat(refused.refusal()).isNotBlank();
        }

        form.set("itemId", " ");
        browser.perform(browser.form("/milestones/workspace/relationships", form, csrf)).andExpect(status().isBadRequest());
        assertThat(browser.page(page).texts("/items", "/title")).doesNotContain(TITLE);

        form.set("itemId", task);
        for (int attempt = 0; attempt < 2; attempt++) {
            browser.perform(browser.form("/milestones/workspace/relationships", form, csrf))
                    .andExpect(redirectedUrl(page)).andExpect(flash().attribute("flashKey", "milestones.relationshipSaved"));
        }
        assertThat(milestones.items(project.project(), milestone.id(), HistoryEntity.TASK, MilestoneItemView.ALL, null, 0, 25).items())
                .singleElement().satisfies(item -> assertThat(item.id()).isEqualTo(task));
        assertThat(browser.page(page).entry("/items", "/id", task).path("title").asString()).isEqualTo(TITLE);

        form.add("remove", "true");
        browser.perform(browser.form("/milestones/workspace/relationships", form, csrf)).andExpect(redirectedUrl(page));
        assertThat(browser.page(page).texts("/items", "/title")).doesNotContain(TITLE);
        assertThat(browser.page("/tasks/detail?id=" + task).text("/task/title")).isEqualTo(TITLE);
        browser.perform(browser.get("/milestones/workspace").param("milestoneId", milestone.id())
                .param("project", seeds.project().project()))
                .andExpect(status().isNotFound());
        browser.perform(browser.get(page.replace("kind=task", "kind=deliverable"))).andExpect(status().isBadRequest());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7756")
    @Test
    void specAndTaskDetailPanelsLinkAndUnlinkMilestonesAndClosedMilestonesBlockNewWork() throws Exception {
        var project = seeds.project();
        var active = milestone(project);
        String spec = seeds.spec(project, "Spec milestone target");
        String task = seeds.task(project, "Task milestone target");
        var browser = Browser.signedIn(mvc);

        String specPage = "/specs/detail?id=" + spec;
        browser.perform(browser.form("/specs/milestones", Form.of("id", spec, "name", active.name()),
                browser.csrfOf(specPage)))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attribute("flashKey", "milestones.itemLinkSaved"));
        assertThat(browser.page(specPage).texts("/linkedMilestones", "/name")).containsExactly(active.name());

        String taskPage = "/tasks/detail?id=" + task;
        browser.perform(browser.form("/tasks/milestones", Form.of("id", task, "name", active.name()),
                browser.csrfOf(taskPage)))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attribute("flashKey", "milestones.itemLinkSaved"));
        assertThat(browser.page(taskPage).texts("/linkedMilestones", "/name")).containsExactly(active.name());

        String milestonesCsrf = browser.csrfOf("/milestones?project=" + project.project());
        browser.perform(browser.form("/milestones/status",
                Form.of("project", project.project(), "milestoneId", active.id(), "version", "0", "status", "CLOSED", "tab", "ACTIVE"),
                milestonesCsrf))
                .andExpect(status().isConflict());
        // nobody can go past the refusal: the specification and the task have to be done, or leave the milestone
        browser.perform(browser.form("/milestones/status",
                Form.of("project", project.project(), "milestoneId", active.id(), "version", "0", "status", "CLOSED", "force", "true",
                        "tab", "ACTIVE"),
                milestonesCsrf))
                .andExpect(status().isConflict());
        milestones.changeItemLink(project.project(), active.id(), HistoryEntity.SPEC, spec, false);
        jdbc.sql("UPDATE task SET state = 'VERIFIED' WHERE id = :id").param("id", task).update();
        browser.perform(browser.form("/milestones/status",
                Form.of("project", project.project(), "milestoneId", active.id(), "version", "0", "status", "CLOSED", "tab", "ACTIVE"),
                milestonesCsrf))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attribute("flashKey", "milestones.statusSaved"));
        assertThat(audits.findBySubjectOrderById(project.project()))
                .extracting(OwnerAuditEntry::operation).contains(OwnerAction.MILESTONE_CLOSED);
        assertThat(browser.page("/milestones?project=" + project.project() + "&status=CLOSED").texts("/milestones", "/name"))
                .contains(active.name());

        String blocked = seeds.issue(project, "Blocked by closed milestone");
        Page refused = Page.of(browser.perform(browser.form("/issues/" + blocked + "/milestones", Form.of("name", active.name()),
                browser.csrfOf("/issues/" + blocked)))
                .andExpect(status().isConflict()));
        assertThat(refused.component()).isEqualTo("issue");
        assertThat(refused.refusal()).isNotBlank();
        assertThat(refused.texts("/linkedMilestones", "/name")).isEmpty();

        String late = seeds.task(project, "Blocked task");
        Page lateRefused = Page.of(browser.perform(browser.form("/tasks/milestones", Form.of("id", late, "name", active.name()),
                browser.csrfOf("/tasks/detail?id=" + late)))
                .andExpect(status().isConflict()));
        assertThat(lateRefused.component()).isEqualTo("task");
        assertThat(lateRefused.refusal()).isNotBlank();

        // Detaching from a CLOSED milestone remains allowed
        browser.perform(browser.form("/tasks/milestones", Form.of("id", task, "name", active.name(), "remove", "true"),
                browser.csrfOf(taskPage)))
                .andExpect(status().is3xxRedirection());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7757")
    @Test
    void preservesInvalidCreateInputAndPagesThroughLinkedItems() throws Exception {
        var project = seeds.project();
        var milestone = milestone(project);
        var browser = Browser.signedIn(mvc);
        String page = "/milestones/workspace?milestoneId=" + milestone.id() + "&project=" + project.project() + "&kind=issue";
        var form = Form.of("milestoneId", milestone.id(), "project", project.project(), "kind", "issue",
                "operationKey", UUID.randomUUID().toString(), "title", TITLE, "category", "ARC", "severity", "P2",
                "reason", Seeds.REASON);
        Page result = Page.of(browser.perform(browser.form("/milestones/workspace/items", form, browser.csrfOf(page)))
                .andExpect(status().isBadRequest()));
        assertThat(result.refusal()).isNotBlank();
        assertThat(result.fieldErrors()).containsOnlyKeys("symptom");

        for (int i = 1; i <= 26; i++) {
            String id = seeds.issue(project, "Issue " + i);
            milestones.changeItemLink(project.project(), milestone.id(), HistoryEntity.ISSUE, id, true);
        }
        String last = project.issueId(26);
        Page first = browser.page(page);
        assertThat(first.texts("/items", "/id")).hasSize(25).doesNotContain(last);
        assertThat(first.at("/total").asLong()).isEqualTo(26);
        assertThat(first.at("/firstRow").asLong()).isEqualTo(1);
        assertThat(first.at("/lastRow").asLong()).isEqualTo(25);
        Page secondPage = browser.page(Objects.requireNonNull(first.text("/paging/nextHref")));
        assertThat(secondPage.texts("/items", "/id")).containsExactly(last);
        assertThat(secondPage.at("/total").asLong()).isEqualTo(26);
        assertThat(secondPage.at("/firstRow").asLong()).isEqualTo(26);
        assertThat(secondPage.at("/lastRow").asLong()).isEqualTo(26);
        assertThat(secondPage.text("/paging/nextHref")).isNull();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7758")
    @Test
    void keepsAnUnavailableIssueMilestoneFilterVisibleAndShowsTotalsForAnUnfilteredProject() throws Exception {
        var project = seeds.project();
        milestone(project);
        seeds.issue(project, TITLE);
        var browser = Browser.signedIn(mvc);
        String issues = "/issues?project=" + project.project();

        assertThat(browser.page(issues).at("/page/matchingCount").asLong()).isEqualTo(1);
        browser.perform(browser.get(issues).param("milestone", "Unavailable"))
                .andExpect(status().isOk()).andExpect(model().attribute("milestoneListed", false));
        Page unavailable = browser.page(issues + "&milestone=Unavailable");
        assertThat(unavailable.text("/filter/milestone")).isEqualTo("Unavailable");
        assertThat(unavailable.at("/page/matchingCount").asLong()).isZero();
        assertThat(unavailable.texts("/page/items", "/title")).isEmpty();
        browser.perform(browser.get("/issues?project=unavailable-project")).andExpect(status().isNotFound());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7759")
    @Test
    void overviewShowsMilestoneReadinessForTheSelectedProject() throws Exception {
        var project = seeds.project();
        var milestone = milestone(project);
        String issue = seeds.issue(project, TITLE);
        String task = seeds.task(project, "Validate recovery");
        milestones.changeItemLink(project.project(), milestone.id(), HistoryEntity.ISSUE, issue, true);
        milestones.changeItemLink(project.project(), milestone.id(), HistoryEntity.TASK, task, true);
        var summary = milestones.readiness(project.project(), false);
        assertThat(summary).singleElement().satisfies(row -> {
            assertThat(row.openIssues()).isEqualTo(1);
            assertThat(row.openSpecs()).isZero();
            assertThat(row.openTasks()).isEqualTo(1);
        });
        var browser = Browser.signedIn(mvc);
        assertThat(browser.page("/?project=" + project.project()).texts("/milestoneReadiness", "/id"))
                .containsExactly(milestone.id());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7760")
    @Test
    void milestoneHistoryIncludesRelatedRecordsAndExcludesUnlinkedOrOutOfProjectRecords() throws Exception {
        var project = seeds.project();
        var external = seeds.project();
        var milestone = milestone(project);
        var otherMilestone = milestone(external);
        String linked = seeds.issue(project, TITLE);
        String unlinked = seeds.issue(project, "An unlinked issue");
        String outside = seeds.issue(external, "An outside issue");
        milestones.changeItemLink(project.project(), milestone.id(), HistoryEntity.ISSUE, linked, true);
        milestones.changeItemLink(external.project(), otherMilestone.id(), HistoryEntity.ISSUE, outside, true);
        for (String id : new String[] {linked, unlinked, outside}) {
            seeds.observe(id, "Case for " + id, "https://example.org/evidence");
        }
        var browser = Browser.signedIn(mvc);
        String path = "/history?project=" + project.project() + "&entity=issue_case&milestone=" + MILESTONE;
        Page shown = browser.page(path);
        assertThat(shown.texts("/page/items", "/entityId")).singleElement().asString().startsWith(linked + "|");
        assertThat(shown.at("/page/matchingCount").asLong()).isEqualTo(1);
        String row = shown.at("/page/items/0/id").asString();
        assertThat(shown.text("/itemHrefs/" + row)).isEqualTo("/issues/" + linked);
        assertThat(shown.texts("/itemMilestones/" + row, "")).containsExactly(MILESTONE);
        assertThat(shown.flag("/defaultPeriod")).isTrue();
        Page oneRecord = browser.page("/history?entity=issue&entityId=" + linked);
        assertThat(oneRecord.flag("/defaultPeriod")).as("the history of one record has no period").isFalse();
        assertThat(oneRecord.texts("/page/items", "/entityId")).contains(linked);
        assertThat(browser.page("/history?project=" + project.project() + "&entity=milestone").texts("/page/items", "/entityId"))
                .contains(milestone.id());
        browser.perform(browser.get("/milestones/options").param("project", project.project())
                .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk()).andExpect(jsonPath("$", contains(MILESTONE)));
        milestones.changeItemLink(project.project(), milestone.id(), HistoryEntity.ISSUE, linked, false);
        Page after = browser.page(path);
        assertThat(after.texts("/page/items", "/entityId")).as("the entry keeps the milestone it was written with")
                .singleElement().asString().startsWith(linked + "|");
        assertThat(after.at("/page/matchingCount").asLong()).isEqualTo(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7761")
    @ParameterizedTest
    @EnumSource(value = HistoryEntity.class, names = {"SPEC", "TASK"})
    void compositeHistoryUsesTheLongestOwnerAcrossProjects(HistoryEntity kind) throws Exception {
        var project = seeds.project();
        var external = seeds.project();
        var milestone = milestone(project);
        var externalMilestone = milestone(external);
        String shorter = project.code() + "-" + kind.token() + "-prefix";
        String longer = shorter + "@extension";
        if (kind == HistoryEntity.SPEC) {
            seeds.spec(project, shorter, "Short id");
            seeds.spec(external, longer, "Long id");
        } else {
            seeds.task(project, shorter, "Short id");
            seeds.task(external, longer, "Long id");
        }
        milestones.changeItemLink(project.project(), milestone.id(), kind, shorter, true);
        milestones.changeItemLink(external.project(), externalMilestone.id(), kind, longer, true);
        var result = deliverables.recordDeliverable(Seeds.AUTHOR, new RecordDeliverableCommand(
                UUID.randomUUID().toString(), kind.token(), longer, "code_change", "evidence-ref", Seeds.REASON,
                "repo/evidence", "Release evidence", null, null, null, false, seeds.archivedAttachment()));
        var historyIds = List.of(result.historyId());

        assertThat(history.milestones(historyIds)).containsEntry(result.historyId(), List.of(MILESTONE));
        var browser = Browser.signedIn(mvc);
        assertThat(browser.page("/history?project=" + project.project() + "&entity=deliverable&milestone=" + MILESTONE)
                .at("/page/matchingCount").asLong()).isZero();

        Page shown = browser.page("/history?project=" + external.project() + "&entity=deliverable&milestone=" + MILESTONE);
        assertThat(shown.at("/page/matchingCount").asLong()).isEqualTo(1);
        // the entry names its record and links to the page of the longer id, not to the one that the shorter id begins
        assertThat(shown.text("/page/items/0/entity")).isEqualTo("deliverable");
        assertThat(shown.text("/page/items/0/entityId")).isEqualTo(kind.token() + ":" + longer + "@code_change:evidence-ref");
        assertThat(shown.text("/page/items/0/ownerKey")).isEqualTo(longer);
        assertThat(shown.text("/itemHrefs/" + shown.at("/page/items/0/id").asString()))
                .startsWith("/" + kind.token() + "s/detail?id=").endsWith("extension");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7762")
    @Test
    void workspaceHandlesSlashAndLongSyntheticIdsAndRecoversInvalidStatus() throws Exception {
        var project = seeds.project();
        String name = "release/1.0/" + "x".repeat(82);
        String syntheticId = "ms:" + project.project() + ":" + name;
        assertThat(syntheticId.length()).isGreaterThan(100);
        jdbc.sql("INSERT INTO milestone (id, project_id, name, description, status, sort_order) "
                + "SELECT :id, :project, :name, NULL, 'ACTIVE', COALESCE(MAX(sort_order), 0) + 1 FROM milestone WHERE project_id = "
                        + ":project")
                .param("id", syntheticId).param("project", project.project()).param("name", name).update();

        var browser = Browser.signedIn(mvc);
        Page workspace = Page.of(browser.perform(browser.get("/milestones/workspace")
                .param("milestoneId", syntheticId).param("project", project.project()).param("kind", "issue"))
                .andExpect(status().isOk()));
        assertThat(workspace.text("/milestone/name")).isEqualTo(name);

        String csrf = browser.csrfOf("/milestones/workspace?milestoneId=" + syntheticId + "&project=" + project.project() + "&kind=issue");
        var createForm = Form.of("milestoneId", syntheticId, "project", project.project(), "kind", "issue",
                "operationKey", UUID.randomUUID().toString(), "title", "Created inside long slash milestone",
                "category", "ARC", "severity", "P2", "symptom", "sym", "rootCause", "cause", "reason", Seeds.REASON);
        browser.perform(browser.form("/milestones/workspace/items", createForm, csrf))
                .andExpect(status().is3xxRedirection());
        assertThat(milestones.items(project.project(), syntheticId, HistoryEntity.ISSUE, MilestoneItemView.ALL, null, 0, 25).items())
                .hasSize(1);

        // an invalid status on the workspace answers 400 with the page, never 500
        Page recovered = Page.of(browser.perform(browser.form("/milestones/workspace/status",
                Form.of("milestoneId", syntheticId, "project", project.project(), "kind", "issue", "status", "NOT_A_STATUS"), csrf))
                .andExpect(status().isBadRequest()));
        assertThat(recovered.refusal()).isNotBlank();
        assertThat(recovered.text("/milestone/name")).isEqualTo(name);

        // Workspace close is refused for a milestone with open work, forced or not; without that work it succeeds, then restore
        browser.perform(browser.form("/milestones/workspace/status",
                Form.of("milestoneId", syntheticId, "version", "0", "project", project.project(), "kind", "issue",
                        "status", "CLOSED"), csrf))
                .andExpect(status().isConflict());
        browser.perform(browser.form("/milestones/workspace/status",
                Form.of("milestoneId", syntheticId, "version", "0", "project", project.project(), "kind", "issue",
                        "status", "CLOSED",
                        "force", "true"), csrf))
                .andExpect(status().isConflict());
        milestones.items(project.project(), syntheticId, HistoryEntity.ISSUE, MilestoneItemView.ALL, null, 0, 25).items()
                .forEach(item -> milestones.changeItemLink(project.project(), syntheticId, HistoryEntity.ISSUE, item.id(), false));
        browser.perform(browser.form("/milestones/workspace/status",
                Form.of("milestoneId", syntheticId, "version", "0", "project", project.project(), "kind", "issue",
                        "status", "CLOSED"), csrf))
                .andExpect(status().is3xxRedirection());
        assertThat(browser.page("/milestones?project=" + project.project()).texts("/milestones", "/name")).doesNotContain(name);
        assertThat(browser.page("/milestones?project=" + project.project() + "&status=ALL").texts("/milestones", "/name"))
                .contains(name);
        browser.perform(browser.form("/milestones/workspace/status",
                Form.of("milestoneId", syntheticId, "version", "1", "project", project.project(), "kind", "issue",
                        "status", "ACTIVE"), csrf))
                .andExpect(status().is3xxRedirection());
        assertThat(browser.page("/milestones?project=" + project.project()).texts("/milestones", "/name")).contains(name);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7763")
    @Test
    void bulkMilestoneLifecycleGuardsOverviewCapAndTamperedTabRecovery() throws Exception {
        var project = seeds.project();
        for (int i = 1; i <= 8; i++) {
            milestones.add(project.project(), "v1.0." + i, null);
        }
        var all = milestones.list(project.project(), true);
        // Make v1.0.1 and v1.0.2 BLOCKED with open issues so Overview puts them ahead of v1.0.8 down to v1.0.3
        String blocked1 = all.stream().filter(m -> "v1.0.1".equals(m.name())).findFirst().orElseThrow().id();
        String blocked2 = all.stream().filter(m -> "v1.0.2".equals(m.name())).findFirst().orElseThrow().id();
        String empty3 = all.stream().filter(m -> "v1.0.3".equals(m.name())).findFirst().orElseThrow().id();
        String empty4 = all.stream().filter(m -> "v1.0.4".equals(m.name())).findFirst().orElseThrow().id();
        milestones.changeItemLink(project.project(), blocked1, HistoryEntity.ISSUE, seeds.issue(project, "Open 1"), true);
        milestones.changeItemLink(project.project(), blocked2, HistoryEntity.ISSUE, seeds.issue(project, "Open 2"), true);

        var browser = Browser.signedIn(mvc);
        // Overview caps at 6 cards, prioritizes BLOCKED first then name DESC, and says how many are not shown
        Page overview = browser.page("/?project=" + project.project());
        assertThat(overview.at("/hiddenMilestoneCount").asInt()).isEqualTo(2);
        assertThat(overview.texts("/milestoneReadiness", "/name"))
                .containsExactly("v1.0.2", "v1.0.1", "v1.0.8", "v1.0.7", "v1.0.6", "v1.0.5");

        // Bulk close with a milestone that has open work -> 409 page, forced or not; tampered tab recovers cleanly (never 500)
        String csrf = browser.csrfOf("/milestones?project=" + project.project());
        var conflictForm = Form.of("project", project.project(), "status", "CLOSED", "tab", "TAMPERED_TAB");
        conflictForm.put("milestoneIds", List.of(empty3, blocked1));
        conflictForm.put("versions", List.of("0", "0"));
        Page conflict = Page.of(browser.perform(browser.form("/milestones/status/bulk", conflictForm, csrf))
                .andExpect(status().isConflict()));
        assertThat(conflict.refusal()).contains("A milestone closes only when all of its items are done");
        conflictForm.set("force", "true");
        browser.perform(browser.form("/milestones/status/bulk", conflictForm, csrf)).andExpect(status().isConflict());
        assertThat(milestones.list(project.project(), true)).allMatch(m -> m.status() == MilestoneStatus.ACTIVE);

        // Bulk close of EMPTY ones with a tampered tab succeeds atomically, normalizes redirect tab to ACTIVE, and records 2 audit entries
        var bulkForm = Form.of("project", project.project(), "status", "CLOSED", "tab", "TAMPERED_TAB");
        bulkForm.put("milestoneIds", List.of(empty3, empty4));
        bulkForm.put("versions", List.of("0", "0"));
        var bulkRedirect = browser.perform(browser.form("/milestones/status/bulk", bulkForm, csrf))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/milestones?project=" + project.project() + "&status=ACTIVE"))
                .andExpect(flash().attribute("flashKey", "milestones.bulkStatusSaved.CLOSED"))
                .andReturn();
        assertThat((Object[]) bulkRedirect.getFlashMap().get("flashArgs")).containsExactly(2);
        assertThat(audits.findBySubjectOrderById(project.project()).stream()
                .filter(e -> e.operation() == OwnerAction.MILESTONE_CLOSED).count()).isEqualTo(2L);

        // Single V32 composite milestone ID containing a comma must not be split by Spring MVC binding
        String commaName = "1.0, hotfix";
        String commaId = "ms:" + project.project() + ":" + commaName;
        jdbc.sql("INSERT INTO milestone (id, project_id, name, description, status, sort_order) "
                + "SELECT :id, :project, :name, NULL, 'ACTIVE', COALESCE(MAX(sort_order), 0) + 1 FROM milestone WHERE project_id = "
                        + ":project")
                .param("id", commaId).param("project", project.project()).param("name", commaName).update();
        var commaBulk = Form.of("project", project.project(), "status", "CLOSED", "tab", "ACTIVE");
        commaBulk.add("milestoneIds", commaId);
        commaBulk.add("versions", "0");
        browser.perform(browser.form("/milestones/status/bulk", commaBulk, csrf))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attribute("flashKey", "milestones.statusSaved"));
        assertThat(browser.page("/milestones?project=" + project.project() + "&status=CLOSED").texts("/milestones", "/name"))
                .contains(commaName);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7764")
    @Test
    @DisplayName("AWM-09: a bulk change of fifty milestones, each with the widest identifier a milestone can have (a migrated composite "
            + "of a 64-character project and a 100-character legacy name of four-byte characters, percent-encoded as a browser sends it), "
            + "fits the default request limit and is applied")
    void awm09_widestBulkSelectionFitsTheRequestLimit() throws Exception {
        String suffix = UUID.randomUUID().toString().replace("-", "");
        String project = ("awm-" + suffix + "-" + suffix).substring(0, 64);
        projects.add(new ProjectCommand(project, "AWM" + suffix.substring(0, 8).toUpperCase(Locale.ROOT),
                "Widest identifiers"), TestOwners.OWNER);
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            String name = Character.toString(0x1F600 + i).repeat(100);
            String id = "msc:" + project + ":" + name;
            jdbc.sql("INSERT INTO milestone (id, project_id, name, description, status, sort_order) "
                    + "SELECT :id, :project, :name, NULL, 'ACTIVE', COALESCE(MAX(sort_order), 0) + 1 FROM milestone WHERE project_id = "
                            + ":project")
                    .param("id", id).param("project", project).param("name", name).update();
            ids.add(id);
        }
        Browser browser = Browser.signedIn(mvc);
        String csrf = browser.csrfOf("/milestones?project=" + project);
        StringBuilder body = new StringBuilder("_csrf=").append(encode(csrf)).append("&project=").append(encode(project))
                .append("&tab=ARCHIVED&status=ARCHIVED");
        ids.forEach(id -> body.append("&milestoneIds=").append(encode(id)).append("&versions=0"));
        byte[] bytes = body.toString().getBytes(StandardCharsets.US_ASCII);

        assertThat(bytes.length).as("the encoded body of the widest selection").isGreaterThan(60_000)
                .isLessThanOrEqualTo(64 * 1024);
        browser.perform(browser.form("/milestones/status/bulk", Form.of(), null).content(bytes))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attribute("flashKey", "milestones.bulkStatusSaved.ARCHIVED"));
        assertThat(milestones.list(project, true)).hasSize(50)
                .allMatch(m -> m.status() == MilestoneStatus.ARCHIVED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10421")
    @Test
    @DisplayName("AWM-16: a bulk change takes more than fifty milestones in one request and changes every one of them")
    void awm16_bulkChangeTakesMoreThanFiftyMilestones() throws Exception {
        var project = seeds.project();
        for (int i = 0; i <= 50; i++) {
            milestones.add(project.project(), "bulk-" + i, null);
        }
        var chosen = milestones.list(project.project(), true);
        Browser browser = Browser.signedIn(mvc);
        var form = Form.of("project", project.project(), "tab", "ARCHIVED", "status", "ARCHIVED");
        chosen.forEach(milestone -> {
            form.add("milestoneIds", milestone.id());
            form.add("versions", "0");
        });

        browser.perform(browser.form("/milestones/status/bulk", form, browser.csrfOf("/milestones?project=" + project.project())))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attribute("flashKey", "milestones.bulkStatusSaved.ARCHIVED"));

        assertThat(milestones.list(project.project(), true)).hasSize(51)
                .allMatch(milestone -> milestone.status() == MilestoneStatus.ARCHIVED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7765")
    @Test
    @DisplayName("AWM-10: the list gives each milestone its own identifier and a status change posted with it changes that milestone "
            + "only, also when the name of that milestone is the identifier of another; a tampered tab of a single change is answered by "
            + "the active tab after the change, never by a refused page")
    void awm10_singleChangeNamesItsMilestoneByIdentifier() throws Exception {
        var project = seeds.project();
        milestones.add(project.project(), "victim", null);
        String victimId = milestones.list(project.project(), true).getFirst().id();
        milestones.add(project.project(), victimId, null);
        String decoyId = milestones.list(project.project(), true).stream().filter(m -> victimId.equals(m.name()))
                .findFirst().orElseThrow().id();
        Browser browser = Browser.signedIn(mvc);
        String posted = browser.page("/milestones?project=" + project.project()).entry("/milestones", "/name", victimId)
                .path("id").asString();
        assertThat(posted).isEqualTo(decoyId);

        browser.perform(browser.form("/milestones/status", Form.of("project", project.project(), "milestoneId", posted,
                "version", "0", "status", "CLOSED", "tab", "TAMPERED_TAB"), browser.csrfOf("/milestones?project="
                + project.project())))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/milestones?project=" + project.project() + "&status=ACTIVE"));
        assertThat(milestones.list(project.project(), true)).extracting(MilestoneService.Milestone::name,
                MilestoneService.Milestone::status).containsExactlyInAnyOrder(
                        tuple("victim", MilestoneStatus.ACTIVE),
                        tuple(victimId, MilestoneStatus.CLOSED));
        browser.page("/milestones?project=" + project.project() + "&status=ACTIVE");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7766")
    @Test
    @DisplayName("AWF-01: the milestone list and the page of a milestone give each milestone its own identifier, also when the name of "
            + "that milestone is the identifier of another; an archive posted with it changes that milestone only")
    void awf01_everyStatusFormNamesItsMilestoneByIdentifier() throws Exception {
        var project = seeds.project();
        String activeVictim = milestoneNamed(project, "victim-active");
        String activeDecoy = milestoneNamed(project, activeVictim);
        String closedVictim = milestoneNamed(project, "victim-closed");
        String closedDecoy = milestoneNamed(project, closedVictim);
        milestones.changeStatuses(project.project(), List.of(seeds.readMilestone(project, closedDecoy)), MilestoneStatus.CLOSED,
                TestOwners.OWNER);
        Browser browser = Browser.signedIn(mvc);

        Page list = browser.page("/milestones?project=" + project.project() + "&status=ALL");
        assertThat(list.texts("/milestones", "/id")).containsExactlyInAnyOrder(activeVictim, activeDecoy, closedVictim, closedDecoy);
        assertThat(list.entry("/milestones", "/name", activeVictim).path("id").asString()).isEqualTo(activeDecoy);
        assertThat(list.entry("/milestones", "/name", closedVictim).path("id").asString()).isEqualTo(closedDecoy);

        for (String decoy : List.of(activeDecoy, closedDecoy)) {
            Page workspace = browser.page("/milestones/workspace?milestoneId=" + encode(decoy) + "&project=" + project.project());
            assertThat(workspace.text("/milestone/id")).isEqualTo(decoy);
            assertThat(workspace.text("/shownParameters/milestoneId")).isEqualTo(decoy);
        }

        browser.perform(browser.form("/milestones/status", Form.of("project", project.project(), "milestoneId", activeDecoy,
                "version", "0", "status", "ARCHIVED", "tab", "ALL"), browser.csrfOf("/milestones?project="
                + project.project())))
                .andExpect(status().is3xxRedirection());
        assertThat(milestones.list(project.project(), true)).extracting(MilestoneService.Milestone::id,
                MilestoneService.Milestone::status).containsExactlyInAnyOrder(
                        tuple(activeVictim, MilestoneStatus.ACTIVE),
                        tuple(activeDecoy, MilestoneStatus.ARCHIVED),
                        tuple(closedVictim, MilestoneStatus.ACTIVE),
                        tuple(closedDecoy, MilestoneStatus.CLOSED));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7767")
    @Test
    @DisplayName("AWF-02: the result of a bulk status change names how many milestones changed and how many had the status already: one "
            + "milestone, several milestones, and a partial result of one changed and one already in the status")
    void awf02_bulkResultsUseTheNumberOfTheirCount() throws Exception {
        var project = seeds.project();
        List<String> ids = new ArrayList<>();
        for (String name : List.of("plural-1", "plural-2", "plural-3")) {
            ids.add(milestoneNamed(project, name));
        }
        Browser browser = Browser.signedIn(mvc);
        String csrf = browser.csrfOf("/milestones?project=" + project.project());

        assertResult(bulkResult(browser, csrf, project, "ARCHIVED", ids.subList(0, 2)), "milestones.bulkStatusSaved.ARCHIVED", 2);
        milestones.changeStatuses(project.project(), List.of(seeds.readMilestone(project, ids.getFirst())), MilestoneStatus.ACTIVE,
                TestOwners.OWNER);
        assertResult(bulkResult(browser, csrf, project, "ACTIVE", ids.subList(0, 2)), "milestones.bulkStatusPartial.ACTIVE", 1, 1);
        assertResult(bulkResult(browser, csrf, project, "CLOSED", ids), "milestones.bulkStatusSaved.CLOSED", 3);
        assertResult(bulkResult(browser, csrf, project, "ARCHIVED", ids.subList(0, 2)), "milestones.bulkStatusSaved.ARCHIVED", 2);
        assertResult(bulkResult(browser, csrf, project, "ARCHIVED", ids), "milestones.bulkStatusPartial.ARCHIVED", 1, 2);
        milestones.changeStatuses(project.project(), List.of(seeds.readMilestone(project, ids.get(0)),
                seeds.readMilestone(project, ids.get(1))), MilestoneStatus.CLOSED, TestOwners.OWNER);
        assertResult(bulkResult(browser, csrf, project, "ARCHIVED", ids), "milestones.bulkStatusPartial.ARCHIVED", 2, 1);
    }

    private static void assertResult(Page result, String key, int... counts) {
        assertThat(result.flash()).isEqualTo(key);
        assertThat(result.at("/flashArgs").valueStream().map(JsonNode::asInt))
                .containsExactlyElementsOf(IntStream.of(counts).boxed().toList());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10061")
    @Test
    @DisplayName("the runs tab of a milestone lists the test runs of that milestone only, and a run leads back to the tab it was opened "
            + "from")
    void theRunsOfAMilestoneAreOnItsPage() throws Exception {
        var project = projectThatUploadsTests();
        String here = milestoneNamed(project, "runs-here");
        milestoneNamed(project, "runs-elsewhere");
        String own = run(project, "runs-here");
        String foreign = run(project, "runs-elsewhere");
        var browser = Browser.signedIn(mvc);
        String tab = "/milestones/workspace?project=" + project.project() + "&milestoneId=" + here + "&kind=test_run&runState=PUBLISHED";

        Page runs = browser.page(tab);
        assertThat(runs.texts("/runs", "/id")).containsExactly(own).doesNotContain(foreign);
        assertThat(runs.at("/total").asLong()).isEqualTo(1);
        Page none = browser.page(tab.replace("PUBLISHED", "FAILED_IMPORT"));
        assertThat(none.texts("/runs", "/id")).isEmpty();
        assertThat(none.texts("/shown/runState", "")).containsExactly("FAILED_IMPORT");

        // the link to the run carries the address of the tab, and the page of the run leads back to it
        String from = Objects.requireNonNull(runs.text("/shownHref"));
        Page run = Page.of(browser.perform(browser.get("/tests/runs/" + own).param("from", from)).andExpect(status().isOk()));
        assertThat(run.text("/backHref")).isEqualTo(from);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10368")
    @Test
    @DisplayName("the runs of a milestone show its code coverage, whether the minimum of the project is met and how it differs from the "
            + "milestone before; the page of the run has the numbers and the commit, and a milestone without numbers never reads as met")
    void theRunsShowTheCodeCoverage() throws Exception {
        var project = projectThatUploadsTests();
        String before = milestoneNamed(project, "covered-1");
        String now = milestoneNamed(project, "covered-2");
        String none = milestoneNamed(project, "covered-3");
        String commit = "c".repeat(40);
        String earlier = run(project, "covered-1");
        String run = run(project, "covered-2");
        jdbc.inTransaction(() -> {
            coverages.insert(earlier, new CodeCoverage(commit, new CodeCoverage.Part(100, 70), new CodeCoverage.Part(0, 0)));
            coverages.insert(run, new CodeCoverage(commit, new CodeCoverage.Part(1000, 799), new CodeCoverage.Part(4, 1)));
        });
        var browser = Browser.signedIn(mvc);
        String tab = "/milestones/workspace?project=" + project.project() + "&kind=test_run&milestoneId=";

        Page shown = browser.page(tab + now);
        assertThat(shown.at("/coverage/latest/coverage/lines/covered").asLong()).isEqualTo(799);
        assertThat(shown.at("/coverage/latest/coverage/lines/total").asLong()).isEqualTo(1000);
        assertThat(shown.at("/coverage/latest/coverage/lines/percent").asDouble()).isEqualTo(79.9);
        assertThat(shown.at("/coverage/latest/coverage/branches/percent").asDouble()).isEqualTo(25.0);
        assertThat(shown.at("/coverage/lineChange").asDouble()).isEqualTo(9.9);
        assertThat(shown.text("/coverage/standing")).isEqualTo("NO_MINIMUM");
        assertThat(shown.text("/coverage/lineMinimum")).isNull();
        Page first = browser.page(tab + before);
        assertThat(first.at("/coverage/latest/coverage/lines/percent").asDouble()).isEqualTo(70.0);
        assertThat(first.text("/coverage/latest/coverage/branches/percent")).isNull();
        assertThat(first.text("/coverage/previous")).isNull();
        assertThat(browser.page(tab + none).text("/coverage")).isNull();

        attributes.set(project.project(), List.of(new ProjectAttrInput("coverage_line_min", List.of("80"), null)), null, TestOwners.OWNER);
        Page below = browser.page(tab + now);
        assertThat(below.text("/coverage/standing")).isEqualTo("NOT_MET");
        assertThat(below.at("/coverage/lineMinimum").asInt()).isEqualTo(80);
        Page unreported = browser.page(tab + none);
        assertThat(unreported.text("/coverage/standing")).isEqualTo("NOT_REPORTED");
        assertThat(unreported.text("/coverage/latest")).isNull();
        assertThat(browser.page("/tests/runs/" + run).everything()).as("the page of the run has the numbers and the commit")
                .contains(commit, "799", "1000");
    }

    /** A new project that uses test cases and whose author may sync and upload results. */
    private Seeds.Seeded projectThatUploadsTests() {
        var project = seeds.project();
        attributes.set(project.project(), List.of(new ProjectAttrInput("test_cases", List.of("Y"), null)), null,
                TestOwners.OWNER);
        grants.grant(new GrantCommand(Seeds.AUTHOR, project.project(), List.of("test_sync", "test_upload"), null, null),
                TestOwners.OWNER);
        return project;
    }

    private String run(Seeds.Seeded project, String milestone) {
        String testCase = seeds.testCase(project, "UNIT", "Case of " + milestone, milestone);
        return testSync.results(Seeds.AUTHOR, new TestResultsCommand(UUID.randomUUID().toString(), project.project(), null,
                milestone, "run-" + milestone, "linux", List.of(new ResultInput(testCase, "PASS", false, 1, 12L, null, null)),
                Seeds.REASON)).runId();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10062")
    @Test
    @DisplayName("a tab of a milestone shows what is left first, then on request what was closed without verification, everything, or "
            + "what a text finds; a write comes back to the same rows")
    void aTabShowsWhatIsLeftAndKeepsItsConditions() throws Exception {
        var project = seeds.project();
        var milestone = milestone(project);
        String open = seeds.task(project, "Open work");
        String cancelled = seeds.task(project, "Dropped work");
        String verified = seeds.task(project, "Proven work");
        for (String task : List.of(open, cancelled, verified)) {
            milestones.changeItemLink(project.project(), milestone.id(), HistoryEntity.TASK, task, true);
        }
        for (var state : Map.of(cancelled, "CANCELLED", verified, "VERIFIED").entrySet()) {
            jdbc.sql("UPDATE task SET state = :state WHERE id = :id").param("state", state.getValue())
                    .param("id", state.getKey()).update();
        }
        var browser = Browser.signedIn(mvc);
        String tab = "/milestones/workspace?milestoneId=" + milestone.id() + "&project=" + project.project() + "&kind=task";

        Page left = browser.page(tab);
        assertThat(left.at("/milestone/remaining").asLong()).isEqualTo(1);
        assertThat(left.at("/milestone/done").asLong()).isEqualTo(2);
        assertThat(left.at("/milestone/total").asLong()).isEqualTo(3);
        assertThat(left.texts("/items", "/id")).containsExactly(open);
        assertThat(browser.page(tab + "&view=unverified").texts("/items", "/id")).containsExactly(cancelled);
        assertThat(browser.page(tab + "&view=all").texts("/items", "/id")).containsExactlyInAnyOrder(open, cancelled, verified);
        String shown = tab + "&view=all&q=Proven";
        assertThat(browser.page(shown).texts("/items", "/id")).containsExactly(verified);

        String back = Objects.requireNonNull(browser.perform(browser.form("/milestones/workspace/relationships",
                Form.of("milestoneId", milestone.id(), "project", project.project(), "kind", "task", "view", "all", "q", "Proven",
                        "itemId", verified, "remove", "true"), browser.csrfOf(shown)))
                .andExpect(status().is3xxRedirection()).andReturn().getResponse().getRedirectedUrl());
        assertThat(back).contains("kind=task", "view=all", "q=Proven");
        Page after = browser.page(back);
        assertThat(after.texts("/items", "/id")).isEmpty();
        assertThat(after.text("/q")).isEqualTo("Proven");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10489")
    @ParameterizedTest
    @ValueSource(strings = {"/milestones/status", "/milestones/workspace/status"})
    @DisplayName("closing or archiving a milestone with open work is refused with the reason on the list and on its page, also when the "
            + "request asks to force it, and no page tells the browser of a way to force it")
    void openWorkRefusesAClose(String action) throws Exception {
        var project = seeds.project();
        String id = milestoneNamed(project, "not-done");
        linkOpenIssue(project, id);
        var browser = Browser.signedIn(mvc);
        String page = action.startsWith("/milestones/workspace")
                ? "/milestones/workspace?milestoneId=" + id + "&project=" + project.project()
                : "/milestones?project=" + project.project();
        assertThat(browser.page(page).everything()).doesNotContain("\"force\"");
        String csrf = browser.csrfOf(page);

        for (String target : List.of("CLOSED", "ARCHIVED")) {
            var form = Form.of("project", project.project(), "milestoneId", id, "version", "0", "status", target,
                    "force", "true", "tab", "ACTIVE", "kind", "issue");
            assertThat(Page.of(browser.perform(browser.form(action, form, csrf)).andExpect(status().isConflict())).refusal())
                    .contains("A milestone closes only when all of its items are done");
        }
        assertThat(milestones.list(project.project(), true)).extracting(MilestoneService.Milestone::status)
                .containsExactly(MilestoneStatus.ACTIVE);
    }

    private void linkOpenIssue(Seeds.Seeded project, String milestoneId) {
        String issue = seeds.issue(project, "Still open");
        milestones.changeItemLink(project.project(), milestoneId, HistoryEntity.ISSUE, issue, true);
    }

    /** Posts a bulk status change of the milestones and answers the page the browser is sent to, with its result. */
    private Page bulkResult(Browser browser, String csrf, Seeds.Seeded project, String status, List<String> ids)
            throws Exception {
        var form = Form.of("project", project.project(), "status", status, "tab", "ALL");
        ids.forEach(id -> {
            form.add("milestoneIds", id);
            form.add("versions", seeds.milestoneVersion(project, id));
        });
        var sent = browser.perform(browser.form("/milestones/status/bulk", form, csrf))
                .andExpect(status().is3xxRedirection()).andReturn();
        return Page.of(browser.perform(browser.get(Objects.requireNonNull(sent.getResponse().getRedirectedUrl()))
                .flashAttrs(sent.getFlashMap())).andExpect(status().isOk()));
    }

    private String milestoneNamed(Seeds.Seeded project, String name) {
        milestones.add(project.project(), name, null);
        return milestones.list(project.project(), true).stream().filter(m -> name.equals(m.name())).findFirst()
                .orElseThrow().id();
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private MilestoneService.Milestone milestone(Seeds.Seeded project) {
        milestones.add(project.project(), MILESTONE, "Release review evidence");
        return milestones.list(project.project(), true).getFirst();
    }
}
