// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.AdminServerTest;
import org.veridger.admin.support.AdminTestSettings;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Browser.Form;
import org.veridger.admin.support.DevToolsBrowser;
import org.veridger.admin.support.DevToolsBrowser.Key;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.admin.support.TestBrowser;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.write.AdrSaveCommand;
import org.veridger.application.write.AdrService;
import org.veridger.application.write.BatchOpInput;
import org.veridger.application.write.BatchService;
import org.veridger.application.write.TestResultsCommand;
import org.veridger.application.write.TestResultsCommand.ResultInput;
import org.veridger.application.write.TestSyncService;
import org.veridger.domain.model.ProjectAttrInput;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.testing.TestOwners;
import tools.jackson.databind.JsonNode;

/** The cards of a detail page, opened as dialogs from its header, in a real browser used with the keyboard. */
@VeridgerKind("INT")
@AdminServerTest
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@RequiredArgsConstructor
class DetailDialogsScriptTest {

    @LocalServerPort
    private int port;
    private final MockMvc mvc;
    private final Seeds seeds;
    private final ProjectAttributeService attributes;
    private final GrantService grants;
    private final MilestoneService milestones;
    private final BatchService batch;
    private final AdrService adrs;
    private final TestSyncService testSync;

    /** The browser of the tests. */
    @RegisterExtension
    private final TestBrowser chrome = TestBrowser.ofPages(1280, 800);

    private Seeded testsProject() {
        Seeded project = seeds.project();
        attributes.set(project.project(), List.of(new ProjectAttrInput("test_cases", List.of("Y"), null),
                new ProjectAttrInput("test_gate", List.of("Y"), null)), null, TestOwners.OWNER);
        return project;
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

    /** Which dialogs are open, and where the focus is. */
    private static JsonNode state(DevToolsBrowser browser) {
        return browser.evaluate("""
                (() => {
                  const open = [...document.querySelectorAll("dialog[open]")];
                  const active = document.activeElement;
                  return {
                    open: open.map((dialog) => dialog.id),
                    focus: active.id,
                    inside: open.some((dialog) => dialog.contains(active)),
                    over: document.documentElement.scrollWidth - document.documentElement.clientWidth
                  };
                })()""");
    }

    private static void focus(DevToolsBrowser browser, String id) {
        browser.evaluate("document.getElementById('%s').focus()".formatted(id));
    }

    /** Runs the script that sends a form and waits for the page that answers it. */
    private static void send(DevToolsBrowser browser, String script) {
        browser.evaluate("""
                (() => { window.nextPage = new Promise((done) =>
                  document.addEventListener("veridger:page", () => done(true), { once: true })); })()""");
        browser.evaluate(script);
        assertThat(browser.evaluate("""
                Promise.race([window.nextPage, new Promise((done) => setTimeout(() => done(false), 20000))])""").asBoolean())
                .as("the page that answers the form").isTrue();
        browser.settle();
    }

    /** The dialog of the card is the one that is open, and the focus is in it. */
    private static void assertOpenWithFocusInside(DevToolsBrowser browser, String card) {
        JsonNode opened = state(browser);
        assertThat(texts(opened.get("open"))).containsExactly("card-" + card);
        assertThat(opened.get("inside").asBoolean()).as("the focus in the dialog of " + card).isTrue();
    }

    /** Escape closes the dialog of the card and gives the focus back to its button. */
    private static void assertEscapeGivesFocusBack(DevToolsBrowser browser, String card) {
        browser.press(Key.ESCAPE);
        JsonNode closed = state(browser);
        assertThat(texts(closed.get("open"))).isEmpty();
        assertThat(closed.get("focus").asString()).isEqualTo("card-" + card + "-open");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10403")
    @Test
    @DisplayName("the header of a task page has a button for each card in one order; a button opens its card in a dialog that "
            + "takes the focus and keeps the page behind it out of reach, and Escape and the close button give the focus back")
    void theButtonsOpenTheCards() throws Exception {
        String task = seeds.task(testsProject(), "Task with cards");
        try (DevToolsBrowser browser = chrome.get().page(1280, 800)) {
            signIn(browser);
            browser.open(address("/tasks/detail?id=" + task));

            assertThat(texts(browser.evaluate(
                    "[...document.querySelectorAll('.page-header-actions [data-modal-open]')].map((button) => button.id)")))
                    .containsExactly("card-verification-open", "status-open-sheet", "card-tests-open", "card-details-open",
                            "card-milestones-open");
            assertThat(browser.evaluate("document.getElementById('status-open-sheet').innerText").asString())
                    .contains("State", "Planned");
            assertThat(browser.evaluate("document.querySelectorAll('.detail-aside').length").asInt()).isZero();
            assertThat(browser.evaluate("document.querySelector('.card-dialog .card').checkVisibility()").asBoolean())
                    .as("a card is shown only in its open dialog").isFalse();

            for (String card : List.of("verification", "tests", "details", "milestones")) {
                focus(browser, "card-" + card + "-open");
                browser.press(Key.ENTER);
                assertOpenWithFocusInside(browser, card);
                focus(browser, "card-details-open");
                assertThat(state(browser).get("inside").asBoolean()).as("the page behind " + card + " takes no focus").isTrue();
                assertEscapeGivesFocusBack(browser, card);
            }
            focus(browser, "card-details-open");
            browser.press(Key.ENTER);
            browser.evaluate("document.querySelector('#card-details .modal-close').click()");
            browser.settle();
            assertThat(state(browser).get("focus").asString()).isEqualTo("card-details-open");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10404")
    @Test
    @DisplayName("a milestone linked from its dialog draws the page in place: the dialog is gone, the button counts the link, "
            + "the heading has the focus, and the page is at its top, not at the anchor inside the closed dialog")
    void aSavedFormOfACardDrawsThePageAnew() throws Exception {
        Seeded project = testsProject();
        milestones.add(project.project(), "1.0.0", null);
        String task = seeds.task(project, "Task to link");
        try (DevToolsBrowser browser = chrome.get().page(1280, 800)) {
            signIn(browser);
            browser.open(address("/tasks/detail?id=" + task));
            focus(browser, "card-milestones-open");
            browser.press(Key.ENTER);

            send(browser, """
                    (() => {
                      const form = document.querySelector("#card-milestones .version-link-form");
                      form.closest("details").open = true;
                      form.elements.name.value = "1.0.0";
                      form.querySelector("button[type=submit]").click();
                    })()""");

            JsonNode after = state(browser);
            assertThat(texts(after.get("open"))).isEmpty();
            assertThat(browser.evaluate("document.activeElement.tagName").asString()).isEqualTo("H1");
            assertThat(browser.evaluate("document.querySelector('#card-milestones-open .badge').textContent").asString())
                    .isEqualTo("1");
            assertThat(browser.evaluate("window.scrollY").asInt()).isZero();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10405")
    @Test
    @DisplayName("a completion that the test gate refuses opens the sheet again with its alert; its link opens the tests card "
            + "above the sheet, which stays, and Escape returns to the link")
    void aRefusalLeadsToTheTestsCard() throws Exception {
        Seeded project = testsProject();
        grants.grant(new GrantService.GrantCommand(Seeds.AUTHOR, project.project(), List.of("test_sync", "test_scope"), null,
                null), TestOwners.OWNER);
        milestones.add(project.project(), "1.0.0", null);
        String milestone = milestones.list(project.project(), true).getFirst().id();
        String gateCase = seeds.testCase(project, "UI", "Gate check", "1.0.0");
        String task = seeds.task(project, "Task blocked by the test gate");
        milestones.changeItemLink(project.project(), milestone, HistoryEntity.TASK, task, true);
        batch.batch(Seeds.AUTHOR, UUID.randomUUID().toString(), List.of(new BatchOpInput.TestLink(project.project(), "task", task,
                "add", null, null, "INCLUDE", "CASE", gateCase, null, null, Seeds.REASON)));
        try (DevToolsBrowser browser = chrome.get().page(1280, 800)) {
            signIn(browser);
            browser.open(address("/tasks/detail?id=" + task));
            focus(browser, "status-open-sheet");
            browser.press(Key.ENTER);

            send(browser, """
                    (() => {
                      document.getElementById("status-to").value = "COMPLETED";
                      document.getElementById("status-reason").value = "the owner decided this at the console";
                      document.getElementById("status-submit").click();
                    })()""");

            assertThat(texts(state(browser).get("open"))).containsExactly("modal-status-change");
            assertThat(browser.evaluate("Boolean(document.querySelector('#modal-status-change [data-refusal]'))").asBoolean())
                    .isTrue();
            browser.evaluate("document.querySelector('#status-tests-refused a[data-modal-open]').focus()");
            browser.press(Key.ENTER);
            assertThat(texts(state(browser).get("open"))).containsExactlyInAnyOrder("card-tests", "modal-status-change");
            assertThat(state(browser).get("inside").asBoolean()).isTrue();
            browser.press(Key.ESCAPE);
            assertThat(texts(state(browser).get("open"))).containsExactly("modal-status-change");
            assertThat(browser.evaluate("document.activeElement.dataset.modalOpen").asString()).isEqualTo("card-tests");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10406")
    @Test
    @DisplayName("what is typed into a dialog that a card opens is that dialog's: the card below it closes without a question")
    void anInnerDialogKeepsItsEditsToItself() throws Exception {
        String task = seeds.task(testsProject(), "Task with a dialog in a card");
        try (DevToolsBrowser browser = chrome.get().page(1280, 800)) {
            signIn(browser);
            browser.open(address("/tasks/detail?id=" + task));
            // a dialog inside a card, as the one that takes back the request of a reviewer, then a partial update that binds it
            browser.evaluate("""
                    (() => {
                      document.querySelector("#card-details .modal-body").insertAdjacentHTML("beforeend",
                        '<button type="button" id="probe-open" data-modal-open="probe" data-keep-parent="true">Probe</button>'
                        + '<dialog id="probe" class="modal-dialog"><div class="modal-body"><form><input id="probe-text">'
                        + '</form></div></dialog>');
                      document.dispatchEvent(new Event("veridger:before-page"));
                      document.dispatchEvent(new Event("veridger:page"));
                    })()""");
            focus(browser, "card-details-open");
            browser.press(Key.ENTER);
            focus(browser, "probe-open");
            browser.press(Key.ENTER);
            focus(browser, "probe-text");
            browser.type("typed");
            browser.evaluate("document.getElementById('probe').close()");
            browser.settle();

            browser.press(Key.ESCAPE);

            assertThat(texts(state(browser).get("open"))).isEmpty();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10407")
    @ParameterizedTest
    @ValueSource(ints = {390, 640})
    @DisplayName("the buttons of the header wrap and the dialog of a card stays inside the window, on a phone and at a zoom of "
            + "200%")
    void theHeaderNeverWidensThePage(int width) throws Exception {
        String task = seeds.task(testsProject(), "Task on a narrow screen");
        try (DevToolsBrowser browser = chrome.get().page(width, 800)) {
            signIn(browser);
            browser.open(address("/tasks/detail?id=" + task));
            assertThat(state(browser).get("over").asInt()).isLessThanOrEqualTo(0);
            focus(browser, "card-details-open");
            browser.press(Key.ENTER);
            assertThat(browser.evaluate("""
                    (() => {
                      const box = document.getElementById("card-details").getBoundingClientRect();
                      return box.left >= 0 && box.right <= window.innerWidth;
                    })()""").asBoolean()).isTrue();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10408")
    @Test
    @DisplayName("without the script the cards follow the main content in the order of the buttons, and the style sheet shows "
            + "them there and leaves the buttons out")
    void withoutTheScriptTheCardsFollowTheContent() throws Exception {
        Seeded project = testsProject();
        Browser owner = Browser.signedIn(mvc);
        for (String page : List.of("/tasks/detail?id=" + seeds.task(project, "Plain task"),
                "/specs/detail?id=" + seeds.spec(project, "Plain spec"),
                "/issues/" + seeds.issue(project, "Plain issue"))) {
            String html = owner.perform(owner.get(page).header(HttpHeaders.ACCEPT_LANGUAGE, "en")).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();

            int at = html.indexOf("data-tabs=");
            assertThat(at).isPositive();
            for (String card : List.of("card-verification", "card-state", "card-tests", "card-details", "card-milestones")) {
                int next = html.indexOf("<dialog id=\"" + card + "\"", at);
                assertThat(next).as("%s of %s after what comes before it", card, page).isGreaterThan(at);
                at = next;
            }
            assertThat(html).doesNotContain("detail-aside");
            // without the script the head loads no-script.css, in which the cards follow the content and their buttons are left out
            assertThat(html).contains("<noscript><link rel=\"stylesheet\" href=\"/css/no-script.css\"></noscript>");
        }
        assertThat(noScriptStyles()).containsPattern("\\.card-button,")
                .containsPattern("main dialog\\.modal-dialog\\.card-dialog \\{\\s*display: block;");
        assertThat(componentStyles()).doesNotContain("scripting");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10409")
    @Test
    @DisplayName("the header of an issue page has a button for each card in the one order, each opens its card in a dialog, and "
            + "Escape gives the focus back")
    void theButtonsOfAnIssueOpenItsCards() throws Exception {
        String issue = seeds.issue(testsProject(), "Issue with cards");
        try (DevToolsBrowser browser = chrome.get().page(1280, 800)) {
            signIn(browser);
            browser.open(address("/issues/" + issue));

            assertThat(headerButtons(browser)).containsExactly("card-verification-open", "status-open-sheet",
                    "card-tests-open", "card-details-open", "card-milestones-open");
            assertThat(browser.evaluate("document.querySelectorAll('.detail-aside').length").asInt()).isZero();
            for (String card : List.of("verification", "tests", "details", "milestones")) {
                focus(browser, "card-" + card + "-open");
                browser.press(Key.ENTER);
                assertThat(texts(state(browser).get("open"))).containsExactly("card-" + card);
                browser.press(Key.ESCAPE);
                assertThat(state(browser).get("focus").asString()).isEqualTo("card-" + card + "-open");
            }
            focus(browser, "status-open-sheet");
            browser.press(Key.ENTER);
            assertThat(texts(state(browser).get("open"))).containsExactly("modal-status-change");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10410")
    @Test
    @DisplayName("a decision record page has the buttons of its state and its details; the state button opens the card of a "
            + "superseded record, which has no state to move to")
    void theButtonsOfADecisionRecordOpenItsCards() throws Exception {
        String superseded = supersededAdr(seeds.project());
        try (DevToolsBrowser browser = chrome.get().page(1280, 800)) {
            signIn(browser);
            browser.open(address("/adrs/" + superseded));

            assertThat(headerButtons(browser)).containsExactly("status-open-sheet", "card-details-open");
            for (String[] card : List.of(new String[] {"status-open-sheet", "card-state"},
                    new String[] {"card-details-open", "card-details"})) {
                focus(browser, card[0]);
                browser.press(Key.ENTER);
                assertThat(texts(state(browser).get("open"))).containsExactly(card[1]);
                browser.press(Key.ESCAPE);
                assertThat(state(browser).get("focus").asString()).isEqualTo(card[0]);
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10411")
    @Test
    @DisplayName("a refused state change of a decision record without a state to move to opens the card of the state, which "
            + "says why")
    void aRefusalWithoutASheetOpensTheStateCard() throws Exception {
        String page = "/adrs/" + supersededAdr(seeds.project());
        Browser owner = Browser.signedIn(mvc);

        String refused = owner.perform(owner.form(page + "/status", Form.of("version", "2", "to", "DEPRECATED", "reason",
                Seeds.REASON, "operationKey", UUID.randomUUID().toString()), owner.csrfOf(page)))
                .andExpect(status().is4xxClientError()).andReturn().getResponse().getContentAsString();

        assertThat(refused).containsPattern("<dialog id=\"card-state\"[^>]*data-open-on-load=\"true\"")
                .containsOnlyOnce("data-refusal");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10450")
    @Test
    @DisplayName("a test run page has the buttons of its shards and its details; each opens its card in a dialog that takes the "
            + "focus, and Escape gives the focus back")
    void theButtonsOfATestRunOpenItsCards() throws Exception {
        String run = testRun(testsProject());
        try (DevToolsBrowser browser = chrome.get().page(1280, 800)) {
            signIn(browser);
            browser.open(address("/tests/runs/" + run));

            assertThat(headerButtons(browser)).containsExactly("card-shards-open", "card-details-open");
            assertThat(browser.evaluate("document.querySelector('#card-shards-open .badge').textContent").asString())
                    .isEqualTo("1");
            assertThat(browser.evaluate("document.querySelectorAll('.detail-aside').length").asInt()).isZero();
            for (String card : List.of("shards", "details")) {
                assertThat(browser.evaluate("document.querySelector('#card-%s .card').checkVisibility()".formatted(card))
                        .asBoolean()).as("%s is shown only in its open dialog", card).isFalse();
                focus(browser, "card-" + card + "-open");
                browser.press(Key.ENTER);
                assertOpenWithFocusInside(browser, card);
                assertEscapeGivesFocusBack(browser, card);
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10451")
    @Test
    @DisplayName("without the script the cards of a test run follow its results in the order of the buttons, with their content "
            + "in the page")
    void withoutTheScriptTheCardsOfATestRunFollowTheResults() throws Exception {
        Seeded project = testsProject();
        String run = testRun(project);
        Browser owner = Browser.signedIn(mvc);

        String html = owner.perform(owner.get("/tests/runs/" + run).header(HttpHeaders.ACCEPT_LANGUAGE, "en"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        assertThat(html).doesNotContain("detail-aside").containsSubsequence("class=\"detail-main\"", "A result of the run",
                "<dialog id=\"card-shards\"", "Shard 1", "<dialog id=\"card-details\"", "rk-dialogs", "</main>");
    }

    /** A published run of one result, in one shard, of a new milestone of the project; returns its number. */
    private String testRun(Seeded project) {
        grants.grant(new GrantService.GrantCommand(Seeds.AUTHOR, project.project(), List.of("test_sync", "test_upload"), null,
                null),
                TestOwners.OWNER);
        milestones.add(project.project(), "1.0.0", null);
        String testCase = seeds.testCase(project, "UNIT", "A result of the run", "1.0.0");
        return testSync.results(Seeds.AUTHOR, new TestResultsCommand(UUID.randomUUID().toString(), project.project(), null,
                "1.0.0", "rk-dialogs", "linux", List.of(new ResultInput(testCase, "PASS", false, 1, 5L, null, null)),
                Seeds.REASON)).runId();
    }

    /** A decision record that a newer one superseded. */
    private String supersededAdr(Seeded project) {
        String old = adr(project, "Old decision", null);
        adr(project, "New decision", List.of(old));
        return old;
    }

    private String adr(Seeded project, String title, @Nullable List<String> supersedes) {
        return adrs.save(Seeds.AUTHOR, new AdrSaveCommand(UUID.randomUUID().toString(), null, null, project.project(), title,
                "the context", "the decision", null, null, null, null, "ACCEPTED", supersedes, null, null, Seeds.REASON)).id();
    }

    private static List<String> headerButtons(DevToolsBrowser browser) {
        return texts(browser.evaluate(
                "[...document.querySelectorAll('.page-header-actions [data-modal-open]')].map((button) => button.id)"));
    }

    private static String noScriptStyles() throws IOException {
        return new ClassPathResource("static/css/no-script.css").getContentAsString(StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    private static String componentStyles() throws IOException {
        return new ClassPathResource("static/css/components.css").getContentAsString(StandardCharsets.UTF_8)
                .replace("\r\n", "\n");
    }

    private static List<String> texts(JsonNode array) {
        List<String> values = new ArrayList<>();
        array.forEach(node -> values.add(node.asString()));
        return values;
    }
}
