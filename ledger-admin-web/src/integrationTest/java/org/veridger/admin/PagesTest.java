// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.application.write.AdrSaveCommand;
import org.veridger.application.write.AdrService;
import org.veridger.testing.TestOwners;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * ADM-003, 004, 006, 016, 017, 018, 039, 044: what the pages show for a seeded project. The rows are made through the
 * real services; the pages are read through the real security chain.
 */
@VeridgerKind("INT")
@AdminTest
@RequiredArgsConstructor
class PagesTest {

    private final MockMvc mvc;

    private final Seeds seeds;

    private final GrantService grants;

    private final AdrService adrs;

    private String page(Browser browser, String uri) throws Exception {
        return browser.perform(browser.get(uri)).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7814")
    @Test
    @DisplayName("a task whose id has the characters / # ? : and an id of 109 characters (free-text ids) are opened from the task list, and the history filter takes the long id")
    void reh3Adm01_freeTextIds() throws Exception {
        Seeded project = seeds.project();
        String odd = "AGS#9/x.y:z_1?a=b";
        String longId = "ags:" + "x".repeat(105);
        seeds.task(project, odd, "odd id task");
        seeds.task(project, longId, "long id task");
        Browser browser = Browser.signedIn(mvc);

        String list = page(browser, "/tasks?project=" + project.project());

        for (String[] row : new String[][] {{odd, "odd id task"}, {longId, "long id task"}}) {
            Matcher link = Pattern.compile("<a [^>]*href=\"([^\"]+)\"[^>]*>" + Pattern.quote(row[0]) + "</a>").matcher(list);
            assertThat(link.find()).as("the list links the task %s", row[0]).isTrue();
            String id = org.springframework.web.util.UriUtils.decode(Objects.requireNonNull(org.springframework.web.util.UriComponentsBuilder
                    .fromUriString(link.group(1).replace("&amp;", "&")).build().getQueryParams().getFirst("id")),
                    java.nio.charset.StandardCharsets.UTF_8);
            assertThat(id).isEqualTo(row[0]);
            assertThat(link.group(1)).startsWith("/tasks/detail?id=");
            String detail = browser.perform(browser.get("/tasks/detail").param("id", id)).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
            assertThat(detail).contains(row[1]);
        }
        String history = page(browser, "/history?project=" + project.project());
        assertThat(history).containsPattern("name=\"entityId\"[^>]*maxlength=\"300\"");
        assertThat(page(browser, "/history?project=" + project.project() + "&entityId=" + longId)).contains(longId);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7815")
    @Test
    @DisplayName("ADM-016: the overview, projects, issues, an issue, specs, a spec, tasks, history, grants and codes each show the seeded rows")
    void adm016_everyPageShowsItsRows() throws Exception {
        Seeded project = seeds.project();
        String issue = seeds.issue(project, "the first issue");
        String spec = seeds.spec(project, "the first spec");
        String task = seeds.task(project, "the first task");
        seeds.dispute(issue, "https://evidence.example/1");
        Browser browser = Browser.signedIn(mvc);

        assertThat(page(browser, "/?project=" + project.project())).contains("mcp-status", "attention",
                "Work breakdown");
        assertThat(page(browser, "/projects")).contains(project.project(), project.code());
        assertThat(page(browser, "/issues?project=" + project.project())).contains(issue, "the first issue");
        assertThat(page(browser, "/issues/" + issue)).contains("symptom of the first issue",
                "cause of the first issue", "Recent changes");
        assertThat(page(browser, "/specs?project=" + project.project())).contains(spec, "the first spec");
        assertThat(page(browser, "/specs/detail?id=" + spec)).contains("summary of the first spec",
                "acceptance of the first spec");
        assertThat(page(browser, "/tasks?project=" + project.project())).contains(task, "the first task");
        assertThat(page(browser, "/tasks/detail?id=" + task)).contains("purpose of the first task", "Recent changes",
                "Created");
        assertThat(page(browser, "/history?project=" + project.project())).contains(issue, "CREATE");
        assertThat(page(browser, "/grants?q=" + Seeds.AUTHOR)).contains(Seeds.AUTHOR, project.project());
        assertThat(page(browser, "/codes")).contains("ISSUE_CATEGORY", "ARC", "RETIRED");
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

        assertThat(page(browser, "/history?project=nosuchproject")).contains("No rows.");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9763")
    @Test
    @DisplayName("the target column of the history links each change to the record it changed, by the id of that record "
            + "(an issue, a spec, a task, an ADR), and shows the number of the change apart from it")
    void historyTargetsNameTheirRecords() throws Exception {
        Seeded project = seeds.project();
        grants.grant(new GrantCommand(Seeds.AUTHOR, project.project(), List.of("adr_create"), null, null),
                TestOwners.OWNER);
        String issue = seeds.issue(project, "history issue");
        String spec = seeds.spec(project, "history spec");
        String task = seeds.task(project, "history task");
        String adr = adrs.save(Seeds.AUTHOR, new AdrSaveCommand(java.util.UUID.randomUUID().toString(), null, null,
                project.project(), "history adr", "Context", "Decision", null, null, null, null, null, null, null,
                null, Seeds.REASON)).id();
        Browser browser = Browser.signedIn(mvc);

        String html = page(browser, "/history?project=" + project.project());

        for (String id : List.of(issue, spec, task, adr)) {
            assertThat(html).as("the link of the change of %s", id)
                    .containsPattern("<a [^>]* title=\"[^\"]+ " + Pattern.quote(id) + "\"[^>]*>#\\d+</a>")
                    .doesNotContain(">" + id + "<");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10324")
    @Test
    @DisplayName("The history list names a project by its display name, links the number of the change, in a column of its own, to the "
            + "record that changed, and titles the column of the kind as such in both languages")
    void theHistoryNamesProjectsAndLinksNumbers() throws Exception {
        Seeded project = seeds.project();
        String issue = seeds.issue(project, "changed issue");
        Browser browser = Browser.signedIn(mvc);

        String html = page(browser, "/history?entity=issue&entityId=" + issue);

        assertThat(html).containsPattern("(?s)<thead[^>]*>\\s*<tr[^>]*>\\s*<th[^>]*>#</th>\\s*<th[^>]*>Kind</th>")
                .containsPattern("<a [^>]* href=\"/issues/" + Pattern.quote(issue) + "\"[^>]*>#\\d+</a>")
                .containsPattern("<a class=\"link-target\" href=\"/history\\?project=" + project.project() + "\">"
                        + Pattern.quote(project.code()) + "</a>");
        String korean = browser.perform(browser.get("/history?entity=issue&entityId=" + issue)
                .header(HttpHeaders.ACCEPT_LANGUAGE, "ko")).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString();
        assertThat(korean).containsPattern("(?s)<thead[^>]*>\\s*<tr[^>]*>\\s*<th[^>]*>#</th>\\s*<th[^>]*>구분</th>");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7817")
    @Test
    @DisplayName("ADM-018: an issue that does not exist is 404 NOT_FOUND (a page for a browser, a problem for a client)")
    void adm018_unknownIssue() throws Exception {
        Browser browser = Browser.signedIn(mvc);

        browser.perform(browser.get("/issues/NOP-I-0001").accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("NOT_FOUND"));
        String html = browser.perform(browser.get("/issues/NOP-I-0001")).andExpect(status().isNotFound()).andReturn()
                .getResponse().getContentAsString();
        assertThat(html).contains("NOT_FOUND").contains("class=\"skip-link\"");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7818")
    @Test
    @DisplayName("ADM-003: skip link, page info, page-size select, previous and next (disabled on the first and the last page), :focus-visible in the CSS")
    void adm003_pagingControls() throws Exception {
        Seeded project = seeds.project();
        seeds.task(project, "task one");
        Browser browser = Browser.signedIn(mvc);

        String html = page(browser, "/tasks?project=" + project.project());

        assertThat(html).contains("class=\"skip-link\" href=\"#main\"").contains("class=\"page-info\"")
                .contains("<select id=\"limit\" name=\"limit\">");
        assertThat(disabledCount(html)).as("previous and next are disabled on a one-page list").isEqualTo(2);
        assertThat(css()).contains(":focus-visible");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7819")
    @Test
    @DisplayName("ADM-016/044: tasks with limit 1 show one row, the total and a next control; next and previous move by cursor; a row inserted meanwhile does not repeat or skip a row")
    void adm016_adm044_pagingByCursor() throws Exception {
        Seeded project = seeds.project();
        String oldest = seeds.task(project, "task oldest");
        seeds.tick();
        String middle = seeds.task(project, "task middle");
        seeds.tick();
        String newest = seeds.task(project, "task newest");
        Browser browser = Browser.signedIn(mvc);

        String first = page(browser, "/tasks?project=" + project.project() + "&limit=1");
        assertThat(first).contains(newest).doesNotContain(middle).contains("1 shown · 3 matching").contains("Page 1, 1 rows");
        assertThat(disabledCount(first)).isEqualTo(1);
        String next = href(first, "rel=\"next\"");

        seeds.tick();
        String inserted = seeds.task(project, "task inserted");
        String second = page(browser, next);
        assertThat(second).contains(middle).doesNotContain(newest).doesNotContain(inserted).contains("Page 2, 1 rows");
        String previous = href(second, "rel=\"prev\"");
        assertThat(page(browser, previous)).contains(inserted).doesNotContain(middle);

        String third = page(browser, href(second, "rel=\"next\""));
        assertThat(third).contains(oldest).doesNotContain(middle).contains("Page 3, 1 rows");
        assertThat(disabledCount(third)).as("next is disabled on the last page").isEqualTo(1);
        assertThat(page(browser, href(third, "rel=\"prev\""))).contains(middle);
    }

    static Stream<String> evidenceAddresses() {
        return Stream.of("https://x.example/e", "http://x.example/e");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7820")
    @ParameterizedTest
    @MethodSource("evidenceAddresses")
    @DisplayName("ADM-004: an http or https evidence address is a link")
    void adm004_httpAddressesAreLinks(String address) throws Exception {
        Seeded project = seeds.project();
        seeds.dispute(seeds.issue(project, "i"), address);
        Browser browser = Browser.signedIn(mvc);

        assertThat(page(browser, "/history?project=" + project.project()))
                .containsPattern("<a [^>]*href=\"" + Pattern.quote(address) + "\"");
    }

    static Stream<String> otherAddresses() {
        return Stream.of("javascript:alert(1)", "data:text/html,x", "file:///etc/passwd");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7821")
    @ParameterizedTest
    @MethodSource("otherAddresses")
    @DisplayName("ADM-004: any other scheme stays plain, escaped text and never becomes a link")
    void adm004_otherAddressesAreText(String address) throws Exception {
        Seeded project = seeds.project();
        String issue = seeds.issue(project, "i");
        seeds.dispute(issue, address);
        seeds.observe(issue, "seen", address);
        Browser browser = Browser.signedIn(mvc);

        for (String html : List.of(page(browser, "/history?project=" + project.project()),
                page(browser, "/issues/" + issue))) {
            assertThat(html).contains(address).doesNotContain("href=\"" + address);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7822")
    @Test
    @DisplayName("ADM-006: markup in titles, observations and reasons is escaped on every page; no script is made")
    void adm006_escaping() throws Exception {
        Seeded project = seeds.project();
        String hostile = "<script>alert(\"x\")</script> & 'q'\nline";
        // a title is one line; the observation keeps its line break
        String issue = seeds.issue(project, hostile.replace('\n', ' '));
        seeds.observe(issue, hostile, "https://x.example/e");
        Browser browser = Browser.signedIn(mvc);

        for (String html : List.of(page(browser, "/issues?project=" + project.project()), page(browser, "/issues/" + issue),
                page(browser, "/history?project=" + project.project()))) {
            assertThat(html).doesNotContain("<script>alert").contains("&lt;script&gt;alert");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7823")
    @Test
    @DisplayName("ADM-039: instants are <time datetime=...Z> in UTC; the page is the same under another JVM zone and names no zone")
    void adm039_utcInstants() throws Exception {
        Seeded project = seeds.project();
        seeds.issue(project, "utc");
        Browser browser = Browser.signedIn(mvc);

        String utc = page(browser, "/issues?project=" + project.project());
        TimeZone before = TimeZone.getDefault();
        String seoul;
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("Asia/Seoul"));
            seoul = page(browser, "/issues?project=" + project.project());
        } finally {
            TimeZone.setDefault(before);
        }

        Matcher time = Pattern.compile("<time datetime=\"(\\d{4}-\\d{2}-\\d{2}T[\\d:.]+Z)\">(\\d{4}-\\d{2}-\\d{2}T[\\d:.]+Z)</time>")
                .matcher(utc);
        assertThat(time.find()).isTrue();
        assertThat(time.group(1)).isEqualTo(time.group(2));
        assertThat(withoutToken(seoul)).isEqualTo(withoutToken(utc)).doesNotContain("Asia/Seoul").doesNotContain("KST");
    }

    private static String withoutToken(String html) {
        return html.replaceAll("name=\"_csrf\" value=\"[^\"]+\"", "name=\"_csrf\"")
                .replaceAll("name=\"_csrf\" content=\"[^\"]+\"", "name=\"_csrf\"");
    }

    /** How many controls of {@code text} are disabled ({@code aria-disabled="true"}). */
    private static int disabledCount(String text) {
        return text.split(Pattern.quote("aria-disabled=\"true\""), -1).length - 1;
    }

    private static String href(String html, String marker) {
        Matcher matcher = Pattern.compile("<a href=\"([^\"]+)\"[^>]*" + Pattern.quote(marker)).matcher(html);
        assertThat(matcher.find()).as("a link with " + marker).isTrue();
        return matcher.group(1).replace("&amp;", "&");
    }

    private static String css() throws IOException {
        Path dir = Path.of("src", "main", "resources", "static", "css");
        StringBuilder all = new StringBuilder();
        for (String name : List.of("tokens.css", "base.css", "layout.css", "components.css", "pages.css", "utilities.css")) {
            all.append(Files.readString(dir.resolve(name))).append('\n');
        }
        return all.toString();
    }
}
