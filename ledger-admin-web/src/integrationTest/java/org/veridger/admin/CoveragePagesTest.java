// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.util.MultiValueMap;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser.Form;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Page;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.admin.support.Seeds;
import org.veridger.testplatform.database.TestSql;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.write.BatchOpInput;
import org.veridger.application.write.BatchService;
import org.veridger.application.write.WriteResult.PurposeResult;
import org.veridger.application.write.WriteResult.SaveResult;
import org.veridger.database.repository.HistoryRepository;
import org.veridger.database.repository.PurposeRepository;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.model.ProjectAttrInput;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.PurposeState;
import org.veridger.testing.TestOwners;
import tools.jackson.databind.JsonNode;

/**
 * The coverage page and the purposes page of the admin web: each count of the coverage page leads to as many records, and the owner
 * decides a proposed purpose on the purposes page.
 */
@VeridgerKind("INT")
@AdminTest
@RequiredArgsConstructor
class CoveragePagesTest {

    private static final String MILESTONE = "Covered";

    private final MockMvc mvc;
    private final Seeds seeds;
    private final TestSql jdbc;
    private final ProjectAttributeService attributes;
    private final BatchService batches;
    private final PurposeRepository purposes;
    private final HistoryRepository history;
    private final GrantService grants;

    private Seeded projectWithCases() {
        Seeded project = seeds.project();
        attributes.set(project.project(), List.of(new ProjectAttrInput("test_cases", List.of("Y"), null)), null, TestOwners.OWNER);
        grants.grant(new GrantCommand(Seeds.AUTHOR, project.project(), List.of("test_sync", "test_scope"), null, null),
                TestOwners.OWNER);
        seeds.milestone(project, MILESTONE);
        return project;
    }

    private static BatchOpInput spec(Seeded project, String title) {
        return new BatchOpInput.Save("spec", Seeds.fieldsOf(Map.of("project_id", project.project(), "title", title, "summary", "s",
                "acceptance_criteria", "Works")), Seeds.REASON, null, 0L, MILESTONE, null);
    }

    /** Follows one count of the coverage page and returns the page of its list. */
    private static Page list(Browser browser, Seeded project, String query) throws Exception {
        return browser.page("/coverage?project=" + project.project() + "&milestone=" + MILESTONE + query);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10385")
    @Test
    @DisplayName("each standing count of the coverage page leads to the list of exactly that many records")
    void eachCountLeadsToItsRecords() throws Exception {
        Seeded project = projectWithCases();
        String caseId = seeds.testCase(project, "UNIT", "covered case", MILESTONE);
        List<String> saved = batches.batch(Seeds.AUTHOR, UUID.randomUUID().toString(), List.of(
                spec(project, "no case"), spec(project, "linked"),
                new BatchOpInput.Save("issue", Seeds.fieldsOf(Map.of("project_id", project.project(), "title", "bare",
                        "category", "ARC", "severity", "P2", "symptom", "s", "root_cause", "c")), Seeds.REASON, null, 0L,
                        MILESTONE, null))).results().stream().map(r -> ((SaveResult) r).id()).toList();
        batches.batch(Seeds.AUTHOR, UUID.randomUUID().toString(), List.of(new BatchOpInput.TestLink(project.project(), "spec",
                saved.get(1), "add", null, null, null, "CASE", caseId, null, null, Seeds.REASON)));
        Browser browser = Browser.signedIn(mvc);

        Page page = list(browser, project, "");
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (JsonNode kind : page.at("/coverage/kinds")) {
            String token = kind.at("/kind").asString().toLowerCase(Locale.ROOT);
            for (Map.Entry<String, JsonNode> standing : kind.at("/counts").properties()) {
                int count = standing.getValue().asInt();
                String query = "&kind=" + token + "&standing=" + standing.getKey();
                assertThat(list(browser, project, query).at("/rows").size()).as(query).isEqualTo(count);
                counts.merge(standing.getKey(), count, Integer::sum);
            }
        }
        assertThat(counts).containsEntry("NO_CASE", 2).containsEntry("NOT_RUN", 1);
        assertThat(counts.getOrDefault("CONFIRMED", 0)).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10401")
    @Test
    @DisplayName("the counts of what is left out, of the cases of a record and of its items lead to lists of that many entries")
    void theOtherCountsLeadToTheirLists() throws Exception {
        Seeded project = projectWithCases();
        String other = "Elsewhere";
        seeds.milestone(project, other);
        String kept = seeds.testCase(project, "UNIT", "kept case", MILESTONE);
        String outside = seeds.testCase(project, "UNIT", "case of another milestone", other);
        String saved = ((SaveResult) batches.batch(Seeds.AUTHOR, UUID.randomUUID().toString(), List.of(new BatchOpInput.Save("spec",
                Seeds.fieldsOf(Map.of("project_id", project.project(), "title", "two items", "summary", "s",
                        "acceptance_criteria", "- Pays\n- Ships\n")), Seeds.REASON, null, 0L, MILESTONE, null))).results()
                .getFirst()).id();
        batches.batch(Seeds.AUTHOR, UUID.randomUUID().toString(), Stream.of(kept, outside)
                .<BatchOpInput>map(id -> new BatchOpInput.TestLink(project.project(), "spec", saved, "add", null, null, null,
                        "CASE", id, null, null, Seeds.REASON)).toList());
        Browser browser = Browser.signedIn(mvc);

        Page page = list(browser, project, "");
        Map<String, Integer> totals = new LinkedHashMap<>();
        for (JsonNode kind : page.at("/coverage/kinds")) {
            String token = "&kind=" + kind.at("/kind").asString().toLowerCase(Locale.ROOT);
            follow(browser, project, totals, "LEFT_OUT", kind.at("/leftOut").asInt(), token);
            follow(browser, project, totals, "RETURNED_RESULTS", kind.at("/returnedResults").asInt(), token);
        }
        // what a record is stands under its kind; the rows of the page name those that it shows
        for (JsonNode row : page.at("/coverage/kinds").valueStream().flatMap(kind -> kind.at("/rows").valueStream()).toList()) {
            String of = "&kind=" + row.at("/kind").asString().toLowerCase(Locale.ROOT) + "&record=" + row.at("/id").asString();
            follow(browser, project, totals, "CASES", row.at("/cases").asInt(), of);
            follow(browser, project, totals, "CASES_LEFT_OUT", row.at("/casesLeftOut").asInt(), of);
            follow(browser, project, totals, "ITEMS_WITHOUT_CASE", row.at("/itemsWithoutCase").asInt(), of);
        }
        assertThat(totals).containsEntry("CASES", 1).containsEntry("CASES_LEFT_OUT", 1).containsEntry("ITEMS_WITHOUT_CASE", 2)
                .containsEntry("LEFT_OUT", 0).containsEntry("RETURNED_RESULTS", 0);
    }

    private static void follow(Browser browser, Seeded project, Map<String, Integer> totals, String listing, int count,
            String query) throws Exception {
        Page list = list(browser, project, query + "&list=" + listing);
        assertThat(list.text("/listing")).isEqualTo(listing);
        assertThat(list.at("/entries").size()).as(listing + query).isEqualTo(count);
        totals.merge(listing, count, Integer::sum);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10402")
    @Test
    @DisplayName("the test cases can be narrowed to those that no record links, and the page of a linked case names its records")
    void theCasesOfNoRecordAreFilteredAndACaseNamesItsRecords() throws Exception {
        Seeded project = projectWithCases();
        String linked = seeds.testCase(project, "UNIT", "linked case", MILESTONE);
        String loose = seeds.testCase(project, "UNIT", "loose case", MILESTONE);
        String saved = ((SaveResult) batches.batch(Seeds.AUTHOR, UUID.randomUUID().toString(), List.of(spec(project, "checked")))
                .results().getFirst()).id();
        batches.batch(Seeds.AUTHOR, UUID.randomUUID().toString(), List.of(new BatchOpInput.TestLink(project.project(), "spec",
                saved, "add", null, null, null, "CASE", linked, null, null, Seeds.REASON)));
        Browser browser = Browser.signedIn(mvc);

        Page list = browser.page("/tests?project=" + project.project() + "&unlinked=true");
        Page detail = browser.page("/tests/" + linked);

        assertThat(list.texts("/page/items", "/id")).containsExactly(loose);
        assertThat(list.flag("/filter/unlinked")).isTrue();
        assertThat(detail.texts("/checkedRecords", "/id")).contains(saved);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10395")
    @Test
    @DisplayName("the purposes page lists a proposed purpose and the owner confirms it there, and the history keeps the owner")
    void theOwnerConfirmsAPurposeOnItsPage() throws Exception {
        Seeded project = projectWithCases();
        PurposeResult proposed = (PurposeResult) batches.batch(Seeds.AUTHOR, UUID.randomUUID().toString(), List.of(
                new BatchOpInput.Purpose(project.project(), "propose", null, "Owners see what is checked", null, Seeds.REASON)))
                .results().getFirst();
        Browser browser = Browser.signedIn(mvc);
        String uri = "/purposes?project=" + project.project();

        Page page = browser.page(uri);
        JsonNode shown = page.entry("/purposes", "/id", proposed.id());
        assertThat(shown.at("/text").asString()).isEqualTo("Owners see what is checked");
        assertThat(shown.at("/state").asString()).isEqualTo("PROPOSED");
        long version = shown.at("/version").asLong();
        assertThat(version).isEqualTo(purposes.find(proposed.id()).orElseThrow().version());
        MultiValueMap<String, String> form = Form.of("project", project.project(), "id", proposed.id(), "version",
                Long.toString(version), "action", "confirm", "operationKey", UUID.randomUUID().toString());
        browser.perform(browser.form("/purposes/decide", form, page.csrf())).andExpect(status().is3xxRedirection());

        assertThat(purposes.find(proposed.id()).orElseThrow().state()).isEqualTo(PurposeState.CONFIRMED);
        HistoryEntry last = history.findByEntityAndEntityIdOrderById(HistoryEntity.PURPOSE, proposed.id()).getLast();
        assertThat(last.authorId().value()).isEqualTo("user:owner");
        // a purpose has no state of a workflow: its history row is an edit that changes the state
        assertThat(last.op()).isEqualTo(HistoryOp.EDIT);
        assertThat(last.changes().text()).contains("CONFIRMED");
        assertThat(browser.page(uri).entry("/purposes", "/id", proposed.id()).at("/state").asString()).isEqualTo("CONFIRMED");

        // the cases kept for reference are told with the standing of their purpose
        String unit = seeds.testCase(project, "UNIT", "reference case", MILESTONE);
        batches.batch(Seeds.AUTHOR, UUID.randomUUID().toString(), List.of(new BatchOpInput.TestLink(project.project(), "purpose",
                proposed.id(), "add", null, null, null, "CASE", unit, null, null, Seeds.REASON)));
        JsonNode check = browser.page(uri + "&milestone=" + MILESTONE).entry("/checks", "/purpose/id", proposed.id());
        assertThat(check.at("/reference").valueStream().map(one -> one.at("/caseId").asString())).containsExactly(unit);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10455")
    @Test
    @DisplayName("after a decision the purposes page comes back to a milestone whose name holds a plus")
    void aDecisionKeepsThePlusOfAMilestoneName() throws Exception {
        Seeded project = projectWithCases();
        String milestone = "1.0.0+rc";
        seeds.milestone(project, milestone);
        PurposeResult proposed = (PurposeResult) batches.batch(Seeds.AUTHOR, UUID.randomUUID().toString(), List.of(
                new BatchOpInput.Purpose(project.project(), "propose", null, "Owners see the plus", null, Seeds.REASON)))
                .results().getFirst();
        Browser browser = Browser.signedIn(mvc);
        long version = purposes.find(proposed.id()).orElseThrow().version();
        MultiValueMap<String, String> form = Form.of("project", project.project(), "milestone", milestone, "id", proposed.id(),
                "version", Long.toString(version), "action", "confirm", "operationKey", UUID.randomUUID().toString());

        String back = browser.perform(browser.form("/purposes/decide", form,
                browser.csrfOf("/purposes?project=" + project.project()))).andExpect(status().is3xxRedirection()).andReturn()
                .getResponse().getRedirectedUrl();

        assertThat(back).isEqualTo("/purposes?project=" + project.project() + "&milestone=1.0.0%2Brc");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10481")
    @Test
    @DisplayName("a decision on a purpose that changed since the page was read is refused, and the refusal keeps the address of the "
            + "purposes of the same project and milestone")
    void anOutdatedDecisionOffersThePurposesAnew() throws Exception {
        Seeded project = projectWithCases();
        PurposeResult proposed = (PurposeResult) batches.batch(Seeds.AUTHOR, UUID.randomUUID().toString(), List.of(
                new BatchOpInput.Purpose(project.project(), "propose", null, "Owners see the latest", null, Seeds.REASON)))
                .results().getFirst();
        Browser browser = Browser.signedIn(mvc);
        long version = purposes.find(proposed.id()).orElseThrow().version();
        MultiValueMap<String, String> form = Form.of("project", project.project(), "milestone", MILESTONE, "id", proposed.id(),
                "version", Long.toString(version + 1), "action", "confirm", "operationKey", UUID.randomUUID().toString());
        String address = "/purposes?project=" + project.project() + "&milestone=" + MILESTONE;

        Page refused = Page.of(browser.perform(browser.form("/purposes/decide", form, browser.csrfOf("/purposes?project=" + project.project()))
                .header("X-Veridger-Page", address)).andExpect(status().isConflict()));

        assertThat(refused.component()).isEqualTo("purposes");
        assertThat(refused.flag("/formOutdated")).isTrue();
        assertThat(refused.refusal()).isNotBlank();
        assertThat(refused.url()).isEqualTo(address);
        assertThat(refused.text("/milestone")).isEqualTo(MILESTONE);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10482")
    @Test
    @DisplayName("guidelines that changed since the page was read are refused, and the refusal keeps the text and the address of the page")
    void outdatedGuidelinesOfferThePageAnew() throws Exception {
        Browser browser = Browser.signedIn(mvc);
        // the guidelines are one text for the whole server, so the version read is the one that the page shows now
        Page shown = browser.page("/reviews/guidelines");
        String read = shown.at("/form/version").asString();
        try {
            browser.perform(browser.form("/reviews/guidelines", Form.of("guidelines", "first", "version", read), shown.csrf()))
                    .andExpect(status().is3xxRedirection());

            Page refused = Page.of(browser.perform(browser.form("/reviews/guidelines", Form.of("guidelines", "second", "version", read), shown.csrf())
                    .header("X-Veridger-Page", "/reviews/guidelines")).andExpect(status().isConflict()));

            assertThat(refused.component()).isEqualTo("review-guidelines");
            assertThat(refused.flag("/formOutdated")).isTrue();
            assertThat(refused.text("/form/guidelines")).isEqualTo("second");
            assertThat(refused.url()).isEqualTo("/reviews/guidelines");
        } finally {
            // the versions of this test go, so that the server has the guidelines that it had, or none
            jdbc.sql("DELETE FROM review_guidelines WHERE version > :read").param("read", Long.parseLong(read)).update();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10456")
    @Test
    @DisplayName("a milestone that the chosen project does not have is told to the coverage and purposes pages, which get no "
            + "count for it")
    void aMilestoneOfAnotherProjectIsNoError() throws Exception {
        Seeded project = projectWithCases();
        Browser browser = Browser.signedIn(mvc);
        String query = "?project=" + project.project() + "&milestone=Elsewhere";

        Page coverage = browser.page("/coverage" + query);
        assertThat(coverage.flag("/milestoneListed")).isFalse();
        assertThat(coverage.text("/coverage")).isNull();
        assertThat(coverage.at("/rows").size()).isZero();
        Page purposePage = browser.page("/purposes" + query);
        assertThat(purposePage.flag("/milestoneListed")).isFalse();
        assertThat(purposePage.at("/checks").size()).isZero();
    }
}
