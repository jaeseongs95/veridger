// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.cookie;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.servlet.http.Cookie;
import java.util.List;
import java.util.TimeZone;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Browser.Form;
import org.veridger.admin.support.Page;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.admin.web.ViewModeService;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * ADM-003, 006, 016, 017, 018, 039, 044: what the server tells the pages of a seeded project. The rows are made through the
 * real services; the pages are read through the real security chain. How the pages draw it is tested with the components
 * (frontend/test).
 */
@VeridgerKind("INT")
@AdminTest
@RequiredArgsConstructor
class PagesTest {

    private final MockMvc mvc;

    private final Seeds seeds;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7814")
    @Test
    @DisplayName("tasks whose free-text ids have the characters / # ? : or 109 characters are listed and opened by those ids, "
            + "and the history is filtered by the long id")
    void reh3Adm01_freeTextIds() throws Exception {
        Seeded project = seeds.project();
        String odd = "AGS#9/x.y:z_1?a=b";
        String longId = "ags:" + "x".repeat(105);
        seeds.task(project, odd, "odd id task");
        seeds.task(project, longId, "long id task");
        Browser browser = Browser.signedIn(mvc);

        Page list = browser.page("/tasks?project=" + project.project());

        assertThat(list.texts("/page/items", "/id")).containsExactlyInAnyOrder(odd, longId);
        for (String[] row : new String[][] {{odd, "odd id task"}, {longId, "long id task"}}) {
            Page detail = Page.of(browser.perform(browser.get("/tasks/detail").param("id", row[0]))
                    .andExpect(status().isOk()));
            assertThat(detail.text("/task/id")).isEqualTo(row[0]);
            assertThat(detail.text("/task/title")).isEqualTo(row[1]);
        }
        Page history = browser.page("/history?project=" + project.project() + "&entityId=" + longId);
        assertThat(history.text("/filter/entityId")).isEqualTo(longId);
        assertThat(history.texts("/page/items", "/entityId")).isNotEmpty().containsOnly(longId);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7815")
    @Test
    @DisplayName("ADM-016: the overview, projects, issues, an issue, specs, a spec, tasks, history, grants and codes are each "
            + "given the seeded rows")
    void adm016_everyPageShowsItsRows() throws Exception {
        Seeded project = seeds.project();
        String issue = seeds.issue(project, "the first issue");
        String spec = seeds.spec(project, "the first spec");
        String task = seeds.task(project, "the first task");
        seeds.dispute(issue, "https://evidence.example/1");
        Browser browser = Browser.signedIn(mvc);

        Page overview = browser.page("/?project=" + project.project());
        assertThat(overview.text("/overview/project")).isEqualTo(project.project());
        assertThat(overview.text("/overview/mcp/state")).isEqualTo("NOT_CONFIGURED");
        assertThat(overview.at("/overview/stats/issues").asInt()).isEqualTo(1);
        assertThat(overview.at("/console/issuesDisputed").asInt()).isEqualTo(1);
        Page projects = browser.page("/projects");
        assertThat(projects.entry("/projects", "/id", project.project()).path("code").asString()).isEqualTo(project.code());
        Page issues = browser.page("/issues?project=" + project.project());
        assertThat(issues.entry("/page/items", "/id", issue).path("title").asString()).isEqualTo("the first issue");
        Page oneIssue = browser.page("/issues/" + issue);
        assertThat(oneIssue.text("/issue/symptom")).isEqualTo("symptom of the first issue");
        assertThat(oneIssue.text("/issue/rootCause")).isEqualTo("cause of the first issue");
        assertThat(oneIssue.texts("/issue/recentChanges", "/op")).contains("CREATE");
        Page specs = browser.page("/specs?project=" + project.project());
        assertThat(specs.entry("/page/items", "/id", spec).path("title").asString()).isEqualTo("the first spec");
        Page oneSpec = browser.page("/specs/detail?id=" + spec);
        assertThat(oneSpec.text("/spec/summary")).isEqualTo("summary of the first spec");
        assertThat(oneSpec.text("/spec/acceptanceCriteria")).isEqualTo("acceptance of the first spec");
        Page tasks = browser.page("/tasks?project=" + project.project());
        assertThat(tasks.entry("/page/items", "/id", task).path("title").asString()).isEqualTo("the first task");
        Page oneTask = browser.page("/tasks/detail?id=" + task);
        assertThat(oneTask.text("/task/purpose")).isEqualTo("purpose of the first task");
        assertThat(oneTask.texts("/recentChanges", "/op")).contains("CREATE");
        Page history = browser.page("/history?project=" + project.project());
        assertThat(history.texts("/page/items", "/entityId")).contains(issue);
        assertThat(history.texts("/page/items", "/op")).contains("CREATE");
        Page grants = browser.page("/grants?q=" + Seeds.AUTHOR);
        assertThat(grants.entry("/rows", "/author", Seeds.AUTHOR).at("/card/projects").valueStream()
                .map(card -> card.path("project").asString())).contains(project.project());
        Page codes = browser.page("/codes");
        assertThat(codes.texts("/groups", "")).contains("ISSUE_CATEGORY");
        assertThat(codes.texts("/codes", "/code")).contains("ARC", "RETIRED");
        browser.perform(browser.get("/api/overview?project=" + project.project()).accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk()).andExpect(jsonPath("$.stats.issues").value(1))
                .andExpect(jsonPath("$.stats.specs").value(1))
                .andExpect(jsonPath("$.mcp.state").value("NOT_CONFIGURED"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7816")
    @Test
    @DisplayName("ADM-017: the history of a project that does not exist is an empty list with status 200")
    void adm017_unknownProjectHistory() throws Exception {
        Browser browser = Browser.signedIn(mvc);

        Page history = browser.page("/history?project=nosuchproject");

        assertThat(history.component()).isEqualTo("history");
        assertThat(history.at("/page/items").isArray()).isTrue();
        assertThat(history.at("/page/items").size()).isZero();
        assertThat(history.flag("/hasFilters")).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10324")
    @Test
    @DisplayName("the history is told the display name of the project and, for each change, its number and the record that it "
            + "changed, in both languages")
    void theHistoryNamesProjectsAndLinksNumbers() throws Exception {
        Seeded project = seeds.project();
        String issue = seeds.issue(project, "changed issue");
        Browser browser = Browser.signedIn(mvc);
        String uri = "/history?entity=issue&entityId=" + issue;

        Page history = browser.page(uri);

        assertThat(history.texts("/page/items", "/entity")).containsOnly("issue");
        assertThat(history.texts("/page/items", "/entityId")).containsOnly(issue);
        String change = history.text("/page/items/0/id");
        assertThat(history.text("/itemProjects/" + change)).isEqualTo(project.project());
        assertThat(history.text("/projectNames/" + project.project())).isEqualTo(project.code());
        assertThat(history.text("/app/locale")).isEqualTo("en");
        Page korean = Page.of(browser.perform(browser.get(uri).header(HttpHeaders.ACCEPT_LANGUAGE, "ko"))
                .andExpect(status().isOk()));
        assertThat(korean.text("/app/locale")).isEqualTo("ko");
        assertThat(korean.text("/projectNames/" + project.project())).isEqualTo(project.code());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7817")
    @Test
    @DisplayName("ADM-018: an issue that does not exist is 404 NOT_FOUND (a page for a browser, a problem for a client)")
    void adm018_unknownIssue() throws Exception {
        Browser browser = Browser.signedIn(mvc);

        browser.perform(browser.get("/issues/NOP-I-0001").accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("NOT_FOUND"));
        Page page = Page.of(browser.perform(browser.get("/issues/NOP-I-0001")).andExpect(status().isNotFound()));
        assertThat(page.component()).isEqualTo("error");
        assertThat(page.text("/code")).isEqualTo("NOT_FOUND");
        assertThat(page.at("/status").asInt()).isEqualTo(404);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7818")
    @Test
    @DisplayName("ADM-003: a list of one page has no previous and no next page and offers the sizes of a page")
    void adm003_pagingControls() throws Exception {
        Seeded project = seeds.project();
        seeds.task(project, "task one");
        Browser browser = Browser.signedIn(mvc);

        Page list = browser.page("/tasks?project=" + project.project());

        assertThat(list.text("/paging/previousHref")).isNull();
        assertThat(list.text("/paging/nextHref")).isNull();
        assertThat(list.at("/paging/number").asInt()).isEqualTo(1);
        assertThat(list.at("/sizes").size()).isGreaterThan(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7819")
    @Test
    @DisplayName("ADM-016/044: tasks with limit 1 give one row, the total and a next page; next and previous move by cursor; a "
            + "row inserted meanwhile does not repeat or skip a row")
    void adm016_adm044_pagingByCursor() throws Exception {
        Seeded project = seeds.project();
        String oldest = seeds.task(project, "task oldest");
        seeds.tick();
        String middle = seeds.task(project, "task middle");
        seeds.tick();
        String newest = seeds.task(project, "task newest");
        Browser browser = Browser.signedIn(mvc);

        Page first = browser.page("/tasks?project=" + project.project() + "&limit=1");
        assertThat(first.texts("/page/items", "/id")).containsExactly(newest);
        assertThat(first.at("/page/matchingCount").asInt()).isEqualTo(3);
        assertThat(first.at("/paging/number").asInt()).isEqualTo(1);
        assertThat(first.text("/paging/previousHref")).isNull();
        String next = href(first, "nextHref");

        seeds.tick();
        String inserted = seeds.task(project, "task inserted");
        Page second = browser.page(next);
        assertThat(second.texts("/page/items", "/id")).containsExactly(middle);
        assertThat(second.at("/paging/number").asInt()).isEqualTo(2);
        Page previous = browser.page(href(second, "previousHref"));
        assertThat(previous.texts("/page/items", "/id")).containsExactly(inserted);

        Page third = browser.page(href(second, "nextHref"));
        assertThat(third.texts("/page/items", "/id")).containsExactly(oldest);
        assertThat(third.at("/paging/number").asInt()).isEqualTo(3);
        assertThat(third.text("/paging/nextHref")).as("no next page after the last").isNull();
        assertThat(browser.page(href(third, "previousHref")).texts("/page/items", "/id")).containsExactly(middle);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7822")
    @Test
    @DisplayName("ADM-006: markup in titles and observations reaches the pages as text: the document that carries the page data "
            + "holds no script of it")
    void adm006_escaping() throws Exception {
        Seeded project = seeds.project();
        String hostile = "<script>alert(\"x\")</script> & 'q'\nline";
        // a title is one line; the observation keeps its line break
        String title = hostile.replace('\n', ' ');
        String issue = seeds.issue(project, title);
        seeds.observe(issue, hostile, "https://x.example/e");
        Browser browser = Browser.signedIn(mvc);

        for (String uri : List.of("/issues?project=" + project.project(), "/issues/" + issue,
                "/history?project=" + project.project())) {
            String document = browser.perform(browser.get(uri)).andExpect(status().isOk()).andReturn().getResponse()
                    .getContentAsString();
            assertThat(document).as(uri).doesNotContain("<script>alert").contains("\\u003cscript>alert");
        }
        assertThat(browser.page("/issues?project=" + project.project()).text("/page/items/0/title")).isEqualTo(title);
        Page detail = browser.page("/issues/" + issue);
        assertThat(detail.text("/issue/title")).isEqualTo(title);
        assertThat(detail.text("/issue/cases/0/observation")).isEqualTo(hostile);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7823")
    @Test
    @DisplayName("ADM-039: instants are given in UTC; the page is the same under another JVM zone and names no zone")
    void adm039_utcInstants() throws Exception {
        Seeded project = seeds.project();
        seeds.issue(project, "utc");
        Browser browser = Browser.signedIn(mvc);

        Page utc = browser.page("/issues?project=" + project.project());
        TimeZone before = TimeZone.getDefault();
        Page seoul;
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("Asia/Seoul"));
            seoul = browser.page("/issues?project=" + project.project());
        } finally {
            TimeZone.setDefault(before);
        }

        assertThat(utc.text("/page/items/0/createdAt")).matches("\\d{4}-\\d{2}-\\d{2}T[\\d:.]+Z");
        assertThat(utc.text("/page/items/0/updatedAt")).matches("\\d{4}-\\d{2}-\\d{2}T[\\d:.]+Z");
        assertThat(withoutToken(seoul)).isEqualTo(withoutToken(utc)).doesNotContain("Asia/Seoul").doesNotContain("KST");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7377")
    @Test
    @DisplayName("a page is made for the kind of device that asks for it, and for the kind the owner chose until the choice is "
            + "given up")
    void thePagesAreMadeForTheDeviceOrTheChoice() throws Exception {
        Browser browser = Browser.signedIn(mvc);
        String iphone = "Mozilla/5.0 (iPhone; CPU iPhone OS 19_0 like Mac OS X) Mobile/15E148";

        Page desktop = browser.page("/projects");
        assertThat(desktop.text("/app/device")).isEqualTo("desktop");
        assertThat(desktop.flag("/app/deviceChosen")).isFalse();
        for (String[] header : new String[][] {{HttpHeaders.USER_AGENT, iphone}, {"Sec-CH-UA-Mobile", "?1"}}) {
            Page phone = Page.of(browser.perform(browser.get("/projects").header(header[0], header[1]))
                    .andExpect(status().isOk()));
            assertThat(phone.text("/app/device")).as(header[0]).isEqualTo("phone");
        }

        browser.perform(browser.form("/ui/view-mode", Form.of("mode", "phone", "returnTo", "/projects"), desktop.csrf()))
                .andExpect(status().is3xxRedirection()).andExpect(redirectedUrl("/projects"))
                .andExpect(cookie().value(ViewModeService.COOKIE_NAME, "phone"));
        Page chosen = Page.of(browser.perform(browser.get("/projects")
                .cookie(new Cookie(ViewModeService.COOKIE_NAME, "phone"))).andExpect(status().isOk()));
        assertThat(chosen.text("/app/device")).isEqualTo("phone");
        assertThat(chosen.flag("/app/deviceChosen")).isTrue();

        browser.perform(browser.form("/ui/view-mode", Form.of("mode", "auto", "returnTo", "/projects"), chosen.csrf()))
                .andExpect(status().is3xxRedirection()).andExpect(cookie().maxAge(ViewModeService.COOKIE_NAME, 0));
    }

    private static String withoutToken(Page page) {
        return page.everything().replace(page.csrf(), "");
    }

    private static String href(Page page, String name) {
        String href = page.text("/paging/" + name);
        assertThat(href).as(name).isNotNull();
        return href;
    }
}
