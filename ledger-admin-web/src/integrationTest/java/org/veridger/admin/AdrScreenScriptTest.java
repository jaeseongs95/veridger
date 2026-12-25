// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.web.servlet.MockMvc;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.DevToolsBrowser;
import org.veridger.admin.support.ScenarioResults;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.StaticAssets;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.application.write.AdrSaveCommand;
import org.veridger.application.write.AdrService;
import tools.jackson.databind.JsonNode;

/**
 * ADR-34 to ADR-36: the decision record pages in a real browser engine, on the pages the application renders (MockMvc, an owner
 * session), saved with the scripts and styles of the application and opened from the disk by a headless Chrome or Edge in a frame
 * of the size of a desktop (1280 x 800) or of a phone (390 x 844). The scenario measures the page and reads the keyboard order; it
 * sends nothing. The browser is looked up as in {@link MilestoneDialogScriptTest}; the test fails, it is not skipped, when
 * there is none.
 */
@VeridgerKind("INT")
@AdminTest
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@RequiredArgsConstructor
class AdrScreenScriptTest {

    private static final List<String> SCRIPTS = List.of(StaticAssets.THEME, StaticAssets.MODULES);

    private static final String BEFORE = """
            "use strict";
            window.adr = { errors: [] };
            window.addEventListener("error", (event) => { window.adr.errors.push(String(event.message)); });
            window.fetch = () => new Promise(() => {});
            window.addEventListener("submit", (event) => { event.preventDefault(); });
            window.adr.q = (selector) => document.querySelector(selector);
            window.adr.shown = (element) => !!element && element.getClientRects().length > 0
              && getComputedStyle(element).visibility !== "hidden";
            // the elements the Tab key reaches inside main, in document order (no positive tabindex is used)
            window.adr.tabbable = () => [...document.querySelectorAll(
                "#main a[href], #main button, #main input, #main select, #main textarea, #main summary, #main [tabindex]")]
              .filter((element) => element.tabIndex >= 0 && !element.disabled && window.adr.shown(element));
            // the results go to the window around the frame of the page, which writes them
            window.adr.done = (results) => {
              window.parent.postMessage(JSON.stringify(Object.assign({ pageErrors: window.adr.errors }, results)), "*");
            };
            """;

    private static final String LIST_SCENARIO = """
            const adr = window.adr;
            const wrap = adr.q(".table-wrap");
            const table = adr.q(".adrs-table");
            const rows = [...document.querySelectorAll(".adrs-table tbody tr")];
            const tabs = adr.tabbable();
            adr.done({
              width: window.innerWidth,
              tableShown: adr.shown(table),
              tableDisplay: table ? getComputedStyle(table).display : "",
              tableRole: table ? table.getAttribute("role") : "",
              cellLabelsVisible: [...document.querySelectorAll(".adrs-table .cell-label")].filter(adr.shown).length,
              duplicateCards: document.querySelectorAll(".adr-cards").length,
              linksPerRow: rows.map((row) => row.querySelectorAll("a[href]").length),
              nestedLinks: document.querySelectorAll("a a").length,
              overflow: document.documentElement.scrollWidth > window.innerWidth + 1,
              tableScroll: wrap ? wrap.scrollWidth > wrap.clientWidth + 1 : false,
              tabOrder: tabs.map((element) => element.getAttribute("href") || element.id || element.tagName)
            });
            """;

    private final MockMvc mvc;
    private final Seeds seeds;
    private final AdrService adrs;

    /** The scripts and styles of the console and the page of the test that runs, which each test writes anew. */
    private Path work;
    /** The one browser of the tests; each page has cookies, storage and a cache of its own in it. */
    @AutoClose
    private DevToolsBrowser browser;

    @BeforeAll
    void startTheBrowser(@TempDir Path work) throws Exception {
        this.work = work;
        StaticAssets.copy(work, SCRIPTS, StaticAssets.STYLES);
        browser = DevToolsBrowser.startForFiles(work.resolve("browser"), 1280, 800);
    }

    /** An accepted record that supersedes {@code supersedes} (none when null). */
    private String accepted(Seeded project, String title, @Nullable List<String> supersedes) {
        return adrs.save(Seeds.AUTHOR, new AdrSaveCommand(UUID.randomUUID().toString(), null, null, project.project(),
                title, "context of " + title, "decision of " + title, null, null, null, null, "ACCEPTED", supersedes, null,
                null, Seeds.REASON)).id();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7551")
    @Test
    @DisplayName("ADR-34: on a desktop the list is a table whose rows hold the number link and, for a superseded record, one link to its successor; the card list is hidden and nothing overflows the width")
    void desktopShowsTheTable() throws Exception {
        Seeded project = seeds.project();
        String a = accepted(project, "Old", null);
        String b = accepted(project, "New", List.of(a));
        JsonNode result = run("/adrs?project=" + project.project() + "&status=all", 1280, 800, LIST_SCENARIO);

        assertThat(result.get("width").asInt()).isEqualTo(1280);
        assertThat(result.get("tableShown").asBoolean()).isTrue();
        assertThat(result.get("tableDisplay").asString()).isEqualTo("table");
        assertThat(result.get("tableRole").asString()).isEqualTo("table");
        assertOneTableWithoutOverflow(result);
        assertThat(texts(result.get("tabOrder"))).containsSubsequence("/adrs/" + b, "/adrs/" + a, "/adrs/" + b);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7552")
    @Test
    @DisplayName("ADR-35: on a phone the single adaptive table renders as stacked row cards with visible column labels and no horizontal overflow")
    void phoneShowsTheCards() throws Exception {
        Seeded project = seeds.project();
        String a = accepted(project, "Old", null);
        accepted(project, "New", List.of(a));
        JsonNode result = run("/adrs?project=" + project.project() + "&status=all", 390, 844, LIST_SCENARIO);

        assertThat(result.get("width").asInt()).isEqualTo(390);
        assertThat(result.get("tableShown").asBoolean()).isTrue();
        assertThat(result.get("tableDisplay").asString()).isEqualTo("block");
        assertThat(result.get("tableRole").asString()).isEqualTo("table");
        assertThat(result.get("cellLabelsVisible").asInt()).isPositive();
        assertOneTableWithoutOverflow(result);
    }

    /**
     * The list is one table (no second set of cards) whose rows hold one and two links, none of them nested, and the page
     * scrolls neither sideways nor inside the table.
     */
    private static void assertOneTableWithoutOverflow(JsonNode result) {
        assertThat(result.get("duplicateCards").asInt()).isZero();
        assertThat(ints(result.get("linksPerRow"))).containsExactly(1, 2);
        assertThat(result.get("nestedLinks").asInt()).isZero();
        assertThat(result.get("overflow").asBoolean()).isFalse();
        assertThat(result.get("tableScroll").asBoolean()).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7553")
    @Test
    @DisplayName("ADR-36: with the keyboard, the detail of a record in a long chain reaches the warning link, the chain links and the summary that unfolds the whole chain in reading order; the summary opens the chain when it is activated, and the record itself is marked aria-current and is no link")
    void keyboardReachesTheChain() throws Exception {
        Seeded project = seeds.project();
        String r1 = accepted(project, "R1", null);
        String r2 = accepted(project, "R2", List.of(r1));
        String r3 = accepted(project, "R3", List.of(r2));
        String r4 = accepted(project, "R4", List.of(r3));
        String r5 = accepted(project, "R5", List.of(r4));
        String r6 = accepted(project, "R6", List.of(r5));
        JsonNode result = run("/adrs/" + r3, 1280, 800, """
                const adr = window.adr;
                const summary = adr.q("#adr-chain details summary");
                const tabs = adr.tabbable().map((element) => element.getAttribute("href") || element.tagName);
                summary.focus();
                const focused = document.activeElement === summary;
                summary.click();
                const near = [...document.querySelectorAll("#adr-chain > ol.adr-chain > li")];
                adr.done({
                  tabs: tabs,
                  focused: focused,
                  opened: adr.q("#adr-chain details").open,
                  near: near.map((li) => li.querySelector(".code").textContent),
                  current: near.filter((li) => li.getAttribute("aria-current") === "true")
                    .map((li) => li.querySelector(".code").tagName),
                  all: [...document.querySelectorAll("#adr-chain details li .code")].map((id) => id.textContent),
                  warning: adr.q(".adr-superseded").getAttribute("role")
                });
                """);

        assertThat(texts(result.get("near"))).containsExactly(r1, r2, r3, r4, r5);
        assertThat(texts(result.get("current"))).containsExactly("SPAN");
        assertThat(texts(result.get("all"))).as("the whole chain in reading order").containsExactly(r1, r2, r3, r4, r5, r6);
        assertThat(result.get("warning").asString()).isEqualTo("note");
        assertThat(result.get("focused").asBoolean()).isTrue();
        assertThat(result.get("opened").asBoolean()).isTrue();
        assertThat(texts(result.get("tabs"))).containsSubsequence("/adrs/" + r4, "/adrs/" + r1, "/adrs/" + r2,
                "/adrs/" + r4, "/adrs/" + r5, "SUMMARY").doesNotContain("/adrs/" + r3);
    }

    private JsonNode run(String uri, int width, int height, String scenario) throws Exception {
        Browser owner = Browser.signedIn(mvc);
        String html = owner.perform(owner.get(uri)).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString();
        Files.writeString(work.resolve("before.js"), BEFORE);
        Files.writeString(work.resolve("scenario.js"), "\"use strict\";\ntry {\n" + scenario + """
                } catch (failure) {
                  window.adr.done({ scenarioError: String((failure && failure.stack) || failure) });
                }
                """);
        String page = StaticAssets.relative(html)
                .replaceFirst("<head>", "<head><script src=\"before.js\"></script>")
                .replace("</body>", "<script src=\"scenario.js\" defer></script></body>");
        Files.writeString(work.resolve("page.html"), page);
        // The page is shown in a frame of exactly the size of the screen: a window of a headless browser has a minimum
        // width, wider than a phone, so the frame is the window the page lays out and measures in.
        Path file = work.resolve("host.html");
        Files.writeString(file, """
                <!DOCTYPE html>
                <html><head><meta charset="utf-8"><script src="host.js"></script></head><body style="margin:0">
                <iframe src="page.html" style="display:block;border:0;width:%dpx;height:%dpx"></iframe>
                </body></html>
                """.formatted(width, height));
        Files.writeString(work.resolve("host.js"), """
                "use strict";
                window.addEventListener("message", (event) => {
                  const out = document.createElement("pre");
                  out.id = "adr-results";
                  out.textContent = String(event.data);
                  document.body.appendChild(out);
                });
                """);
        return ScenarioResults.of(browser, file, "adr-results", "the scenario", 1400, 1000);
    }


    private static List<String> texts(JsonNode array) {
        List<String> values = new ArrayList<>();
        array.forEach(node -> values.add(node.asString()));
        return values;
    }

    private static List<Integer> ints(JsonNode array) {
        List<Integer> values = new ArrayList<>();
        array.forEach(node -> values.add(node.asInt()));
        return values;
    }
}
