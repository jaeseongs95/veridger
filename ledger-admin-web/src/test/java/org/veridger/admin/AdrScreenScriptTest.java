// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.test.web.servlet.MockMvc;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.HeadlessBrowser;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.application.write.AdrSaveCommand;
import org.veridger.application.write.AdrService;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * ADR-34 .. ADR-36: the decision record pages in a real browser engine, on the pages the application renders (MockMvc, an owner
 * session), saved with the scripts and styles of the application and opened from the disk by a headless Chrome or Edge in a frame
 * of the size of a desktop (1280 x 800) or of a phone (390 x 844). The scenario measures the page and reads the keyboard order; it
 * sends nothing. The browser is looked up as in {@link MilestoneDialogScriptTest}; the test fails, it is not skipped, when
 * there is none.
 */
@AdminTest
class AdrScreenScriptTest {

    private static final List<String> SCRIPTS = List.of("theme-init.js", "local-time.js", "passkey.js", "admin-shell.js",
            "admin-ui.js", "admin-navigation.js");
    private static final List<String> STYLES = List.of("tokens.css", "base.css", "layout.css", "components.css", "pages.css",
            "utilities.css");
    private static final Pattern RESULTS = Pattern.compile("<pre id=\"adr-results\">(.*?)</pre>", Pattern.DOTALL);
    private static final JsonMapper JSON = JsonMapper.builder().build();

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

    @Autowired
    private MockMvc mvc;
    @Autowired
    private Seeds seeds;
    @Autowired
    private AdrService adrs;

    @TempDir
    private Path work;

    private String adr(Seeded project, String title, String status, List<String> supersedes) {
        return adrs.save(Seeds.AUTHOR, new AdrSaveCommand(UUID.randomUUID().toString(), null, null, project.project(),
                title, "context of " + title, "decision of " + title, null, null, null, null, status, supersedes, null,
                null, Seeds.REASON)).id();
    }

    @Test
    @DisplayName("ADR-34: on a desktop the list is a table whose rows hold the number link and, for a superseded record, one link to its successor; the card list is hidden and nothing overflows the width")
    void desktopShowsTheTable() throws Exception {
        Seeded project = seeds.project();
        String a = adr(project, "Old", "ACCEPTED", null);
        String b = adr(project, "New", "ACCEPTED", List.of(a));
        JsonNode result = run("/adrs?project=" + project.project() + "&status=all", 1280, 800, LIST_SCENARIO);

        assertThat(result.get("width").asInt()).isEqualTo(1280);
        assertThat(result.get("tableShown").asBoolean()).isTrue();
        assertThat(result.get("tableDisplay").asString()).isEqualTo("table");
        assertThat(result.get("tableRole").asString()).isEqualTo("table");
        assertThat(result.get("duplicateCards").asInt()).isZero();
        assertThat(ints(result.get("linksPerRow"))).containsExactly(1, 2);
        assertThat(result.get("nestedLinks").asInt()).isZero();
        assertThat(result.get("overflow").asBoolean()).isFalse();
        assertThat(result.get("tableScroll").asBoolean()).isFalse();
        assertThat(texts(result.get("tabOrder"))).containsSubsequence("/adrs/" + b, "/adrs/" + a, "/adrs/" + b);
    }

    @Test
    @DisplayName("ADR-35: on a phone the single adaptive table renders as stacked row cards with visible column labels and no horizontal overflow")
    void phoneShowsTheCards() throws Exception {
        Seeded project = seeds.project();
        String a = adr(project, "Old", "ACCEPTED", null);
        adr(project, "New", "ACCEPTED", List.of(a));
        JsonNode result = run("/adrs?project=" + project.project() + "&status=all", 390, 844, LIST_SCENARIO);

        assertThat(result.get("width").asInt()).isEqualTo(390);
        assertThat(result.get("tableShown").asBoolean()).isTrue();
        assertThat(result.get("tableDisplay").asString()).isEqualTo("block");
        assertThat(result.get("tableRole").asString()).isEqualTo("table");
        assertThat(result.get("cellLabelsVisible").asInt()).isPositive();
        assertThat(result.get("duplicateCards").asInt()).isZero();
        assertThat(ints(result.get("linksPerRow"))).containsExactly(1, 2);
        assertThat(result.get("nestedLinks").asInt()).isZero();
        assertThat(result.get("overflow").asBoolean()).isFalse();
        assertThat(result.get("tableScroll").asBoolean()).isFalse();
    }

    @Test
    @DisplayName("ADR-36: with the keyboard, the detail of a record in a long chain reaches the warning link, the chain links and the summary that unfolds the whole chain in reading order; the summary opens the chain when it is activated, and the record itself is marked aria-current and is no link")
    void keyboardReachesTheChain() throws Exception {
        Seeded project = seeds.project();
        String r1 = adr(project, "R1", "ACCEPTED", null);
        String r2 = adr(project, "R2", "ACCEPTED", List.of(r1));
        String r3 = adr(project, "R3", "ACCEPTED", List.of(r2));
        String r4 = adr(project, "R4", "ACCEPTED", List.of(r3));
        String r5 = adr(project, "R5", "ACCEPTED", List.of(r4));
        String r6 = adr(project, "R6", "ACCEPTED", List.of(r5));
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
                  all: [...document.querySelectorAll("#adr-chain details li")].length,
                  warning: adr.q(".adr-superseded").getAttribute("role")
                });
                """);

        assertThat(texts(result.get("near"))).containsExactly(r1, r2, r3, r4, r5);
        assertThat(texts(result.get("current"))).containsExactly("SPAN");
        assertThat(result.get("all").asInt()).isEqualTo(6);
        assertThat(result.get("warning").asString()).isEqualTo("note");
        assertThat(result.get("focused").asBoolean()).isTrue();
        assertThat(result.get("opened").asBoolean()).isTrue();
        assertThat(texts(result.get("tabs"))).containsSubsequence("/adrs/" + r4, "/adrs/" + r1, "/adrs/" + r2,
                "/adrs/" + r4, "/adrs/" + r5, "SUMMARY").doesNotContain("/adrs/" + r3);
        assertThat(r6).isNotBlank();
    }

    private JsonNode run(String uri, int width, int height, String scenario) throws Exception {
        Browser owner = Browser.signedIn(mvc);
        String html = owner.perform(owner.get(uri)).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString();
        Files.createDirectories(work.resolve("js"));
        Files.createDirectories(work.resolve("css"));
        for (String script : SCRIPTS) {
            copy("static/js/" + script, work.resolve("js").resolve(script));
        }
        for (String style : STYLES) {
            copy("static/css/" + style, work.resolve("css").resolve(style));
        }
        Files.writeString(work.resolve("before.js"), BEFORE);
        Files.writeString(work.resolve("scenario.js"), "\"use strict\";\ntry {\n" + scenario + """
                } catch (failure) {
                  window.adr.done({ scenarioError: String((failure && failure.stack) || failure) });
                }
                """);
        String page = html.replace("=\"/js/", "=\"js/").replace("=\"/css/", "=\"css/")
                .replaceFirst("<head>", "<head><script src=\"before.js\"></script>")
                .replace("</body>", "<script src=\"scenario.js\" defer></script></body>");
        Files.writeString(work.resolve("page.html"), page);
        // The page is shown in a frame of exactly the size of the screen: a window of a headless browser has a smallest
        // width, wider than a phone, so the frame is the window the page lays out and measures in.
        Path file = work.resolve("host.html");
        Files.writeString(file, """
                <!DOCTYPE html>
                <html><head><meta charset="utf-8"></head><body style="margin:0">
                <iframe src="page.html" style="display:block;border:0;width:%dpx;height:%dpx"></iframe>
                <script src="host.js"></script>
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
        Path out = work.resolve("dom.html");
        Path err = work.resolve("browser.log");
        // --no-sandbox: the page is the test's own file, and the sandbox of a headless browser is not available on every
        // runner (unprivileged user namespaces); nothing from the network is loaded.
        HeadlessBrowser.run(List.of(HeadlessBrowser.executable(), "--headless=new", "--no-sandbox", "--disable-gpu",
                "--no-first-run", "--no-default-browser-check", "--disable-extensions", "--disable-background-networking",
                "--window-size=1400,1000", "--user-data-dir=" + work.resolve("profile"),
                "--virtual-time-budget=5000", "--dump-dom", file.toUri().toString()), out, err, work.resolve("profile"),
                Duration.ofSeconds(120));
        String dom = Files.readString(out, StandardCharsets.UTF_8);
        Matcher matcher = RESULTS.matcher(dom);
        assertThat(matcher.find()).as("the results of the scenario (log %s)", Files.readString(err, StandardCharsets.UTF_8))
                .isTrue();
        JsonNode results = JSON.readTree(matcher.group(1).replace("&lt;", "<").replace("&gt;", ">")
                .replace("&quot;", "\"").replace("&amp;", "&"));
        assertThat(results.path("scenarioError").isMissingNode()).as("the scenario ran to its end: %s",
                results.path("scenarioError")).isTrue();
        assertThat(texts(results.get("pageErrors"))).as("errors of the scripts of the page").isEmpty();
        return results;
    }

    private static void copy(String resource, Path target) throws IOException {
        try (InputStream in = new ClassPathResource(resource).getInputStream()) {
            Files.copy(in, target);
        }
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
