// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Browser.Form;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.application.write.AdrSaveCommand;
import org.veridger.application.write.AdrSaveCommand.LinkInput;
import org.veridger.application.write.AdrService;
import org.veridger.database.repository.AdrRepository;
import org.veridger.database.repository.HistoryRepository;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.rule.AdrStatus;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.value.AdrId;

/**
 * ADR-29 to ADR-33: the decision records of the console: the menu entry under the specifications, the list (records in force
 * or proposed by default, newest number first, a superseded record muted with a link to its successor, the time each record
 * was registered, the empty states), the detail (safe Markdown with raw HTML escaped, read-only notice, the warning of a superseded
 * record, the chain, the links) and the decision of the owner, the one write of the console.
 */
@VeridgerKind("INT")
@AdminTest
class AdrPagesTest {

    private static final String REASON = "the owner decided this at the console";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private Seeds seeds;

    @Autowired
    private AdrService adrs;

    @Autowired
    private AdrRepository rows;

    @Autowired
    private HistoryRepository history;

    private String adr(Seeded project, String title, @Nullable String status, @Nullable List<String> supersedes,
            String context) {
        return adrs.save(Seeds.AUTHOR, new AdrSaveCommand(UUID.randomUUID().toString(), null, null, project.project(),
                title, context, "the decision", null, null, null, null, status, supersedes, null, null, Seeds.REASON))
                .id();
    }

    private String page(Browser browser, String uri) throws Exception {
        return browser.perform(browser.get(uri)).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7546")
    @Test
    @DisplayName("ADR-29: the menu names the decision records under the specifications; the list shows the records in force or proposed, newest number first, and status=all shows the superseded record muted with a link to its successor named as a sentence")
    void theListShowsTheValidRecordsFirst() throws Exception {
        Seeded project = seeds.project();
        String a = adr(project, "First decision", "ACCEPTED", null, "ctx");
        String b = adr(project, "Second decision", "ACCEPTED", List.of(a), "ctx");
        String c = adr(project, "Open proposal", null, null, "ctx");
        Browser browser = Browser.signedIn(mvc);

        String html = page(browser, "/adrs?project=" + project.project());
        assertThat(html).contains("href=\"/adrs\"").contains("Decisions (ADR)");
        assertThat(html.indexOf(">Records<")).isLessThan(html.indexOf("href=\"/adrs\""));
        assertThat(html.indexOf("href=\"/adrs\"")).isLessThan(html.indexOf("href=\"/history\""));
        assertThat(html).contains("href=\"/adrs/" + c + "\"").contains("href=\"/adrs/" + b + "\"")
                .doesNotContain("href=\"/adrs/" + a + "\"");
        assertThat(html.indexOf("/adrs/" + c)).as("newest number first").isLessThan(html.indexOf("/adrs/" + b));
        assertThat(html).contains("<caption class=\"sr-only\">Decision records (ADR)</caption>")
                .contains("class=\"adrs-table adaptive-table\" role=\"table\"")
                .doesNotContain("class=\"adr-cards\"");
        // each record shows when it was registered, under its own column header
        assertThat(html).containsPattern("<th scope=\"col\" role=\"columnheader\" class=\"[^\"]*\">Registered</th>");
        assertThat(html.split("<span class=\"cell-label\">Registered</span>", -1)).as("one registered time per record")
                .hasSize(3);

        String all = page(browser, "/adrs?project=" + project.project() + "&status=all");
        assertThat(all).contains("href=\"/adrs/" + a + "\"").contains("muted-row")
                .contains("aria-label=\"Superseded by " + b + "\"")
                .contains(">Superseded<");
        String superseded = page(browser, "/adrs?project=" + project.project() + "&status=SUPERSEDED&q=first");
        // B is no row of the result; it is named only as the successor of A
        assertThat(superseded).contains("<a href=\"/adrs/" + a + "\">First decision</a>")
                .contains("<span>" + a + "</span>")
                .doesNotContain("<a href=\"/adrs/" + b + "\">Second decision</a>")
                .contains("class=\"code adr-successor\" href=\"/adrs/" + b + "\"").contains("Reset filters");
        String none = page(browser, "/adrs?project=" + project.project() + "&q=nothing-matches");
        assertThat(none).contains("No items match the current filters.");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7547")
    @Test
    @DisplayName("ADR-30: a project without records says that agents create them with the MCP tool; a page with no project offers the projects")
    void theEmptyStates() throws Exception {
        Seeded project = seeds.project();
        Browser browser = Browser.signedIn(mvc);
        String html = page(browser, "/adrs?project=" + project.project());
        assertThat(html).contains("ledger_adr_save").doesNotContain("class=\"adrs-table\"");
        assertThat(page(browser, "/adrs?project=no-such-project")).contains("Decision records (ADR)");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7548")
    @Test
    @DisplayName("ADR-31: the detail shows the four parts as safe Markdown with raw HTML escaped and line breaks kept, the read-only notice, the warning of a superseded record with a link to its successor, the chain with the record itself marked, the links and the milestones; an unknown record is 404")
    void theDetailIsReadOnlyAndShowsTheChain() throws Exception {
        Seeded project = seeds.project();
        String a = adr(project, "Old", "ACCEPTED", null, "line one\nline <b>two</b>");
        String issue = seeds.issue(project, "Linked issue");
        seeds.milestone(project, "M-ADR");
        adrs.save(Seeds.AUTHOR, new AdrSaveCommand(UUID.randomUUID().toString(), a, 2L, null, null, null, null, null,
                null, null, null, null, null, null, List.of(new LinkInput("issue", issue, null),
                        new LinkInput("milestone", "M-ADR", null)), Seeds.REASON));
        String b = adr(project, "New", "ACCEPTED", List.of(a), "ctx");
        Browser browser = Browser.signedIn(mvc);

        String html = page(browser, "/adrs/" + a);
        assertThat(html).contains("<h2>Context</h2>").contains("<h2>Decision</h2>").contains("<h2>Alternatives</h2>")
                .contains("<h2>Consequences</h2>").contains("class=\"md-prose\"")
                .contains("<p>line one<br />\nline &lt;b&gt;two&lt;/b&gt;</p>")
                .doesNotContain("<b>two</b>");
        assertThat(html).contains("This record is read-only here.");
        assertThat(html).contains("class=\"alert alert-warning adr-superseded\" role=\"note\"")
                .contains("This decision was superseded by " + b + ".")
                .contains("href=\"/adrs/" + b + "\"");
        assertThat(html).contains("<ol class=\"adr-chain\">").contains("aria-current=\"true\"").contains("In force");
        assertThat(html).contains("href=\"/issues/" + issue + "\"").contains(">M-ADR</a>").doesNotContain("MilestoneRef");
        assertThat(html).contains("id=\"status-change\"").contains("This record has no other state to move to.");
        assertThat(html).contains("href=\"/history?project=" + project.project() + "&amp;entity=adr&amp;entityId=" + a);

        String current = page(browser, "/adrs/" + b);
        assertThat(current).doesNotContain("adr-superseded").contains("value=\"DEPRECATED\"")
                .doesNotContain("value=\"SUPERSEDED\"");
        browser.perform(browser.get("/adrs/" + project.code() + "-ADR-0404")).andExpect(status().isNotFound());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7549")
    @Test
    @DisplayName("ADR-32: the owner accepts a proposed record with a reason; the history keeps the owner as the reviewer; a missing reason and a stale version show the page again with the reason and change nothing")
    void theOwnerDecides() throws Exception {
        Seeded project = seeds.project();
        String id = adr(project, "To decide", null, null, "ctx");
        Browser browser = Browser.signedIn(mvc);
        String uri = "/adrs/" + id;
        String html = page(browser, uri);
        assertThat(html).contains("action=\"/adrs/" + id + "/status\"").contains("value=\"ACCEPTED\"")
                .contains("value=\"REJECTED\"").doesNotContain("value=\"DEPRECATED\"");

        String noKey = browser.perform(browser.form(uri + "/status", Form.of("version", "1", "to", "ACCEPTED",
                "reason", REASON), browser.csrfOf(uri))).andExpect(status().isBadRequest()).andReturn().getResponse()
                .getContentAsString();
        assertThat(noKey).contains("id=\"status-change\"").contains("alert-danger")
                .containsPattern("name=\"operationKey\" value=\"[0-9a-f-]{36}\"");
        String noReason = browser.perform(browser.form(uri + "/status", Form.of("version", "1", "to", "ACCEPTED",
                "operationKey", UUID.randomUUID().toString()), browser.csrfOf(uri))).andExpect(status().isBadRequest())
                .andReturn().getResponse().getContentAsString();
        assertThat(noReason).contains("id=\"status-change\"").contains("alert-danger");
        String stale = browser.perform(browser.form(uri + "/status", Form.of("version", "7", "to", "ACCEPTED",
                "reason", REASON, "operationKey", UUID.randomUUID().toString()), browser.csrfOf(uri)))
                .andExpect(status().isConflict()).andReturn().getResponse().getContentAsString();
        assertThat(stale).contains("alert-danger").contains(REASON);
        assertThat(rows.findById(AdrId.of(id)).orElseThrow().status()).isEqualTo(AdrStatus.PROPOSED);

        browser.perform(browser.form(uri + "/status", Form.of("version", "1", "to", "ACCEPTED", "reason", REASON,
                "operationKey", UUID.randomUUID().toString()), browser.csrfOf(uri)))
                .andExpect(status().is3xxRedirection()).andExpect(redirectedUrl(uri));
        assertThat(rows.findById(AdrId.of(id)).orElseThrow().status()).isEqualTo(AdrStatus.ACCEPTED);
        HistoryEntry row = history.findByEntityAndEntityIdOrderById(HistoryEntity.ADR, id).getLast();
        assertThat(row.toState()).isEqualTo("ACCEPTED");
        assertThat(row.authorId().value()).isEqualTo("user:owner");
        assertThat(row.login()).isEqualTo("ledger_reviewer");
        assertThat(page(browser, uri)).contains("The state was changed.");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7550")
    @Test
    @DisplayName("ADR-33: without a sign-in or without the CSRF token the decision is refused and the record stays proposed")
    void onlyTheSignedInOwnerDecides() throws Exception {
        Seeded project = seeds.project();
        String id = adr(project, "Guarded", null, null, "ctx");
        String uri = "/adrs/" + id + "/status";
        Browser anonymous = new Browser(mvc);
        anonymous.perform(anonymous.form(uri, Form.of("version", "1", "to", "ACCEPTED", "reason", REASON),
                anonymous.csrfOf("/login")).accept(MediaType.APPLICATION_JSON)).andExpect(status().isUnauthorized());
        Browser owner = Browser.signedIn(mvc);
        owner.perform(owner.form(uri, Form.of("version", "1", "to", "ACCEPTED", "reason", REASON), null)
                .accept(MediaType.APPLICATION_JSON)).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("CSRF_REJECTED"));
        assertThat(rows.findById(AdrId.of(id)).orElseThrow().status()).isEqualTo(AdrStatus.PROPOSED);
    }
}
