// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Browser.Form;
import org.veridger.admin.support.Page;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.Seeds.Seeded;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.util.MultiValueMap;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import tools.jackson.databind.JsonNode;

/**
 * What the server gives the console for its shell, the overview drilldown, the lists, the history links and the flash
 * feedback, its icon and its error page (while preserving JSON ProblemDetail responses). The screens are tested with the
 * pages (frontend/test).
 */
@VeridgerKind("INT")
@AdminTest
@RequiredArgsConstructor
class UiOverhaulTest {

    private final MockMvc mvc;

    private final Seeds seeds;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7899")
    @Test
    @DisplayName("UI-01: a signed-in owner gets pages that are told they belong to the console, and /codes is reachable by its address")
    void ui01_shellAndStaticAssets() throws Exception {
        Browser browser = Browser.signedIn(mvc);

        Page overview = browser.page("/");
        assertThat(overview.flag("/app/console")).isTrue();
        assertThat(overview.flag("/app/signedIn")).isTrue();
        assertThat(browser.page("/codes").component()).isEqualTo("codes");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7900")
    @Test
    @DisplayName("AWM-11: every page declares the icon of the console in its head (the sign-in page, a page of the console and an error page), so a browser asks for that icon and not for the undeclared /favicon.ico; the icon is served to a client that is not signed in, within the content security policy")
    void awm11_theIconIsDeclaredAndServed() throws Exception {
        Browser anonymous = new Browser(mvc);
        String declaration = "<link rel=\"icon\" href=\"/favicon.svg\" type=\"image/svg+xml\">";

        String svg = anonymous.perform(anonymous.get("/favicon.svg").accept(MediaType.ALL)).andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith("image/svg+xml"))
                .andExpect(header().string("Content-Security-Policy", containsString("img-src 'self'")))
                .andReturn().getResponse().getContentAsString();
        assertThat(svg).startsWith("<svg").doesNotContain("<script", "href=\"http");
        assertThat(anonymous.perform(anonymous.get("/login")).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString()).contains(declaration);

        Browser browser = Browser.signedIn(mvc);
        assertThat(browser.perform(browser.get("/")).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString()).contains(declaration);
        assertThat(browser.perform(browser.get("/issues/ZZZ-I-9999").accept(MediaType.TEXT_HTML))
                .andExpect(status().isNotFound()).andReturn().getResponse().getContentAsString()).contains(declaration);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7901")
    @Test
    @DisplayName("AWF-03: a signed-in browser that opens a path that does not exist, or sends a method a page does not take, gets the error page of the console (its head with the icon, the status kept, the code, a sentence of the console in the language of the browser) and not the problem detail; a client that asks for JSON still gets the problem detail with the same status")
    void awf03_standardFailuresOfANavigationRenderTheErrorPage() throws Exception {
        Browser browser = Browser.signedIn(mvc);
        String declaration = "<link rel=\"icon\" href=\"/favicon.svg\" type=\"image/svg+xml\">";

        for (String path : List.of("/no-such-page", "/milestones/no-such")) {
            String page = browser.perform(browser.get(path)).andExpect(status().isNotFound())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_HTML))
                    .andReturn().getResponse().getContentAsString();
            assertThat(page).contains(declaration).doesNotContain("No static resource");
            Page error = Page.ofDocument(page);
            assertThat(error.component()).isEqualTo("error");
            assertThat(error.at("/status").asInt()).isEqualTo(404);
            assertThat(error.text("/code")).isEqualTo("NOT_FOUND");
            assertThat(error.text("/detail")).isEqualTo("This page does not exist. Check the address, or go back to the start.");
        }
        String korean = browser.perform(browser.get("/no-such-page").header("Accept-Language", "ko"))
                .andExpect(status().isNotFound()).andReturn().getResponse().getContentAsString();
        assertThat(korean).contains(declaration);
        assertThat(Page.ofDocument(korean).text("/detail")).startsWith("없는 페이지입니다.");
        String method = browser.perform(browser.form("/milestones", Form.of(), browser.csrfOf("/")).with(request -> {
            request.setMethod("PUT");
            return request;
        })).andExpect(status().isMethodNotAllowed()).andExpect(header().exists("Allow"))
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_HTML))
                .andReturn().getResponse().getContentAsString();
        assertThat(method).contains(declaration);
        assertThat(Page.ofDocument(method).at("/status").asInt()).isEqualTo(405);
        assertThat(Page.ofDocument(method).text("/code")).isEqualTo("HTTP_405");

        browser.perform(browser.get("/no-such-page").accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("NOT_FOUND"))
                .andExpect(jsonPath("$.status").value(404));
        browser.perform(browser.get("/no-such-page").accept(MediaType.ALL))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7902")
    @Test
    @DisplayName("AWF-04: the icon address that a browser asks for by itself (/favicon.ico) answers 204 No Content, signed in or not, so a page without an icon of its own leaves no failed request")
    void awf04_theDefaultIconAddressAnswersNoContent() throws Exception {
        Browser anonymous = new Browser(mvc);
        anonymous.perform(anonymous.get("/favicon.ico").accept(MediaType.ALL)).andExpect(status().isNoContent());
        Browser browser = Browser.signedIn(mvc);
        browser.perform(browser.get("/favicon.ico").accept(MediaType.parseMediaType("image/avif"),
                        MediaType.parseMediaType("image/webp"), MediaType.ALL))
                .andExpect(status().isNoContent());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7903")
    @Test
    @DisplayName("UI-02: the overview gets the counts per state, the attention kinds, and for a chosen kind its rows and the address of the full list")
    void ui02_overviewDrilldownLinks() throws Exception {
        Seeded project = seeds.project();
        String issue = seeds.issue(project, "drilldown issue");
        seeds.spec(project, "drilldown spec");
        seeds.task(project, "drilldown task");
        Browser browser = Browser.signedIn(mvc);

        Page overview = browser.page("/?project=" + project.project());
        assertThat(overview.text("/overview/project")).isEqualTo(project.project());
        assertThat(overview.texts("/console/activeAttentionCounts", "/kind")).contains("OPEN_NO_OWNER");
        assertThat(overview.at("/console/nonZeroIssuesByStatus/OPEN").asInt()).isEqualTo(1);
        assertThat(overview.text("/selectedAttentionAllHref")).isNull();

        Page filtered = browser.page("/?project=" + project.project() + "&attentionKind=OPEN_NO_OWNER");
        assertThat(filtered.text("/selectedAttentionKind")).isEqualTo("OPEN_NO_OWNER");
        assertThat(filtered.texts("/console/attentionItems", "/id")).containsExactly(issue);
        assertThat(filtered.text("/selectedAttentionAllHref"))
                .isEqualTo("/issues?project=" + project.project() + "&attention=OPEN_NO_OWNER");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7904")
    @Test
    @DisplayName("UI-03: a filtered list with no row is told apart and gets the address that resets it, and history gives the pages of the issue and task of its rows")
    void ui03_listFilterResetAndHistoryDeepLinks() throws Exception {
        Seeded project = seeds.project();
        String issueId = seeds.issue(project, "history linked issue");
        String taskId = seeds.task(project, "history linked task");
        seeds.observe(issueId, "a case with its own history row", "https://example.org/evidence");
        Browser browser = Browser.signedIn(mvc);

        Page filteredEmpty = browser.page("/issues?project=" + project.project() + "&owner=nobody-here");
        assertThat(filteredEmpty.texts("/page/items", "/id")).isEmpty();
        assertThat(filteredEmpty.flag("/hasFilters")).isTrue();
        assertThat(filteredEmpty.text("/resetHref")).isEqualTo("/issues?project=" + project.project());

        Page history = browser.page("/history?project=" + project.project());
        assertThat(history.at("/itemHrefs").valueStream().map(JsonNode::asString))
                .contains("/issues/" + issueId, "/tasks/detail?id=" + taskId);
        assertThat(history.at("/page/items").valueStream().anyMatch(row -> !row.path("changes").isNull())).isTrue();
        Page caseHistory = Page.of(browser.perform(browser.get("/history").param("project", project.project())
                .param("entity", "issue_case").header("Accept-Language", "ko"))
                .andExpect(status().isOk()));
        assertThat(caseHistory.at("/itemHrefs").valueStream().map(JsonNode::asString)).containsExactly("/issues/" + issueId);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7906")
    @Test
    @DisplayName("UI-05: successful project creation sets a flash message for the redirected page")
    void ui05_flashFeedbackOnRedirect() throws Exception {
        Browser browser = Browser.signedIn(mvc);
        // a project of its own beside the one of the seeds, which makes the name unique
        Seeded seed = seeds.project();
        MultiValueMap<String, String> valid = Form.of("id", seed.project() + "-flash", "code", seed.code() + "_FLASH",
                "title", "Flash Project");

        browser.perform(browser.form("/projects", valid, browser.csrfOf("/projects")))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attribute("flashKey", "flash.projectAdded"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7907")
    @Test
    void milestoneFormsKeepIssueLinksAcrossRenames() throws Exception {
        Seeded project = seeds.project();
        String issue = seeds.issue(project, "Issue linked to the review milestone");
        String unrelated = seeds.issue(project, "Issue without a milestone");
        Browser browser = Browser.signedIn(mvc);
        String milestones = "/milestones";
        String milestonesCsrf = browser.csrfOf(milestones + "?project=" + project.project());
        var create = Form.of("project", project.project(), "name", "Review draft", "description", "First review");
        browser.perform(browser.form(milestones, create, milestonesCsrf)).andExpect(status().is3xxRedirection())
                .andExpect(flash().attribute("flashKey", "milestones.saved"));
        browser.perform(browser.form(milestones, create, milestonesCsrf)).andExpect(status().isConflict());

        String detail = "/issues/" + issue;
        String detailCsrf = browser.csrfOf(detail);
        browser.perform(browser.form(detail + "/milestones", Form.of("name", "Review draft"), detailCsrf))
                .andExpect(status().is3xxRedirection()).andExpect(flash().attribute("flashKey", "milestones.itemLinkSaved"));

        var edit = Form.of("project", project.project(), "milestoneId", seeds.milestoneId(project, "Review draft"),
                "version", "0", "name", "Review final",
                "description", "Ready for decision");
        browser.perform(browser.form(milestones + "/edit", edit, milestonesCsrf)).andExpect(status().is3xxRedirection());
        String reviewed = "/issues?project=" + project.project() + "&milestone=Review final";
        Page filtered = browser.page(reviewed);
        assertThat(filtered.texts("/page/items", "/id")).containsExactly(issue).doesNotContain(unrelated);
        assertThat(filtered.entry("/page/items", "/id", issue).path("milestones").valueStream().map(JsonNode::asString))
                .containsExactly("Review final");

        browser.perform(browser.form(detail + "/milestones", Form.of("name", "Review final", "remove", "true"), detailCsrf))
                .andExpect(status().is3xxRedirection());
        assertThat(browser.page(reviewed).texts("/page/items", "/id")).doesNotContain(issue);
    }
}
