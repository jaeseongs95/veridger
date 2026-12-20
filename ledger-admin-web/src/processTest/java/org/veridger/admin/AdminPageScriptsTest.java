// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.admin.support.HeadlessBrowser;
import org.veridger.admin.support.StaticAssets;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The module scripts and the style sheets of the admin pages in a real browser engine, on small pages of the test (no server,
 * no database): the project attributes that cannot be read, the warning style of a sensitive preset, the state of a grid row,
 * and the widths of the grid columns, which are measured in the font of the page and follow the width of the grid. Each page
 * is opened from the disk by a headless Chrome or Edge ({@link HeadlessBrowser}); the test fails, it is not skipped, when there
 * is no browser.
 */
class AdminPageScriptsTest {

    private static final Pattern RESULTS = Pattern.compile("<pre id=\"results\">(.*?)</pre>", Pattern.DOTALL);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static final String BEFORE = """
            "use strict";
            window.t = { errors: [] };
            window.addEventListener("error", (e) => window.t.errors.push(String(e.message)));
            window.addEventListener("unhandledrejection", (e) => window.t.errors.push(String(e.reason)));
            window.t.done = (results) => {
              document.getElementById("results").textContent = JSON.stringify(Object.assign({ errors: window.t.errors }, results));
            };
            window.t.gridsReady = () => document.documentElement.dataset.vgGridsReady === "false"
              ? new Promise((done) => document.addEventListener("veridger:grids-ready", done, { once: true }))
              : Promise.resolve();
            window.t.frames = () => new Promise((done) => requestAnimationFrame(() => requestAnimationFrame(() => setTimeout(done, 30))));
            // a headless browser that dumps the DOM draws no frame while a modal dialog is open: wait for a task instead
            window.t.task = () => new Promise((done) => setTimeout(done, 0));
            """;

    @TempDir
    private Path work;

    @Test
    @DisplayName("project attributes whose stored JSON cannot be read keep the edit dialog from being saved, say so in an alert, and are not replaced by the defaults; readable ones unlock it again")
    void unreadableProjectAttributesBlockTheSave() throws Exception {
        String body = """
                <p id="navigation-status" data-load-failed="Could not load the page." hidden></p>
                <main id="main"><h1>Projects</h1>
                <button type="button" id="good" data-modal-open="modal-project-edit" data-project="P1" data-version="3"
                        data-name="One" data-attrs='{"kinds":["A"]}'>Edit one</button>
                <button type="button" id="bad" data-modal-open="modal-project-edit" data-project="P2" data-version="4"
                        data-name="Two" data-attrs='{"kinds": ["A"'>Edit two</button>
                <dialog id="modal-project-edit" class="modal-dialog">
                  <form id="edit-form" method="post" action="projects/edit">
                    <div class="modal-body">
                      <input id="edit-project" type="hidden" name="id">
                      <input id="edit-project-version" type="hidden" name="version">
                      <input id="edit-project-name" name="name">
                      <fieldset data-project-attributes>
                        <div data-attr-name="kinds" data-attr-default="B">
                          <label><input type="checkbox" name="kinds" value="A">A</label>
                          <label><input type="checkbox" name="kinds" value="B">B</label>
                        </div>
                      </fieldset>
                    </div>
                    <div class="modal-footer"><button type="submit" id="save">Save</button></div>
                  </form>
                </dialog>
                </main>
                """;
        String scenario = """
                const sent = [];
                document.addEventListener("submit", (e) => { sent.push(e.target.id); e.preventDefault(); }, true);
                const dialog = document.getElementById("modal-project-edit");
                const save = document.getElementById("save");
                const checked = (value) => dialog.querySelector('input[value="' + value + '"]').checked;
                document.getElementById("good").click();
                const readable = { disabled: save.disabled, a: checked("A"), b: checked("B"),
                  alert: Boolean(dialog.querySelector("[data-attrs-parse-error]")) };
                dialog.close();
                await window.t.task();
                document.getElementById("bad").click();
                const alertEl = dialog.querySelector("[data-attrs-parse-error]");
                save.click();
                const unreadable = { open: dialog.open, disabled: save.disabled, a: checked("A"), b: checked("B"),
                  role: alertEl ? alertEl.getAttribute("role") : "", text: alertEl ? alertEl.textContent : "", sent };
                dialog.close();
                await window.t.task();
                document.getElementById("good").click();
                const again = { disabled: save.disabled, alert: Boolean(dialog.querySelector("[data-attrs-parse-error]")) };
                window.t.done({ readable, unreadable, again });
                """;
        JsonNode result = run(page(body, false), scenario, "1280,900");

        assertThat(result.at("/readable/disabled").asBoolean()).isFalse();
        assertThat(result.at("/readable/a").asBoolean()).isTrue();
        assertThat(result.at("/readable/b").asBoolean()).isFalse();
        assertThat(result.at("/readable/alert").asBoolean()).isFalse();
        assertThat(result.at("/unreadable/open").asBoolean()).isTrue();
        assertThat(result.at("/unreadable/disabled").asBoolean()).as("save is blocked").isTrue();
        assertThat(result.at("/unreadable/sent").size()).as("nothing was sent").isZero();
        assertThat(result.at("/unreadable/role").asString()).isEqualTo("alert");
        assertThat(result.at("/unreadable/text").asString()).isEqualTo("Could not load the page.");
        assertThat(result.at("/unreadable/b").asBoolean()).as("the default is not filled in").isFalse();
        assertThat(result.at("/again/disabled").asBoolean()).isFalse();
        assertThat(result.at("/again/alert").asBoolean()).isFalse();
    }

    @Test
    @DisplayName("a preset with sensitive scopes is drawn in the warning colors, not like the other secondary preset buttons")
    void sensitivePresetShowsTheWarningStyle() throws Exception {
        String body = """
                <main id="main">
                <button type="button" class="secondary btn-sm custom-preset-btn" id="plain">Plain</button>
                <button type="button" class="secondary btn-sm custom-preset-btn custom-preset-btn-sensitive" id="sensitive">Sensitive</button>
                </main>
                """;
        String scenario = """
                const style = (el) => { const s = getComputedStyle(el); return { background: s.backgroundColor, border: s.borderTopColor, color: s.color }; };
                const probe = document.createElement("span");
                probe.style.backgroundColor = "var(--warning-bg)";
                probe.style.borderTopColor = "var(--warning-border)";
                probe.style.color = "var(--warning-text)";
                probe.style.borderTopStyle = "solid";
                document.body.appendChild(probe);
                window.t.done({ plain: style(document.getElementById("plain")),
                  sensitive: style(document.getElementById("sensitive")), warning: style(probe) });
                """;
        JsonNode result = run(page(body, false), scenario, "1280,900");

        assertThat(result.get("sensitive")).isEqualTo(result.get("warning"));
        assertThat(result.at("/sensitive/background").asString()).isNotEqualTo(result.at("/plain/background").asString());
    }

    @Test
    @DisplayName("after the project of a write form is switched, a choice list gets back the choice made before even though "
            + "it has a value of its own, a typed field gets back its text, and a choice that the new page no longer offers is not forced")
    void aProjectSwitchKeepsTheChoicesOfTheForm() throws Exception {
        String body = """
                <script>
                  window.sessionStorage.setItem("veridger:draft:" + window.location.pathname,
                    JSON.stringify({ kind: "MANUAL", title: "Typed before", state: "GONE", project: "p1" }));
                </script>
                <main id="main">
                <form id="case-form" method="post" action="tests">
                  <select name="project" data-project-reload="tests/new"><option value="p2" selected>P2</option></select>
                  <button type="button" data-project-reload-trigger>Switch</button>
                  <select id="case-kind" name="kind"><option value="UNIT" selected>Unit</option><option value="MANUAL">Manual</option></select>
                  <select id="case-state" name="state"><option value="ACTIVE" selected>Active</option></select>
                  <input id="case-title" name="title">
                </form>
                </main>
                """;
        String scenario = """
                window.t.done({ kind: document.getElementById("case-kind").value,
                  state: document.getElementById("case-state").value,
                  title: document.getElementById("case-title").value,
                  left: window.sessionStorage.getItem("veridger:draft:" + window.location.pathname) });
                """;
        JsonNode result = run(page(body, false), scenario, "1280,900");

        assertThat(result.get("kind").asString()).as("the choice made before").isEqualTo("MANUAL");
        assertThat(result.get("state").asString()).as("a choice that is no longer offered").isEqualTo("ACTIVE");
        assertThat(result.get("title").asString()).isEqualTo("Typed before");
        assertThat(result.get("left").isNull()).as("the draft is used once").isTrue();
    }

    @Test
    @DisplayName("a code whose stored attributes cannot be read opens its editor with the alert shown and the save blocked; "
            + "a readable code opens it again with the alert gone")
    void aCodeWhoseAttributesCannotBeReadShowsWhyItCannotBeSaved() throws Exception {
        String body = """
                <main id="main">
                <button type="button" id="bad" data-modal-open="modal-code-editor" data-code-action="edit"
                        data-group="ISSUE_CATEGORY" data-code="BAD" data-attrs='{"slot1": "x"'>Edit bad</button>
                <button type="button" id="good" data-modal-open="modal-code-editor" data-code-action="edit"
                        data-group="ISSUE_CATEGORY" data-code="GOOD" data-attrs='{"slot1": "x"}'>Edit good</button>
                <dialog id="modal-code-editor" class="modal-dialog">
                  <h2 id="modal-code-editor-title">Edit code</h2>
                  <div class="modal-body">
                    <p class="alert alert-danger" role="alert" data-modal-status hidden></p>
                    <form id="code-editor-form" method="post" action="codes" data-corrupt-error="The stored attributes cannot be read."
                          data-operational-slots="{}">
                      <select id="group" name="group"><option value="ISSUE_CATEGORY">Issue category</option></select>
                      <input id="code" name="code">
                      <div class="modal-footer"><button type="submit" id="save">Save</button></div>
                    </form>
                  </div>
                </dialog>
                </main>
                """;
        String scenario = """
                const dialog = document.getElementById("modal-code-editor");
                const status = dialog.querySelector("[data-modal-status]");
                const save = document.getElementById("save");
                const shown = () => ({ open: dialog.open, hidden: status.hidden, text: status.textContent,
                  role: status.getAttribute("role"), disabled: save.disabled });
                document.getElementById("bad").click();
                await window.t.task();
                const unreadable = shown();
                dialog.close();
                await window.t.task();
                document.getElementById("good").click();
                await window.t.task();
                window.t.done({ unreadable, readable: shown() });
                """;
        JsonNode result = run(page(body, false), scenario, "1280,900");

        assertThat(result.at("/unreadable/open").asBoolean()).isTrue();
        assertThat(result.at("/unreadable/hidden").asBoolean()).as("the alert stays visible").isFalse();
        assertThat(result.at("/unreadable/text").asString()).isEqualTo("The stored attributes cannot be read.");
        assertThat(result.at("/unreadable/role").asString()).isEqualTo("alert");
        assertThat(result.at("/unreadable/disabled").asBoolean()).as("save is blocked").isTrue();
        assertThat(result.at("/readable/hidden").asBoolean()).isTrue();
        assertThat(result.at("/readable/text").asString()).isEmpty();
        assertThat(result.at("/readable/disabled").asBoolean()).isFalse();
    }

    @Test
    @DisplayName("the confirmation of a dangerous form asks again after the browser's own validation stopped the accepted "
            + "submit, shows the label of the form it asks about, and sends nothing once it was cancelled")
    void theConfirmationOfADangerousFormIsNeverSkipped() throws Exception {
        String body = """
                <main id="main">
                <form id="revoke" method="post" action="revoke" data-confirm-title="Revoke the token?"
                      data-confirm-submit="Revoke now">
                  <input id="reason" name="reason" required>
                  <button type="submit" id="revoke-send">Revoke</button>
                </form>
                <form id="retire" method="post" action="retire" data-confirm-title="Retire the rule set?">
                  <button type="submit" id="retire-send">Retire</button>
                </form>
                </main>
                <dialog id="modal-confirm-action" class="modal-dialog">
                  <h2 id="modal-confirm-action-title">Confirm action</h2>
                  <p id="modal-confirm-action-body"></p>
                  <button type="button" id="cancel" data-modal-close data-confirm-cancel>Cancel</button>
                  <button type="button" id="accept" data-confirm-accept>Confirm</button>
                </dialog>
                """;
        String scenario = """
                const sent = [];
                document.addEventListener("submit", (e) => { sent.push(e.target.id); e.preventDefault(); }, true);
                const dialog = document.getElementById("modal-confirm-action");
                const accept = document.getElementById("accept");
                // valid when the confirmation opens, emptied before it is accepted: the browser then stops the submit
                document.getElementById("reason").value = "typed";
                document.getElementById("revoke-send").click();
                await window.t.task();
                const asked = { open: dialog.open, label: accept.textContent };
                document.getElementById("reason").value = "";
                accept.click();
                await window.t.task();
                const blocked = { sent: sent.slice(), flag: document.getElementById("revoke").dataset.confirmAccepted || "" };
                document.getElementById("reason").value = "rotated";
                document.getElementById("revoke-send").click();
                await window.t.task();
                const again = { open: dialog.open, sent: sent.slice() };
                document.getElementById("cancel").click();
                await window.t.task();
                accept.click();
                await window.t.task();
                const cancelled = { open: dialog.open, sent: sent.slice() };
                document.getElementById("retire-send").click();
                await window.t.task();
                const other = { open: dialog.open, label: accept.textContent };
                accept.click();
                await window.t.task();
                window.t.done({ asked, blocked, again, cancelled, other, sent });
                """;
        JsonNode result = run(page(body, false), scenario, "1280,900");

        assertThat(result.at("/asked/open").asBoolean()).isTrue();
        assertThat(result.at("/asked/label").asString()).isEqualTo("Revoke now");
        assertThat(result.at("/blocked/sent").size()).as("the browser's validation stopped the submit").isZero();
        assertThat(result.at("/blocked/flag").asString()).as("no mark is left to skip the next confirmation").isEmpty();
        assertThat(result.at("/again/open").asBoolean()).as("the next submit asks again").isTrue();
        assertThat(result.at("/again/sent").size()).isZero();
        assertThat(result.at("/cancelled/open").asBoolean()).isFalse();
        assertThat(result.at("/cancelled/sent").size()).as("a cancelled confirmation sends nothing").isZero();
        assertThat(result.at("/other/open").asBoolean()).isTrue();
        assertThat(result.at("/other/label").asString()).as("the label of the form before does not stay")
                .isEqualTo("Confirm");
        assertThat(texts(result.get("sent"))).containsExactly("retire");
    }

    @Test
    @DisplayName("in a grid, a failed check row and the selected session row keep the colors of their state on the Tabulator rows")
    void gridRowsKeepTheColorsOfTheirState() throws Exception {
        String body = """
                <main id="main">
                <div class="table-wrap"><table id="verification-items" class="verification-items adaptive-table">
                  <thead><tr><th>#</th><th>What</th><th>Outcome</th></tr></thead>
                  <tbody>
                    <tr class="item-failed"><td class="num">1</td><td>Acknowledgment missing</td><td><span class="badge badge-FAIL">FAIL</span></td></tr>
                    <tr><td class="num">2</td><td>Handoff logged</td><td><span class="badge badge-PASS">PASS</span></td></tr>
                  </tbody></table></div>
                <div class="table-wrap"><table class="session-table adaptive-table">
                  <thead><tr><th>Session</th><th>Grants</th></tr></thead>
                  <tbody>
                    <tr class="session-row is-selected"><td>host:alpha</td><td class="num">3</td></tr>
                    <tr class="session-row"><td>host:beta</td><td class="num">1</td></tr>
                  </tbody></table></div>
                </main>
                """;
        String scenario = """
                await window.t.gridsReady();
                const background = (el) => el ? getComputedStyle(el).backgroundColor : "";
                const token = (name) => { const p = document.createElement("span"); p.style.backgroundColor = "var(" + name + ")";
                  document.body.appendChild(p); return getComputedStyle(p).backgroundColor; };
                window.t.done({
                  failed: background(document.querySelector(".verification-items .tabulator-row.item-failed")),
                  passed: background(document.querySelector(".verification-items .tabulator-row:not(.item-failed)")),
                  selected: background(document.querySelector(".session-table .tabulator-row.is-selected")),
                  other: background(document.querySelector(".session-table .tabulator-row:not(.is-selected)")),
                  danger: token("--danger-bg"), accent: token("--accent-soft")
                });
                """;
        JsonNode result = run(page(body, true), scenario, "1500,1000");

        assertThat(result.get("failed").asString()).isEqualTo(result.get("danger").asString())
                .isNotEqualTo(result.get("passed").asString());
        assertThat(result.get("selected").asString()).isEqualTo(result.get("accent").asString())
                .isNotEqualTo(result.get("other").asString());
    }

    @Test
    @DisplayName("the minimum width of a grid column is measured in the font its cells are drawn with: the same table in a larger font asks for wider columns")
    void columnWidthsFollowTheFontOfTheCells() throws Exception {
        String body = "<style>.large td, .large .tabulator-cell { font-size: 28px; }</style><main id=\"main\">"
                + "<div id=\"normal\">" + table() + "</div><div id=\"large\" class=\"large\">" + table() + "</div></main>";
        String scenario = """
                await window.t.gridsReady();
                const widths = (box) => [...document.querySelectorAll("#" + box + " .tabulator-col")]
                  .map((c) => parseFloat(c.style.minWidth));
                window.t.done({ normal: widths("normal"), large: widths("large") });
                """;
        JsonNode result = run(page(body, true), scenario, "1500,1000");

        List<Double> normal = numbers(result.get("normal"));
        List<Double> large = numbers(result.get("large"));
        assertThat(normal).hasSize(5);
        assertThat(large).hasSize(5);
        // the title column (a long word) and the id column (an id on one line) grow with the font of their cells
        assertThat(large.get(1)).isGreaterThan(normal.get(1) * 1.4);
        assertThat(large.get(2)).isGreaterThan(normal.get(2) * 1.4);
    }

    @Test
    @DisplayName("on a desktop the columns of a grid are laid out again when the grid itself gets narrower (no window resize), and still fit it without cutting a word")
    void columnWidthsFollowTheWidthOfTheGrid() throws Exception {
        String body = "<main id=\"main\"><div id=\"box\">" + table() + "</div></main>";
        String scenario = """
                await window.t.gridsReady();
                const grid = document.querySelector("#box .veridger-grid");
                const widths = () => [...grid.querySelectorAll(".tabulator-col")].map((c) => parseFloat(c.style.minWidth));
                const wide = widths();
                // narrower than what the content asks for in any font: the fonts of the platform set that width
                const asked = wide.reduce((a, b) => a + b, 0);
                document.getElementById("box").style.width = Math.floor(asked * 0.9) + "px";
                await window.t.frames();
                const narrow = widths();
                const split = [];
                for (const cell of grid.querySelectorAll(".tabulator-cell")) {
                  const walker = document.createTreeWalker(cell, NodeFilter.SHOW_TEXT);
                  for (let node = walker.nextNode(); node; node = walker.nextNode()) {
                    if (node.parentElement.closest(".cell-id")) { continue; }
                    const pattern = /\\S+/g;
                    let match;
                    while ((match = pattern.exec(node.data)) !== null) {
                      const range = document.createRange();
                      range.setStart(node, match.index);
                      range.setEnd(node, match.index + match[0].length);
                      const tops = new Set([...range.getClientRects()].filter((r) => r.width > 0).map((r) => Math.round(r.top)));
                      if (tops.size > 1) { split.push(match[0]); }
                    }
                  }
                }
                window.t.done({ wide, narrow, split, gridWidth: grid.clientWidth,
                  scrollWidth: grid.closest(".table-wrap").scrollWidth, wrapWidth: grid.closest(".table-wrap").clientWidth,
                  collapsed: grid.querySelectorAll(".tabulator-responsive-collapse dd").length });
                """;
        JsonNode result = run(page(body, true), scenario, "1500,1000");

        List<Double> wide = numbers(result.get("wide"));
        List<Double> narrow = numbers(result.get("narrow"));
        assertThat(narrow).hasSameSizeAs(wide);
        assertThat(narrow.stream().mapToDouble(Double::doubleValue).sum())
                .as("the minimum widths shrink to the new width of the grid")
                .isLessThan(wide.stream().mapToDouble(Double::doubleValue).sum())
                .isLessThanOrEqualTo(result.get("gridWidth").asDouble());
        assertThat(result.get("collapsed").asInt()).as("no column collapses on a desktop").isZero();
        assertThat(result.get("scrollWidth").asInt()).isLessThanOrEqualTo(result.get("wrapWidth").asInt() + 1);
        assertThat(texts(result.get("split"))).as("words cut inside, Korean included").isEmpty();
    }

    @Test
    @DisplayName("on a desktop a row of buttons that does not wrap (the attachment actions) stays inside its column when the grid gets narrower")
    void aRowOfButtonsThatDoesNotWrapFitsItsColumn() throws Exception {
        String body = "<main id=\"main\"><div id=\"box\">" + attachmentTable() + "</div></main>";
        String scenario = """
                await window.t.gridsReady();
                const grid = document.querySelector("#box .veridger-grid");
                const asked = [...grid.querySelectorAll(".tabulator-col")].map((c) => parseFloat(c.style.minWidth)).reduce((a, b) => a + b, 0);
                document.getElementById("box").style.width = Math.floor(asked * 0.8) + "px";
                await window.t.frames();
                const over = [...grid.querySelectorAll(".attachment-actions")].map((group) => {
                  const cell = group.closest(".tabulator-cell");
                  const inner = cell.getBoundingClientRect().right - parseFloat(getComputedStyle(cell).paddingRight);
                  return group.getBoundingClientRect().right - inner;
                });
                window.t.done({ over, collapsed: grid.querySelectorAll(".tabulator-responsive-collapse dd").length });
                """;
        JsonNode result = run(page(body, true), scenario, "1500,1000");

        assertThat(result.get("collapsed").asInt()).as("no column collapses on a desktop").isZero();
        assertThat(numbers(result.get("over"))).as("how far each row of buttons reaches past its column").hasSize(3)
                .allSatisfy(over -> assertThat(over).isLessThanOrEqualTo(0.5));
    }

    /** A list of four columns: a summary with long words, the two attachment buttons of a row, a project and an author. */
    private static String attachmentTable() {
        String row = """
                <tr><td class="cell-title">Communications acknowledgment checklist for the backup channel handoff</td>
                <td class="cell-nowrap"><span class="attachment-actions">
                <button type="button" class="ghost attachment-action" aria-label="Download"><svg class="icon" viewBox="0 0 24 24" aria-hidden="true"><path d="M12 3v12"/></svg></button>
                <button type="button" class="ghost attachment-action" aria-label="Details"><svg class="icon" viewBox="0 0 24 24" aria-hidden="true"><path d="M2 12h20"/></svg></button>
                </span></td>
                <td>Harbor Response Drill</td><td>codex:drill-coordinator</td></tr>
                """;
        return """
                <div class="table-wrap"><table class="adaptive-table">
                <thead><tr><th>Summary</th><th>Files</th><th>Project</th><th>Recorded by</th></tr></thead>
                <tbody>%s</tbody></table></div>
                """.formatted(row.repeat(3));
    }

    /** A list of five columns: a number, a title with long words, an id, a badge and a Korean owner. */
    private static String table() {
        StringBuilder rows = new StringBuilder();
        for (int i = 1; i <= 3; i++) {
            rows.append("""
                    <tr><td class="num">%d</td>
                    <td class="cell-title">Communications acknowledgment checklist for the backup channel handoff</td>
                    <td class="cell-id"><a href="#">OPS-ISSUE-000%d</a></td>
                    <td><span class="badge badge-OPEN">OPEN</span></td>
                    <td>검증요구사항 확인절차 책임자</td></tr>
                    """.formatted(i, i));
        }
        return """
                <div class="table-wrap"><table class="adaptive-table">
                <thead><tr><th>#</th><th>Title</th><th class="col-id">ID</th><th>State</th><th>Owner</th></tr></thead>
                <tbody>%s</tbody></table></div>
                """.formatted(rows);
    }

    private static String page(String body, boolean grids) {
        StringBuilder styles = new StringBuilder();
        for (String style : StaticAssets.STYLES) {
            styles.append("<link rel=\"stylesheet\" href=\"css/").append(style).append("\">");
        }
        return """
                <!DOCTYPE html>
                <html lang="en"><head><meta charset="utf-8"><title>Test</title>
                <script src="before.js"></script>
                %s
                </head><body>
                <div id="ui-toast" popover="manual"></div>
                %s
                <pre id="results"></pre>
                %s<script type="module" src="js/admin/main.js"></script>
                <script src="scenario.js" defer></script>
                </body></html>
                """.formatted(styles, body, grids ? "<script src=\"js/vendor/tabulator.min.js\" defer></script>\n" : "");
    }

    private JsonNode run(String html, String scenario, String windowSize) throws Exception {
        Path dir = Files.createTempDirectory(work, "page");
        StaticAssets.copy(dir, List.of(StaticAssets.GRIDS, StaticAssets.MODULES), StaticAssets.STYLES);
        Files.writeString(dir.resolve("before.js"), BEFORE, StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("scenario.js"), "\"use strict\";\nwindow.addEventListener(\"load\", async () => {\ntry {\n"
                + scenario + """
                } catch (failure) {
                  window.t.done({ scenarioError: String((failure && failure.stack) || failure) });
                }
                });
                """, StandardCharsets.UTF_8);
        Path page = dir.resolve("page.html");
        Files.writeString(page, html, StandardCharsets.UTF_8);
        HeadlessBrowser.Dump dump = HeadlessBrowser.dumpDom(dir, page.toUri().toString(), windowSize, 5000);
        JsonNode result = JSON.readTree(dump.results(RESULTS, "the scenario"));
        assertThat(result.path("scenarioError").isMissingNode()).as("the scenario ran to its end: %s",
                result.path("scenarioError")).isTrue();
        assertThat(texts(result.get("errors"))).as("errors of the scripts").isEmpty();
        return result;
    }

    private static List<Double> numbers(JsonNode array) {
        List<Double> values = new ArrayList<>();
        array.forEach(node -> values.add(node.asDouble()));
        return values;
    }

    private static List<String> texts(JsonNode array) {
        List<String> values = new ArrayList<>();
        array.forEach(node -> values.add(node.asString()));
        return values;
    }
}
