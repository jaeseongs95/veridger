// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.filter.annotation.TypeExcludeFilters;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ContextConfiguration;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.AdminTestInfrastructure;
import org.veridger.admin.support.AdminTestSettings;
import org.veridger.admin.support.DevToolsBrowser;
import org.veridger.admin.support.DevToolsBrowser.Key;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.database.repository.TestTagRepository;
import org.veridger.domain.model.ProjectAttrInput;
import org.veridger.domain.rule.TestTagState;
import org.veridger.testing.TestOwners;
import org.veridger.testing.database.TestDatabaseScanFilter;
import org.veridger.testing.database.TestDriverRegistration;
import org.veridger.testplatform.database.ClonedDatabaseInitializer;
import tools.jackson.databind.JsonNode;

/** The tag screens in a real browser, used with the keyboard: the list of the tags and the tags to choose on a case. */
@VeridgerKind("INT")
@ContextConfiguration(initializers = {ClonedDatabaseInitializer.class, TestDriverRegistration.class})
@SpringBootTest(classes = LedgerAdminApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {AdminTestSettings.TOKEN_PROPERTY, AdminTestSettings.AGENT_TOKEN_PROPERTY,
            AdminTestSettings.INSECURE_COOKIE, AdminTestSettings.NO_GLOBAL_CAP, AdminTestSettings.QUIET_BANNER,
            AdminTestSettings.QUIET_LOG, AdminTestSettings.NO_JMX, "ledger.admin.sign-in=token"})
@TypeExcludeFilters(TestDatabaseScanFilter.class)
@Import({AdminTestInfrastructure.class, Seeds.class})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class TestTagsScriptTest {

    private static final int MANY = 300;

    /** What the edit dialog of a case shows of its tags. */
    private static final String PICKER = """
            (() => {
              const dialog = document.getElementById("modal-test-case-edit");
              const labels = [...dialog.querySelectorAll("[data-tag-option]")];
              const active = document.activeElement;
              return {
                open: dialog.open,
                asks: Boolean(dialog.querySelector("[data-dirty-confirm]")),
                search: dialog.querySelector("[data-tag-search]").value,
                shown: labels.filter((el) => el.checkVisibility()).length,
                chosen: labels.filter((el) => el.querySelector("input").checked).map((el) => el.querySelector("input").value),
                count: dialog.querySelector("[data-tag-count]").textContent,
                focus: active.id || active.value || active.dataset.modalOpen || active.tagName,
                over: document.documentElement.scrollWidth - window.innerWidth
              };
            })()""";

    @LocalServerPort
    private int port;
    @Autowired
    private Seeds seeds;
    @Autowired
    private ProjectAttributeService attributes;
    @Autowired
    private GrantService grants;
    @Autowired
    private TestTagRepository tags;
    @Autowired
    private JdbcClient jdbc;

    /** The one browser of the tests; each page has cookies, storage and a cache of its own in it. */
    @AutoClose
    private final DevToolsBrowser chrome;

    TestTagsScriptTest(@TempDir Path work) throws Exception {
        chrome = DevToolsBrowser.start(work, 1280, 800);
    }

    private Seeded testsProject() {
        Seeded project = seeds.project();
        attributes.set(project.project(), List.of(new ProjectAttrInput("test_cases", List.of("Y"), null)), null,
                TestOwners.OWNER);
        return project;
    }

    /** A tag SLOW of the project, named "Slow test". */
    private void slowTag(Seeded project) {
        tags.insert(new TestTagRepository.Tag(project.project(), "SLOW", "Slow test", TestTagState.ACTIVE, 0, "user:owner",
                Instant.parse("2026-12-23T00:00:00Z")));
    }

    private void signIn(DevToolsBrowser browser, String language) {
        browser.setLanguage(language, language);
        browser.open("http://127.0.0.1:" + port + "/login");
        browser.submit("""
                (() => {
                  const field = document.getElementById("token");
                  field.value = "%s";
                  field.form.requestSubmit();
                })()""".formatted(AdminTestSettings.TOKEN));
    }

    private static void focus(DevToolsBrowser browser, String selector) {
        assertThat(browser.evaluate("""
                (() => {
                  const el = document.querySelector('%s');
                  el.focus();
                  return document.activeElement === el;
                })()""".formatted(selector)).asBoolean()).as("%s takes the focus", selector).isTrue();
    }

    /** Presses a key that sends a form and waits for the page that answers it. */
    private static void send(DevToolsBrowser browser, Key key) {
        browser.evaluate("""
                (() => { window.nextPage = new Promise((done) =>
                  document.addEventListener("veridger:page", () => done(true), { once: true })); })()""");
        browser.press(key);
        assertThat(browser.evaluate("""
                Promise.race([window.nextPage, new Promise((done) => setTimeout(() => done(false), 20000))])""").asBoolean())
                .as("the page that answers the form").isTrue();
        browser.settle();
    }

    private static String text(DevToolsBrowser browser, String script) {
        return browser.evaluate(script).asString();
    }

    /** Replaces the text of the focused input as a person does who selects all of it. */
    private static void retype(DevToolsBrowser browser, String text) {
        browser.evaluate("document.activeElement.select()");
        browser.type(text);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9782")
    @Test
    @DisplayName("the owner adds, renames and retires a tag with the keyboard alone: a wrong code is not sent, a refused form puts the focus on the input that is wrong with the typed text kept, and a retired tag is told")
    void theTagsAreKeptWithTheKeyboard() throws Exception {
        Seeded project = testsProject();
        String focused = "document.activeElement.id + '=' + document.activeElement.value";
        try (DevToolsBrowser browser = chrome.page(1280, 800)) {
            signIn(browser, "en-US");
            browser.open("http://127.0.0.1:" + port + "/tests?project=" + project.project());

            focus(browser, "main [data-modal-open=\"modal-test-tags\"]");
            browser.press(Key.ENTER);
            assertThat(text(browser, "document.activeElement.id")).as("the focus in the dialog").isEqualTo("tag-code");
            browser.type("smoke");
            browser.press(Key.TAB);
            browser.type("Smoke test");
            browser.press(Key.ENTER);
            assertThat(text(browser, focused)).as("the browser stops a code of another form").isEqualTo("tag-code=smoke");
            assertThat(tags.active(project.project())).isEmpty();
            retype(browser, "SMOKE");
            send(browser, Key.ENTER);
            assertThat(text(browser, "document.querySelector('.version-list li').innerText")).contains("Smoke test", "SMOKE", "Active");
            assertThat(text(browser, "document.querySelector('dialog[open] .alert-success').innerText")).isEqualTo("Tag SMOKE added.");

            slowTag(project);
            browser.reload();
            assertThat(text(browser, "document.activeElement.id")).isEqualTo("tag-code");
            browser.type("OTHER");
            browser.press(Key.TAB);
            browser.type("Slow test");
            send(browser, Key.ENTER);
            assertThat(text(browser, focused)).as("the focus after a name that is taken").isEqualTo("tag-name=Slow test");
            assertThat(text(browser, "document.getElementById('tag-code').value")).isEqualTo("OTHER");
            assertThat(text(browser, "document.getElementById(document.activeElement.getAttribute('aria-describedby').split(' ')[1]).innerText"))
                    .isEqualTo("This project already has a tag with this name.");

            focus(browser, ".version-list li:nth-child(2) summary");
            browser.press(Key.ENTER);
            browser.press(Key.TAB);
            retype(browser, "Slow test");
            send(browser, Key.ENTER);
            assertThat(text(browser, focused)).as("the focus after a rename to a name that is taken")
                    .isEqualTo("tag-rename-1=Slow test");
            retype(browser, "Quick check");
            send(browser, Key.ENTER);
            assertThat(text(browser, "document.querySelector('.version-list li:nth-child(2)').innerText")).contains("Quick check", "SMOKE");

            focus(browser, ".version-list li:nth-child(2) button[name=\"state\"]");
            send(browser, Key.SPACE);
            assertThat(text(browser, "document.querySelector('.version-list li:nth-child(2)').innerText")).contains("Retired", "Use again");
            assertThat(text(browser, "document.querySelector('dialog[open] .alert-success').innerText")).isEqualTo("Tag SMOKE retired.");
            browser.press(Key.ESCAPE);
            assertThat(text(browser, "String(document.querySelector('dialog[open]')) + document.activeElement.dataset.modalOpen"))
                    .as("the focus after the dialog").isEqualTo("nullmodal-test-tags");
            assertThat(browser.runtimeExceptions()).isEmpty();
            assertThat(browser.cspViolations()).isEmpty();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9783")
    @ParameterizedTest
    @CsvSource({"en-US, 1280, false, '1 chosen, 300 of 300 shown', '2 chosen, 10 of 300 shown'",
        "ko-KR, 390, true, '1개 선택, 300개 중 300개 표시', '2개 선택, 300개 중 10개 표시'"})
    @DisplayName("among some hundred tags the owner finds one by name and chooses it with the keyboard: the search sends nothing and is no edit, a Korean syllable that is being composed narrows nothing yet, and the focus goes back to the button of the dialog")
    void aTagIsFoundAmongHundreds(String language, int width, boolean mobile, String before, String after)
            throws Exception {
        Seeded project = testsProject();
        jdbc.sql("""
                INSERT INTO test_tag (project_id, tag_code, name, state, version, created_by, created_at)
                SELECT :project, 'T' || lpad(n::text, 3, '0'), '시험 묶음 ' || lpad(n::text, 3, '0'), 'ACTIVE', 0, 'user:owner',
                       TIMESTAMP '2026-12-23 00:00:00'
                FROM generate_series(0, :last) AS n""").param("project", project.project()).param("last", MANY - 1).update();
        grants.grant(new GrantCommand(Seeds.AUTHOR, project.project(), List.of("test_sync"), null, null), TestOwners.OWNER);
        seeds.milestone(project, "2026.12");
        String caseId = seeds.testCase(project, "MANUAL", "Case with a tag", "2026.12");
        tags.attach(List.of(new TestTagRepository.CaseTag(project.project(), caseId, "T250")));
        try (DevToolsBrowser browser = chrome.page(width, 800)) {
            browser.setViewport(width, 800, mobile);
            signIn(browser, language);
            browser.open("http://127.0.0.1:" + port + "/tests/" + caseId);
            focus(browser, "main [data-modal-open=\"modal-test-case-edit\"]");
            browser.press(Key.ENTER);
            JsonNode opened = browser.evaluate(PICKER);
            assertThat(opened.path("focus").asString()).isEqualTo("edit-tc-title");
            assertThat(opened.path("count").asString()).isEqualTo(before);
            assertThat(opened.path("over").asInt()).as("horizontal overflow").isLessThanOrEqualTo(0);
            assertThat(text(browser, "document.querySelector('#modal-test-case-edit [data-tag-option] input').value"))
                    .as("the chosen tag comes first").isEqualTo("T250");

            focus(browser, "#edit-tc-tags-search");
            browser.evaluate("""
                    (() => {
                      const input = document.activeElement;
                      input.dispatchEvent(new CompositionEvent("compositionstart", { bubbles: true }));
                      input.value = "ㅁ";
                      input.dispatchEvent(new InputEvent("input", { bubbles: true, isComposing: true }));
                    })()""");
            assertThat(browser.evaluate(PICKER).path("shown").asInt()).as("while a syllable is composed").isEqualTo(MANY);
            browser.evaluate("""
                    (() => {
                      const input = document.activeElement;
                      input.value = "묶음 29";
                      input.dispatchEvent(new CompositionEvent("compositionend", { bubbles: true }));
                    })()""");
            browser.press(Key.ENTER);
            JsonNode found = browser.evaluate(PICKER);
            assertThat(found.path("shown").asInt()).isEqualTo(10);
            assertThat(found.path("open").asBoolean()).as("Enter in the search sends nothing").isTrue();

            browser.press(Key.ESCAPE);
            JsonNode closed = browser.evaluate(PICKER);
            assertThat(closed.path("open").asBoolean()).as("a search alone is no unsaved edit").isFalse();
            assertThat(closed.path("focus").asString()).isEqualTo("modal-test-case-edit");
            browser.press(Key.ENTER);
            JsonNode again = browser.evaluate(PICKER);
            assertThat(again.path("shown").asInt()).as("a dialog that opens again shows every tag").isEqualTo(MANY);
            assertThat(again.path("count").asString()).isEqualTo(before);

            focus(browser, "#edit-tc-tags-search");
            browser.type("t29");
            browser.press(Key.TAB);
            // the scrolling list of the tags may take the focus before its first checkbox does
            if (!"T290".equals(browser.evaluate(PICKER).path("focus").asString())) {
                browser.press(Key.TAB);
            }
            browser.press(Key.SPACE);
            JsonNode chosen = browser.evaluate(PICKER);
            assertThat(chosen.path("focus").asString()).isEqualTo("T290");
            assertThat(chosen.path("count").asString()).isEqualTo(after);
            assertThat(chosen.path("chosen")).extracting(JsonNode::asString).containsExactly("T250", "T290");
            browser.press(Key.ESCAPE);
            assertThat(browser.evaluate(PICKER).path("asks").asBoolean()).as("a chosen tag is an unsaved edit").isTrue();

            focus(browser, "#modal-test-case-edit form button[type=\"submit\"]");
            send(browser, Key.ENTER);
            assertThat(tags.tagsOfCases(project.project(), List.of(caseId)).get(caseId))
                    .extracting(TestTagRepository.Tag::code).containsExactly("T250", "T290");
            assertThat(browser.runtimeExceptions()).isEmpty();
            assertThat(browser.cspViolations()).isEmpty();
            assertThat(browser.consoleErrors()).isEmpty();
        }
    }
}
