// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.AdminServerTest;
import org.veridger.admin.support.AdminTestSettings;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.DevToolsBrowser;
import org.veridger.admin.support.DevToolsBrowser.Key;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.admin.support.TestBrowser;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.write.BatchOpInput;
import org.veridger.application.write.BatchService;
import org.veridger.application.write.RecordVerificationCommand;
import org.veridger.application.write.RecordVerificationService;
import org.veridger.application.write.TestResultsCommand;
import org.veridger.application.write.TestResultsCommand.ResultInput;
import org.veridger.application.write.TestSyncService;
import org.veridger.domain.model.ProjectAttrInput;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.testing.TestOwners;
import tools.jackson.databind.JsonNode;

/** The tabs and the card dialogs of the pages of a test case and of a verification record, in a real browser. */
@VeridgerKind("INT")
@AdminServerTest
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@RequiredArgsConstructor
class CaseAndVerificationPagesScriptTest {

    @LocalServerPort
    private int port;
    private final MockMvc mvc;
    private final Seeds seeds;
    private final ProjectAttributeService attributes;
    private final GrantService grants;
    private final MilestoneService milestones;
    private final BatchService batch;
    private final TestSyncService testSync;
    private final RecordVerificationService records;

    /** The browser of the tests. */
    @RegisterExtension
    private final TestBrowser chrome = TestBrowser.ofPages(1280, 800);

    private Seeded project() {
        Seeded project = seeds.project();
        attributes.set(project.project(), List.of(new ProjectAttrInput("test_cases", List.of("Y"), null),
                new ProjectAttrInput("test_gate", List.of("N"), null)), null, TestOwners.OWNER);
        seeds.requireVerification(project);
        grants.grant(new GrantService.GrantCommand(Seeds.AUTHOR, project.project(),
                List.of("test_sync", "test_upload", "test_scope", "verification_record"), null, null), TestOwners.OWNER);
        milestones.add(project.project(), "1.0.0", null);
        milestones.add(project.project(), "2.0.0", null);
        return project;
    }

    private void publish(Seeded project, String runKey, String caseId) {
        testSync.results(Seeds.AUTHOR, new TestResultsCommand(UUID.randomUUID().toString(), project.project(), null, "1.0.0",
                runKey, "linux", List.of(new ResultInput(caseId, "PASS", false, 1, 1L, null, null)), Seeds.REASON));
    }

    /** A verification of a task that a test case with a published result checks, and a second one of the same task. */
    private String verification(Seeded project) {
        String caseId = seeds.testCase(project, "UNIT", "Checked case", "1.0.0");
        String task = seeds.task(project, "Verified task");
        String milestone = milestones.list(project.project(), true).stream().filter(m -> "1.0.0".equals(m.name()))
                .findFirst().orElseThrow().id();
        milestones.changeItemLink(project.project(), milestone, HistoryEntity.TASK, task, true);
        batch.batch(Seeds.AUTHOR, UUID.randomUUID().toString(), List.of(new BatchOpInput.TestLink(project.project(), "task", task,
                "add", null, null, "INCLUDE", "CASE", caseId, null, null, Seeds.REASON)));
        publish(project, "rk-verification", caseId);
        seeds.tick();
        record(project, task);
        seeds.tick();
        return record(project, task);
    }

    private String record(Seeded project, String task) {
        return records.recordVerification(Seeds.AUTHOR, new RecordVerificationCommand(UUID.randomUUID().toString(),
                project.project(), List.of(new RecordVerificationCommand.TargetInput("task", task)), "Ran the checks.",
                List.of(new RecordVerificationCommand.ItemInput("the check", null, null, null, "PASS")), "PASS",
                Seeds.REASON, null, null, null)).id();
    }

    private String address(String path) {
        return "http://127.0.0.1:" + port + path;
    }

    private void signIn(DevToolsBrowser browser) {
        browser.open(address("/login"));
        browser.submit("""
                (() => {
                  const field = document.getElementById("token");
                  field.value = "%s";
                  field.form.requestSubmit();
                })()""".formatted(AdminTestSettings.TOKEN));
    }

    /** The tabs, the panels that are shown, the dialogs that are open and the buttons of the header that open one. */
    private static JsonNode state(DevToolsBrowser browser) {
        return browser.evaluate("""
                (() => {
                  const panels = [...document.querySelectorAll("[data-tabs] > [data-tab-label]")];
                  return {
                    panels: panels.map((panel) => panel.id),
                    shown: panels.filter((panel) => !panel.hidden && panel.offsetParent !== null).map((panel) => panel.id),
                    tabs: document.querySelectorAll(".section-tabs [role='tab']").length,
                    open: [...document.querySelectorAll("dialog[open]")].map((dialog) => dialog.id),
                    buttons: [...document.querySelectorAll(".page-header-actions [data-modal-open]")]
                      .map((button) => button.dataset.modalOpen)
                  };
                })()""");
    }

    private static void click(DevToolsBrowser browser, String selector) {
        browser.evaluate("document.querySelector('%s').click()".formatted(selector));
        browser.settle();
    }

    /** Runs the script that leaves the page and waits for the page that answers it. */
    private static void send(DevToolsBrowser browser, String script) {
        browser.evaluate("""
                (() => { window.nextPage = new Promise((done) =>
                  document.addEventListener("veridger:page", () => done(true), { once: true })); })()""");
        browser.evaluate(script);
        assertThat(browser.evaluate("""
                Promise.race([window.nextPage, new Promise((done) => setTimeout(() => done(false), 20000))])""").asBoolean())
                .as("the page that answers").isTrue();
        browser.settle();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-NEW-d31-1")
    @Test
    @DisplayName("without the script the pages of a test case and of a verification show every part and then every card: the "
            + "server sends each panel with its label, none hidden, and no tab")
    void withoutTheScriptEveryPartAndCardIsShown() throws Exception {
        Seeded project = project();
        Browser owner = Browser.signedIn(mvc);
        for (String[] page : List.of(
                new String[] {"/tests/" + seeds.testCase(project, "UNIT", "Plain case", "1.0.0"), "case-spec", "case-test",
                        "case-results", "case-specs", "case-records", "card-details", "card-milestones"},
                new String[] {"/verifications/" + verification(project), "verification-method", "verification-checks",
                        "verification-targets", "verification-results", "verification-evidence", "card-same-target",
                        "card-details"})) {
            String html = owner.perform(owner.get(page[0]).header(HttpHeaders.ACCEPT_LANGUAGE, "en")).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();

            assertThat(html).contains("data-tabs=\"Sections of this record\"")
                    .doesNotContain("role=\"tab\"", "role=\"tablist\"", "detail-aside");
            int at = 0;
            for (int i = 1; i < page.length; i++) {
                var part = Pattern.compile("<(section|dialog)[^>]*id=\"" + page[i] + "\"[^>]*>").matcher(html);
                assertThat(part.find(at)).as("%s of %s after the parts before it", page[i], page[0]).isTrue();
                if (!page[i].startsWith("card-")) {
                    assertThat(part.group()).contains("data-tab-label=\"").doesNotContain("hidden");
                }
                at = part.end();
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-NEW-d31-2")
    @Test
    @DisplayName("the page of a test case shows its parts as tabs and its details and milestones as buttons of the header that "
            + "open dialogs; the next results keep the tab of the results")
    void theTestCasePageHasTabsAndCards() throws Exception {
        Seeded project = project();
        String caseId = seeds.testCase(project, "UNIT", "Case with results", "1.0.0");
        publish(project, "rk-first", caseId);
        seeds.tick();
        publish(project, "rk-second", caseId);
        try (DevToolsBrowser browser = chrome.get().page(1280, 800)) {
            signIn(browser);
            browser.open(address("/tests/" + caseId + "?limit=1"));

            JsonNode start = state(browser);
            assertThat(texts(start.get("panels"))).containsExactly("case-spec", "case-test", "case-results", "case-specs",
                    "case-records");
            assertThat(start.get("tabs").asInt()).isEqualTo(5);
            assertThat(texts(start.get("shown"))).containsExactly("case-spec");
            assertThat(texts(start.get("buttons"))).containsExactly("card-details", "card-milestones",
                    "modal-test-case-edit");
            for (String card : List.of("card-details", "card-milestones")) {
                browser.evaluate("document.getElementById('%s-open').focus()".formatted(card));
                browser.press(Key.ENTER);
                assertThat(texts(state(browser).get("open"))).containsExactly(card);
                browser.press(Key.ESCAPE);
                assertThat(texts(state(browser).get("open"))).isEmpty();
            }

            click(browser, "#case-results-tab");
            send(browser, "document.querySelector('#case-results .pager a[rel=next]').click()");

            assertThat(browser.evaluate("window.location.search").asString()).contains("cursor=");
            assertThat(texts(state(browser).get("shown"))).containsExactly("case-results");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-NEW-d31-3")
    @Test
    @DisplayName("a refused specification link of a test case is shown on its tab with what was typed, and a refused milestone "
            + "link opens the dialog of the milestones with the reason in it")
    void aRefusedFormOfATestCaseIsShown() throws Exception {
        Seeded project = project();
        String caseId = seeds.testCase(project, "UNIT", "Case with refusals", "1.0.0");
        try (DevToolsBrowser browser = chrome.get().page(1280, 800)) {
            signIn(browser);
            browser.open(address("/tests/" + caseId));
            click(browser, "#case-specs-tab");

            send(browser, """
                    (() => {
                      const input = document.getElementById("link-spec");
                      input.value = "NO-SUCH-SPEC";
                      input.form.requestSubmit();
                    })()""");

            assertThat(texts(state(browser).get("shown"))).containsExactly("case-specs");
            assertThat(browser.evaluate("document.getElementById('link-spec').value").asString()).isEqualTo("NO-SUCH-SPEC");

            browser.open(address("/tests/" + caseId));
            click(browser, "#card-milestones-open");
            send(browser, """
                    (() => {
                      const form = document.getElementById("link-milestone").form;
                      form.elements.operationKey.value = "";
                      form.requestSubmit();
                    })()""");

            assertThat(texts(state(browser).get("open"))).containsExactly("card-milestones");
            assertThat(browser.evaluate("document.querySelectorAll('#card-milestones [data-refusal]').length").asInt())
                    .isEqualTo(1);
            assertThat(browser.evaluate("document.querySelectorAll('[data-refusal]').length").asInt()).isEqualTo(1);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-NEW-d31-4")
    @Test
    @DisplayName("the link of the list to the other milestones of a test case opens its page with the dialog of the milestones")
    void theListOpensTheMilestonesOfACase() throws Exception {
        Seeded project = project();
        String caseId = seeds.testCase(project, "UNIT", "Case of two milestones", "1.0.0");
        String second = milestones.list(project.project(), true).stream().filter(m -> "2.0.0".equals(m.name()))
                .findFirst().orElseThrow().id();
        batch.batch(Seeds.AUTHOR, UUID.randomUUID().toString(),
                List.of(new BatchOpInput.Link("test_case_milestone", caseId, second, Seeds.REASON, false)));
        try (DevToolsBrowser browser = chrome.get().page(1280, 800)) {
            signIn(browser);
            browser.open(address("/tests?project=" + project.project()));

            send(browser, "document.querySelector('main a[href*=\"card=milestones\"]').click()");

            assertThat(texts(state(browser).get("open"))).containsExactly("card-milestones");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-NEW-d31-5")
    @Test
    @DisplayName("the page of a verification shows its parts as tabs, the records of the same target and the details as dialogs; "
            + "the link to the targets opens their tab, and the retraction opens from any tab")
    void theVerificationPageHasTabsAndCards() throws Exception {
        String id = verification(project());
        try (DevToolsBrowser browser = chrome.get().page(1280, 800)) {
            signIn(browser);
            browser.open(address("/verifications/" + id));

            JsonNode start = state(browser);
            assertThat(texts(start.get("panels"))).containsExactly("verification-method", "verification-checks",
                    "verification-targets", "verification-results", "verification-evidence");
            assertThat(start.get("tabs").asInt()).isEqualTo(5);
            assertThat(texts(start.get("shown"))).containsExactly("verification-method");
            assertThat(texts(start.get("buttons"))).containsExactly("card-same-target", "card-details",
                    "modal-verification-retract");
            for (String card : List.of("card-same-target", "card-details")) {
                browser.evaluate("document.getElementById('%s-open').focus()".formatted(card));
                browser.press(Key.ENTER);
                assertThat(texts(state(browser).get("open"))).containsExactly(card);
                browser.press(Key.ESCAPE);
                assertThat(texts(state(browser).get("open"))).isEmpty();
            }

            click(browser, ".verification-head a[href=\"#verification-targets\"]");
            assertThat(texts(state(browser).get("shown"))).containsExactly("verification-targets");
            click(browser, "#verification-retract-open");
            assertThat(texts(state(browser).get("open"))).containsExactly("modal-verification-retract");
        }
    }

    private static List<String> texts(JsonNode array) {
        List<String> values = new ArrayList<>();
        array.forEach(node -> values.add(node.asString()));
        return values;
    }
}
