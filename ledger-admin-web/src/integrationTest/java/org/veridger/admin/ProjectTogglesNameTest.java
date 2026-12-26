// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.stream.StreamSupport;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.AdminServerTest;
import org.veridger.admin.support.AdminTestSettings;
import org.veridger.admin.support.DevToolsBrowser;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.admin.support.TestBrowser;
import org.veridger.application.admin.ProjectService;
import org.veridger.application.admin.ProjectService.ActiveCommand;
import org.veridger.database.repository.DefaultProjectRepository;
import org.veridger.testing.TestOwners;
import org.veridger.testplatform.database.TestSql;
import tools.jackson.databind.JsonNode;

/**
 * What a real browser tells a screen reader about the switches in the row of a project: the name that it computes and whether the
 * switch is pressed, beside the text that the switch shows.
 */
@VeridgerKind("INT")
@AdminServerTest
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@RequiredArgsConstructor
class ProjectTogglesNameTest {

    /** The default, the active and the verification switch of a project, in the order of the columns. */
    private static final String SWITCHES = "form:has(> input[name='id'][value='%s']) > .project-toggle-btn";

    /** A switch as a screen reader gets it. */
    private record Switch(String role, String name, String pressed) {

        private static Switch of(JsonNode node) {
            String pressed = StreamSupport.stream(node.path("properties").spliterator(), false)
                    .filter(property -> "pressed".equals(property.path("name").asString()))
                    .map(property -> property.path("value").path("value").asString()).findFirst().orElse("none");
            return new Switch(node.path("role").path("value").asString(), node.path("name").path("value").asString(), pressed);
        }
    }

    @LocalServerPort
    private int port;
    private final Seeds seeds;
    private final ProjectService projects;
    private final DefaultProjectRepository defaultProject;
    private final TestSql jdbc;

    /** The browser of the tests. */
    @RegisterExtension
    private final TestBrowser chrome = TestBrowser.ofPages(1280, 800);

    @AfterEach
    void noDefaultProject() {
        jdbc.inTransaction(() -> defaultProject.setDefaultProjectId(null));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10280")
    @ParameterizedTest
    @CsvSource({"en-US, Default, Active, Verification, Required", "ko-KR, 대표, 사용, 완료 검증, 필수"})
    @DisplayName("each switch of a project keeps one name, the project and the text that it shows, whether it is on or off, and only its "
            + "pressed state tells which it is")
    void aSwitchHasOneNameAndTellsItsState(String language, String isDefault, String active, String verification, String required)
            throws Exception {
        Seeded on = seeds.project();
        seeds.requireVerification(on);
        jdbc.inTransaction(() -> defaultProject.setDefaultProjectId(on.project()));
        Seeded off = seeds.project();
        projects.setActive(new ActiveCommand(off.project(), false, versionOf(off)), TestOwners.OWNER);

        try (DevToolsBrowser browser = chrome.get().page(1280, 800)) {
            browser.setLanguage(language, language);
            signIn(browser);
            browser.open("http://127.0.0.1:" + port + "/projects");
            // the list leaves out the projects that are not used until it is asked for them
            browser.evaluate("document.getElementById('project-active-only').click()");

            for (Seeded project : List.of(on, off)) {
                String pressed = Boolean.toString(project == on);
                String name = project.code();
                String switches = SWITCHES.formatted(project.project());
                assertThat(shown(browser, switches + " .badge")).containsExactly(isDefault, active, required);
                assertThat(browser.accessibleNodes(switches)).extracting(Switch::of).containsExactly(
                        new Switch("button", name + " " + isDefault, pressed), new Switch("button", name + " " + active, pressed),
                        new Switch("button", name + " " + verification + " " + required, pressed));
            }
        }
    }

    private long versionOf(Seeded project) {
        return jdbc.sql("SELECT version FROM project WHERE id = :id").param("id", project.project()).query(Long.class).single();
    }

    /** The texts of the elements that match {@code selector}. */
    private static List<String> shown(DevToolsBrowser browser, String selector) {
        JsonNode texts = browser.evaluate(
                "[...document.querySelectorAll(\"%s\")].map((el) => el.textContent.trim())".formatted(selector));
        return StreamSupport.stream(texts.spliterator(), false).map(JsonNode::asString).toList();
    }

    private void signIn(DevToolsBrowser browser) {
        browser.open("http://127.0.0.1:" + port + "/login");
        browser.submit("""
                (() => {
                  const field = document.getElementById("token");
                  field.value = "%s";
                  field.form.requestSubmit();
                })()""".formatted(AdminTestSettings.TOKEN));
    }
}
