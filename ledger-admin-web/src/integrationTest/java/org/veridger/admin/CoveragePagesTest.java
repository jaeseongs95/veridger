// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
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
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.admin.support.Seeds;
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

/**
 * The coverage page and the purposes page of the admin web: each count of the coverage page leads to as many records, and the owner
 * decides a proposed purpose on the purposes page.
 */
@VeridgerKind("INT")
@AdminTest
@RequiredArgsConstructor
class CoveragePagesTest {

    private static final String MILESTONE = "Covered";
    private static final Pattern COUNT = Pattern.compile("<a href=\"(/coverage\\?[^\"]*standing=([A-Z_]+))\"\\s*>(\\d+)</a>");
    private static final Pattern ROW = Pattern.compile("<span class=\"cell-id\">");
    private static final Pattern LIST = Pattern.compile("href=\"(/coverage\\?[^\"]*list=([A-Z_]+))\"[^>]*>(\\d+)");
    private static final Pattern ENTRY = Pattern.compile("<li data-coverage-entry");

    private final MockMvc mvc;
    private final Seeds seeds;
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

    /**
     * Follows every count of {@code page} that {@code link} finds (address, kind, number), checks that its list holds that many
     * matches of {@code entry}, and returns the counts summed by kind.
     */
    private static Map<String, Integer> countsLeadingToLists(Browser browser, String page, Pattern link, Pattern entry)
            throws Exception {
        Map<String, Integer> counts = new LinkedHashMap<>();
        Matcher m = link.matcher(page);
        while (m.find()) {
            int n = Integer.parseInt(m.group(3));
            String list = browser.perform(browser.get(m.group(1).replace("&amp;", "&"))).andExpect(status().isOk()).andReturn()
                    .getResponse().getContentAsString();
            assertThat(count(entry, list)).as(m.group(1)).isEqualTo(n);
            counts.merge(m.group(2), n, Integer::sum);
        }
        return counts;
    }

    private static int count(Pattern pattern, String page) {
        Matcher m = pattern.matcher(page);
        int n = 0;
        while (m.find()) {
            n++;
        }
        return n;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10385")
    @Test
    @DisplayName("each count of the coverage page is a link to the list of exactly that many records")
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

        String page = browser.perform(browser.get("/coverage?project=" + project.project() + "&milestone=" + MILESTONE))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        Map<String, Integer> counts = countsLeadingToLists(browser, page, COUNT, ROW);
        assertThat(counts).containsEntry("NO_CASE", 2).containsEntry("NOT_RUN", 1).containsEntry("CONFIRMED", 0);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10401")
    @Test
    @DisplayName("the counts of what is left out, of the cases of a record and of its items are links to lists of that many entries")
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

        String page = browser.perform(browser.get("/coverage?project=" + project.project() + "&milestone=" + MILESTONE))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        Map<String, Integer> totals = countsLeadingToLists(browser, page, LIST, ENTRY);
        assertThat(totals).containsEntry("CASES", 1).containsEntry("CASES_LEFT_OUT", 1).containsEntry("ITEMS_WITHOUT_CASE", 2)
                .containsEntry("LEFT_OUT", 0).containsEntry("RETURNED_RESULTS", 0);
        // the links of the cases of one record wrap in a row of their own, with room between them
        assertThat(page).containsPattern("<div class=\"coverage-case-links\">\\s*<a class=\"link-target\" href=\"[^\"]*list=CASES\"");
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

        String list = browser.perform(browser.get("/tests?project=" + project.project() + "&unlinked=true"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String detail = browser.perform(browser.get("/tests/" + linked)).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString();

        assertThat(list).contains(loose).doesNotContain(linked).containsPattern("name=\"unlinked\"[^>]*checked");
        assertThat(detail).containsSubsequence("id=\"case-records\"", saved);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10395")
    @Test
    @DisplayName("the purposes page lists a proposed purpose, and the owner confirms it there; the history keeps the owner, and each "
            + "button of a row names the purpose it decides")
    void theOwnerConfirmsAPurposeOnItsPage() throws Exception {
        Seeded project = projectWithCases();
        PurposeResult proposed = (PurposeResult) batches.batch(Seeds.AUTHOR, UUID.randomUUID().toString(), List.of(
                new BatchOpInput.Purpose(project.project(), "propose", null, "Owners see what is checked", null, Seeds.REASON)))
                .results().getFirst();
        Browser browser = Browser.signedIn(mvc);
        String uri = "/purposes?project=" + project.project();

        String page = browser.perform(browser.get(uri)).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString();
        assertThat(page).contains(proposed.id()).contains("Owners see what is checked").contains("value=\"confirm\"");
        // the buttons of a row say whose purpose they decide
        assertThat(page).contains("aria-label=\"Confirm " + proposed.id() + "\"").contains("aria-label=\"Refuse " + proposed.id() + "\"");
        long version = purposes.find(proposed.id()).orElseThrow().version();
        MultiValueMap<String, String> form = Form.of("project", project.project(), "id", proposed.id(), "version",
                Long.toString(version), "action", "confirm", "operationKey", UUID.randomUUID().toString());
        browser.perform(browser.form("/purposes/decide", form, browser.csrfOf(uri))).andExpect(status().is3xxRedirection());

        assertThat(purposes.find(proposed.id()).orElseThrow().state()).isEqualTo(PurposeState.CONFIRMED);
        HistoryEntry last = history.findByEntityAndEntityIdOrderById(HistoryEntity.PURPOSE, proposed.id()).getLast();
        assertThat(last.authorId().value()).isEqualTo("user:owner");
        // a purpose has no state of a workflow: its history row is an edit that changes the state
        assertThat(last.op()).isEqualTo(HistoryOp.EDIT);
        assertThat(last.changes().text()).contains("CONFIRMED");
        String confirmed = browser.perform(browser.get(uri)).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString().replaceAll("\\s+", " ");
        assertThat(confirmed).contains("class=\"secondary danger-outline\" aria-label=\"Retire " + proposed.id() + "\"");

        // the count of the cases kept for reference opens the list of them
        String unit = seeds.testCase(project, "UNIT", "reference case", MILESTONE);
        batches.batch(Seeds.AUTHOR, UUID.randomUUID().toString(), List.of(new BatchOpInput.TestLink(project.project(), "purpose",
                proposed.id(), "add", null, null, null, "CASE", unit, null, null, Seeds.REASON)));
        String checked = browser.perform(browser.get(uri + "&milestone=" + MILESTONE)).andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertThat(checked).containsSubsequence("data-purpose-reference", "href=\"/tests/" + unit + "\"", "</details>");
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
    @DisplayName("a decision on a purpose that changed since the page was read is refused, and the refusal opens the purposes of the "
            + "same project and milestone anew")
    void anOutdatedDecisionOffersThePurposesAnew() throws Exception {
        Seeded project = projectWithCases();
        PurposeResult proposed = (PurposeResult) batches.batch(Seeds.AUTHOR, UUID.randomUUID().toString(), List.of(
                new BatchOpInput.Purpose(project.project(), "propose", null, "Owners see the latest", null, Seeds.REASON)))
                .results().getFirst();
        Browser browser = Browser.signedIn(mvc);
        long version = purposes.find(proposed.id()).orElseThrow().version();
        MultiValueMap<String, String> form = Form.of("project", project.project(), "milestone", MILESTONE, "id", proposed.id(),
                "version", Long.toString(version + 1), "action", "confirm", "operationKey", UUID.randomUUID().toString());

        String refused = browser.perform(browser.form("/purposes/decide", form, browser.csrfOf("/purposes?project=" + project.project())))
                .andExpect(status().isConflict()).andReturn().getResponse().getContentAsString();

        assertThat(refused).containsPattern("<a [^>]*href=\"" + Pattern.quote("/purposes?project=" + project.project() + "&amp;milestone="
                + MILESTONE) + "\" data-spa-bypass=\"true\">Load latest</a>");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10482")
    @Test
    @DisplayName("guidelines that changed since the page was read are refused, and the refusal opens the guidelines anew")
    void outdatedGuidelinesOfferThePageAnew() throws Exception {
        Browser browser = Browser.signedIn(mvc);
        String csrf = browser.csrfOf("/reviews/guidelines");
        // the guidelines are one text for the whole server, so the version read is the one that the page shows now
        Matcher shown = Pattern.compile("name=\"version\" value=\"(\\d+)\"").matcher(browser.perform(browser.get("/reviews/guidelines"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertThat(shown.find()).isTrue();
        String read = shown.group(1);
        browser.perform(browser.form("/reviews/guidelines", Form.of("guidelines", "first", "version", read), csrf))
                .andExpect(status().is3xxRedirection());

        String refused = browser.perform(browser.form("/reviews/guidelines", Form.of("guidelines", "second", "version", read), csrf))
                .andExpect(status().isConflict()).andReturn().getResponse().getContentAsString();

        assertThat(refused).contains("second").containsPattern(
                "<a [^>]*href=\"/reviews/guidelines\" data-spa-bypass=\"true\">Load latest</a>");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10456")
    @Test
    @DisplayName("a milestone that the chosen project does not have is said on the coverage and purposes pages, which show no "
            + "count for it; their project choice reloads the milestone choices")
    void aMilestoneOfAnotherProjectIsNoError() throws Exception {
        Seeded project = projectWithCases();
        Browser browser = Browser.signedIn(mvc);

        for (String path : List.of("/coverage", "/purposes")) {
            String page = browser.perform(browser.get(path + "?project=" + project.project() + "&milestone=Elsewhere"))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

            assertThat(page).as(path).contains("data-milestone-missing").containsPattern("name=\"project\"[^>]*data-milestone-source")
                    .contains("data-options-url=\"/milestones/options\"")
                    .doesNotContain("id=\"coverage-counts\"").doesNotContain("id=\"purpose-checks-heading\"");
        }
    }
}
