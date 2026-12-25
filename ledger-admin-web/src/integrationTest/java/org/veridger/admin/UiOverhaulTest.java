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
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Browser.Form;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.Seeds.Seeded;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.util.MultiValueMap;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * Verifies the overhauled admin web UI/UX contracts: grouped sidebar shell, static design system assets,
 * overview drilldown links, list filter reset & empty states, history detail deep-links, flash feedback,
 * and HTML form error recovery with input preservation (while preserving JSON ProblemDetail responses).
 */
@VeridgerKind("INT")
@AdminTest
class UiOverhaulTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private Seeds seeds;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7899")
    @Test
    @DisplayName("UI-01: static tokens.css and the module script admin/main.js are served and the console shell renders grouped sidebar, theme toggle, and top-of-page passkey-status")
    void ui01_shellAndStaticAssets() throws Exception {
        Browser browser = Browser.signedIn(mvc);

        for (String style : List.of("/css/tokens.css", "/css/base.css", "/css/layout.css", "/css/components.css",
                "/css/pages.css", "/css/utilities.css")) {
            browser.perform(browser.get(style).accept(MediaType.ALL)).andExpect(status().isOk());
        }
        browser.perform(browser.get("/js/theme-init.js").accept(MediaType.ALL)).andExpect(status().isOk());
        browser.perform(browser.get("/js/admin/main.js").accept(MediaType.ALL)).andExpect(status().isOk());
        browser.perform(browser.get("/js/admin/dom.js").accept(MediaType.ALL)).andExpect(status().isOk());

        String overview = browser.perform(browser.get("/")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(overview).contains("id=\"sidebar\"", "id=\"bottom-nav\"", "id=\"theme-toggle\"",
                        "/js/theme-init.js", "/css/tokens.css", "/css/base.css", "/css/layout.css",
                        "/css/components.css", "/css/pages.css", "/css/utilities.css",
                        "<script type=\"module\" src=\"/js/admin/main.js\"></script>",
                        "<meta name=\"veridger-base\" content=\"/\">")
                .contains(">Work<", ">Quality<", ">Records<", ">Management<", ">System<", "href=\"/rule-sets\"")
                .doesNotContain("href=\"/codes\"");
        // Direct /codes URL remains accessible for 16.1.0 minor compatibility
        browser.perform(browser.get("/codes")).andExpect(status().isOk());
        assertThat(overview.indexOf("id=\"passkey-status\"")).isLessThan(overview.indexOf("<main id=\"main\""));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7900")
    @Test
    @DisplayName("AWM-11: every page declares the icon of the console in its head (the sign-in page, a page of the console and an error page), so a browser asks for that icon and not for the undeclared /favicon.ico; the icon is served to a client that is not signed in, within the content security policy")
    void awm11_theIconIsDeclaredAndServed() throws Exception {
        Browser anonymous = new Browser(mvc);
        String declaration = "<link rel=\"icon\" type=\"image/svg+xml\" href=\"/favicon.svg\">";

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
        String declaration = "<link rel=\"icon\" type=\"image/svg+xml\" href=\"/favicon.svg\">";

        for (String path : List.of("/no-such-page", "/milestones/no-such")) {
            String page = browser.perform(browser.get(path)).andExpect(status().isNotFound())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_HTML))
                    .andReturn().getResponse().getContentAsString();
            assertThat(page).contains(declaration, "id=\"main\"", "id=\"navigation-status\"", ">404<", ">NOT_FOUND<",
                    "This page does not exist.").doesNotContain("No static resource", "\"code\"");
        }
        String korean = browser.perform(browser.get("/no-such-page").header("Accept-Language", "ko"))
                .andExpect(status().isNotFound()).andReturn().getResponse().getContentAsString();
        assertThat(korean).contains(declaration, "없는 페이지입니다.");
        String method = browser.perform(browser.form("/milestones", Form.of(), browser.csrfOf("/")).with(request -> {
            request.setMethod("PUT");
            return request;
        })).andExpect(status().isMethodNotAllowed()).andExpect(header().exists("Allow"))
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_HTML))
                .andReturn().getResponse().getContentAsString();
        assertThat(method).contains(declaration, "id=\"main\"", ">405<", ">HTTP_405<");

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
    @DisplayName("UI-02: overview renders clickable KPI, attention drilldown, and status/severity distribution links")
    void ui02_overviewDrilldownLinks() throws Exception {
        Seeded project = seeds.project();
        seeds.issue(project, "drilldown issue");
        seeds.spec(project, "drilldown spec");
        seeds.task(project, "drilldown task");
        seeds.criterion(project, "R1", "1.0", "C1");
        Browser browser = Browser.signedIn(mvc);

        String html = browser.perform(browser.get("/?project=" + project.project())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(html)
                .contains("href=\"/issues?project=" + project.project() + "\"")
                .contains("href=\"/specs?project=" + project.project() + "\"")
                .contains("href=\"/tasks?project=" + project.project() + "\"")
                .contains("href=\"/criteria?project=" + project.project() + "\"")
                .contains("data-attention-kind=\"OPEN_NO_OWNER\"")
                .contains("href=\"/?project=" + project.project() + "&amp;attentionKind=OPEN_NO_OWNER#attention\"")
                .contains("href=\"/issues?project=" + project.project() + "&amp;status=OPEN\"");

        String filtered = browser.perform(browser.get("/?project=" + project.project() + "&attentionKind=OPEN_NO_OWNER"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(filtered)
                .contains("id=\"attention-filter-open-list\"")
                .contains("href=\"/issues?project=" + project.project() + "&amp;attention=OPEN_NO_OWNER\"");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7904")
    @Test
    @DisplayName("UI-03: list pages distinguish filtered empty state with reset link, and history deep-links issue/spec/task rows")
    void ui03_listFilterResetAndHistoryDeepLinks() throws Exception {
        Seeded project = seeds.project();
        String issueId = seeds.issue(project, "history linked issue");
        String taskId = seeds.task(project, "history linked task");
        seeds.observe(issueId, "a case with its own history row", "https://example.org/evidence");
        Browser browser = Browser.signedIn(mvc);

        String filteredEmpty = browser.perform(browser.get("/issues?project=" + project.project() + "&owner=nobody-here"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(filteredEmpty).contains("No rows.")
                .contains("No items match the current filters.")
                .contains("href=\"/issues?project=" + project.project() + "\"");

        String history = browser.perform(browser.get("/history?project=" + project.project()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(history).contains("href=\"/issues/" + issueId + "\">" + issueId + "</a>")
                .contains("href=\"/tasks/detail?id=" + taskId + "\">" + taskId + "</a>")
                .containsPattern("class=\"code muted\">#[0-9]+</span>")
                .contains("data-changes-json");
        String caseHistory = browser.perform(browser.get("/history").param("project", project.project())
                .param("entity", "issue_case").header("Accept-Language", "ko"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(caseHistory).contains("href=\"/issues/" + issueId + "\">" + issueId)
                .contains(">조회</button>").doesNotContain(">적용</button>");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7905")
    @Test
    @DisplayName("UI-04: HTML form validation error stays on the page with inline error banner and preserved input; JSON keeps ProblemDetail")
    void ui04_htmlFormRecoveryPreservesInputAndJsonKeepsProblemDetail() throws Exception {
        Browser browser = Browser.signedIn(mvc);
        MultiValueMap<String, String> invalidProject = Form.of("id", "keep-this-id", "code", "lowercase", "title", "Preserved Title");

        String html = browser.perform(browser.form("/projects", invalidProject, browser.csrfOf("/projects")))
                .andExpect(status().isBadRequest())
                .andReturn().getResponse().getContentAsString();
        assertThat(html).contains("Could not save the form")
                .contains("value=\"keep-this-id\"")
                .contains("value=\"lowercase\"")
                .contains("value=\"Preserved Title\"");

        browser.perform(browser.form("/projects", invalidProject, browser.csrfOf("/projects"))
                .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.errors[0].path").value("project_code"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7906")
    @Test
    @DisplayName("UI-05: successful project creation sets a flash message for the redirected page")
    void ui05_flashFeedbackOnRedirect() throws Exception {
        Browser browser = Browser.signedIn(mvc);
        MultiValueMap<String, String> valid = Form.of("id", "ui-flash-proj", "code", "UIFLASH", "title", "Flash Project");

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
        String filtered = browser.perform(browser.get("/issues").param("project", project.project())
                .param("milestone", "Review final")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(filtered).contains(issue, "Review final").doesNotContain(unrelated);

        browser.perform(browser.form(detail + "/milestones", Form.of("name", "Review final", "remove", "true"), detailCsrf))
                .andExpect(status().is3xxRedirection());
        String unlinked = browser.perform(browser.get("/issues").param("project", project.project())
                .param("milestone", "Review final")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(unlinked).doesNotContain(issue);
    }
}
