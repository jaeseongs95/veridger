// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.test.web.servlet.MockMvc;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.ScenarioResults;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.StaticAssets;
import org.veridger.admin.support.TestBrowser;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.write.AdrSaveCommand;
import org.veridger.application.write.AdrService;
import org.veridger.application.write.RecordDeliverableCommand;
import org.veridger.application.write.RecordDeliverableService;
import org.veridger.application.write.RecordVerificationCommand;
import org.veridger.application.write.RecordVerificationService;
import org.veridger.application.write.TestResultsCommand;
import org.veridger.application.write.TestResultsCommand.ResultInput;
import org.veridger.application.write.TestSyncCommand.TestInput;
import org.veridger.application.write.TestSyncService;
import org.veridger.domain.model.ProjectAttrInput;
import org.veridger.testing.TestOwners;
import tools.jackson.databind.JsonNode;

/**
 * the tables of the admin lists in a real browser engine. A word of a heading or of a cell (letters only,
 * such as "Registered" or "Communications") is wrapped only between words, never cut inside, at the width of a desktop and of a
 * tablet; on a phone the table scrolls inside its frame instead. A token (an id, an address, a hash) may still break, so that a
 * long one never makes a column overflow. The pages are rendered by the application (MockMvc, an owner session), saved with
 * the styles and scripts of the application and opened from the disk by a headless Chrome or Edge in a frame of the size of
 * the screen ({@link AdrScreenScriptTest}); the test fails, it is not skipped, when there is no browser.
 */
@VeridgerKind("INT")
@AdminTest
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@RequiredArgsConstructor
class TableWordWrapScriptTest {

    private static final List<String> SCRIPTS = List.of(StaticAssets.THEME, StaticAssets.GRIDS, StaticAssets.MODULES);
    private static final String LONG_TOKEN = "https://example.org/" + "a1b2c3d4e5f6".repeat(12);

    private static final String BEFORE = """
            "use strict";
            window.wrap = { errors: [] };
            window.addEventListener("error", (event) => { window.wrap.errors.push(String(event.message)); });
            window.fetch = () => new Promise(() => {});
            window.addEventListener("submit", (event) => { event.preventDefault(); });
            window.wrap.done = (results) => {
              window.parent.postMessage(JSON.stringify(Object.assign({ size: window.name, pageErrors: window.wrap.errors }, results)), "*");
            };
            """;

    /**
     * Every word of letters in a shown heading or cell of a table that is laid out on more than one line, as "page: word";
     * text inside an id, code or other token element is a token and is not read. The widest cell content of a table that
     * reaches out of its cell, and whether a table frame is wider than the page.
     */
    private static final String SCENARIO = """
            const split = [];
            const outside = [];
            const tokens = ".cell-id, code, .code, .fingerprint, kbd, samp, pre";
            const shown = (element) => Boolean(element) && element.getClientRects().length > 0
              && element.checkVisibility({ visibilityProperty: true });
            for (const cell of document.querySelectorAll(".table-wrap :is(th, td, .tabulator-col-title, .tabulator-cell)")) {
              if (!shown(cell)) { continue; }
              const walker = document.createTreeWalker(cell, NodeFilter.SHOW_TEXT);
              for (let node = walker.nextNode(); node; node = walker.nextNode()) {
                if (node.parentElement.closest(tokens)) { continue; }
                const pattern = /\\S+/g;
                let match;
                while ((match = pattern.exec(node.data)) !== null) {
                  const word = match[0].replace(/^[(\\[]+/, "").replace(/[.,;:!?)\\]]+$/, "");
                  if (!/^\\p{L}{2,}$/u.test(word)) { continue; }
                  const start = match.index + match[0].indexOf(word);
                  const range = document.createRange();
                  range.setStart(node, start);
                  range.setEnd(node, start + word.length);
                  const tops = new Set([...range.getClientRects()].filter((r) => r.width > 0).map((r) => Math.round(r.top)));
                  if (tops.size > 1) { split.push(word); }
                }
              }
              const box = cell.getBoundingClientRect();
              for (const child of cell.querySelectorAll("*")) {
                if (!shown(child) || getComputedStyle(child).position === "absolute") { continue; }
                const inner = child.getBoundingClientRect();
                if (inner.right > box.right + 1) { outside.push(child.textContent.trim().slice(0, 40)); }
              }
            }
            const times = [...document.querySelectorAll(".table-wrap :is(td, .tabulator-cell) time[datetime]")].filter(shown);
            const tallTimes = times.filter((time) => {
              const range = document.createRange();
              range.selectNodeContents(time);
              return new Set([...range.getClientRects()].filter((r) => r.width > 0).map((r) => Math.round(r.top))).size > 2;
            });
            const frames = [...document.querySelectorAll(".table-wrap")];
            window.wrap.done({
              tables: document.querySelectorAll(".table-wrap table, .table-wrap .veridger-grid.tabulator").length,
              tabulatorGrids: document.querySelectorAll(".table-wrap .veridger-grid.tabulator").length,
              split: split,
              outside: outside,
              times: times.length,
              tallTimes: tallTimes.map((time) => time.textContent),
              pageWider: document.documentElement.scrollWidth > document.documentElement.clientWidth + 1,
              framesWider: frames.filter((f) => f.getBoundingClientRect().right > document.documentElement.clientWidth + 1).length,
              scrolling: frames.filter((f) => f.classList.contains("results-table") && f.scrollWidth > f.clientWidth + 1)
                .map((f) => f.clientWidth + " < " + f.scrollWidth + ": "
                  + [...f.querySelectorAll("thead th, .tabulator-col")]
                    .map((th, i) => (i + 1) + "=" + Math.round(th.getBoundingClientRect().width)).join(" "))
            });
            """;

    private final MockMvc mvc;
    private final Seeds seeds;
    private final GrantService grants;
    private final RecordVerificationService verifications;
    private final RecordDeliverableService deliverables;
    private final AdrService decisions;
    private final ProjectAttributeService attributes;
    private final TestSyncService testSync;

    /** Its folder holds the scripts and styles of the console and the page of the test that runs, which each test writes anew. */
    @RegisterExtension
    private final TestBrowser browser = TestBrowser.ofFiles(SCRIPTS);

    /** A project with ordinary long words in each list and a long token in the texts that may hold one. */
    private Seeded project() {
        Seeded project = seeds.project();
        grants.grant(new GrantService.GrantCommand(Seeds.AUTHOR, project.project(),
                List.of("verification_record", "adr_create", "adr_update", "test_sync", "test_upload", "test_scope"),
                null, null), TestOwners.OWNER);
        attributes.set(project.project(), List.of(new ProjectAttrInput("test_cases", List.of("Y"), null)), null,
                TestOwners.OWNER);
        String issue = seeds.issue(project, "Communications checklist misses the acknowledgment");
        String spec = seeds.spec(project, "Acknowledgment procedure for communications");
        String task = seeds.task(project, "Rehearse the communications handoff");
        seeds.milestone(project, "Field drill");
        verifications.recordVerification(Seeds.AUTHOR, new RecordVerificationCommand(UUID.randomUUID().toString(),
                project.project(), List.of(new RecordVerificationCommand.TargetInput("task", task)),
                "Compared the communications log with the acknowledgment procedure.",
                List.of(new RecordVerificationCommand.ItemInput("Acknowledgments", null, null, null, "PASS")), "PASS",
                Seeds.REASON, null, null, null));
        deliverables.recordDeliverable(Seeds.AUTHOR, new RecordDeliverableCommand(UUID.randomUUID().toString(), "issue",
                issue, "document", LONG_TOKEN, Seeds.REASON, LONG_TOKEN, "Communications checklist with acknowledgments",
                null, null, null, false, seeds.archivedAttachment()));
        decisions.save(Seeds.AUTHOR, new AdrSaveCommand(UUID.randomUUID().toString(), null, null, project.project(),
                "Acknowledge every communications handoff", "Context", "Decision", null, null, null, null, null, null,
                null, List.of(new AdrSaveCommand.LinkInput("spec", spec, null)), Seeds.REASON));
        String testCase = seeds.testCase(project, "UNIT", "Communications acknowledgment test", "Field drill");
        seeds.syncSuite(project, "drill", new TestInput("comm::" + LONG_TOKEN, "UNIT", List.of(testCase), "junit", null, false));
        testSync.results(Seeds.AUTHOR, new TestResultsCommand(UUID.randomUUID().toString(), project.project(), null,
                "Field drill", "run-1", "linux", List.of(new ResultInput(testCase, "PASS", false, 1, 12L, null, null)),
                Seeds.REASON));
        return project;
    }

    private static List<String> pages(Seeded project) {
        String p = "?project=" + project.project();
        return List.of("/" + p, "/issues" + p, "/specs" + p, "/tasks" + p, "/adrs" + p,
                "/verifications" + p, "/tests" + p, "/history" + p,
                "/deliverables" + p, "/grants", "/projects");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7885")
    @Test
    @DisplayName("at 1440 x 900 and 1024 x 768 no word of a heading or a cell of an admin list table is cut inside, no cell content reaches out of its cell, the tables stay inside the page and at 1440 no list table scrolls sideways")
    void wordsAreWholeOnDesktopAndTablet() throws Exception {
        Map<String, String> pages = rendered(pages(project()));
        List<String> failures = new ArrayList<>();
        List<Size> sizes = List.of(new Size(1440, 900), new Size(1024, 768));
        for (String page : pages.keySet()) {
            Map<Size, JsonNode> results = run(page, pages.get(page), sizes);
            for (Size size : sizes) {
                JsonNode result = results.get(size);
                String where = page + " at " + size.width();
                assertThat(result.get("tables").asInt()).as("tables of %s", where).isPositive();
                assertThat(result.get("tabulatorGrids").asInt()).as("Tabulator grids of %s", where).isPositive();
                texts(result.get("split")).forEach(word -> failures.add(where + ": cut word '" + word + "'"));
                texts(result.get("outside")).forEach(text -> failures.add(where + ": out of its cell '" + text + "'"));
                if (result.get("pageWider").asBoolean() || result.get("framesWider").asInt() > 0) {
                    failures.add(where + ": a table is wider than the page");
                }
                if (size.width() == 1440) {
                    texts(result.get("scrolling")).forEach(table -> failures.add(where + ": a list scrolls sideways "
                            + "on a desktop (" + table + ")"));
                }
            }
        }
        assertThat(failures).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7886")
    @Test
    @DisplayName("at 390 x 844, and at 640 x 400 (a laptop at a zoom of 200%), the adaptive tables of the admin lists keep their words whole without sideways scrolling")
    void tablesFitAPhoneAndAZoomedLaptop() throws Exception {
        Seeded project = project();
        List<String> failures = new ArrayList<>();
        Map<String, String> pages = rendered(List.of("/history?project=" + project.project(), "/issues?project=" + project.project()));
        List<Size> sizes = List.of(new Size(390, 844), new Size(640, 400));
        for (String page : pages.keySet()) {
            Map<Size, JsonNode> results = run(page, pages.get(page), sizes);
            for (Size size : sizes) {
                JsonNode result = results.get(size);
                String where = page + " at " + size.width();
                texts(result.get("split")).forEach(word -> failures.add(where + ": cut word '" + word + "'"));
                if (result.get("pageWider").asBoolean() || result.get("framesWider").asInt() > 0) {
                    failures.add(where + ": wider than the screen");
                }
                texts(result.get("scrolling")).forEach(table -> failures.add(where + ": scrolls sideways (" + table + ")"));
            }
        }
        assertThat(failures).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10332")
    @Test
    @DisplayName("at 1280 x 800 a time in a list takes two lines at most, the date and the time of day, and nothing reaches out of its cell")
    void aTimeTakesTwoLinesAtMost() throws Exception {
        Seeded project = project();
        List<String> failures = new ArrayList<>();
        String p = "?project=" + project.project();
        // the recent changes of a record, in their own tab, have times as the lists do
        String task = seeds.task(project, "Recent changes of the communications handoff");
        Map<String, String> pages = rendered(List.of("/issues" + p, "/specs" + p, "/tasks" + p, "/deliverables" + p, "/history" + p,
                "/tests" + p, "/tasks/detail?id=" + task + "#task-recent"));
        Size laptop = new Size(1280, 800);
        for (String page : pages.keySet()) {
            JsonNode result = run(page, pages.get(page), List.of(laptop)).get(laptop);
            assertThat(result.get("times").asInt()).as("times of %s", page).isPositive();
            texts(result.get("tallTimes")).forEach(time -> failures.add(page + ": more than two lines '" + time + "'"));
            texts(result.get("outside")).forEach(text -> failures.add(page + ": out of its cell '" + text + "'"));
        }
        assertThat(failures).isEmpty();
    }

    /** The pages as the server answers them, by address; the answer is the same for every size of the window. */
    private Map<String, String> rendered(List<String> uris) throws Exception {
        Browser owner = Browser.signedIn(mvc);
        Map<String, String> pages = new LinkedHashMap<>();
        for (String uri : uris) {
            // the fragment chooses the tab of a record page in the browser; the server never sees it
            pages.put(uri, owner.perform(owner.get(uri.replaceFirst("#.*", ""))).andExpect(status().isOk()).andReturn()
                    .getResponse().getContentAsString());
        }
        return pages;
    }

    /** The size of the frame a page is shown in. */
    private record Size(int width, int height) {
    }

    /** Opens the page {@code html} of {@code uri} anew in one frame of each size, side by side, and measures its tables. */
    private Map<Size, JsonNode> run(String uri, String html, List<Size> sizes) throws Exception {
        Files.writeString(browser.folder().resolve("before.js"), BEFORE);
        Files.writeString(browser.folder().resolve("scenario.js"), "\"use strict\";\nwindow.addEventListener(\"load\", async () => {\ntry {\n"
                + "if (document.documentElement.dataset.vgGridsReady === \"false\") {\n"
                + "  await new Promise((done) => document.addEventListener(\"veridger:grids-ready\", done, { once: true }));\n"
                + "}\n"
                + "void document.documentElement.offsetHeight;\n"
                + SCENARIO + """
                } catch (failure) {
                  window.wrap.done({ scenarioError: String((failure && failure.stack) || failure) });
                }
                });
                """);
        String page = StaticAssets.relative(html)
                .replaceFirst("<head>", "<head><script src=\"before.js\"></script>")
                .replace("</body>", "<script src=\"scenario.js\" defer></script></body>");
        Files.writeString(browser.folder().resolve("page.html"), page);
        Path file = browser.folder().resolve("host.html");
        StringBuilder frames = new StringBuilder();
        String fragment = uri.contains("#") ? uri.substring(uri.indexOf('#')) : "";
        for (Size size : sizes) {
            frames.append("<iframe name=\"").append(size.width()).append("\" src=\"page.html").append(fragment)
                    .append("\" style=\"flex:none;border:0;width:")
                    .append(size.width()).append("px;height:").append(size.height()).append("px\"></iframe>");
        }
        Files.writeString(file, """
                <!DOCTYPE html>
                <html><head><meta charset="utf-8"><script src="host.js"></script></head>
                <body data-frames="%d" style="margin:0;display:flex;align-items:start">%s</body></html>
                """.formatted(sizes.size(), frames));
        Files.writeString(browser.folder().resolve("host.js"), """
                "use strict";
                const all = { pageErrors: [], sizes: {} };
                window.addEventListener("message", (event) => {
                  const result = JSON.parse(event.data);
                  all.sizes[result.size] = result;
                  all.pageErrors.push(...result.pageErrors);
                  if (result.scenarioError) { all.scenarioError = result.scenarioError; }
                  if (Object.keys(all.sizes).length < Number(document.body.dataset.frames)) { return; }
                  const out = document.createElement("pre");
                  out.id = "wrap-results";
                  out.textContent = JSON.stringify(all);
                  document.body.appendChild(out);
                });
                """);
        JsonNode all = ScenarioResults.of(browser.get(), file, "wrap-results", "the scenario of " + uri,
                sizes.stream().mapToInt(Size::width).sum(), 1000);
        Map<Size, JsonNode> results = new LinkedHashMap<>();
        for (Size size : sizes) {
            results.put(size, all.get("sizes").get(String.valueOf(size.width())));
        }
        return results;
    }

    private static List<String> texts(JsonNode array) {
        List<String> values = new ArrayList<>();
        array.forEach(node -> values.add(node.asString()));
        return values;
    }
}
