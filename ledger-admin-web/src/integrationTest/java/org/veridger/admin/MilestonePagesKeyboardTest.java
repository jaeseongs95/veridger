// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.filter.annotation.TypeExcludeFilters;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ContextConfiguration;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.AdminTestInfrastructure;
import org.veridger.admin.support.AdminTestSettings;
import org.veridger.admin.support.DevToolsBrowser;
import org.veridger.admin.support.DevToolsBrowser.Key;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.domain.model.ProjectAttrInput;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.testing.TestOwners;
import org.veridger.testing.database.TestDatabaseScanFilter;
import org.veridger.testing.database.TestDriverRegistration;
import org.veridger.testplatform.database.ClonedDatabaseInitializer;
import tools.jackson.databind.JsonNode;

/**
 * The milestone pages in a real browser: the menu of a row and the dialog that links a record with the keyboard, and the
 * choice of a view as it is drawn.
 */
@VeridgerKind("UI")
@ContextConfiguration(initializers = {ClonedDatabaseInitializer.class, TestDriverRegistration.class})
@SpringBootTest(classes = LedgerAdminApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {AdminTestSettings.TOKEN_PROPERTY, AdminTestSettings.AGENT_TOKEN_PROPERTY,
            AdminTestSettings.INSECURE_COOKIE, AdminTestSettings.NO_GLOBAL_CAP, AdminTestSettings.QUIET_BANNER,
            AdminTestSettings.QUIET_LOG, AdminTestSettings.NO_JMX, "ledger.admin.sign-in=token"})
@TypeExcludeFilters(TestDatabaseScanFilter.class)
@Import({AdminTestInfrastructure.class, Seeds.class})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class MilestonePagesKeyboardTest {

    /** The menu of the row, the dialog of its form and where the focus is. */
    private static final String ROW = """
            (() => {
              const button = document.querySelector(".cell-menu [popovertarget]");
              const active = document.activeElement;
              return {
                expanded: button.getAttribute("aria-expanded"),
                open: document.getElementById(button.getAttribute("popovertarget")).matches(":popover-open"),
                onButton: active === button,
                focus: active.textContent.trim(),
                editing: document.getElementById("modal-milestone-edit").open,
                name: document.querySelector("#modal-milestone-edit [name=name]").value
              };
            })()""";

    /** What the search of the link dialog found, and whether something can be sent. */
    private static final String FOUND = """
            (() => ({
              choices: [...document.querySelectorAll("[data-link-results] input")].map((el) => el.value + (el.disabled ? " linked" : "")),
              canSend: !document.querySelector("[data-link-submit]").disabled
            }))()""";

    /**
     * Each view that the select offers, with the width of its text as it is drawn and the width that the select has for a
     * text: its own width without that of a select whose only option is empty.
     */
    private static final String VIEWS = """
            (() => {
              const select = document.querySelector(".milestone-filter select[name=view]");
              const empty = select.cloneNode(false);
              empty.append(document.createElement("option"));
              select.after(empty);
              const room = select.getBoundingClientRect().width - empty.getBoundingClientRect().width;
              empty.remove();
              const style = getComputedStyle(select);
              return [...select.options].map((option) => {
                const drawn = document.createElement("span");
                drawn.style.font = style.font;
                drawn.style.textRendering = style.textRendering;
                drawn.style.whiteSpace = "pre";
                drawn.style.position = "absolute";
                drawn.textContent = option.text;
                document.body.append(drawn);
                const width = drawn.getBoundingClientRect().width;
                drawn.remove();
                return { text: option.text, fits: width <= room + 0.5, width, room };
              });
            })()""";

    @LocalServerPort
    private int port;
    @Autowired
    private Seeds seeds;
    @Autowired
    private MilestoneService milestones;
    @Autowired
    private ProjectAttributeService attributes;

    /** The one browser of the tests; each page has cookies, storage and a cache of its own in it. */
    @AutoClose
    private final DevToolsBrowser chrome;

    MilestonePagesKeyboardTest(@TempDir Path work) throws Exception {
        chrome = DevToolsBrowser.start(work, 1280, 800);
    }

    private void open(DevToolsBrowser browser, String path) {
        open(browser, "en-US", path);
    }

    private void open(DevToolsBrowser browser, String language, String path) {
        browser.setLanguage(language, language);
        browser.open("http://127.0.0.1:" + port + "/login");
        browser.submit("""
                (() => {
                  const field = document.getElementById("token");
                  field.value = "%s";
                  field.form.requestSubmit();
                })()""".formatted(AdminTestSettings.TOKEN));
        browser.open("http://127.0.0.1:" + port + path);
    }

    private String milestone(Seeded project) {
        milestones.add(project.project(), "2.0.0", null);
        return milestones.list(project.project(), true).getFirst().id();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UI-0154")
    @Test
    @DisplayName("the menu of a milestone opens, moves and closes with the keyboard, and the focus comes back to its button, also from the dialog that the menu opened")
    void theMenuOfARowIsUsedWithTheKeyboard() throws Exception {
        Seeded project = seeds.project();
        milestone(project);
        try (DevToolsBrowser browser = chrome.page(1280, 800)) {
            open(browser, "/milestones?project=" + project.project());
            assertThat(browser.evaluate(ROW).get("expanded").asString()).isEqualTo("false");

            browser.evaluate("document.querySelector('.cell-menu [popovertarget]').focus()");
            browser.press(Key.ARROW_DOWN);
            JsonNode opened = browser.evaluate(ROW);
            assertThat(opened.get("open").asBoolean()).as("the menu is open").isTrue();
            assertThat(opened.get("expanded").asString()).isEqualTo("true");
            assertThat(opened.get("focus").asString()).as("the first action has the focus").isEqualTo("Edit");
            browser.press(Key.ARROW_DOWN);
            assertThat(browser.evaluate(ROW).get("focus").asString()).isEqualTo("Close…");
            browser.press(Key.ESCAPE);
            JsonNode closed = browser.evaluate(ROW);
            assertThat(closed.get("open").asBoolean()).as("Escape closes the menu").isFalse();
            assertThat(closed.get("onButton").asBoolean()).as("the focus is back on the button").isTrue();

            browser.press(Key.ENTER);
            browser.press(Key.ENTER);
            JsonNode editing = browser.evaluate(ROW);
            assertThat(editing.get("editing").asBoolean()).as("Edit opens its dialog").isTrue();
            assertThat(editing.get("name").asString()).isEqualTo("2.0.0");
            browser.press(Key.ESCAPE);
            JsonNode back = browser.evaluate(ROW);
            assertThat(back.get("editing").asBoolean()).isFalse();
            assertThat(back.get("onButton").asBoolean()).as("the focus is back on the button of the menu").isTrue();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UI-0155")
    @Test
    @DisplayName("the link dialog offers what a number or a title finds, not what is linked already, sends only a chosen one, and the tab then shows it")
    void anExistingRecordIsFoundAndLinked() throws Exception {
        Seeded project = seeds.project();
        String milestone = milestone(project);
        String linked = seeds.issue(project, "Slow search of records");
        String free = seeds.issue(project, "Slow start of the server");
        seeds.issue(project, "Another matter");
        seeds.issue(seeds.project(), "Slow in another project");
        milestones.changeItemLink(project.project(), milestone, HistoryEntity.ISSUE, linked, true);
        try (DevToolsBrowser browser = chrome.page(1280, 800)) {
            open(browser, "/milestones/workspace?kind=issue&milestoneId=" + milestone + "&project=" + project.project());
            browser.evaluate("document.querySelector('[data-modal-open=modal-milestone-link]').focus()");
            browser.press(Key.ENTER);
            assertThat(browser.evaluate("document.activeElement.id").asString()).isEqualTo("milestone-link-search");
            JsonNode found = searchSlow(browser);
            assertThat(found.get("choices").values()).extracting(JsonNode::asString)
                    .containsExactly(free, linked + " linked");
            assertThat(found.get("canSend").asBoolean()).as("nothing is chosen yet").isFalse();

            browser.press(Key.TAB);
            browser.press(Key.SPACE);
            assertThat(browser.evaluate(FOUND).get("canSend").asBoolean()).as("a record is chosen").isTrue();
            browser.evaluate("""
                    (() => { window.nextPage = new Promise((done) =>
                      document.addEventListener("veridger:page", () => done(true), { once: true })); })()""");
            browser.press(Key.ENTER);
            assertThat(browser.evaluate("window.nextPage").asBoolean()).isTrue();
            browser.settle();
            assertThat(browser.evaluate("document.querySelector('.milestone-table tbody').textContent").asString())
                    .contains(free, linked);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UI-0156")
    @Test
    @DisplayName("the select of the views shows every Korean view to its end, with its count")
    void aKoreanViewIsShownToItsEnd() throws Exception {
        Seeded project = seeds.project();
        attributes.set(project.project(), List.of(new ProjectAttrInput("test_cases", List.of("Y"), null)), null, TestOwners.OWNER);
        String milestone = milestone(project);
        try (DevToolsBrowser browser = chrome.page(1280, 800)) {
            open(browser, "ko-KR", "/milestones/workspace?kind=test_case&view=dropped&milestoneId=" + milestone + "&project="
                    + project.project());
            JsonNode views = browser.evaluate(VIEWS);
            assertThat(views.values()).extracting(view -> view.get("text").asString()).contains("충족 전에 빠짐 0");
            assertThat(views.values()).allSatisfy(view -> assertThat(view.get("fits").asBoolean()).as(view.toString()).isTrue());
        }
    }

    /** Types "slow" into the search of the dialog and waits for what it finds. */
    private static JsonNode searchSlow(DevToolsBrowser browser) {
        browser.evaluate("""
                (() => { window.found = new Promise((done) => new MutationObserver(() => done(true))
                  .observe(document.querySelector("[data-link-results]"), { childList: true })); })()""");
        browser.type("slow");
        assertThat(browser.evaluate("window.found").asBoolean()).isTrue();
        return browser.evaluate(FOUND);
    }
}
