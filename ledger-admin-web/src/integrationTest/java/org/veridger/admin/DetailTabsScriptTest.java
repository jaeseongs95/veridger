// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.ScenarioResults;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.StaticAssets;
import org.veridger.admin.support.TestBrowser;
import org.veridger.application.write.AdrSaveCommand;
import org.veridger.application.write.AdrSaveCommand.LinkInput;
import org.veridger.application.write.AdrService;
import org.veridger.application.write.LinkCommand;
import org.veridger.application.write.LinkService;
import org.veridger.application.write.RecordDeliverableCommand;
import org.veridger.application.write.RecordDeliverableService;
import tools.jackson.databind.JsonNode;

/** The tabs of the long parts of a detail page, in a real browser (as {@link VerificationScriptTest}). */
@VeridgerKind("INT")
@AdminTest
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@RequiredArgsConstructor
class DetailTabsScriptTest {

    /** What the tab group shows: its tabs, their wiring and the panels that are shown. */
    private static final String STATE = """
            const state = () => {
              const tabs = [...document.querySelectorAll(".section-tabs [role='tab']")];
              const panels = [...document.querySelectorAll("[data-tabs] > [data-tab-label]")];
              return {
                lists: document.querySelectorAll("[role='tablist']").length,
                ids: panels.map((panel) => panel.id),
                selected: tabs.filter((tab) => tab.getAttribute("aria-selected") === "true").map((tab) => tab.id),
                reachable: tabs.filter((tab) => tab.tabIndex === 0).map((tab) => tab.id),
                shown: panels.filter((panel) => !panel.hidden && panel.offsetParent !== null).map((panel) => panel.id),
                wired: tabs.length === panels.length && tabs.every((tab, at) =>
                  tab.getAttribute("aria-controls") === panels[at].id && panels[at].getAttribute("role") === "tabpanel"
                  && panels[at].getAttribute("aria-labelledby") === tab.id && tab.textContent === panels[at].dataset.tabLabel),
                hash: window.location.hash,
                focus: document.activeElement.id,
                entries: window.history.length
              };
            };
            const press = (key) => document.activeElement.dispatchEvent(
              new KeyboardEvent("keydown", { key, bubbles: true, cancelable: true }));
            const tick = () => new Promise((resolve) => { setTimeout(resolve, 50); });
            const results = { pageErrors: window.pageErrors };
            const done = () => {
              const out = document.createElement("pre");
              out.id = "tab-results";
              out.textContent = JSON.stringify(results);
              document.body.appendChild(out);
            };
            """;

    private final MockMvc mvc;
    private final Seeds seeds;
    private final AdrService adrs;
    private final RecordDeliverableService deliverables;
    private final LinkService links;

    @RegisterExtension
    private final TestBrowser browser = TestBrowser.ofFiles(List.of(StaticAssets.THEME, StaticAssets.MODULES));

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-NEW-d29-1")
    @Test
    @DisplayName("the parts of a task page become tabs with their roles wired, one shown at a time; arrows, Home and End move and "
            + "activate them with a roving tab stop, and the choice is written into the address without a new history entry")
    void keysMoveAndActivateTheTabs() throws Exception {
        String html = html("/tasks/detail?id=" + seeds.task(seeds.project(), "Task with long parts"));

        JsonNode result = run(html, "", """
                results.start = state();
                document.getElementById("task-purpose-tab").focus();
                press("ArrowRight");
                results.right = state();
                press("ArrowLeft");
                press("ArrowLeft");
                results.wrapped = state();
                press("Home");
                results.home = state();
                press("End");
                results.end = state();
                document.getElementById("task-success-tab").click();
                results.clicked = state();
                done();
                """, 1280);

        JsonNode start = result.get("start");
        List<String> ids = texts(start.get("ids"));
        assertThat(ids).startsWith("task-purpose", "task-success").endsWith("task-recent");
        assertThat(start.get("lists").asInt()).isEqualTo(1);
        assertThat(start.get("wired").asBoolean()).isTrue();
        assertThat(texts(start.get("shown"))).containsExactly("task-purpose");
        assertThat(texts(start.get("selected"))).containsExactly("task-purpose-tab");
        assertThat(texts(start.get("reachable"))).containsExactly("task-purpose-tab");
        assertThat(start.get("hash").asString()).isEmpty();
        assertTab(result.get("right"), "task-success");
        assertTab(result.get("wrapped"), "task-recent");
        assertTab(result.get("home"), "task-purpose");
        assertTab(result.get("end"), "task-recent");
        assertThat(texts(result.get("clicked").get("shown"))).containsExactly("task-success");
        assertThat(result.get("clicked").get("hash").asString()).isEqualTo("#task-success");
        assertThat(result.get("clicked").get("entries").asInt()).isEqualTo(start.get("entries").asInt());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-NEW-d30-1")
    @Test
    @DisplayName("the symptom, the root cause, the deliverables, the observed cases, the links and the recent changes of an issue "
            + "page are tabs, one shown at a time")
    void thePartsOfAnIssueAreTabs() throws Exception {
        Seeds.Seeded project = seeds.project();
        String issue = seeds.issue(project, "Issue with long parts");
        seeds.observe(issue, "seen once", "https://evidence.example/1");
        deliverables.recordDeliverable(Seeds.AUTHOR, new RecordDeliverableCommand(UUID.randomUUID().toString(), "issue", issue,
                "code_change", "a".repeat(40), Seeds.REASON, "repo/fix", "fix", null, null, null, false,
                seeds.archivedAttachment()));
        links.link(Seeds.AUTHOR, new LinkCommand(UUID.randomUUID().toString(), "issue_task", issue,
                seeds.task(project, "Task of the issue"), Seeds.REASON, false));
        String html = html("/issues/" + issue);

        JsonNode result = run(html, "", """
                results.start = state();
                document.getElementById("issue-cause-tab").click();
                results.clicked = state();
                done();
                """, 1280);

        assertThat(texts(result.get("start").get("ids"))).containsExactly("issue-symptom", "issue-cause", "issue-deliverables",
                "issue-cases", "issue-links", "issue-recent");
        assertThat(result.get("start").get("wired").asBoolean()).isTrue();
        assertThat(texts(result.get("start").get("shown"))).containsExactly("issue-symptom");
        assertThat(texts(result.get("clicked").get("shown"))).containsExactly("issue-cause");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-NEW-d30-2")
    @Test
    @DisplayName("the four parts, the supersede chain, the related records and the recent changes of a decision record are tabs; "
            + "the address opens the chain, and the read-only notice stays above the tabs")
    void thePartsOfADecisionRecordAreTabs() throws Exception {
        Seeds.Seeded project = seeds.project();
        String html = html("/adrs/" + adr(project, List.of(new LinkInput("issue", seeds.issue(project, "Linked"), null))));

        JsonNode result = run(html, "window.location.hash = \"#adr-chain\";", """
                results.load = state();
                results.notice = document.querySelector(".adr-read-only").offsetParent !== null;
                done();
                """, 1280);

        assertThat(texts(result.get("load").get("ids"))).containsExactly("adr-context", "adr-decision", "adr-alternatives",
                "adr-consequences", "adr-chain", "adr-links", "adr-recent");
        assertThat(result.get("load").get("wired").asBoolean()).isTrue();
        assertThat(texts(result.get("load").get("shown"))).containsExactly("adr-chain");
        assertThat(result.get("notice").asBoolean()).isTrue();
    }

    private String adr(Seeds.Seeded project, List<LinkInput> linked) {
        return adrs.save(Seeds.AUTHOR, new AdrSaveCommand(UUID.randomUUID().toString(), null, null, project.project(),
                "Decision with long parts", "the context", "the decision", null, null, null, null, "ACCEPTED", null, null,
                linked, Seeds.REASON)).id();
    }

    private static void assertTab(JsonNode state, String panel) {
        assertThat(texts(state.get("shown"))).containsExactly(panel);
        assertThat(texts(state.get("selected"))).containsExactly(panel + "-tab");
        assertThat(texts(state.get("reachable"))).containsExactly(panel + "-tab");
        assertThat(state.get("focus").asString()).isEqualTo(panel + "-tab");
        assertThat(state.get("hash").asString()).isEqualTo("#" + panel);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-NEW-d29-2")
    @Test
    @DisplayName("a fragment of the address opens the panel it names, or the panel that holds the element it names, on load and "
            + "when it changes")
    void theAddressOpensItsPanel() throws Exception {
        String html = html("/specs/detail?id=" + seeds.spec(seeds.project(), "Spec with long parts"));
        String named = """
                results.load = state();
                window.location.hash = "#spec-recent";
                await tick();
                results.changed = state();
                const inside = document.createElement("p");
                inside.id = "inside-acceptance";
                document.getElementById("spec-acceptance").appendChild(inside);
                window.location.hash = "#inside-acceptance";
                await tick();
                results.inside = state();
                done();
                """;

        JsonNode result = run(html, "window.location.hash = \"#spec-acceptance\";", named, 1280);

        assertThat(texts(result.get("load").get("shown"))).containsExactly("spec-acceptance");
        assertThat(texts(result.get("changed").get("shown"))).containsExactly("spec-recent");
        assertThat(texts(result.get("inside").get("shown"))).containsExactly("spec-acceptance");
        assertThat(result.get("inside").get("hash").asString()).isEqualTo("#inside-acceptance");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-NEW-d29-3")
    @Test
    @DisplayName("a panel with a refused form is opened before the one the address names, and a form that could not be sent "
            + "shows its panel")
    void aRefusedFormShowsItsPanel() throws Exception {
        String html = html("/tasks/detail?id=" + seeds.task(seeds.project(), "Task with a refused form"))
                .replace("id=\"task-success\"", "id=\"task-success\" data-probe")
                .replaceFirst("(<section[^>]*data-probe[^>]*>)",
                        "$1<form id=\"probe\"><p role=\"alert\" data-refusal>Refused</p></form>");

        JsonNode result = run(html, "window.location.hash = \"#task-recent\";", """
                results.load = state();
                document.getElementById("task-purpose-tab").click();
                document.getElementById("probe").dispatchEvent(new CustomEvent("veridger:write-failed", { bubbles: true }));
                results.failed = state();
                done();
                """, 1280);

        assertThat(texts(result.get("load").get("shown"))).containsExactly("task-success");
        assertThat(texts(result.get("failed").get("shown"))).containsExactly("task-success");
        assertThat(texts(result.get("failed").get("selected"))).containsExactly("task-success-tab");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-NEW-d29-4")
    @Test
    @DisplayName("a partial update takes the tabs apart and builds them once again, and the same page keeps the chosen tab "
            + "though its new address has no fragment")
    void aPartialUpdateBuildsTheTabsAgain() throws Exception {
        String html = html("/tasks/detail?id=" + seeds.task(seeds.project(), "Task drawn again"));

        JsonNode result = run(html, "", """
                document.getElementById("task-success-tab").click();
                document.dispatchEvent(new Event("veridger:before-page"));
                results.apart = state();
                results.apartRoles = document.querySelectorAll("[role='tabpanel']").length;
                window.history.replaceState(null, "", window.location.pathname);
                document.dispatchEvent(new Event("veridger:page"));
                document.dispatchEvent(new Event("veridger:address"));
                results.again = state();
                done();
                """, 1280);

        JsonNode apart = result.get("apart");
        assertThat(apart.get("lists").asInt()).isZero();
        assertThat(result.get("apartRoles").asInt()).isZero();
        assertThat(texts(apart.get("shown"))).containsExactlyElementsOf(texts(apart.get("ids")));
        assertThat(result.get("again").get("lists").asInt()).isEqualTo(1);
        assertThat(texts(result.get("again").get("shown"))).containsExactly("task-success");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-NEW-d29-5")
    @Test
    @DisplayName("without the script the pages show every part one after another: the server sends each panel with its label, "
            + "none hidden and no tab")
    void withoutTheScriptEveryPartIsShown() throws Exception {
        Seeds.Seeded project = seeds.project();
        for (String[] page : List.of(
                new String[] {"/tasks/detail?id=" + seeds.task(project, "Plain task"), "task-purpose", "task-success",
                        "task-recent"},
                new String[] {"/specs/detail?id=" + seeds.spec(project, "Plain spec"), "spec-summary", "spec-acceptance",
                        "spec-recent"},
                new String[] {"/issues/" + seeds.issue(project, "Plain issue"), "issue-symptom", "issue-cause",
                        "issue-recent"},
                new String[] {"/adrs/" + adr(project, List.of()), "adr-context", "adr-decision", "adr-alternatives",
                        "adr-consequences", "adr-chain", "adr-recent"})) {
            String html = html(page[0]);
            assertThat(html).contains("data-tabs=\"Sections of this record\"").doesNotContain("role=\"tab\"", "role=\"tablist\"");
            int at = 0;
            for (int i = 1; i < page.length; i++) {
                var panel = Pattern.compile("<(section|div)[^>]*id=\"" + page[i] + "\"[^>]*>").matcher(html);
                assertThat(panel.find(at)).as("%s after the parts before it", page[i]).isTrue();
                assertThat(panel.group()).contains("data-tab-label=\"").doesNotContain("hidden");
                at = panel.end();
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-NEW-d29-6")
    @ParameterizedTest
    @ValueSource(ints = {390, 640, 1280})
    @DisplayName("the row of tabs wraps inside itself: the page never scrolls sideways, also in the window of a zoom of 200%")
    void theTabsNeverWidenThePage(int width) throws Exception {
        String html = html("/specs/detail?id=" + seeds.spec(seeds.project(), "Spec on a narrow screen"));

        JsonNode result = run(html, "", """
                const list = document.querySelector(".section-tabs");
                results.page = document.documentElement.scrollWidth - document.documentElement.clientWidth;
                results.row = list.scrollWidth - list.clientWidth;
                done();
                """, width);

        assertThat(result.get("page").asInt()).isLessThanOrEqualTo(0);
        assertThat(result.get("row").asInt()).isLessThanOrEqualTo(0);
    }

    private String html(String uri) throws Exception {
        Browser owner = Browser.signedIn(mvc);
        return owner.perform(owner.get(uri).header(HttpHeaders.ACCEPT_LANGUAGE, "en")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
    }

    /** Opens the page: {@code before} runs before its scripts, {@code scenario} after them. */
    private JsonNode run(String html, String before, String scenario, int width) throws Exception {
        Path folder = browser.folder();
        Files.writeString(folder.resolve("before.js"), """
                "use strict";
                window.pageErrors = [];
                window.addEventListener("error", (event) => { window.pageErrors.push(String(event.message)); });
                """ + before + "\n");
        Files.writeString(folder.resolve("scenario.js"), "\"use strict\";\nwindow.addEventListener(\"load\", async () => {\n"
                + STATE + "try {\n" + scenario + """
                  } catch (failure) {
                    results.scenarioError = String((failure && failure.stack) || failure);
                    done();
                  }
                });
                """);
        String page = StaticAssets.relative(html)
                .replaceFirst("<head>", "<head><script src=\"before.js\"></script>")
                .replace("</body>", "<script src=\"scenario.js\" defer></script></body>");
        Path file = folder.resolve("page.html");
        Files.writeString(file, page);
        return ScenarioResults.of(browser.get(), file, "tab-results", "the scenario", width, 800);
    }

    private static List<String> texts(JsonNode array) {
        List<String> values = new ArrayList<>();
        array.forEach(node -> values.add(node.asString()));
        return values;
    }
}
