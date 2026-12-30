// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Browser.Form;
import org.veridger.admin.support.Page;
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
 * ADR-29 to ADR-33: what the server tells the pages of the decision records: the list (records in force or proposed by
 * default, newest number first, the successor of a superseded record, the time each record was registered, the empty
 * states), the detail (the texts, the chain, the links) and the decision of the owner, the one write of the console. How the
 * pages draw it is tested with the components (frontend/test).
 */
@VeridgerKind("INT")
@AdminTest
@RequiredArgsConstructor
class AdrPagesTest {

    private static final String REASON = "the owner decided this at the console";

    private final MockMvc mvc;

    private final Seeds seeds;

    private final AdrService adrs;

    private final AdrRepository rows;

    private final HistoryRepository history;

    private String adr(Seeded project, String title, @Nullable String status, @Nullable List<String> supersedes,
            String context) {
        return adrs.save(Seeds.AUTHOR, new AdrSaveCommand(UUID.randomUUID().toString(), null, null, project.project(),
                title, context, "the decision", null, null, null, null, status, supersedes, null, null, Seeds.REASON))
                .id();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7546")
    @Test
    @DisplayName("ADR-29: the list gives the records in force or proposed, newest number first, and status=all also the "
            + "superseded record with its successor and the time each record was registered")
    void theListShowsTheValidRecordsFirst() throws Exception {
        Seeded project = seeds.project();
        String a = adr(project, "First decision", "ACCEPTED", null, "ctx");
        String b = adr(project, "Second decision", "ACCEPTED", List.of(a), "ctx");
        String c = adr(project, "Open proposal", null, null, "ctx");
        Browser browser = Browser.signedIn(mvc);

        Page list = browser.page("/adrs?project=" + project.project());
        assertThat(list.component()).isEqualTo("adrs");
        assertThat(list.texts("/page/items", "/id")).as("newest number first").containsExactly(c, b);
        assertThat(list.texts("/page/items", "/createdAt")).allMatch(at -> at.endsWith("Z"));
        assertThat(list.flag("/hasFilters")).isFalse();

        Page all = browser.page("/adrs?project=" + project.project() + "&status=all");
        assertThat(all.texts("/page/items", "/id")).containsExactly(c, b, a);
        assertThat(all.entry("/page/items", "/id", a).path("supersededBy").asString()).isEqualTo(b);
        assertThat(all.entry("/page/items", "/id", a).path("status").asString()).isEqualTo("SUPERSEDED");
        Page superseded = browser.page("/adrs?project=" + project.project() + "&status=SUPERSEDED&q=first");
        // B is no row of the result; it is named only as the successor of A
        assertThat(superseded.texts("/page/items", "/id")).containsExactly(a);
        assertThat(superseded.text("/page/items/0/supersededBy")).isEqualTo(b);
        assertThat(superseded.flag("/hasFilters")).isTrue();
        assertThat(superseded.text("/resetHref")).isEqualTo("/adrs?project=" + project.project());
        Page none = browser.page("/adrs?project=" + project.project() + "&q=nothing-matches");
        assertThat(none.at("/page/items").size()).isZero();
        assertThat(none.flag("/hasFilters")).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7547")
    @Test
    @DisplayName("ADR-30: a project without records has an empty list that nothing narrows, and an unknown project still has "
            + "the page")
    void theEmptyStates() throws Exception {
        Seeded project = seeds.project();
        Browser browser = Browser.signedIn(mvc);

        Page list = browser.page("/adrs?project=" + project.project());

        assertThat(list.at("/page/items").isArray()).isTrue();
        assertThat(list.at("/page/items").size()).isZero();
        assertThat(list.flag("/hasFilters")).isFalse();
        assertThat(browser.page("/adrs?project=no-such-project").component()).isEqualTo("adrs");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7548")
    @Test
    @DisplayName("ADR-31: the detail gives the four parts as written, the successor of a superseded record, the chain, the "
            + "links and the milestones, and no state to move to for a superseded record; an unknown record is 404")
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

        Page old = browser.page("/adrs/" + a);
        assertThat(old.text("/adr/context")).isEqualTo("line one\nline <b>two</b>");
        assertThat(old.text("/adr/decision")).isEqualTo("the decision");
        assertThat(old.text("/adr/supersededBy")).isEqualTo(b);
        assertThat(old.text("/adr/chain/current")).isEqualTo(b);
        assertThat(old.texts("/adr/chain/entries", "/id")).containsExactly(a, b);
        assertThat(old.texts("/adr/links", "/id")).containsExactly(issue);
        assertThat(old.texts("/adr/milestones", "/name")).containsExactly("M-ADR");
        assertThat(old.at("/statusChoices/targets").isArray()).isTrue();
        assertThat(old.at("/statusChoices/targets").size()).isZero();

        Page current = browser.page("/adrs/" + b);
        assertThat(current.text("/adr/supersededBy")).isNull();
        assertThat(current.texts("/statusChoices/targets", "")).contains("DEPRECATED").doesNotContain("SUPERSEDED");
        browser.perform(browser.get("/adrs/" + project.code() + "-ADR-0404")).andExpect(status().isNotFound());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7549")
    @Test
    @DisplayName("ADR-32: the owner accepts a proposed record with a reason; the history keeps the owner as the reviewer; a "
            + "missing reason and a stale version show the page again with the reason of the refusal and change nothing")
    void theOwnerDecides() throws Exception {
        Seeded project = seeds.project();
        String id = adr(project, "To decide", null, null, "ctx");
        Browser browser = Browser.signedIn(mvc);
        String uri = "/adrs/" + id;
        assertThat(browser.page(uri).texts("/statusChoices/targets", "")).contains("ACCEPTED", "REJECTED")
                .doesNotContain("DEPRECATED");

        Page noKey = Page.of(browser.perform(browser.form(uri + "/status", Form.of("version", "1", "to", "ACCEPTED",
                "reason", REASON), browser.csrfOf(uri))).andExpect(status().isBadRequest()));
        assertThat(noKey.refusal()).isNotBlank();
        assertThat(noKey.text("/statusOperationKey")).matches("[0-9a-f-]{36}");
        Page noReason = Page.of(browser.perform(browser.form(uri + "/status", Form.of("version", "1", "to", "ACCEPTED",
                "operationKey", UUID.randomUUID().toString()), browser.csrfOf(uri))).andExpect(status().isBadRequest()));
        assertThat(noReason.refusal()).isNotBlank();
        assertThat(noReason.fieldErrors()).containsKey("reason");
        Page stale = Page.of(browser.perform(browser.form(uri + "/status", Form.of("version", "7", "to", "ACCEPTED",
                "reason", REASON, "operationKey", UUID.randomUUID().toString()), browser.csrfOf(uri)))
                .andExpect(status().isConflict()));
        assertThat(stale.refusal()).isNotBlank();
        assertThat(rows.findById(AdrId.of(id)).orElseThrow().status()).isEqualTo(AdrStatus.PROPOSED);

        browser.perform(browser.form(uri + "/status", Form.of("version", "1", "to", "ACCEPTED", "reason", REASON,
                "operationKey", UUID.randomUUID().toString()), browser.csrfOf(uri)))
                .andExpect(status().is3xxRedirection()).andExpect(redirectedUrl(uri));
        assertThat(rows.findById(AdrId.of(id)).orElseThrow().status()).isEqualTo(AdrStatus.ACCEPTED);
        HistoryEntry row = history.findByEntityAndEntityIdOrderById(HistoryEntity.ADR, id).getLast();
        assertThat(row.toState()).isEqualTo("ACCEPTED");
        assertThat(row.authorId().value()).isEqualTo("user:owner");
        assertThat(row.login()).isEqualTo("ledger_reviewer");
        assertThat(browser.page(uri).flash()).isEqualTo("status.changed");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10411")
    @Test
    @DisplayName("a refused state change of a decision record without a state to move to gives the page again with why")
    void aRefusalOfARecordWithoutAStateSaysWhy() throws Exception {
        Seeded project = seeds.project();
        String superseded = adr(project, "Old decision", "ACCEPTED", null, "ctx");
        adr(project, "New decision", "ACCEPTED", List.of(superseded), "ctx");
        String uri = "/adrs/" + superseded;
        Browser browser = Browser.signedIn(mvc);

        Page refused = Page.of(browser.perform(browser.form(uri + "/status", Form.of("version", "2", "to", "DEPRECATED",
                "reason", Seeds.REASON, "operationKey", UUID.randomUUID().toString()), browser.csrfOf(uri)))
                .andExpect(status().is4xxClientError()));

        assertThat(refused.component()).isEqualTo("adr");
        assertThat(refused.refusal()).isNotBlank();
        assertThat(refused.flag("/statusFormFailed")).isTrue();
        assertThat(refused.at("/statusChoices/targets").size()).isZero();
    }
}
