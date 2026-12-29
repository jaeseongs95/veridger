// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.hamcrest.Matchers.contains;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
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
import org.veridger.admin.support.Browser.Form;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Seeds;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.admin.ProjectService.ProjectCommand;
import org.veridger.application.admin.ProjectService;
import org.veridger.application.write.RecordDeliverableCommand;
import org.veridger.application.write.RecordDeliverableService;
import org.veridger.application.write.TestResultsCommand.ResultInput;
import org.veridger.application.write.TestResultsCommand;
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

@VeridgerKind("INT")
@AdminTest
@RequiredArgsConstructor
class MilestoneWorkspaceTest {
    private static final String MILESTONE = "6.0.0";
    private static final String TITLE = "Milestone workspace evidence";
    private static final Pattern NEXT_LINK = Pattern.compile("<a href=\"([^\"]*+)\" rel=\"next\"");
    private static final Pattern FORM_ACTION = Pattern.compile("action=\"([^\"]*+)\"");
    private static final Pattern ROW_BOX = Pattern.compile("class=\"milestone-select-box\"[^>]*? value=\"([^\"]*)\"");
    private static final Pattern MILESTONE_FIELD = Pattern.compile("name=\"milestoneId\" value=\"([^\"]*)\"");
    private static final Pattern STATUS_FIELD = Pattern.compile("name=\"status\" value=\"([^\"]*)\"");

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
        assertThat(html(browser, page)).contains(items.getFirst().id(), title, "Release review evidence");
        String id = items.getFirst().id();
        String details = switch (kind) {
            case SPEC -> "/specs/detail?id=" + id;
            case ISSUE -> "/issues/" + id;
            case TASK -> "/tasks/detail?id=" + id;
            default -> throw new AssertionError("Unexpected milestone item kind");
        };
        assertThat(html(browser, details)).contains("href=\"/milestones/workspace?milestoneId=" + milestone.id() + "&amp;project=" + project.project());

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
        String listHtml = html(browser, listing + filter);
        assertThat(listHtml).contains("name=\"milestone\"", ">" + MILESTONE + "</", ">6.1.0 pilot</",
                id, "1 shown · 1 matching");
        String historyHtml = html(browser, "/history" + filter + "&entity=" + kind.token());
        assertThat(historyHtml).contains(id, "<span class=\"version-tag\">" + MILESTONE + "</span>",
                "<span class=\"version-tag\">6.1.0 pilot</span>");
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
            String refused = browser.perform(browser.form("/milestones/workspace/relationships", form, csrf))
                    .andExpect(status().isNotFound()).andReturn().getResponse().getContentAsString();
            assertThat(refused).contains("value=\"" + unavailable + "\"");
        }

        form.set("itemId", " ");
        browser.perform(browser.form("/milestones/workspace/relationships", form, csrf)).andExpect(status().isBadRequest());
        assertThat(html(browser, page)).doesNotContain(TITLE);

        form.set("itemId", task);
        for (int attempt = 0; attempt < 2; attempt++) {
            browser.perform(browser.form("/milestones/workspace/relationships", form, csrf))
                    .andExpect(redirectedUrl(page)).andExpect(flash().attribute("flashKey", "milestones.relationshipSaved"));
        }
        assertThat(milestones.items(project.project(), milestone.id(), HistoryEntity.TASK, MilestoneItemView.ALL, null, 0, 25).items())
                .singleElement().satisfies(item -> assertThat(item.id()).isEqualTo(task));
        assertThat(html(browser, page)).contains(task, TITLE);

        form.add("remove", "true");
        browser.perform(browser.form("/milestones/workspace/relationships", form, csrf)).andExpect(redirectedUrl(page));
        assertThat(html(browser, page)).doesNotContain(TITLE);
        assertThat(html(browser, "/tasks/detail?id=" + task)).contains(TITLE);
        browser.perform(browser.get("/milestones/workspace").param("milestoneId", milestone.id()).param("project", seeds.project().project()))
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
        assertThat(html(browser, specPage)).contains("id=\"project-milestones\"", active.name());

        String taskPage = "/tasks/detail?id=" + task;
        browser.perform(browser.form("/tasks/milestones", Form.of("id", task, "name", active.name()),
                browser.csrfOf(taskPage)))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attribute("flashKey", "milestones.itemLinkSaved"));
        assertThat(html(browser, taskPage)).contains("id=\"project-milestones\"", active.name());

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
        assertThat(html(browser, "/milestones?project=" + project.project() + "&status=CLOSED"))
                .contains(active.name());

        String blocked = seeds.issue(project, "Blocked by closed milestone");
        String refused = browser.perform(browser.form("/issues/" + blocked + "/milestones", Form.of("name", active.name()),
                browser.csrfOf("/issues/" + blocked)))
                .andExpect(status().isConflict()).andReturn().getResponse().getContentAsString();
        assertThat(refused).as("the one alert that all pages share tells the refused link")
                .containsOnlyOnce("role=\"alert\" data-refusal").contains("<div class=\"alert-title\">Could not save the form</div>")
                .doesNotContain("role=\"alert\">")
                .containsPattern("<dialog id=\"card-milestones\"[^>]*data-open-on-load=\"true\"");
        assertThat(refused.indexOf("data-refusal")).as("the milestones of the item tell it")
                .isGreaterThan(refused.indexOf("id=\"project-milestones\""));

        // the page of a task keeps its milestones in a dialog, which a refused link opens again with its alert
        String late = seeds.task(project, "Blocked task");
        assertThat(browser.perform(browser.form("/tasks/milestones", Form.of("id", late, "name", active.name()),
                browser.csrfOf("/tasks/detail?id=" + late)))
                .andExpect(status().isConflict()).andReturn().getResponse().getContentAsString())
                .containsPattern("<dialog id=\"card-milestones\"[^>]*data-open-on-load=\"true\"")
                .containsOnlyOnce("role=\"alert\" data-refusal");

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
        String result = browser.perform(browser.form("/milestones/workspace/items", form, browser.csrfOf(page)))
                .andExpect(status().isBadRequest()).andReturn().getResponse().getContentAsString();
        assertThat(result).contains("Could not save the form", "value=\"" + TITLE + "\"");

        for (int i = 1; i <= 26; i++) {
            String id = seeds.issue(project, "Issue " + i);
            milestones.changeItemLink(project.project(), milestone.id(), HistoryEntity.ISSUE, id, true);
        }
        String last = project.issueId(26);
        String first = html(browser, page);
        assertThat(first).contains("1–25 of 26").doesNotContain(last);
        String secondPage = html(browser, NEXT_LINK.matcher(first).results().findFirst().orElseThrow().group(1).replace("&amp;", "&"));
        String secondPageMain = secondPage.substring(secondPage.indexOf("<main"), secondPage.indexOf("</main>"));
        assertThat(secondPageMain).contains(last, "26–26 of 26").doesNotContain("rel=\"next\"", project.issueId(25));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7758")
    @Test
    void keepsAnUnavailableIssueMilestoneFilterVisibleAndShowsTotalsForAnUnfilteredProject() throws Exception {
        var project = seeds.project();
        milestone(project);
        seeds.issue(project, TITLE);
        var browser = Browser.signedIn(mvc);
        String issues = "/issues?project=" + project.project();

        assertThat(html(browser, issues)).contains("1 shown · 1 matching");
        browser.perform(browser.get(issues).param("milestone", "Unavailable"))
                .andExpect(status().isOk()).andExpect(model().attribute("milestoneListed", false));
        assertThat(html(browser, issues + "&milestone=Unavailable")).contains("value=\"Unavailable\"", "0 shown · 0 matching")
                .doesNotContain(TITLE);
        assertThat(html(browser, "/issues?project=unavailable-project"))
                .containsPattern("value=\"unavailable-project\"\\s+selected>unavailable-project</option>");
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
        assertThat(html(browser, "/?project=" + project.project()))
                .contains("Active milestones", milestone.id());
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
        assertThat(html(browser, path)).contains(linked + "|", "1 shown · 1 matching")
                .doesNotContain(unlinked + "|", outside + "|")
                .containsPattern("<a [^>]* href=\"/issues/" + linked + "\"[^>]* title=\"[^\"]* " + linked + "\\|[^>]*>#\\d+</a>")
                .contains("only the last 7 days up to the end date (or now) are shown")
                .containsPattern("<span class=\"hint\">Milestones at the time</span>\\s*<div class=\"version-tags\">\\s*"
                        + "<span class=\"version-tag\">" + Pattern.quote(MILESTONE) + "</span>");
        assertThat(html(browser, "/history?entity=issue&entityId=" + linked)).as("the history of one record has no period")
                .contains(linked).doesNotContain("only the last 7 days");
        assertThat(html(browser, "/history?project=" + project.project() + "&entity=milestone"))
                .containsPattern("<(?:a|span) class=\"code[^\"]*\"[^>]* title=\"[^\"]* " + Pattern.quote(milestone.id()) + "\"[^>]*>#\\d+</(?:a|span)>");
        browser.perform(browser.get("/milestones/options").param("project", project.project())
                .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk()).andExpect(jsonPath("$", contains(MILESTONE)));
        milestones.changeItemLink(project.project(), milestone.id(), HistoryEntity.ISSUE, linked, false);
        assertThat(html(browser, path)).as("the entry keeps the milestone it was written with")
                .contains(linked + "|", "1 shown · 1 matching");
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
        assertThat(html(browser, "/history?project=" + project.project() + "&entity=deliverable&milestone=" + MILESTONE))
                .contains("0 shown · 0 matching");

        String shown = html(browser, "/history?project=" + external.project() + "&entity=deliverable&milestone=" + MILESTONE);
        assertThat(shown).contains("1 shown · 1 matching", longer);
        // the entry names its record and links to the page of the longer id, not to the one that the shorter id begins
        assertThat(shown)
                .containsPattern("<a class=\"code\" href=\"/" + kind.token() + "s/detail\\?id=[^\"]*extension\"[^>]* title=\"[^\"]*"
                        + Pattern.quote(kind.token() + ":" + longer + "@code_change:evidence-ref") + "\"[^>]*>#\\d+</a>")
                .containsPattern("<span class=\"cell-target\">\\s*<span class=\"badge\" title=\"Deliverable\"[^>]*>");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7762")
    @Test
    void workspaceHandlesSlashAndLongSyntheticIdsAndRecoversInvalidStatus() throws Exception {
        var project = seeds.project();
        String name = "release/1.0/" + "x".repeat(82);
        String syntheticId = "ms:" + project.project() + ":" + name;
        assertThat(syntheticId.length()).isGreaterThan(100);
        jdbc.sql("INSERT INTO milestone (id, project_id, name, description, status, sort_order) "
                + "SELECT :id, :project, :name, NULL, 'ACTIVE', COALESCE(MAX(sort_order), 0) + 1 FROM milestone WHERE project_id = :project")
                .param("id", syntheticId).param("project", project.project()).param("name", name).update();

        var browser = Browser.signedIn(mvc);
        String workspaceHtml = browser.perform(browser.get("/milestones/workspace")
                .param("milestoneId", syntheticId).param("project", project.project()).param("kind", "issue"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(workspaceHtml).contains(name);

        String csrf = browser.csrfOf("/milestones/workspace?milestoneId=" + syntheticId + "&project=" + project.project() + "&kind=issue");
        var createForm = Form.of("milestoneId", syntheticId, "project", project.project(), "kind", "issue",
                "operationKey", UUID.randomUUID().toString(), "title", "Created inside long slash milestone",
                "category", "ARC", "severity", "P2", "symptom", "sym", "rootCause", "cause", "reason", Seeds.REASON);
        browser.perform(browser.form("/milestones/workspace/items", createForm, csrf))
                .andExpect(status().is3xxRedirection());
        assertThat(milestones.items(project.project(), syntheticId, HistoryEntity.ISSUE, MilestoneItemView.ALL, null, 0, 25).items()).hasSize(1);

        // Invalid status on workspace recovers with 400 HTML (never 500 TemplateProcessingException)
        String recovered = browser.perform(browser.form("/milestones/workspace/status",
                Form.of("milestoneId", syntheticId, "project", project.project(), "kind", "issue", "status", "NOT_A_STATUS"), csrf))
                .andExpect(status().isBadRequest()).andReturn().getResponse().getContentAsString();
        assertThat(recovered).contains("Could not save the form", name);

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
        assertThat(html(browser, "/milestones?project=" + project.project())).doesNotContain(name);
        assertThat(html(browser, "/milestones?project=" + project.project() + "&status=ALL")).contains(name);
        browser.perform(browser.form("/milestones/workspace/status",
                Form.of("milestoneId", syntheticId, "version", "1", "project", project.project(), "kind", "issue",
                        "status", "ACTIVE"), csrf))
                .andExpect(status().is3xxRedirection());
        assertThat(html(browser, "/milestones?project=" + project.project())).contains(name);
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
        String overviewPage = html(browser, "/?project=" + project.project());
        String overviewHtml = overviewPage.substring(overviewPage.indexOf("version-readiness-grid"));
        assertThat(overviewPage).contains(">2 more</span>");
        assertThat(overviewHtml).contains("v1.0.2", "v1.0.1", "v1.0.8", "v1.0.5")
                .doesNotContain("milestoneId=" + empty3, "milestoneId=" + empty4);
        assertThat(overviewHtml.indexOf("v1.0.2")).isLessThan(overviewHtml.indexOf("v1.0.8"));

        // Milestones page renders confirmation dialog inside <main> and quick-select controls
        String listHtml = html(browser, "/milestones?project=" + project.project());
        assertThat(listHtml).contains("id=\"modal-milestone-lifecycle\"", "data-milestone-select=\"READY_TO_CLOSE\"",
                "data-milestone-select=\"EMPTY\"");
        assertThat(listHtml.indexOf("id=\"modal-milestone-lifecycle\"")).isLessThan(listHtml.indexOf("</main>"));

        // Bulk close with a milestone that has open work -> 409 HTML, forced or not; tampered tab recovers cleanly (never 500)
        String csrf = browser.csrfOf("/milestones?project=" + project.project());
        var conflictForm = Form.of("project", project.project(), "status", "CLOSED", "tab", "TAMPERED_TAB");
        conflictForm.put("milestoneIds", List.of(empty3, blocked1));
        conflictForm.put("versions", List.of("0", "0"));
        String conflictHtml = browser.perform(browser.form("/milestones/status/bulk", conflictForm, csrf))
                .andExpect(status().isConflict())
                .andReturn().getResponse().getContentAsString();
        assertThat(conflictHtml).contains("Could not save the form", "A milestone closes only when all of its items are done");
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
                + "SELECT :id, :project, :name, NULL, 'ACTIVE', COALESCE(MAX(sort_order), 0) + 1 FROM milestone WHERE project_id = :project")
                .param("id", commaId).param("project", project.project()).param("name", commaName).update();
        var commaBulk = Form.of("project", project.project(), "status", "CLOSED", "tab", "ACTIVE");
        commaBulk.add("milestoneIds", commaId);
        commaBulk.add("versions", "0");
        browser.perform(browser.form("/milestones/status/bulk", commaBulk, csrf))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attribute("flashKey", "milestones.statusSaved"));
        assertThat(html(browser, "/milestones?project=" + project.project() + "&status=CLOSED")).contains(commaName);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7764")
    @Test
    @DisplayName("AWM-09: a bulk change of fifty milestones, each with the widest identifier a milestone can have (a migrated composite of a 64-character project and a 100-character legacy name of four-byte characters, percent-encoded as a browser sends it), fits the default request limit and is applied")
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
                    + "SELECT :id, :project, :name, NULL, 'ACTIVE', COALESCE(MAX(sort_order), 0) + 1 FROM milestone WHERE project_id = :project")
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
    @DisplayName("AWM-10: the close button of a row posts the identifier of its own milestone, also when the name of that milestone is the identifier of another; a tampered tab of a single change is answered by the active tab after the change, never by a refused page")
    void awm10_singleChangeNamesItsMilestoneByIdentifier() throws Exception {
        var project = seeds.project();
        milestones.add(project.project(), "victim", null);
        String victimId = milestones.list(project.project(), true).getFirst().id();
        milestones.add(project.project(), victimId, null);
        String decoyId = milestones.list(project.project(), true).stream().filter(m -> victimId.equals(m.name()))
                .findFirst().orElseThrow().id();
        Browser browser = Browser.signedIn(mvc);
        String page = html(browser, "/milestones?project=" + project.project());
        String posted = statusFormsByRow(page, "/milestones/status").get(decoyId).getFirst().substring("CLOSED=".length());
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
        html(browser, "/milestones?project=" + project.project() + "&status=ACTIVE");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7766")
    @Test
    @DisplayName("AWF-01: every status form of the milestone list (close, archive, activate) and of the milestone workspace posts the identifier of its own milestone, also when the name of that milestone is the identifier of another; the archive posted from such a row changes that row only")
    void awf01_everyStatusFormNamesItsMilestoneByIdentifier() throws Exception {
        var project = seeds.project();
        String activeVictim = milestoneNamed(project, "victim-active");
        String activeDecoy = milestoneNamed(project, activeVictim);
        String closedVictim = milestoneNamed(project, "victim-closed");
        String closedDecoy = milestoneNamed(project, closedVictim);
        milestones.changeStatuses(project.project(), List.of(seeds.readMilestone(project, closedDecoy)), MilestoneStatus.CLOSED,
                TestOwners.OWNER);
        Browser browser = Browser.signedIn(mvc);

        var rows = statusFormsByRow(html(browser, "/milestones?project=" + project.project() + "&status=ALL"),
                "/milestones/status");
        assertThat(rows).containsOnlyKeys(activeVictim, activeDecoy, closedVictim, closedDecoy);
        for (String active : List.of(activeVictim, activeDecoy, closedVictim)) {
            assertThat(rows.get(active)).as("the forms of the active row %s", active)
                    .containsExactly("CLOSED=" + active, "ARCHIVED=" + active);
        }
        assertThat(rows.get(closedDecoy)).as("the forms of the closed decoy row")
                .containsExactly("ACTIVE=" + closedDecoy, "ARCHIVED=" + closedDecoy);

        assertThat(statusFormsByRow(html(browser, "/milestones/workspace?milestoneId=" + encode(activeDecoy) + "&project="
                + project.project()), "/milestones/workspace/status").values())
                .containsExactly(List.of("CLOSED=" + activeDecoy, "ARCHIVED=" + activeDecoy));
        assertThat(statusFormsByRow(html(browser, "/milestones/workspace?milestoneId=" + encode(closedDecoy) + "&project="
                + project.project()), "/milestones/workspace/status").values())
                .containsExactly(List.of("ACTIVE=" + closedDecoy, "ARCHIVED=" + closedDecoy));

        String posted = rows.get(activeDecoy).get(1).substring("ARCHIVED=".length());
        browser.perform(browser.form("/milestones/status", Form.of("project", project.project(), "milestoneId", posted,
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
    @DisplayName("AWF-02: the English result of a bulk status change counts its milestones in the right number: one milestone, several milestones, and a partial result of one changed and one already in the status")
    void awf02_bulkResultsUseTheNumberOfTheirCount() throws Exception {
        var project = seeds.project();
        List<String> ids = new ArrayList<>();
        for (String name : List.of("plural-1", "plural-2", "plural-3")) {
            ids.add(milestoneNamed(project, name));
        }
        Browser browser = Browser.signedIn(mvc);
        String csrf = browser.csrfOf("/milestones?project=" + project.project());

        assertThat(bulkResult(browser, csrf, project, "ARCHIVED", ids.subList(0, 2)))
                .contains("Archived 2 milestones.");
        milestones.changeStatuses(project.project(), List.of(seeds.readMilestone(project, ids.getFirst())), MilestoneStatus.ACTIVE,
                TestOwners.OWNER);
        assertThat(bulkResult(browser, csrf, project, "ACTIVE", ids.subList(0, 2)))
                .contains("Activated 1 milestone (1 already active).").doesNotContain("1 milestones");
        assertThat(bulkResult(browser, csrf, project, "CLOSED", ids))
                .contains("Closed 3 milestones.");
        assertThat(bulkResult(browser, csrf, project, "ARCHIVED", ids.subList(0, 2)))
                .contains("Archived 2 milestones.");
        assertThat(bulkResult(browser, csrf, project, "ARCHIVED", ids))
                .contains("Archived 1 milestone (2 already archived).");
        milestones.changeStatuses(project.project(), List.of(seeds.readMilestone(project, ids.get(0)),
                seeds.readMilestone(project, ids.get(1))), MilestoneStatus.CLOSED, TestOwners.OWNER);
        assertThat(bulkResult(browser, csrf, project, "ARCHIVED", ids))
                .contains("Archived 2 milestones (1 already archived).");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10061")
    @Test
    @DisplayName("the runs tab of a milestone lists the test runs of that milestone only, and a run leads back to the tab it was opened from")
    void theRunsOfAMilestoneAreOnItsPage() throws Exception {
        var project = projectThatUploadsTests();
        String here = milestoneNamed(project, "runs-here");
        milestoneNamed(project, "runs-elsewhere");
        String own = run(project, "runs-here");
        String foreign = run(project, "runs-elsewhere");
        var browser = Browser.signedIn(mvc);
        String tab = "/milestones/workspace?project=" + project.project() + "&milestoneId=" + here + "&kind=test_run&runState=PUBLISHED";

        String runs = html(browser, tab);
        assertThat(runs).contains(own, "1–1 of 1").doesNotContain(foreign);
        assertThat(html(browser, tab.replace("PUBLISHED", "FAILED_IMPORT"))).contains("Nothing matches.").doesNotContain(own);

        Matcher link = Pattern.compile("href=\"(/tests/runs/[^\"?]*+)\\?from=([^\"]*+)\"").matcher(runs);
        assertThat(link.find()).as("the link to the run").isTrue();
        String from = URLDecoder.decode(link.group(2), StandardCharsets.UTF_8);
        String back = browser.perform(browser.get(link.group(1)).param("from", from)).andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertThat(back).containsPattern("href=\"/milestones/workspace\\?[^\"]*" + Pattern.quote(here) + "[^\"]*runState=PUBLISHED");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10368")
    @Test
    @DisplayName("the runs of a milestone show its code coverage, whether the minimum of the project is met and how it differs from the milestone before; the page of the run has the numbers and the commit, and a milestone without numbers never reads as met")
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

        assertThat(html(browser, tab + now)).contains("Lines 79.9% (799 of 1,000)", "Branches 25.0% (1 of 4)", "lines +9.9 points")
                .doesNotContain("Below the minimum", "Lines at least");
        assertThat(html(browser, tab + before)).contains("Lines 70.0% (70 of 100)").doesNotContain("Branches 0", "Against ");
        assertThat(html(browser, tab + none)).doesNotContain("milestone-coverage");

        attributes.set(project.project(), List.of(new ProjectAttrInput("coverage_line_min", List.of("80"), null)), null, TestOwners.OWNER);
        assertThat(html(browser, tab + now)).contains("Below the minimum", "Lines at least 80%");
        assertThat(html(browser, tab + none)).contains("Not reported", "No run has reported a coverage.").doesNotContain("Minimum met");
        assertThat(html(browser, "/tests/runs/" + run)).contains("Lines 79.9% (799 of 1,000)", commit);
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
    @DisplayName("a tab of a milestone shows what is left first, then on request what was closed without verification, everything, or what a text finds; a write comes back to the same rows")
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

        assertThat(html(browser, tab)).contains("1 left before it can be closed", "2 of 3 issues, tasks and specs done", ">" + open + "<")
                .doesNotContain(">" + cancelled + "<", ">" + verified + "<");
        assertThat(html(browser, tab + "&view=unverified")).contains(">" + cancelled + "<")
                .doesNotContain(">" + open + "<", ">" + verified + "<");
        assertThat(html(browser, tab + "&view=all")).contains(">" + open + "<", ">" + cancelled + "<", ">" + verified + "<");
        String shown = tab + "&view=all&q=Proven";
        assertThat(html(browser, shown)).contains(">" + verified + "<").doesNotContain(">" + open + "<", ">" + cancelled + "<");

        String back = Objects.requireNonNull(browser.perform(browser.form("/milestones/workspace/relationships",
                Form.of("milestoneId", milestone.id(), "project", project.project(), "kind", "task", "view", "all", "q", "Proven",
                        "itemId", verified, "remove", "true"), browser.csrfOf(shown)))
                .andExpect(status().is3xxRedirection()).andReturn().getResponse().getRedirectedUrl());
        assertThat(back).contains("kind=task", "view=all", "q=Proven");
        assertThat(html(browser, back)).contains("Nothing matches.");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10487")
    @Test
    @DisplayName("the milestone list and the overview show the work left open in earlier milestones of any status, the oldest first and marked in words, with the counts linking to what is open, and show nothing when no earlier milestone has open work")
    void workLeftInEarlierMilestonesIsShownOldestFirst() throws Exception {
        var project = seeds.project();
        String oldest = milestoneNamed(project, "left-oldest");
        String older = milestoneNamed(project, "left-older");
        String newest = milestoneNamed(project, "left-newest");
        String first = linkedIssue(project, oldest, "Open in the oldest");
        String second = linkedIssue(project, oldest, "Open in the oldest too");
        String task = seeds.task(project, "Open task");
        milestones.changeItemLink(project.project(), older, HistoryEntity.TASK, task, true);
        String spec = seeds.spec(project, "Open specification");
        milestones.changeItemLink(project.project(), older, HistoryEntity.SPEC, spec, true);
        // the newest milestone is where work is now: nothing is behind in it
        String current = linkedIssue(project, newest, "Open in the newest");
        var browser = Browser.signedIn(mvc);

        for (String path : List.of("/milestones?project=" + project.project(),
                "/milestones?project=" + project.project() + "&status=CLOSED", "/?project=" + project.project())) {
            String panel = leftBehind(html(browser, path));
            assertThat(panel.indexOf(">left-oldest<")).as(path).isPositive().isLessThan(panel.indexOf(">left-older<"));
            assertThat(panel).as(path).containsOnlyOnce(">Oldest<").doesNotContain(">left-newest<")
                    .contains(openLink(project, oldest, "issue"), openLink(project, older, "task"),
                            openLink(project, older, "spec"), ">Issues 2</a>", ">Tasks 1</a>", ">Specs 1</a>")
                    .doesNotContain(openLink(project, oldest, "task"), openLink(project, older, "issue"));
            assertThat(panel.indexOf(">Oldest<")).as(path).isLessThan(panel.indexOf(">left-oldest<"));
        }

        // an item reopened after its milestone was archived is left behind as much, and the row names the status
        jdbc.sql("UPDATE milestone SET status = 'ARCHIVED' WHERE project_id = :project AND id = :id")
                .param("project", project.project()).param("id", oldest).update();
        String archivedPanel = leftBehind(html(browser, "/milestones?project=" + project.project()));
        assertThat(archivedPanel).contains(">left-oldest<", ">Archived</span>", ">Issues 2</a>");
        assertThat(archivedPanel.indexOf(">left-oldest<")).isLessThan(archivedPanel.indexOf(">left-older<"));

        jdbc.sql("UPDATE issue SET status = 'VERIFIED' WHERE id IN (:ids)").param("ids", List.of(first, second)).update();
        jdbc.sql("UPDATE task SET state = 'VERIFIED' WHERE id = :id").param("id", task).update();
        jdbc.sql("UPDATE spec SET status = 'CANCELLED' WHERE id = :id").param("id", spec).update();
        assertThat(current).isNotBlank();
        for (String path : List.of("/milestones?project=" + project.project(), "/?project=" + project.project())) {
            assertThat(html(browser, path)).as(path).doesNotContain("id=\"left-behind\"");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10488")
    @Test
    @DisplayName("the page of a milestone warns how many open items of earlier milestones neither it nor a later one holds and leads to them, and the list shows that number beside what is left")
    void aMilestoneSaysWhatWasLeftBehindBeforeIt() throws Exception {
        var project = seeds.project();
        String oldest = milestoneNamed(project, "behind-oldest");
        String middle = milestoneNamed(project, "behind-middle");
        String newest = milestoneNamed(project, "behind-newest");
        linkedIssue(project, oldest, "Left behind");
        linkedIssue(project, oldest, "Left behind too");
        String carried = linkedIssue(project, oldest, "Carried over");
        milestones.changeItemLink(project.project(), newest, HistoryEntity.ISSUE, carried, true);
        linkedIssue(project, middle, "Left behind in the middle");
        var browser = Browser.signedIn(mvc);
        String workspace = "/milestones/workspace?project=" + project.project() + "&milestoneId=";

        assertThat(html(browser, workspace + newest)).contains("id=\"milestone-left-behind\"",
                "neither this milestone nor a later one holds: 3",
                "href=\"/milestones?project=" + project.project() + "&amp;status=ALL#left-behind\"");
        assertThat(html(browser, workspace + oldest)).doesNotContain("milestone-left-behind");
        // the middle one does not hold the three of the oldest; the one carried to the newest is held by a later one
        assertThat(html(browser, workspace + middle)).contains("neither this milestone nor a later one holds: 2");
        assertThat(html(browser, "/milestones?project=" + project.project()))
                .contains(">Left behind 3</span>", ">Left behind 2</span>").doesNotContain(">Left behind 0<");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10489")
    @ParameterizedTest
    @ValueSource(strings = {"/milestones/status", "/milestones/workspace/status"})
    @DisplayName("closing or archiving a milestone with open work is refused with the reason on the list and on its page, also when the request asks to force it, and no page offers to force it")
    void openWorkRefusesAClose(String action) throws Exception {
        var project = seeds.project();
        String id = milestoneNamed(project, "not-done");
        linkedIssue(project, id, "Still open");
        var browser = Browser.signedIn(mvc);
        String page = action.startsWith("/milestones/workspace")
                ? "/milestones/workspace?milestoneId=" + id + "&project=" + project.project()
                : "/milestones?project=" + project.project();
        assertThat(html(browser, page)).doesNotContain("name=\"force\"");
        String csrf = browser.csrfOf(page);

        for (String target : List.of("CLOSED", "ARCHIVED")) {
            var form = Form.of("project", project.project(), "milestoneId", id, "version", "0", "status", target,
                    "force", "true", "tab", "ACTIVE", "kind", "issue");
            assertThat(browser.perform(browser.form(action, form, csrf)).andExpect(status().isConflict()).andReturn()
                    .getResponse().getContentAsString())
                    .contains("Could not save the form", "A milestone closes only when all of its items are done");
        }
        assertThat(milestones.list(project.project(), true)).extracting(MilestoneService.Milestone::status)
                .containsExactly(MilestoneStatus.ACTIVE);
    }

    private String linkedIssue(Seeds.Seeded project, String milestoneId, String title) {
        String issue = seeds.issue(project, title);
        milestones.changeItemLink(project.project(), milestoneId, HistoryEntity.ISSUE, issue, true);
        return issue;
    }

    /** The panel of the work left open in earlier milestones of a page. */
    private static String leftBehind(String page) {
        int start = page.indexOf("id=\"left-behind\"");
        assertThat(start).as("the panel").isPositive();
        return page.substring(start, page.indexOf("</section>", start));
    }

    private static String openLink(Seeds.Seeded project, String milestoneId, String kind) {
        return "href=\"/milestones/workspace?milestoneId=" + milestoneId + "&amp;project=" + project.project() + "&amp;kind="
                + kind + "&amp;view=open\"";
    }

    /** Posts a bulk status change of the milestones and answers the page the browser is sent to, with its result. */
    private String bulkResult(Browser browser, String csrf, Seeds.Seeded project, String status, List<String> ids)
            throws Exception {
        var form = Form.of("project", project.project(), "status", status, "tab", "ALL");
        ids.forEach(id -> {
            form.add("milestoneIds", id);
            form.add("versions", seeds.milestoneVersion(project, id));
        });
        var sent = browser.perform(browser.form("/milestones/status/bulk", form, csrf))
                .andExpect(status().is3xxRedirection()).andReturn();
        return browser.perform(browser.get(Objects.requireNonNull(sent.getResponse().getRedirectedUrl())).flashAttrs(sent.getFlashMap()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    private String milestoneNamed(Seeds.Seeded project, String name) {
        milestones.add(project.project(), name, null);
        return milestones.list(project.project(), true).stream().filter(m -> name.equals(m.name())).findFirst()
                .orElseThrow().id();
    }

    /**
     * The status forms of a page by the milestone of their row ({@code status=milestoneId} in the order of the page): the
     * row of the milestone list starts at its selection box; the workspace page has one milestone, kept under the empty key.
     * The form of the confirmation dialog is not one of them.
     */
    private static Map<String, List<String>> statusFormsByRow(String page, String action) {
        List<Integer> starts = new ArrayList<>();
        List<String> keys = new ArrayList<>();
        Matcher box = ROW_BOX.matcher(page);
        while (box.find()) {
            starts.add(box.start());
            keys.add(box.group(1));
        }
        if (keys.isEmpty()) {
            starts.add(0);
            keys.add("");
        }
        Map<String, List<String>> rows = new LinkedHashMap<>();
        for (int i = 0; i < keys.size(); i++) {
            int end = i + 1 < starts.size() ? starts.get(i + 1) : page.length();
            List<String> forms = new ArrayList<>();
            for (PageForm form : forms(page.substring(starts.get(i), end))) {
                // the form of the confirmation dialog gets its milestones from the script when it is opened
                if (action.equals(form.action()) && !form.body().contains("data-ms-modal-inputs")) {
                    Matcher id = MILESTONE_FIELD.matcher(form.body());
                    Matcher target = STATUS_FIELD.matcher(form.body());
                    assertThat(id.find() && target.find()).as("a status form with its milestone and status").isTrue();
                    forms.add(target.group(1) + "=" + id.group(1));
                }
            }
            rows.put(keys.get(i), forms);
        }
        return rows;
    }

    /**
     * The forms of a part of a page in their order, each as its action and the text between its tag and its end tag: a form is
     * a {@code <form } tag that holds an action, up to the first {@code </form>} after it; a tag without an action or without an
     * end tag is no form. The tag and the end tag are found by their text, so no pattern spans the body of a form.
     */
    private static List<PageForm> forms(String part) {
        List<PageForm> forms = new ArrayList<>();
        int start = part.indexOf("<form ");
        while (start >= 0) {
            int tagEnd = part.indexOf('>', start);
            int close = tagEnd < 0 ? -1 : part.indexOf("</form>", tagEnd);
            int next = start + 1;
            if (close >= 0) {
                Matcher action = FORM_ACTION.matcher(part.substring(start, tagEnd));
                if (action.find()) {
                    forms.add(new PageForm(action.group(1), part.substring(tagEnd + 1, close)));
                    next = close + "</form>".length();
                }
            }
            start = part.indexOf("<form ", next);
        }
        return forms;
    }

    /** A form of a page: its action and the text between its tag and its end tag. */
    private record PageForm(String action, String body) {
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private MilestoneService.Milestone milestone(Seeds.Seeded project) {
        milestones.add(project.project(), MILESTONE, "Release review evidence");
        return milestones.list(project.project(), true).getFirst();
    }

    private static String html(Browser browser, String path) throws Exception {
        return browser.perform(browser.get(path)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }
}
