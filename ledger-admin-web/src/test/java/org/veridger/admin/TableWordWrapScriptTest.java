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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.write.AdrSaveCommand;
import org.veridger.application.write.AdrService;
import org.veridger.application.write.BatchOpInput;
import org.veridger.application.write.BatchService;
import org.veridger.application.write.FieldsInput;
import org.veridger.application.write.RecordDeliverableCommand;
import org.veridger.application.write.RecordDeliverableService;
import org.veridger.application.write.RecordVerificationCommand;
import org.veridger.application.write.RecordVerificationService;
import org.veridger.application.write.SaveCommand;
import org.veridger.application.write.SaveService;
import org.veridger.application.write.TestResultsCommand;
import org.veridger.application.write.TestResultsCommand.ResultInput;
import org.veridger.application.write.TestSyncCommand;
import org.veridger.application.write.TestSyncCommand.CaseInput;
import org.veridger.application.write.TestSyncService;
import org.veridger.domain.model.ProjectAttrInput;
import org.veridger.domain.value.Patch;
import org.veridger.testing.TestOwners;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * the tables of the admin lists in a real browser engine. A word of a heading or of a cell (letters only,
 * such as "Registered" or "Communications") is wrapped only between words, never cut inside, at the width of a desktop and of a
 * tablet; on a phone the table scrolls inside its frame instead. A token (an id, an address, a hash) may still break, so that a
 * long one never makes a column overflow. The pages are rendered by the application (MockMvc, an owner session), saved with
 * the styles and scripts of the application and opened from the disk by a headless Chrome or Edge in a frame of the size of
 * the screen ({@link AdrScreenScriptTest}); the test fails, it is not skipped, when there is no browser.
 */
@AdminTest
class TableWordWrapScriptTest {

    private static final List<String> SCRIPTS = List.of("theme-init.js", "vendor/tabulator.min.js", "local-time.js",
            "passkey.js", "admin-shell.js", "admin-grid.js", "admin-ui.js", "admin-navigation.js");
    private static final List<String> STYLES = List.of("tokens.css", "base.css", "layout.css", "components.css", "pages.css",
            "utilities.css");
    private static final Pattern RESULTS = Pattern.compile("<pre id=\"wrap-results\">(.*?)</pre>", Pattern.DOTALL);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String LONG_TOKEN = "https://example.org/" + "a1b2c3d4e5f6".repeat(12);

    private static final String BEFORE = """
            "use strict";
            window.wrap = { errors: [] };
            window.addEventListener("error", (event) => { window.wrap.errors.push(String(event.message)); });
            window.fetch = () => new Promise(() => {});
            window.addEventListener("submit", (event) => { event.preventDefault(); });
            window.wrap.done = (results) => {
              window.parent.postMessage(JSON.stringify(Object.assign({ pageErrors: window.wrap.errors }, results)), "*");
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
            const frames = [...document.querySelectorAll(".table-wrap")];
            window.wrap.done({
              tables: document.querySelectorAll(".table-wrap table, .table-wrap .veridger-grid.tabulator").length,
              tabulatorGrids: document.querySelectorAll(".table-wrap .veridger-grid.tabulator").length,
              split: split,
              outside: outside,
              pageWider: document.documentElement.scrollWidth > window.innerWidth + 1,
              framesWider: frames.filter((f) => f.getBoundingClientRect().right > window.innerWidth + 1).length,
              scrolling: frames.filter((f) => f.classList.contains("results-table") && f.scrollWidth > f.clientWidth + 1)
                .map((f) => f.clientWidth + " < " + f.scrollWidth + ": "
                  + [...f.querySelectorAll("thead th, .tabulator-col")]
                    .map((th, i) => (i + 1) + "=" + Math.round(th.getBoundingClientRect().width)).join(" "))
            });
            """;

    @Autowired
    private MockMvc mvc;
    @Autowired
    private Seeds seeds;
    @Autowired
    private SaveService saves;
    @Autowired
    private GrantService grants;
    @Autowired
    private RecordVerificationService verifications;
    @Autowired
    private RecordDeliverableService deliverables;
    @Autowired
    private AdrService decisions;
    @Autowired
    private ProjectAttributeService attributes;
    @Autowired
    private TestSyncService testSync;
    @Autowired
    private BatchService batch;

    @TempDir
    private Path work;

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
        List<String> goals = List.of("Communications", "Responsibilities", "Acknowledgment");
        for (int number = 1; number <= goals.size(); number++) {
            String goal = goals.get(number - 1);
            Map<String, String> fields = new LinkedHashMap<>();
            fields.put("project_id", project.project());
            fields.put("milestone_name", "Field drill");
            fields.put("code", "OPS-0" + number);
            fields.put("goal_label", goal);
            fields.put("criterion_text", "Two crews demonstrate the backup channel handoff. " + LONG_TOKEN);
            saves.save(Seeds.AUTHOR, new SaveCommand(UUID.randomUUID().toString(), "criterion",
                    project.code() + "-C-000" + number, 0L, fields(fields),
                    Seeds.REASON));
        }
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
        testSync.sync(Seeds.AUTHOR, new TestSyncCommand(UUID.randomUUID().toString(), project.project(), null, null,
                null, List.of("Field drill"), false,
                List.of(new CaseInput("UNIT", "comm::" + LONG_TOKEN,
                        "Communications acknowledgment test", "Verify communications handoff acknowledgment.",
                        null, null, null, "P2", "junit", null, null, false)),
                List.of(), "commit-1", Seeds.REASON));
        testSync.results(Seeds.AUTHOR, new TestResultsCommand(UUID.randomUUID().toString(), project.project(), null,
                "Field drill", "run-1", "linux", List.of(new ResultInput(null, "comm::" + LONG_TOKEN, "PASS", false, 1,
                        12L, null)), Seeds.REASON));
        batch.batch(Seeds.AUTHOR, UUID.randomUUID().toString(), List.of(new BatchOpInput.TestWaiver(project.project(),
                "request", null, "Field drill", null, "comm::" + LONG_TOKEN, "FLAKY", null, null,
                "Communications acknowledgment waiver request for layout verification.")));
        return project;
    }

    private static List<String> pages(Seeded project) {
        String p = "?project=" + project.project();
        return List.of("/" + p, "/criteria" + p, "/issues" + p, "/specs" + p, "/tasks" + p, "/adrs" + p,
                "/verifications" + p, "/tests" + p, "/tests/waivers" + p, "/tests/runs" + p, "/history" + p,
                "/deliverables" + p, "/grants", "/projects");
    }

    @Test
    @DisplayName("at 1440 x 900 and 1024 x 768 no word of a heading or a cell of an admin list table is cut inside, no cell content reaches out of its cell, the tables stay inside the page and at 1440 no list table scrolls sideways")
    void wordsAreWholeOnDesktopAndTablet() throws Exception {
        Seeded project = project();
        List<String> failures = new ArrayList<>();
        for (int[] size : List.of(new int[] {1440, 900}, new int[] {1024, 768})) {
            for (String page : pages(project)) {
                JsonNode result = run(page, size[0], size[1]);
                String where = page + " at " + size[0];
                assertThat(result.get("tables").asInt()).as("tables of %s", where).isPositive();
                assertThat(result.get("tabulatorGrids").asInt()).as("Tabulator grids of %s", where).isPositive();
                texts(result.get("split")).forEach(word -> failures.add(where + ": cut word '" + word + "'"));
                texts(result.get("outside")).forEach(text -> failures.add(where + ": out of its cell '" + text + "'"));
                if (result.get("pageWider").asBoolean() || result.get("framesWider").asInt() > 0) {
                    failures.add(where + ": a table is wider than the page");
                }
                if (size[0] == 1440) {
                    texts(result.get("scrolling")).forEach(table -> failures.add(where + ": a list scrolls sideways "
                            + "on a desktop (" + table + ")"));
                }
            }
        }
        assertThat(failures).isEmpty();
    }

    @Test
    @DisplayName("at 390 x 844 the adaptive tables of the admin lists keep their words whole as stacked row cards without sideways scrolling")
    void tablesScrollOnAPhone() throws Exception {
        Seeded project = project();
        List<String> failures = new ArrayList<>();
        for (String page : List.of("/criteria?project=" + project.project(), "/history?project=" + project.project(),
                "/issues?project=" + project.project())) {
            JsonNode result = run(page, 390, 844);
            texts(result.get("split")).forEach(word -> failures.add(page + ": cut word '" + word + "'"));
            if (result.get("pageWider").asBoolean() || result.get("framesWider").asInt() > 0) {
                failures.add(page + ": wider than the screen");
            }
            texts(result.get("scrolling")).forEach(table -> failures.add(page + ": scrolls sideways on a phone (" + table + ")"));
        }
        assertThat(failures).isEmpty();
    }

    private JsonNode run(String uri, int width, int height) throws Exception {
        Browser owner = Browser.signedIn(mvc);
        String html = owner.perform(owner.get(uri)).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString();
        Path dir = Files.createTempDirectory(work, "page");
        Files.createDirectories(dir.resolve("js"));
        Files.createDirectories(dir.resolve("css"));
        for (String script : SCRIPTS) {
            copy("static/js/" + script, dir.resolve("js").resolve(script));
        }
        for (String style : STYLES) {
            copy("static/css/" + style, dir.resolve("css").resolve(style));
        }
        Files.writeString(dir.resolve("before.js"), BEFORE);
        Files.writeString(dir.resolve("scenario.js"), "\"use strict\";\nwindow.addEventListener(\"load\", async () => {\ntry {\n"
                + "if (window.VeridgerGrid && typeof window.VeridgerGrid.ready === \"function\") { await window.VeridgerGrid.ready(); }\n"
                + "void document.documentElement.offsetHeight;\n"
                + SCENARIO + """
                } catch (failure) {
                  window.wrap.done({ scenarioError: String((failure && failure.stack) || failure) });
                }
                });
                """);
        String page = html.replace("=\"/js/", "=\"js/").replace("=\"/css/", "=\"css/")
                .replaceFirst("<head>", "<head><script src=\"before.js\"></script>")
                .replace("</body>", "<script src=\"scenario.js\" defer></script></body>");
        Files.writeString(dir.resolve("page.html"), page);
        Path file = dir.resolve("host.html");
        Files.writeString(file, """
                <!DOCTYPE html>
                <html><head><meta charset="utf-8"><script src="host.js"></script></head><body style="margin:0">
                <iframe src="page.html" style="display:block;border:0;width:%dpx;height:%dpx"></iframe>
                </body></html>
                """.formatted(width, height));
        Files.writeString(dir.resolve("host.js"), """
                "use strict";
                window.addEventListener("message", (event) => {
                  const out = document.createElement("pre");
                  out.id = "wrap-results";
                  out.textContent = String(event.data);
                  document.body.appendChild(out);
                });
                """);
        Path out = dir.resolve("dom.html");
        Path err = dir.resolve("browser.log");
        HeadlessBrowser.run(List.of(HeadlessBrowser.executable(), "--headless=new", "--no-sandbox", "--disable-gpu",
                "--no-first-run", "--no-default-browser-check", "--disable-extensions", "--disable-background-networking",
                "--window-size=1500,1000", "--user-data-dir=" + dir.resolve("profile"),
                "--virtual-time-budget=5000", "--dump-dom", file.toUri().toString()), out, err, dir.resolve("profile"),
                Duration.ofSeconds(120));
        String dom = Files.readString(out, StandardCharsets.UTF_8);
        Matcher matcher = RESULTS.matcher(dom);
        assertThat(matcher.find()).as("the results of %s (dom %s, log %s)", uri, dom,
                Files.readString(err, StandardCharsets.UTF_8)).isTrue();
        JsonNode results = JSON.readTree(matcher.group(1).replace("&lt;", "<").replace("&gt;", ">")
                .replace("&quot;", "\"").replace("&amp;", "&"));
        assertThat(results.path("scenarioError").isMissingNode()).as("the scenario of %s ran to its end: %s", uri,
                results.path("scenarioError")).isTrue();
        assertThat(texts(results.get("pageErrors"))).as("errors of the scripts of %s", uri).isEmpty();
        return results;
    }

    private static FieldsInput fields(Map<String, String> raw) {
        return new FieldsInput(patch(raw, "project_id"), null, null, null, null, null, null, null, null, null, null, null,
                null, null, null, patch(raw, "milestone_name"), patch(raw, "goal_label"), patch(raw, "code"),
                patch(raw, "criterion_text"));
    }

    private static Patch<String> patch(Map<String, String> raw, String key) {
        return raw.containsKey(key) ? Patch.set(raw.get(key)) : null;
    }

    private static void copy(String resource, Path target) throws IOException {
        Files.createDirectories(target.getParent());
        try (InputStream in = new ClassPathResource(resource).getInputStream()) {
            Files.copy(in, target);
        }
    }

    private static List<String> texts(JsonNode array) {
        List<String> values = new ArrayList<>();
        array.forEach(node -> values.add(node.asString()));
        return values;
    }
}
