// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;
import org.veridger.admin.console.Paging;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Browser.Form;
import org.veridger.admin.support.Page;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.write.LinkCommand;
import org.veridger.application.write.LinkService;
import org.veridger.application.write.RecordDeliverableCommand;
import org.veridger.application.write.RecordDeliverableService;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.DefaultProjectRepository;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.testplatform.database.TestSql;

/**
 * What the server gives the console for the Issues taskId filter, dates and sorting, projects, milestone archiving, the
 * overview (preserving /api/overview JSON), deliverables and history. The screens are tested with the pages
 * (frontend/test).
 */
@VeridgerKind("INT")
@AdminTest
@RequiredArgsConstructor
class AdminUiRedesignTest {

    private final MockMvc mvc;

    private final Seeds seeds;

    private final LinkService linkService;

    private final RecordDeliverableService deliverables;

    private final MilestoneService milestones;

    private final TestSql jdbc;

    private final DefaultProjectRepository defaultProject;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7534")
    @Test
    void dateRangesAndSortingUseTheSameCalendarAndContinueAcrossPages() throws Exception {
        Seeded project = seeds.project();
        String late = seeds.issue(project, "Date filter late");
        String early = seeds.issue(project, "Date filter early");
        String nextDay = seeds.issue(project, "Date filter next day");
        setIssueTime(late, "2026-09-01T14:59:59");
        setIssueTime(early, "2026-08-31T15:00:00");
        setIssueTime(nextDay, "2026-09-01T15:00:00");
        Browser browser = Browser.signedIn(mvc);

        var first = browser.perform(browser.get("/issues").param("project", project.project())
                .param("dateField", "updated").param("dateFrom", "2026-09-01").param("dateTo", "2026-09-01")
                .param("dateZone", "Asia/Seoul").param("sort", "updated").param("direction", "asc").param("limit", "1"))
                .andExpect(status().isOk()).andReturn();
        Page firstPage = Page.ofDocument(first.getResponse().getContentAsString());
        assertThat(firstPage.texts("/page/items", "/id")).containsExactly(early);
        assertThat(firstPage.text("/updatedSort/ariaSort")).isEqualTo("ascending");
        Paging paging = pagingOf(first);
        assertThat(paging.nextHref()).contains("dateField=updated", "dateFrom=2026-09-01", "dateTo=2026-09-01",
                "sort=updated", "direction=asc", "dateZone=Asia/Seoul");
        var second = browser.perform(browser.get(Objects.requireNonNull(paging.nextHref()))).andExpect(status().isOk()).andReturn();
        assertThat(Page.ofDocument(second.getResponse().getContentAsString()).texts("/page/items", "/id")).containsExactly(late);
        assertThat(pagingOf(second).nextHref()).isNull();

        var history = browser.perform(browser.get("/history").param("project", project.project())
                .param("dateFrom", "2026-09-01").param("dateTo", "2026-09-01").param("dateZone", "Asia/Seoul")
                .param("sort", "created").param("direction", "asc").param("limit", "1"))
                .andExpect(status().isOk()).andReturn();
        assertThat(Page.ofDocument(history.getResponse().getContentAsString()).texts("/page/items", "/entityId"))
                .containsExactly(early);
        Paging historyPaging = pagingOf(history);
        assertThat(browser.page(Objects.requireNonNull(historyPaging.nextHref())).texts("/page/items", "/entityId"))
                .containsExactly(late);
    }

    private void setIssueTime(String id, String timestamp) {
        LocalDateTime time = LocalDateTime.parse(timestamp);
        jdbc.sql("UPDATE issue SET updated_at = :time WHERE id = :id").param("time", time).param("id", id).update();
        jdbc.sql("UPDATE history SET occurred_at = :time WHERE entity = 'ISSUE' AND entity_id = :id")
                .param("time", time).param("id", id).update();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7536")
    @Test
    void aProjectCanBeRenamedWithoutChangingItsIdentifierOrGrants() throws Exception {
        Seeded project = seeds.project();
        String originalId = seeds.issue(project, "Before rename");
        Browser browser = Browser.signedIn(mvc);
        String version = jdbc.sql("SELECT version FROM project WHERE id = :id").param("id", project.project())
                .query(Long.class).single().toString();
        String csrf = browser.csrfOf("/projects");
        browser.perform(browser.form("/projects/rename",
                Form.of("id", project.project(), "displayName", "새 프로젝트명", "version", version), csrf))
                .andExpect(redirectedUrl("/projects"));
        browser.perform(browser.form("/projects/rename",
                Form.of("id", project.project(), "displayName", "Stale edit", "version", version), csrf))
                .andExpect(status().isConflict());

        assertThat(browser.page("/projects").entry("/projects", "/id", project.project()).path("displayName").asString())
                .isEqualTo("새 프로젝트명");
        Page grants = Page.of(browser.perform(browser.get("/grants").param("q", Seeds.AUTHOR)).andExpect(status().isOk()));
        assertThat(grants.entry("/filterProjects", "/id", project.project()).path("displayName").asString())
                .isEqualTo("새 프로젝트명");
        String taskId = seeds.task(project, "Task after rename");
        String specId = seeds.spec(project, "Specification after rename");
        List<String> details = List.of("/issues/" + originalId, "/tasks/detail?id=" + taskId,
                "/specs/detail?id=" + specId);
        for (String detail : details) {
            assertThat(browser.page(detail).text("/app/projects/" + project.project())).isEqualTo("새 프로젝트명");
        }
        Page issues = browser.page("/issues?project=" + project.project());
        assertThat(issues.entry("/choice/projects", "/id", project.project()).path("displayName").asString())
                .isEqualTo("새 프로젝트명");
        assertThat(browser.page("/?project=" + project.project()).text("/projectNames/" + project.project()))
                .isEqualTo("새 프로젝트명");
        assertThat(originalId).isEqualTo(project.issueId(1));
        assertThat(seeds.issue(project, "After rename")).isEqualTo(project.issueId(2));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7537")
    @Test
    void projectEditSavesBothFieldsAndRejectsStalePayloads() throws Exception {
        Seeded project = seeds.project();
        Browser browser = Browser.signedIn(mvc);
        String version = jdbc.sql("SELECT version FROM project WHERE id = :id").param("id", project.project())
                .query(Long.class).single().toString();
        String csrf = browser.csrfOf("/projects");
        var edit = Form.of("id", project.project(), "displayName", "Updated name", "title", "Updated description",
                "version", version);
        browser.perform(browser.form("/projects/edit", edit, csrf)).andExpect(redirectedUrl("/projects"));
        var stale = Form.of("id", project.project(), "displayName", "Uncommitted form name",
                "title", "Uncommitted form description", "version", version);
        Page conflict = Page.of(browser.perform(browser.form("/projects/edit", stale, csrf)).andExpect(status().isConflict()));
        assertThat(conflict.component()).isEqualTo("projects");
        assertThat(conflict.refusal()).isNotBlank();
        var kept = browser.page("/projects").entry("/projects", "/id", project.project());
        assertThat(kept.path("displayName").asString()).isEqualTo("Updated name");
        assertThat(kept.path("title").asString()).isEqualTo("Updated description");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7538")
    @Test
    void milestoneArchiveKeepsItemsAndHistoryAndOnlyHidesTheMilestoneOfTheSelectedProject() throws Exception {
        Seeded project = seeds.project();
        Seeded other = seeds.project();
        String milestone = "Recovery plan #2";
        String issue = seeds.issue(project, "Work of the archived milestone");
        seeds.milestone(project, milestone);
        seeds.milestone(project, "Current plan");
        seeds.milestone(other, milestone);
        Browser browser = Browser.signedIn(mvc);
        String csrf = browser.csrfOf("/milestones?project=" + project.project());
        String milestoneId = jdbc.sql("SELECT id FROM milestone WHERE project_id = :p AND name = :n")
                .param("p", project.project()).param("n", milestone).query(String.class).single();
        milestones.changeItemLink(project.project(), milestoneId, HistoryEntity.ISSUE, issue, true);
        var archive = Form.of("project", project.project(), "milestoneId", milestoneId, "version", "0", "status",
                "ARCHIVED", "tab", "ACTIVE");
        browser.perform(browser.form("/milestones/status", archive, csrf))
                .andExpect(status().isConflict());
        // asking to force it changes nothing about an open item
        var forced = Form.of("project", project.project(), "milestoneId", milestoneId, "version", "0", "status", "ARCHIVED",
                "force", "true", "tab", "ACTIVE");
        browser.perform(browser.form("/milestones/status", forced, csrf))
                .andExpect(status().isConflict());
        assertThat(milestones.list(project.project(), false)).extracting(MilestoneService.Milestone::name)
                .contains(milestone);
        jdbc.sql("UPDATE issue SET status = 'VERIFIED' WHERE id = :id").param("id", issue).update();
        browser.perform(browser.form("/milestones/status", archive, csrf))
                .andExpect(redirectedUrl("/milestones?project=" + project.project() + "&status=ACTIVE"));
        // asked for again on the page as it is now: it has the state already
        archive.set("version", "1");
        browser.perform(browser.form("/milestones/status", archive, csrf))
                .andExpect(status().is3xxRedirection());
        Page archived = browser.page("/milestones?project=" + project.project() + "&status=ARCHIVED");
        assertThat(archived.entry("/milestones", "/name", milestone).path("status").asString()).isEqualTo("ARCHIVED");
        assertThat(milestones.list(project.project(), false)).extracting(MilestoneService.Milestone::name)
                .containsExactly("Current plan");
        assertThat(milestones.list(other.project(), false)).extracting(MilestoneService.Milestone::name)
                .containsExactly(milestone);
        assertThat(browser.page("/issues/" + issue).texts("/issue/milestones", "/name")).contains(milestone);
        assertThat(browser.page("/history?project=" + project.project() + "&entityId=" + issue).texts("/page/items", "/entityId"))
                .contains(issue);
        var restore = Form.of("project", project.project(), "milestoneId", milestoneId, "version", "1", "status", "ACTIVE",
                "tab", "ARCHIVED");
        browser.perform(browser.form("/milestones/status", restore, csrf))
                .andExpect(redirectedUrl("/milestones?project=" + project.project() + "&status=ARCHIVED"));
        assertThat(milestones.list(project.project(), false)).extracting(MilestoneService.Milestone::name)
                .containsExactlyInAnyOrder(milestone, "Current plan");
        var missing = Form.of("project", project.project(), "milestoneId", "missing", "status", "ARCHIVED",
                "tab", "ACTIVE");
        browser.perform(browser.form("/milestones/status", missing, csrf)).andExpect(status().isNotFound());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7539")
    @Test
    void pagedListsShowMatchingTotalsEvenWhenNoRowsMatch() throws Exception {
        Seeded project = seeds.project();
        seeds.issue(project, "Issue");
        seeds.task(project, "Task");
        seeds.spec(project, "Specification");
        Browser browser = Browser.signedIn(mvc);
        for (String route : List.of("/issues", "/tasks", "/specs")) {
            assertThat(browser.page(route + "?project=" + project.project()).at("/page/matchingCount").asLong()).isEqualTo(1);
        }
        Page none = browser.page("/issues?project=" + project.project() + "&status=RESOLVED");
        assertThat(none.at("/page/matchingCount").asLong()).isZero();
        assertThat(none.texts("/page/items", "/id")).isEmpty();
        assertThat(browser.page("/history?project=" + project.project() + "&entity=issue").at("/page/matchingCount").asLong())
                .isEqualTo(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7540")
    @Test
    @DisplayName("UI-430-01: /issues filters by taskId, keeps the filter value and gets the address that resets it")
    void v430_01_issuesFilterByTaskId() throws Exception {
        Seeded project = seeds.project();
        String issueOne = seeds.issue(project, "Issue linked to task A");
        String issueTwo = seeds.issue(project, "Issue linked to task B");
        String taskA = seeds.task(project, "Task A");
        String taskB = seeds.task(project, "Task B");
        linkService.link(Seeds.AUTHOR, new LinkCommand(UUID.randomUUID().toString(), "issue_task", issueOne, taskA,
                Seeds.REASON, false));
        linkService.link(Seeds.AUTHOR, new LinkCommand(UUID.randomUUID().toString(), "issue_task", issueTwo, taskB,
                Seeds.REASON, false));
        Browser browser = Browser.signedIn(mvc);

        Page filtered = browser.page("/issues?project=" + project.project() + "&taskId=" + taskA);

        assertThat(filtered.text("/filter/taskId")).isEqualTo(taskA);
        assertThat(filtered.texts("/page/items", "/id")).containsExactly(issueOne).doesNotContain(issueTwo);
        assertThat(filtered.texts("/page/items", "/title")).containsExactly("Issue linked to task A");
        assertThat(filtered.flag("/hasFilters")).isTrue();
        assertThat(filtered.text("/resetHref")).isEqualTo("/issues?project=" + project.project());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7542")
    @Test
    @DisplayName("UI-430-03: the overview gets the totals and attention rows of the console while /api/overview JSON stays as it is")
    void v430_03_overviewCockpitAndUnchangedApi() throws Exception {
        Seeded emptyProj = seeds.project();
        Browser browser = Browser.signedIn(mvc);

        Page empty = browser.page("/?project=" + emptyProj.project());
        assertThat(empty.at("/console/totalItems").asLong()).isZero();
        assertThat(empty.texts("/console/attentionItems", "/id")).isEmpty();

        Seeded project = seeds.project();
        String issueId = seeds.issue(project, "Cockpit attention issue title");
        seeds.spec(project, "Cockpit spec");
        seeds.task(project, "Cockpit task");

        Page cockpit = browser.page("/?project=" + project.project());
        assertThat(cockpit.at("/console/totalItems").asLong()).isEqualTo(3);
        assertThat(cockpit.at("/console/needsVerification").asLong()).isZero();
        assertThat(cockpit.at("/console/hygieneAnomalies/count").asLong()).isPositive();
        assertThat(cockpit.at("/console/activeWork").asLong()).isEqualTo(1);
        assertThat(cockpit.at("/console/blockedDisputed").asLong()).isZero();
        assertThat(cockpit.entry("/console/attentionItems", "/id", issueId).path("title").asString())
                .isEqualTo("Cockpit attention issue title");
        assertThat(cockpit.text("/overview/mcp/state")).isNotBlank();

        // /api/overview JSON contract remains completely unchanged
        browser.perform(browser.get("/api/overview?project=" + project.project()).accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.stats.issues").value(1))
                .andExpect(jsonPath("$.stats.specs").value(1))
                .andExpect(jsonPath("$.stats.tasks").value(1))
                .andExpect(jsonPath("$.attention[0].id").value(issueId))
                .andExpect(jsonPath("$.attention[0].title").doesNotExist());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7544")
    @Test
    @DisplayName("UI-430-05: the page of an issue gets every field of its deliverable, /history gets the changes of its rows, and the documents have no inline style")
    void v430_05_deliverablesCardsAndHistoryJsonModal() throws Exception {
        Seeded project = seeds.project();
        String issueId = seeds.issue(project, "Issue with long deliverable");
        String longSha = "5ebe8183e407ec0fa1f3ff2ea89ff001aa2f7b07";
        deliverables.recordDeliverable(Seeds.AUTHOR, new RecordDeliverableCommand(
                UUID.randomUUID().toString(), "issue", issueId, "code_change", longSha, Seeds.REASON,
                "jaeseongs95/veridger@feature/v4.3.0-admin-ui-ux",
                "Signed integration commit with full review summary text that must not wrap into vertical columns.",
                "https://ci.example/runs/42", "passed", "2026-11-26T00:00:00Z", false, seeds.archivedAttachment()));
        Browser browser = Browser.signedIn(mvc);

        String issueHtml = browser.perform(browser.get("/issues/" + issueId))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(issueHtml).doesNotContain("<style", " style=");
        var deliverable = Page.ofDocument(issueHtml).at("/issue/deliverables/0");
        assertThat(deliverable.path("deliverableRef").asString()).isEqualTo(longSha);
        assertThat(deliverable.path("checkResult").asString()).isEqualTo("passed");
        assertThat(deliverable.path("checkRef").asString()).isEqualTo("https://ci.example/runs/42");

        String historyHtml = browser.perform(browser.get("/history?project=" + project.project()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(historyHtml).doesNotContain("<style", " style=");
        Page history = Page.ofDocument(historyHtml);
        assertThat(history.text("/projectNames/" + project.project())).isNotBlank();
        assertThat(history.at("/page/items").valueStream().map(row -> history.text("/itemProjects/" + row.path("id").asString())))
                .containsOnly(project.project());
        assertThat(history.at("/page/items").valueStream().anyMatch(row -> !row.path("changes").isNull())).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7545")
    @Test
    @DisplayName("Default project toggle on /projects applies to Overview and /api/overview/attention serves localized inline drilldown rows")
    void defaultProjectAndOverviewInlineAttentionApi() throws Exception {
        Seeded primary = seeds.project();
        Seeded secondary = seeds.project();
        String issueId = seeds.issue(primary, "Primary attention issue");
        Browser browser = Browser.signedIn(mvc);

        long version = jdbc.sql("SELECT version FROM project WHERE id = :id").param("id", primary.project())
                .query(Long.class).single();
        String csrf = browser.csrfOf("/projects");
        browser.perform(browser.form("/projects/default",
                Form.of("id", primary.project(), "primary", "true", "version", Long.toString(version),
                        "shown", Objects.requireNonNull(browser.page("/projects").text("/defaultShown"))), csrf))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/projects"));

        // Overview defaults to the primary project without needing ?project=
        Page overviewKo = Page.of(browser.perform(browser.get("/").header(HttpHeaders.ACCEPT_LANGUAGE, "ko"))
                .andExpect(status().isOk()));
        assertThat(overviewKo.text("/overview/project")).isEqualTo(primary.project());
        assertThat(overviewKo.text("/defaultProjectId")).isEqualTo(primary.project());
        assertThat(overviewKo.texts("/console/attentionItems", "/id")).contains(issueId);

        // Explicit ALL_PROJECTS sentinel ("*") shows all projects even when a default project is configured
        Page overviewAll = browser.page("/?project=*");
        assertThat(overviewAll.text("/overview/project")).isNull();
        assertThat(overviewAll.text("/allProjectsToken")).isEqualTo("*");

        // Inline attention JSON endpoint returns localized rows for the default project
        browser.perform(browser.get("/api/overview/attention")
                        .param("project", primary.project())
                        .param("kind", "OPEN_NO_OWNER")
                        .header(HttpHeaders.ACCEPT_LANGUAGE, "ko")
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.project").value(primary.project()))
                .andExpect(jsonPath("$.kind").value("OPEN_NO_OWNER"))
                .andExpect(jsonPath("$.items[0].id").value(issueId))
                .andExpect(jsonPath("$.items[0].itemHref").value("/issues/" + issueId))
                .andExpect(jsonPath("$.items[0].entityLabel").value("이슈"))
                .andExpect(jsonPath("$.allHref").value("/issues?project=" + primary.project() + "&attention=OPEN_NO_OWNER"));

        // Unset default project
        long nextVersion = jdbc.sql("SELECT version FROM project WHERE id = :id").param("id", primary.project())
                .query(Long.class).single();
        browser.perform(browser.form("/projects/default",
                Form.of("id", primary.project(), "primary", "false", "version", Long.toString(nextVersion),
                        "shown", Objects.requireNonNull(browser.page("/projects").text("/defaultShown"))),
                browser.csrfOf("/projects")))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/projects"));

        assertThat(browser.page("/projects").texts("/projects", "/id")).contains(secondary.project());
        assertThat(browser.page("/").text("/defaultProjectId")).isNull();
    }

    /** The classes of this context share its database; also a test that failed half way leaves no default project. */
    @AfterEach
    void clearTheDefaultProject() {
        jdbc.inTransaction(() -> defaultProject.setDefaultProjectId(null));
    }

    /** The paging that the page of {@code result} rendered. */
    private static Paging pagingOf(MvcResult result) {
        return (Paging) Objects.requireNonNull(result.getModelAndView()).getModel().get("paging");
    }
}
