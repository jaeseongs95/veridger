// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.SimpleFileServer;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.ClassPathResource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.DevToolsBrowser;
import org.veridger.admin.support.HeadlessBrowser;
import org.veridger.admin.support.StaticAssets;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The module scripts and the style sheets of the admin pages in a real browser engine, on small pages of the test (no server,
 * no database): the project attributes that cannot be read, the warning style of a sensitive preset, the state of a grid row,
 * and the widths of the grid columns, which are measured in the font of the page and follow the width of the grid. Each page
 * is opened from the disk in the one headless Chrome or Edge of the tests ({@link DevToolsBrowser}); the test fails, it is not
 * skipped, when there is no browser.
 */
@VeridgerKind("CLI")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AdminPageScriptsTest {

    private static final Pattern RESULTS = Pattern.compile("<pre id=\"results\"[^>]*>(.*?)</pre>", Pattern.DOTALL);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    /** The one sentence of the page for stored values that cannot be read, which every dialog shows. */
    private static final String UNREADABLE = "The stored values cannot be read.";

    private static final String BEFORE = """
            "use strict";
            window.t = { errors: [] };
            window.addEventListener("error", (e) => window.t.errors.push(String(e.message)));
            window.addEventListener("unhandledrejection", (e) => window.t.errors.push(String(e.reason)));
            window.t.done = (results) => {
              document.getElementById("results").textContent = JSON.stringify(Object.assign({ errors: window.t.errors }, results));
              window.t.finish();
            };
            window.t.finished = new Promise((done) => { window.t.finish = done; });
            window.t.gridsReady = () => document.documentElement.dataset.vgGridsReady === "false"
              ? new Promise((done) => document.addEventListener("veridger:grids-ready", done, { once: true }))
              : Promise.resolve();
            window.t.frames = () => new Promise((done) => requestAnimationFrame(() => requestAnimationFrame(() => setTimeout(done, 30))));
            // a headless browser that dumps the DOM draws no frame while a modal dialog is open: wait for a task instead
            window.t.task = () => new Promise((done) => setTimeout(done, 0));
            // the width of every column that is drawn
            window.t.widths = (grid) => [...grid.querySelectorAll(".tabulator-col")].map((c) => c.getBoundingClientRect().width);
            // the words in the cells of a grid that are drawn on more than one line
            window.t.split = (grid, except) => {
              const split = [];
              for (const cell of grid.querySelectorAll(".tabulator-cell")) {
                const walker = document.createTreeWalker(cell, NodeFilter.SHOW_TEXT);
                for (let node = walker.nextNode(); node; node = walker.nextNode()) {
                  if (except && node.parentElement.closest(except)) { continue; }
                  for (const word of node.data.matchAll(/\\S+/g)) {
                    const range = document.createRange();
                    range.setStart(node, word.index);
                    range.setEnd(node, word.index + word[0].length);
                    const tops = new Set([...range.getClientRects()].filter((r) => r.width > 0).map((r) => Math.round(r.top)));
                    if (tops.size > 1) { split.push(word[0]); }
                  }
                }
              }
              return split;
            };
            // makes the box as narrow as its grid can be with every word (an id is one, too) on one line
            window.t.narrowest = async (box) => {
              const grid = box.querySelector(".veridger-grid");
              let [low, high] = [0, Math.floor(box.getBoundingClientRect().width)];
              const set = async (width) => { box.style.width = width + "px"; await window.t.frames(); };
              while (high - low > 1) {
                const width = Math.floor((low + high) / 2);
                await set(width);
                if (window.t.split(grid).length === 0) { high = width; } else { low = width; }
              }
              await set(high);
              return high;
            };
            // Looks for the least width of the box at which every column is shown, and measures at each such width on the way, that
            // one included, how far each row of buttons reaches past its column.
            window.t.buttonsPastTheirColumn = async (box) => {
              const grid = box.querySelector(".veridger-grid");
              const over = [];
              let [low, high] = [0, Math.floor(box.getBoundingClientRect().width)];
              while (high - low > 1) {
                const width = Math.floor((low + high) / 2);
                box.style.width = width + "px";
                await window.t.frames();
                if (grid.querySelector(".tabulator-responsive-collapse dd") !== null) { low = width; continue; }
                high = width;
                over.push([...grid.querySelectorAll(".attachment-actions")].map((group) => {
                  const cell = group.closest(".tabulator-cell");
                  const inner = cell.getBoundingClientRect().right - parseFloat(getComputedStyle(cell).paddingRight);
                  return group.getBoundingClientRect().right - inner;
                }));
              }
              return { over };
            };
            // drags the edge of a column as the mouse does
            window.t.drag = async (column, by) => {
              const edge = column.nextElementSibling;
              const box = edge.getBoundingClientRect();
              const at = { bubbles: true, cancelable: true, button: 0,
                clientX: box.left + box.width / 2, clientY: box.top + box.height / 2 };
              edge.dispatchEvent(new MouseEvent("mousedown", at));
              document.body.dispatchEvent(new MouseEvent("mousemove", { ...at, clientX: at.clientX + by }));
              document.body.dispatchEvent(new MouseEvent("mouseup", { ...at, clientX: at.clientX + by }));
              await window.t.frames();
            };
            """;
    /**
     * The functions of a scenario that say what is drawn: {@code parse(color)}, {@code drawn(element, end, own)}, the color of the
     * element on all that is around it (a gradient as its first or last color, {@code end}), and {@code ratio(a, b)}.
     */
    private static final String COLORS = """
            const parse = (c) => {
              const rgb = c.match(/^rgba?\\(([^)]+)\\)$/);
              const srgb = c.match(/^color\\(srgb ([^)]+)\\)$/);
              const parts = (rgb ? rgb[1] : srgb ? srgb[1] : "").split(/[\\s,\\/]+/).filter(Boolean).map(Number);
              if (parts.length < 3) { throw new Error("unknown color " + c); }
              const scale = rgb ? 1 : 255;
              return { r: parts[0] * scale, g: parts[1] * scale, b: parts[2] * scale, a: parts.length > 3 ? parts[3] : 1 };
            };
            const over = (top, under) => ({ r: top.r * top.a + under.r * (1 - top.a), g: top.g * top.a + under.g * (1 - top.a),
              b: top.b * top.a + under.b * (1 - top.a), a: 1 });
            // the element and what is around it, from the page down: an opacity fades an element with all that is in it
            // (a gradient is drawn as its first or as its last color)
            const ground = (style, end) => {
              const stops = style.backgroundImage.match(/rgba?\\([^)]+\\)/g);
              return parse(stops ? stops.at(end) : style.backgroundColor); };
            const drawn = (el, end, own) => {
              const path = [];
              for (let node = el; node; node = node.parentElement) { path.unshift(getComputedStyle(node)); }
              const draw = (i, backdrop) => {
                if (i === path.length) { return own ? over(own, backdrop) : backdrop; }
                const inside = draw(i + 1, over(ground(path[i], end), backdrop));
                return over({ ...inside, a: Number(path[i].opacity) }, backdrop);
              };
              return draw(0, { r: 255, g: 255, b: 255, a: 1 });
            };
            const linear = (v) => { const s = v / 255; return s <= 0.04045 ? s / 12.92 : Math.pow((s + 0.055) / 1.055, 2.4); };
            const luminance = (c) => [c.r, c.g, c.b].map(linear)
              .reduce((sum, v, i) => sum + v * [0.2126, 0.7152, 0.0722][i], 0);
            const ratio = (a, b) => (Math.max(luminance(a), luminance(b)) + 0.05) / (Math.min(luminance(a), luminance(b)) + 0.05);
            """;

    /** The assets of the console and the page of the test that runs, which each test writes anew. */
    private final Path work;
    /** The one browser of the tests; each page has cookies, storage and a cache of its own in it. */
    @AutoClose
    private final DevToolsBrowser browser;

    AdminPageScriptsTest(@TempDir Path work) throws Exception {
        this.work = work;
        StaticAssets.copy(work, List.of(StaticAssets.GRIDS, StaticAssets.MODULES), StaticAssets.STYLES);
        Files.writeString(work.resolve("before.js"), BEFORE, StandardCharsets.UTF_8);
        browser = DevToolsBrowser.startForFiles(work.resolve("browser"), 1280, 900);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1532")
    @Test
    @DisplayName("project attributes whose stored JSON cannot be read keep the edit dialog from being saved, say so in the "
            + "sentence of the page for unreadable values, and are not replaced by the defaults; readable ones unlock it again")
    void unreadableProjectAttributesBlockTheSave() throws Exception {
        String body = """
                <main id="main"><h1>Projects</h1>
                <button type="button" id="good" data-modal-open="modal-project-edit" data-project="P1" data-version="3"
                        data-name="One" data-attrs='{"kinds":["A"]}'>Edit one</button>
                <button type="button" id="bad" data-modal-open="modal-project-edit" data-project="P2" data-version="4"
                        data-name="Two" data-attrs='{"kinds": ["A"'>Edit two</button>
                <dialog id="modal-project-edit" class="modal-dialog">
                  <p class="alert alert-danger" data-modal-status role="alert" hidden></p>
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
                const status = dialog.querySelector("[data-modal-status]");
                document.getElementById("good").click();
                const readable = { disabled: save.disabled, a: checked("A"), b: checked("B"),
                  alert: !status.hidden };
                dialog.close();
                await window.t.task();
                document.getElementById("bad").click();
                save.click();
                const unreadable = { open: dialog.open, disabled: save.disabled, a: checked("A"), b: checked("B"),
                  hidden: status.hidden, role: status.getAttribute("role"), text: status.textContent, sent };
                dialog.close();
                await window.t.task();
                document.getElementById("good").click();
                const again = { disabled: save.disabled, alert: !status.hidden };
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
        assertThat(result.at("/unreadable/hidden").asBoolean()).isFalse();
        assertThat(result.at("/unreadable/role").asString()).isEqualTo("alert");
        assertThat(result.at("/unreadable/text").asString()).isEqualTo(UNREADABLE);
        assertThat(result.at("/unreadable/b").asBoolean()).as("the default is not filled in").isFalse();
        assertThat(result.at("/unreadable/a").asBoolean()).as("the value of the project before is gone").isFalse();
        assertThat(result.at("/again/disabled").asBoolean()).isFalse();
        assertThat(result.at("/again/alert").asBoolean()).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1533")
    @Test
    @DisplayName("a preset with sensitive scopes is drawn in the warning colors, not like the other secondary preset buttons")
    void sensitivePresetShowsTheWarningStyle() throws Exception {
        String body = """
                <main id="main">
                <button type="button" class="secondary btn-sm custom-preset-btn" id="plain">Plain</button>
                <button type="button" class="secondary btn-sm custom-preset-btn" data-sensitive="true" id="sensitive">Sensitive</button>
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

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1534")
    @Test
    @DisplayName("after the project of a write form is switched, a choice list gets back the choice made before even though "
            + "it has a value of its own, a typed field gets back its text, every box of a list its tick, with the number of the "
            + "chosen tags, and a choice that the new page no longer offers is not forced")
    void aProjectSwitchKeepsTheChoicesOfTheForm() throws Exception {
        String body = """
                <main id="main">
                <form id="case-form" method="post" action="tests">
                  <select name="project" data-project-reload="page.html">
                    <option value="p1">P1</option><option value="p2">P2</option></select>
                  <button type="button" id="switch" data-project-reload-trigger>Switch</button>
                  <select id="case-kind" name="kind"><option value="UNIT" selected>Unit</option><option value="MANUAL">Manual</option></select>
                  <select id="case-state" name="state"><option value="ACTIVE" selected>Active</option>
                    <option value="GONE">Gone</option></select>
                  <input id="case-title" name="title">
                  <fieldset data-tag-picker><legend>Tags</legend>
                    <div data-tag-search-bar hidden><input data-tag-search></div>
                    <label data-tag-option><input type="checkbox" name="tags" value="SMOKE">Smoke</label>
                    <label data-tag-option><input type="checkbox" name="tags" value="SECURITY">Security</label>
                    <label data-tag-option><input type="checkbox" name="tags" value="SLOW" checked>Slow</label>
                    <p data-tag-count hidden data-count-pattern="{0} chosen, {1} of {2} shown"></p></fieldset>
                  <label><input type="radio" name="scope" value="ALL" checked>All</label>
                  <label><input type="radio" name="scope" value="ONE">One</label>
                </form>
                </main>
                """;
        // the page loads twice: once for the project before and once for the one that is switched to
        String scenario = """
                const field = (id) => document.getElementById(id);
                const ticked = (name) => [...document.querySelectorAll("input[name=" + name + "]:checked")].map((box) => box.value);
                if (new URLSearchParams(window.location.search).get("project") !== "p2") {
                  field("case-kind").value = "MANUAL";
                  field("case-state").value = "GONE";
                  field("case-title").value = "Typed before";
                  for (const box of document.querySelectorAll("[name=tags], [name=scope][value=ONE]")) { box.click(); }
                  const select = document.querySelector("[data-project-reload]");
                  select.dataset.projectReload = window.location.pathname;
                  select.value = "p2";
                  field("switch").click();
                  return;
                }
                window.t.done({ kind: field("case-kind").value, state: field("case-state").value, title: field("case-title").value,
                  tags: ticked("tags"), scope: ticked("scope"), count: document.querySelector("[data-tag-count]").textContent,
                  left: window.sessionStorage.length });
                """;
        String offered = body + """
                <script>
                  if (window.location.search) { document.querySelector("option[value=GONE]").remove(); }
                </script>
                """;
        JsonNode result = run(page(offered, false), scenario, "1280,900");

        assertThat(result.get("kind").asString()).as("the choice made before").isEqualTo("MANUAL");
        assertThat(result.get("state").asString()).as("a choice that is no longer offered").isEqualTo("ACTIVE");
        assertThat(result.get("title").asString()).isEqualTo("Typed before");
        assertThat(texts(result.get("tags"))).as("every tag that was chosen, and none that was taken off")
                .containsExactly("SMOKE", "SECURITY");
        assertThat(texts(result.get("scope"))).containsExactly("ONE");
        assertThat(result.get("count").asString()).as("the number of the chosen tags").isEqualTo("2 chosen, 3 of 3 shown");
        assertThat(result.get("left").asInt()).as("the draft is used once").isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1535")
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
                    <form id="code-editor-form" method="post" action="codes" data-operational-slots="{}">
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
                  disabled: save.disabled });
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
        assertThat(result.at("/unreadable/text").asString()).as("the same sentence as every other dialog")
                .isEqualTo(UNREADABLE);
        assertThat(result.at("/unreadable/disabled").asBoolean()).as("save is blocked").isTrue();
        assertThat(result.at("/readable/hidden").asBoolean()).isTrue();
        assertThat(result.at("/readable/text").asString()).isEmpty();
        assertThat(result.at("/readable/disabled").asBoolean()).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1536")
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

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1537")
    @ParameterizedTest
    @ValueSource(strings = {"", "  "})
    @DisplayName("a dangerous form whose confirmation texts are blank asks under the dialog's own title and button, also after "
            + "another form asked on a page before")
    void aBlankConfirmationTextStillAsks(String text) throws Exception {
        String body = """
                <main id="main">
                <form id="revoke" method="post" action="revoke" data-confirm-title="Revoke?" data-confirm-submit="Revoke now">
                  <button type="submit" id="revoke-send">Revoke</button>
                </form>
                <form id="retire" method="post" action="retire" data-confirm-title="%s" data-confirm-submit="%s">
                  <button type="submit" id="retire-send">Retire</button>
                </form>
                </main>
                <dialog id="modal-confirm-action" class="modal-dialog">
                  <h2 id="modal-confirm-action-title">Confirm action</h2>
                  <p id="modal-confirm-action-body"></p>
                  <button type="button" id="cancel" data-modal-close data-confirm-cancel>Cancel</button>
                  <button type="button" id="accept" data-confirm-accept>Confirm</button>
                </dialog>
                """.formatted(text, text);
        String scenario = """
                const dialog = document.getElementById("modal-confirm-action");
                document.getElementById("revoke-send").click();
                document.getElementById("cancel").click();
                await window.t.task();
                document.dispatchEvent(new Event("veridger:before-page"));
                document.dispatchEvent(new Event("veridger:page"));
                const sent = [];
                document.addEventListener("submit", (e) => { sent.push(e.target.id); e.preventDefault(); }, true);
                document.getElementById("retire-send").click();
                await window.t.task();
                const asked = { open: dialog.open, sent: sent.slice(), label: document.getElementById("accept").textContent,
                  title: document.getElementById("modal-confirm-action-title").textContent };
                document.getElementById("accept").click();
                await window.t.task();
                window.t.done({ asked, sent });
                """;
        JsonNode result = run(page(body, false), scenario, "1280,900");

        assertThat(result.at("/asked/open").asBoolean()).isTrue();
        assertThat(result.at("/asked/sent")).isEmpty();
        assertThat(result.at("/asked/title").asString()).isEqualTo("Confirm action");
        assertThat(result.at("/asked/label").asString()).isEqualTo("Confirm");
        assertThat(texts(result.get("sent"))).containsExactly("retire");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1538")
    @Test
    @DisplayName("reopening the confirmation dialog synchronously after cancel keeps the new form when the queued close event arrives")
    void reopeningConfirmSynchronouslyAfterCancelStillSubmitsNewForm() throws Exception {
        String body = """
                <main id="main">
                <form id="revoke" method="post" action="revoke" data-confirm-title="Revoke?">
                  <button type="submit" id="revoke-send">Revoke</button>
                </form>
                <form id="retire" method="post" action="retire" data-confirm-title="Retire?">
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
                document.getElementById("revoke-send").click();
                document.getElementById("cancel").click();
                // Reopen before the queued close event from the cancelled dialog fires
                document.getElementById("retire-send").click();
                await window.t.task();
                const openBeforeAccept = dialog.open;
                document.getElementById("accept").click();
                await window.t.task();
                window.t.done({ openBeforeAccept, sent });
                """;
        JsonNode result = run(page(body, false), scenario, "1280,900");

        assertThat(result.get("openBeforeAccept").asBoolean()).isTrue();
        assertThat(texts(result.get("sent"))).containsExactly("retire");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1539")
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
                  selected: background(document.querySelector(".session-table .tabulator-row.is-selected[data-vg-selected]")),
                  other: background(document.querySelector(".session-table .tabulator-row:not(.is-selected, [data-vg-selected])")),
                  danger: token("--danger-bg"), accent: token("--accent-soft")
                });
                """;
        JsonNode result = runInFrames(page(body, true), scenario, "1500,1000");

        assertThat(result.get("failed").asString()).isEqualTo(result.get("danger").asString())
                .isNotEqualTo(result.get("passed").asString());
        assertThat(result.get("selected").asString()).isEqualTo(result.get("accent").asString())
                .isNotEqualTo(result.get("other").asString());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1540")
    @Test
    @DisplayName("the width that a grid column needs is measured in the font its cells are drawn with: the same table in a larger "
            + "font keeps its words whole only with wider columns")
    void columnWidthsFollowTheFontOfTheCells() throws Exception {
        String body = "<style>.large td, .large .tabulator-cell { font-size: 28px; }</style><main id=\"main\">"
                + "<div id=\"normal\">" + table() + "</div><div id=\"large\" class=\"large\">" + table() + "</div></main>";
        String scenario = """
                await window.t.gridsReady();
                const widths = async (id) => {
                  const box = document.getElementById(id);
                  await window.t.narrowest(box);
                  return window.t.widths(box);
                };
                window.t.done({ normal: await widths("normal"), large: await widths("large") });
                """;
        JsonNode result = runInFrames(page(body, true), scenario, "1500,1000");

        List<Double> normal = numbers(result.get("normal"));
        List<Double> large = numbers(result.get("large"));
        assertThat(normal).hasSize(5);
        assertThat(large).hasSize(5);
        // the title column (a long word) and the id column (an id on one line) grow with the font of their cells
        assertThat(large.get(1)).isGreaterThan(normal.get(1) * 1.4);
        assertThat(large.get(2)).isGreaterThan(normal.get(2) * 1.4);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1541")
    @Test
    @DisplayName("on a desktop the columns of a grid are laid out again when the grid itself gets narrower (no window resize), and still fit it without cutting a word")
    void columnWidthsFollowTheWidthOfTheGrid() throws Exception {
        String body = "<main id=\"main\"><div id=\"box\">" + table() + "</div></main>";
        String scenario = """
                await window.t.gridsReady();
                const grid = document.querySelector("#box .veridger-grid");
                const box = document.getElementById("box");
                // narrower than what the content asks for in any font: the fonts of the platform set that width
                const asked = await window.t.narrowest(box);
                const wide = window.t.widths(grid);
                box.style.width = Math.floor(asked * 0.9) + "px";
                await window.t.frames();
                const narrow = window.t.widths(grid);
                const split = window.t.split(grid, ".cell-id");
                window.t.done({ wide, narrow, split, gridWidth: grid.clientWidth,
                  scrollWidth: grid.closest(".table-wrap").scrollWidth, wrapWidth: grid.closest(".table-wrap").clientWidth,
                  collapsed: grid.querySelectorAll(".tabulator-responsive-collapse dd").length });
                """;
        JsonNode result = runInFrames(page(body, true), scenario, "1500,1000");

        List<Double> wide = numbers(result.get("wide"));
        List<Double> narrow = numbers(result.get("narrow"));
        assertThat(narrow).hasSameSizeAs(wide);
        assertThat(narrow.stream().mapToDouble(Double::doubleValue).sum())
                .as("the columns shrink to the new width of the grid")
                .isLessThan(wide.stream().mapToDouble(Double::doubleValue).sum())
                .isLessThanOrEqualTo(result.get("gridWidth").asDouble());
        assertThat(result.get("collapsed").asInt()).as("no column collapses on a desktop").isZero();
        assertThat(result.get("scrollWidth").asInt()).isLessThanOrEqualTo(result.get("wrapWidth").asInt() + 1);
        assertThat(texts(result.get("split"))).as("words cut inside, Korean included").isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1542")
    @Test
    @DisplayName("on a desktop a row of buttons that does not wrap (the attachment actions) stays inside its column when the grid gets narrower")
    void aRowOfButtonsThatDoesNotWrapFitsItsColumn() throws Exception {
        String body = "<main id=\"main\"><div id=\"box\">" + attachmentTable() + "</div></main>";
        String scenario = """
                await window.t.gridsReady();
                window.t.done(await window.t.buttonsPastTheirColumn(document.getElementById("box")));
                """;
        JsonNode result = runInFrames(page(body, true), scenario, "1500,1000");

        assertThatEveryRowOfButtonsFits(result);
    }

    private static void assertThatEveryRowOfButtonsFits(JsonNode result) {
        assertThat(result.get("over")).as("how far each row of buttons reaches past its column, at each width with every column shown")
                .isNotEmpty()
                .allSatisfy(atOneWidth -> assertThat(numbers(atOneWidth)).hasSize(3)
                        .allSatisfy(over -> assertThat(over).isLessThanOrEqualTo(0.5)));
    }

    /** A list of four columns: a summary with long words, the two attachment buttons of a row, a project and an author. */
    private static String attachmentTable() {
        return attachmentTable(false);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1543")
    @Test
    @DisplayName("on a desktop a row of buttons that does not wrap stays inside its column also when each button is the "
            + "only shown child of its own form (a write with its hidden fields)")
    void aRowOfButtonsInFormsFitsItsColumn() throws Exception {
        String body = "<main id=\"main\"><div id=\"box\">" + attachmentTable(true) + "</div></main>";
        String scenario = """
                await window.t.gridsReady();
                const forms = document.querySelectorAll("#box .veridger-grid .attachment-actions form").length;
                const measured = await window.t.buttonsPastTheirColumn(document.getElementById("box"));
                window.t.done({ ...measured, forms });
                """;
        JsonNode result = runInFrames(page(body, true), scenario, "1500,1000");

        assertThat(result.get("forms").asInt()).as("the buttons sit in their forms").isEqualTo(6);
        assertThatEveryRowOfButtonsFits(result);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1544")
    @Test
    @DisplayName("a cell that is the header of its row (<th scope=\"row\"> with its own name) stays the header of its row "
            + "with that name once the table is a grid")
    void aRowHeaderStaysARowHeaderInTheGrid() throws Exception {
        String body = """
                <main id="main">
                <div class="table-wrap"><table class="adaptive-table">
                  <thead><tr><th>#</th><th>What</th><th>Outcome</th></tr></thead>
                  <tbody>
                    <tr><td class="num">1</td><th scope="row" aria-label="Check 1: Acknowledgment"><span class="cell-label">What</span>Acknowledgment</th><td>FAIL</td></tr>
                    <tr><td class="num">2</td><th scope="row" aria-label="Check 2: Handoff"><span class="cell-label">What</span>Handoff</th><td>PASS</td></tr>
                  </tbody></table></div>
                </main>
                """;
        String scenario = """
                await window.t.gridsReady();
                const headers = [...document.querySelectorAll(".veridger-grid .tabulator-row [role='rowheader']")];
                const grid = document.querySelector(".veridger-grid");
                const count = (role) => grid.querySelectorAll("[role='" + role + "']").length;
                // the elements between the table and a role that a table does not know break the table apart
                const stray = [...grid.querySelectorAll("[role='row'], [role='cell'], [role='rowheader'], [role='columnheader']")]
                  .flatMap((el) => { const between = [];
                    for (let up = el.parentElement; up !== grid; up = up.parentElement) {
                      const role = up.getAttribute("role");
                      if (role && !["none", "rowgroup", "row"].includes(role)) { between.push(role); }
                    }
                    return between; });
                window.t.done({ labels: headers.map((h) => h.getAttribute("aria-label")),
                  table: grid.getAttribute("role"), owns: grid.hasAttribute("aria-owns"), rows: count("row"),
                  groups: count("rowgroup"),
                  columns: [...grid.querySelectorAll("[role='columnheader']")].map((c) => c.textContent.trim()), stray,
                  cells: document.querySelectorAll(".veridger-grid .tabulator-row .tabulator-cell[role='cell']").length });
                """;
        JsonNode result = runInFrames(page(body, true), scenario, "1500,1000");

        assertThat(texts(result.get("labels"))).containsExactly("Check 1: Acknowledgment", "Check 2: Handoff");
        assertThat(result.get("cells").asInt()).as("the other cells of the two rows").isEqualTo(4);
        assertThat(result.get("table").asString()).isEqualTo("table");
        assertThat(result.get("owns").asBoolean()).as("the table points at no rows that it owns as a grid").isFalse();
        assertThat(result.get("rows").asInt()).as("the header row and the two rows").isEqualTo(3);
        assertThat(result.get("groups").asInt()).as("the header and the body").isEqualTo(2);
        assertThat(texts(result.get("columns"))).containsExactly("#", "What", "Outcome");
        assertThat(texts(result.get("stray"))).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1545")
    @Test
    @DisplayName("the project choice of a compact filter bar only takes the choice: moving through it sends nothing, its "
            + "own button sends the filter with the project chosen")
    void theProjectChoiceOfTheCompactBarWaitsForItsButton() throws Exception {
        String body = """
                <main id="main">
                <form class="list-filters" id="filters" method="get" action="tests">
                  <div class="filter-field"><label for="project">Project</label>
                    <select id="project" name="project"><option value="p1" selected>P1</option><option value="p2">P2</option></select></div>
                  <button type="submit">Search</button>
                </form>
                </main>
                """;
        String scenario = """
                const sent = [];
                document.addEventListener("submit", (e) => { sent.push(new FormData(e.target).get("project")); e.preventDefault(); });
                const proxy = document.querySelector("[data-filter-primary] select");
                proxy.value = "p2";
                proxy.dispatchEvent(new Event("change", { bubbles: true }));
                const afterChange = sent.slice();
                const apply = document.querySelector("[data-filter-primary] button");
                apply.click();
                window.t.done({ afterChange, sent, label: apply.textContent, type: apply.type });
                """;
        JsonNode result = run(page(body, false), scenario, "390,844");

        assertThat(result.get("afterChange").size()).as("a new choice alone sends nothing").isZero();
        assertThat(texts(result.get("sent"))).containsExactly("p2");
        assertThat(result.get("label").asString()).isEqualTo("Search");
        assertThat(result.get("type").asString()).isEqualTo("button");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1546")
    @Test
    @DisplayName("the lifecycle confirmation of milestones is sent once: while it is sent its buttons are disabled and "
            + "cancelling keeps it open; a failed write unlocks it and cancel closes it again")
    void theMilestoneConfirmationIsLockedWhileItIsSent() throws Exception {
        String body = """
                <main id="main">
                <dialog id="modal-milestone-lifecycle" class="modal-dialog">
                  <div class="modal-body">
                    <form id="milestone-lifecycle-modal-form" method="post" action="milestones/status" data-send-once>
                      <div class="modal-footer"><div class="modal-footer-actions">
                        <button type="button" id="cancel" class="secondary" data-modal-close>Cancel</button>
                        <button type="submit" id="confirm">Close milestones</button>
                      </div></div>
                    </form>
                  </div>
                </dialog>
                </main>
                """;
        String scenario = """
                const sent = [];
                // what the page itself drops (a second submit) is not sent
                document.addEventListener("submit", (e) => { if (!e.defaultPrevented) { sent.push(e.target.id); } e.preventDefault(); });
                const dialog = document.getElementById("modal-milestone-lifecycle");
                const form = document.getElementById("milestone-lifecycle-modal-form");
                const cancel = document.getElementById("cancel");
                const confirm = document.getElementById("confirm");
                dialog.showModal();
                form.requestSubmit(confirm);
                form.requestSubmit(confirm);
                const sending = { confirmDisabled: confirm.disabled, cancelDisabled: cancel.disabled, sent: sent.slice() };
                dialog.dispatchEvent(new MouseEvent("click", { bubbles: true, clientX: -10, clientY: -10 }));
                const escape = new Event("cancel", { cancelable: true });
                dialog.dispatchEvent(escape);
                sending.openAfterBackdropAndEscape = dialog.open;
                sending.escapeBlocked = escape.defaultPrevented;
                form.dispatchEvent(new CustomEvent("veridger:write-failed", { bubbles: true }));
                const failed = { confirmDisabled: confirm.disabled, cancelDisabled: cancel.disabled };
                cancel.click();
                await window.t.task();
                window.t.done({ sending, failed, closed: !dialog.open });
                """;
        JsonNode result = run(page(body, false), scenario, "1280,900");

        assertThat(texts(result.at("/sending/sent"))).as("the second submit is dropped")
                .containsExactly("milestone-lifecycle-modal-form");
        assertThat(result.at("/sending/confirmDisabled").asBoolean()).isTrue();
        assertThat(result.at("/sending/cancelDisabled").asBoolean()).isTrue();
        assertThat(result.at("/sending/openAfterBackdropAndEscape").asBoolean()).isTrue();
        assertThat(result.at("/sending/escapeBlocked").asBoolean()).isTrue();
        assertThat(result.at("/failed/confirmDisabled").asBoolean()).isFalse();
        assertThat(result.at("/failed/cancelDisabled").asBoolean()).isFalse();
        assertThat(result.get("closed").asBoolean()).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1547")
    @Test
    @DisplayName("a link, a form or the back button used while a write is being sent says that it waits for the write, "
            + "and the address stays the one shown")
    void whatIsUsedDuringAWriteSaysItWaits() throws Exception {
        String body = """
                <script>window.fetch = () => new Promise(() => {});</script>
                <p id="navigation-status" data-write-pending="A form is being sent." hidden></p>
                <div class="global-alerts"></div>
                <main id="main"><h1>Codes</h1>
                <form id="save" method="post" action="codes"><input name="code" value="A"><button type="submit" id="send">Save</button></form>
                <a id="other" href="/codes">Codes</a>
                </main>
                """;
        String scenario = """
                const toasts = () => [...document.querySelectorAll("#ui-toast .toast")].map((t) => t.textContent);
                const shown = window.location.href;
                document.getElementById("send").click();
                window.dispatchEvent(new PopStateEvent("popstate", { state: null }));
                const back = { toasts: toasts(), address: window.location.href === shown };
                document.getElementById("other").click();
                const link = { toasts: toasts(), address: window.location.href === shown };
                window.t.done({ back, link });
                """;
        JsonNode result = run(page(body, false), scenario, "1280,900");

        assertThat(texts(result.at("/back/toasts"))).containsExactly("A form is being sent.");
        assertThat(result.at("/back/address").asBoolean()).isTrue();
        assertThat(texts(result.at("/link/toasts"))).containsExactly("A form is being sent.", "A form is being sent.");
        assertThat(result.at("/link/address").asBoolean()).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1548")
    @Test
    @DisplayName("on a phone the body of a dialog keeps a focused field out from under its sticky footer: its scroll padding "
            + "is at least as tall as the footer, also when the buttons of the footer wrap onto more rows")
    void theStickyFooterOfADialogLeavesRoomForTheFocus() throws Exception {
        String body = """
                <main id="main">
                <button type="button" id="open" data-modal-open="modal-x">Open</button>
                <dialog id="modal-x" class="modal-dialog">
                  <div class="modal-body">
                    <form method="post" action="grants">
                      <input name="a"><input name="b"><input name="c">
                      <div class="modal-footer"><span class="muted"></span><div class="modal-footer-actions">
                        <button type="button" class="secondary" data-modal-close>Cancel without saving the scopes</button>
                        <button type="button" class="danger">Revoke every scope of this project</button>
                        <button type="submit">Save the scopes of this session</button>
                      </div></div>
                    </form>
                  </div>
                </dialog>
                </main>
                """;
        String scenario = """
                const dialog = document.getElementById("modal-x");
                document.getElementById("open").click();
                await window.t.task();
                const footer = dialog.querySelector(".modal-footer").getBoundingClientRect().height;
                const padding = parseFloat(getComputedStyle(dialog.querySelector(".modal-body")).scrollPaddingBottom);
                window.t.done({ footer, padding });
                """;
        JsonNode result = run(page(body, false), scenario, "390,844");

        assertThat(result.get("footer").asDouble()).as("the buttons wrap onto more than one row").isGreaterThan(80);
        assertThat(result.get("padding").asDouble()).isGreaterThanOrEqualTo(result.get("footer").asDouble());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1656")
    @Test
    @DisplayName("the bar of the chosen milestones, which stays at the top of the window, hides no part of a control that takes the "
            + "focus, forwards or backwards, on a laptop, on a phone and at a zoom of 200%")
    void theBarOfTheChosenMilestonesHidesNoFocus() throws Exception {
        String body = """
                <main id="main"><div class="milestone-page" data-milestone-list data-selected-pattern="{0} selected">
                <div class="card milestone-selection" data-milestone-selection hidden>
                  <strong role="status" data-milestone-selected-count></strong>
                  <button type="button" class="secondary btn-sm" data-milestone-bulk-action="CLOSED">Close</button>
                  <button type="button" class="secondary btn-sm" data-milestone-bulk-action="ARCHIVED">Archive</button>
                  <button type="button" class="secondary btn-sm" data-milestone-bulk-action="ACTIVE">Activate again</button>
                  <button type="button" class="secondary btn-sm milestone-selection-clear" data-milestone-select="CLEAR">Clear
                    selection</button>
                </div>
                <section class="card">
                  <button type="button" id="all" data-milestone-select="ALL">All in this list</button>
                  <table class="milestone-table milestone-table-choice"><tbody>%s</tbody></table>
                </section></div></main>
                """.formatted("""
                <tr data-milestone='{"id":"M1","name":"1.0.0","status":"ACTIVE","state":"READY_TO_CLOSE"}'>
                  <td class="cell-choice"><input type="checkbox" class="milestone-select-box" aria-label="Select 1.0.0"></td>
                  <td class="cell-main"><a class="milestone-name" href="#">1.0.0</a></td>
                  <td class="cell-menu"><button type="button" class="ghost btn-sm" aria-label="Actions">⋯</button></td></tr>
                """.repeat(30));
        String scenario = """
                document.getElementById("all").click();
                await window.t.frames();
                const bar = document.querySelector(".milestone-selection");
                const controls = [...document.querySelectorAll("#main table :is(a, button, input)")];
                const hidden = [];
                let stuck = 0;
                for (const el of [...controls, ...controls.toReversed()]) {
                  el.focus();
                  const box = el.getBoundingClientRect();
                  if (bar.getBoundingClientRect().top < 100) { stuck++; }
                  if (!el.contains(document.elementFromPoint(box.left + box.width / 2, box.top + 2))) {
                    hidden.push(el.outerHTML.slice(0, 60) + " at " + Math.round(box.top)); }
                }
                window.t.done({ focused: controls.length, stuck, hidden });
                """;
        for (String windowSize : List.of("1280,800", "390,844", "640,400")) {
            JsonNode result = runInFrames(page(body, false), scenario, windowSize);

            assertThat(result.get("focused").asInt()).as("controls of the list").isEqualTo(3 * 30);
            assertThat(result.get("stuck").asInt()).as("focused while the bar was at the top at %s", windowSize).isGreaterThan(60);
            assertThat(texts(result.get("hidden"))).as("focused controls under the bar at %s", windowSize).isEmpty();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1657")
    @Test
    @DisplayName("a row of tabs that is wider than a phone has a shadow at each edge that hides a tab, and none at its ends")
    void aRowOfTabsShowsThatItGoesOn() throws Exception {
        String body = """
                <main id="main"><nav class="tab-row">%s</nav></main>
                """.formatted("<a href=\"#\" style=\"width: 100px\" aria-label=\"Tab\"></a>".repeat(6));
        try (DevToolsBrowser page = browser.page(390, 844)) {
            page.open(write(page(body, false), "window.t.done({});").toUri().toString());
            List<List<Boolean>> shadows = new ArrayList<>();
            for (String place : List.of("0", "row.scrollWidth / 4", "row.scrollWidth")) {
                JsonNode points = page.evaluate("""
                        (() => {
                          const row = document.querySelector(".tab-row");
                          row.scrollLeft = %s;
                          const box = row.getBoundingClientRect();
                          return [box.left - 4, box.left + 1, box.right - 2, box.top + row.clientHeight / 2].map(Math.floor);
                        })()""".formatted(place));
                Path picture = work.resolve("tabs.png");
                page.captureViewport(picture);
                BufferedImage drawn = ImageIO.read(picture.toFile());
                int middle = points.get(3).asInt();
                int ground = drawn.getRGB(points.get(0).asInt(), middle);
                shadows.add(List.of(drawn.getRGB(points.get(1).asInt(), middle) != ground,
                        drawn.getRGB(points.get(2).asInt(), middle) != ground));
            }
            assertThat(shadows).as("a shadow at the left and at the right edge: at the start, on the way and at the end")
                    .containsExactly(List.of(false, true), List.of(true, true), List.of(true, false));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1549")
    @Test
    @DisplayName("on a 320px screen (a 640px window at 200%) a file name or a project attribute without a space wraps "
            + "inside its card: the page does not get wider than the window")
    void textWithoutSpacesWrapsOnANarrowScreen() throws Exception {
        String scenario = """
                window.t.done({ scroll: document.documentElement.scrollWidth, width: document.documentElement.clientWidth });
                """;
        JsonNode result = run(page(cardOfTextWithoutSpaces(), false), scenario, "320,640");

        assertThat(result.get("scroll").asInt()).isLessThanOrEqualTo(result.get("width").asInt());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1709")
    @Test
    @DisplayName("the viewer of an attachment is the full-screen dialog of the others on a phone, and wider than the others and "
            + "centered from a tablet on")
    void theViewerOfAnAttachmentFitsEveryScreen() throws Exception {
        String body = """
                <main id="main"><dialog id="viewer" class="modal-dialog"><div class="modal-body">
                <div class="attachment-viewer"><div class="attachment-viewer-bar">file.txt</div></div></div></dialog>
                <dialog id="other" class="modal-dialog"><div class="modal-body">text</div></dialog></main>
                """;
        // the dialogs are laid out in the window less the gutter that the page keeps for its scroll bar
        String scenario = """
                const area = document.createElement("div");
                area.style.cssText = "position: fixed; left: 0; right: 0; top: 0; height: 1px";
                document.body.append(area);
                const boxOf = (id) => {
                  const dialog = document.getElementById(id);
                  dialog.showModal();
                  const box = dialog.getBoundingClientRect();
                  const edge = area.getBoundingClientRect().right;
                  dialog.close();
                  return { left: box.left, right: edge - box.right, width: box.width };
                };
                const other = boxOf("other");
                const box = boxOf("viewer");
                window.t.done({ left: box.left, right: box.right, width: box.width, otherLeft: other.left, otherWidth: other.width });
                """;
        for (String windowSize : List.of("320,568", "390,844")) {
            JsonNode phone = runInFrames(page(body, false), scenario, windowSize);
            assertThat(phone.get("width").asDouble()).as("the width at %s", windowSize)
                    .isEqualTo(phone.get("otherWidth").asDouble());
            assertThat(phone.get("left").asDouble()).as("the left edge at %s", windowSize).isZero()
                    .isEqualTo(phone.get("otherLeft").asDouble());
        }
        JsonNode wide = runInFrames(page(body, false), scenario, "1280,900");
        assertThat(wide.get("width").asDouble()).as("wider than a dialog of 800px").isGreaterThan(800);
        assertThat(wide.get("left").asDouble()).as("centered").isCloseTo(wide.get("right").asDouble(), within(1.0));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1710")
    @Test
    @DisplayName("the text of the review guidelines and the choice of their file are written in the size of every field, and on a "
            + "touch screen the button that chooses the file is as tall as a finger needs")
    void theGuidelineFieldsHaveTheSizeOfAField() throws Exception {
        String body = """
                <main id="main"><form><textarea id="text" class="guidelines-text">Rules</textarea>
                <input id="file" type="file"></form></main>
                """;
        String scenario = """
                const file = document.getElementById("file");
                window.t.done({ text: parseFloat(getComputedStyle(document.getElementById("text")).fontSize),
                  file: parseFloat(getComputedStyle(file).fontSize),
                  button: parseFloat(getComputedStyle(file, "::file-selector-button").minHeight),
                  height: file.getBoundingClientRect().height });
                """;
        JsonNode result = runInFrames(page(body, false), scenario, "390,844", page -> page.setViewport(390, 844, true));

        assertThat(result.get("text").asDouble()).isGreaterThanOrEqualTo(16);
        assertThat(result.get("file").asDouble()).isGreaterThanOrEqualTo(16);
        assertThat(result.get("button").asDouble()).isGreaterThanOrEqualTo(44);
        assertThat(result.get("height").asDouble()).isGreaterThanOrEqualTo(44);
    }

    /** A card whose link, code and project attribute are one long file name without a space. */
    private static String cardOfTextWithoutSpaces() {
        String token = "release-candidate-evidence-bundle-" + "0123456789abcdef".repeat(6) + ".tar.zst";
        return """
                <main id="main">
                <section class="card"><h2>Files</h2>
                  <ul class="plain-list"><li><a href="#">%1$s</a></li><li><code>%1$s</code></li></ul>
                  <div class="pill-list"><span class="project-attr"><span class="muted">Kind:</span><span>%1$s</span></span></div>
                </section>
                </main>
                """.formatted(token);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1550")
    @Test
    @DisplayName("the current page of the sub-section tabs and of the version kinds looks the same")
    void theCurrentPageOfEveryRowOfPageLinksLooksTheSame() throws Exception {
        String body = """
                <main id="main">
                <nav class="tab-list"><a class="tab-btn" id="tab" aria-current="page" href="#">Current tab</a></nav>
                <nav class="version-kinds"><a class="button secondary" id="kind" aria-current="page" href="#">Current kind</a></nav>
                </main>
                """;
        String scenario = """
                const look = (id) => { const s = getComputedStyle(document.getElementById(id));
                  return [s.backgroundColor, s.color, s.borderTopColor, s.boxShadow, s.fontWeight].join(" | "); };
                window.t.done({ tab: look("tab"), kind: look("kind") });
                """;
        JsonNode result = run(page(body, false), scenario, "1280,900");

        assertThat(result.get("kind").asString()).isEqualTo(result.get("tab").asString());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1551")
    @Test
    @DisplayName("the format and the code group of a system attribute cannot be changed in its editor, yet the form still "
            + "sends their values; the editor of another attribute leaves them free and sends them once")
    void theLockedChoicesOfASystemAttributeStillSendTheirValues() throws Exception {
        String body = """
                <main id="main">
                <button type="button" id="system" data-modal-open="modal-attr-def" data-attr-def-action="edit" data-system="true"
                        data-name="kinds" data-type="CODE" data-code-group="PROJECT_KIND">System</button>
                <button type="button" id="plain" data-modal-open="modal-attr-def" data-attr-def-action="edit" data-system="false"
                        data-name="owner" data-type="TEXT" data-code-group="">Plain</button>
                <dialog id="modal-attr-def" class="modal-dialog">
                  <h2 id="modal-attr-def-title">Attribute</h2>
                  <form id="attr-def-form" method="post" action="project-attributes">
                    <input id="attr-def-name" name="name">
                    <select id="attr-def-type" name="type"><option value="TEXT">Text</option><option value="CODE">Code</option></select>
                    <select id="attr-def-codeGroup" name="codeGroup"><option value="">None</option><option value="PROJECT_KIND">Kind</option></select>
                    <button type="submit" id="save">Save</button>
                  </form>
                </dialog>
                </main>
                """;
        String scenario = """
                const form = document.getElementById("attr-def-form");
                const dialog = document.getElementById("modal-attr-def");
                const state = () => ({ typeDisabled: document.getElementById("attr-def-type").disabled,
                  groupDisabled: document.getElementById("attr-def-codeGroup").disabled,
                  types: new FormData(form).getAll("type"), groups: new FormData(form).getAll("codeGroup") });
                document.getElementById("system").click();
                const system = state();
                dialog.close();
                await window.t.task();
                document.getElementById("plain").click();
                window.t.done({ system, plain: state() });
                """;
        JsonNode result = run(page(body, false), scenario, "1280,900");

        assertThat(result.at("/system/typeDisabled").asBoolean()).isTrue();
        assertThat(result.at("/system/groupDisabled").asBoolean()).isTrue();
        assertThat(texts(result.at("/system/types"))).containsExactly("CODE");
        assertThat(texts(result.at("/system/groups"))).containsExactly("PROJECT_KIND");
        assertThat(result.at("/plain/typeDisabled").asBoolean()).isFalse();
        assertThat(texts(result.at("/plain/types"))).containsExactly("TEXT");
        assertThat(texts(result.at("/plain/groups"))).containsExactly("");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1552")
    @Test
    @DisplayName("a dialog form sent while another write is still being sent is refused, not locked: its buttons work, its "
            + "edits count as unsaved again, it is sent once the first write is over, and a failure unlocks it too")
    void aFormRefusedDuringAnotherWriteIsNotLocked() throws Exception {
        String body = """
                <script>
                  window.requests = [];
                  window.fetch = (url) => new Promise((done, fail) => window.requests.push({ url: String(url), fail }));
                </script>
                <p id="navigation-status" data-write-pending="A form is being sent." data-write-failed="Not saved." hidden></p>
                <div class="global-alerts"></div>
                <main id="main"><h1>Milestones</h1>
                <form id="first" method="post" action="codes"><button type="submit" id="first-send">Save</button></form>
                <button type="button" id="open" data-modal-open="modal-milestone-lifecycle">Open</button>
                <dialog id="modal-milestone-lifecycle" class="modal-dialog">
                  <form id="milestone-lifecycle-modal-form" method="post" action="milestones/status" data-send-once>
                    <input id="reason" name="reason">
                    <button type="button" id="cancel" data-modal-close>Cancel</button>
                    <button type="submit" id="confirm" data-busy-text="Sending">Close milestones</button>
                  </form>
                </dialog>
                </main>
                """;
        String scenario = """
                const dialog = document.getElementById("modal-milestone-lifecycle");
                const cancel = document.getElementById("cancel");
                const confirm = document.getElementById("confirm");
                const reason = document.getElementById("reason");
                const logged = [];
                console.error = (...parts) => logged.push(parts.map(String).join(" "));
                const state = () => ({ open: dialog.open, confirm: confirm.disabled, label: confirm.textContent,
                  cancel: cancel.disabled, locked: dialog.dataset.modalLocked === "true", dirty: dialog.dataset.dirty === "true",
                  requests: window.requests.length });
                document.getElementById("first-send").click();
                document.getElementById("open").click();
                reason.value = "typed";
                reason.dispatchEvent(new Event("input", { bubbles: true }));
                confirm.click();
                const refused = state();
                window.requests[0].fail(new Error("first write failed"));
                await window.t.task();
                confirm.click();
                const sending = state();
                window.requests[1]?.fail(new Error("second write failed"));
                await window.t.task();
                const failed = { ...state(), told: dialog.querySelector("[data-spa-write-error]")?.textContent };
                delete dialog.dataset.dirty;
                cancel.click();
                await window.t.task();
                const closed = !dialog.open;
                // closed while it is sent, by the page itself, and opened again before the close event arrives
                document.getElementById("open").click();
                confirm.click();
                dialog.close();
                await window.t.task();
                document.getElementById("open").click();
                window.requests[2]?.fail(new Error("third write failed"));
                await window.t.task();
                window.t.done({ refused, sending, failed, closed, reopened: state(), logged });
                """;
        JsonNode result = run(page(body, false), scenario, "1280,900");

        for (String moment : List.of("refused", "failed", "reopened")) {
            JsonNode state = result.get(moment);
            assertThat(state.get("open").asBoolean()).as("%s: open", moment).isTrue();
            assertThat(state.get("confirm").asBoolean()).as("%s: the submit is disabled", moment).isFalse();
            assertThat(state.get("label").asString()).as("%s: label of the submit", moment).isEqualTo("Close milestones");
            assertThat(state.get("cancel").asBoolean()).as("%s: cancel is disabled", moment).isFalse();
            assertThat(state.get("locked").asBoolean()).as("%s: locked", moment).isFalse();
        }
        assertThat(result.at("/refused/requests").asInt()).as("the refused form was not sent").isEqualTo(1);
        assertThat(result.at("/refused/dirty").asBoolean()).as("the edits of the refused form are unsaved").isTrue();
        assertThat(result.at("/sending/requests").asInt()).as("sent once the first write was over").isEqualTo(2);
        assertThat(result.at("/sending/locked").asBoolean()).isTrue();
        assertThat(result.at("/sending/confirm").asBoolean()).isTrue();
        assertThat(result.at("/failed/dirty").asBoolean()).as("the edits of the failed write are unsaved").isTrue();
        assertThat(result.at("/failed/told").asString()).isEqualTo("Not saved.");
        assertThat(result.get("closed").asBoolean()).isTrue();
        assertThat(texts(result.get("logged"))).as("every failure is logged").hasSize(3);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1553")
    @Test
    @DisplayName("a page that cannot be loaded says so and logs why, also when the failure carries no reason")
    void aPageThatCannotBeLoadedIsLogged() throws Exception {
        String body = """
                <script>window.reasons = [new TypeError("connection lost"), null];
                  window.fetch = () => Promise.reject(window.reasons.shift());</script>
                <p id="navigation-status" data-load-failed="Could not load." hidden></p>
                <div class="global-alerts"></div>
                <main id="main"><h1>Codes</h1><a id="other" href="/codes">Codes</a></main>
                """;
        String scenario = """
                const logged = [];
                console.error = (...parts) => logged.push(parts.map(String).join(" "));
                const told = [];
                for (let i = 0; i < 2; i += 1) {
                  document.getElementById("other").click();
                  await window.t.task();
                  told.push(document.querySelector("[data-spa-nav-error] span")?.textContent ?? "nothing");
                }
                window.t.done({ logged, told });
                """;
        JsonNode result = run(page(body, false), scenario, "1280,900");

        assertThat(texts(result.get("told"))).containsExactly("Could not load.", "Could not load.");
        assertThat(texts(result.get("logged"))).hasSize(2);
        assertThat(texts(result.get("logged")).getFirst()).contains("connection lost");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1554")
    @Test
    @DisplayName("a code editor that the page opens by itself keeps the alert of stored attributes that cannot be read, and "
            + "one opened from its button does not show the attributes of the code before; the same holds when the list of the "
            + "operational attributes cannot be read")
    void unreadableCodeAttributesAreToldHoweverTheEditorOpens() throws Exception {
        String editor = """
                <main id="main">
                <button type="button" id="good" data-modal-open="modal-code-editor" data-code-action="edit"
                        data-group="ISSUE_CATEGORY" data-code="GOOD" data-attrs='{"slot1": "stored"}'>Edit good</button>
                <button type="button" id="bad" data-modal-open="modal-code-editor" data-code-action="edit"
                        data-group="ISSUE_CATEGORY" data-code="BAD" data-attrs='{"slot1": "x"'>Edit bad</button>
                <dialog id="modal-code-editor" class="modal-dialog" data-open-on-load="%s">
                  <h2 id="modal-code-editor-title">Edit code</h2>
                  <p class="alert alert-danger" role="alert" data-modal-status hidden></p>
                  <form id="code-editor-form" method="post" action="codes" data-operational-slots='%s' data-code-action="edit"
                        data-original-attrs='%s'>
                    <select id="group" name="group"><option value="ISSUE_CATEGORY">Issue category</option></select>
                    <input id="code" name="code">
                    <div data-code-slot><input id="slot" name="slot1" data-slot-column="slot1"></div>
                    <button type="submit" id="save">Save</button>
                  </form>
                </dialog>
                </main>
                """;
        String shown = """
                const dialog = document.getElementById("modal-code-editor");
                const status = dialog.querySelector("[data-modal-status]");
                const shown = () => ({ open: dialog.open, alert: status.hidden ? "" : status.textContent,
                  disabled: document.getElementById("save").disabled, slot: document.getElementById("slot").value });
                """;
        for (String body : List.of(editor.formatted("true", "{}", "{\"slot1\": \"x\""),
                editor.formatted("true", "{\"ISSUE_CATEGORY\": [\"slot1\"", "{}"))) {
            JsonNode alone = run(page(body, false), shown + """
                    await window.t.task();
                    window.t.done(shown());
                    """, "1280,900");
            assertThat(alone.get("open").asBoolean()).isTrue();
            assertThat(alone.get("alert").asString()).isEqualTo(UNREADABLE);
            assertThat(alone.get("disabled").asBoolean()).isTrue();
        }

        JsonNode clicked = run(page(editor.formatted("false", "{}", "{}"), false), shown + """
                document.getElementById("good").click();
                const good = shown();
                dialog.close();
                document.getElementById("bad").click();
                await window.t.task();
                window.t.done({ good, bad: shown() });
                """, "1280,900");
        assertThat(clicked.at("/good/slot").asString()).isEqualTo("stored");
        assertThat(clicked.at("/bad/slot").asString()).as("the value of the code before").isEmpty();
        assertThat(clicked.at("/bad/alert").asString()).as("the late close event keeps the alert").isEqualTo(UNREADABLE);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1555")
    @Test
    @DisplayName("the editor of a system attribute that opens again after a refused edit keeps its name, format and code "
            + "group fixed and still sends them; a refused new attribute stays free")
    void aRefusedEditOfASystemAttributeStaysLocked() throws Exception {
        String editor = """
                <style>* { transition: none !important; }</style>
                <main id="main">
                <dialog id="modal-attr-def" class="modal-dialog" data-open-on-load="true">
                  <h2 id="modal-attr-def-title" data-title-add="Add" data-title-edit="Edit">Add</h2>
                  <form id="attr-def-form" method="post" action="project-attributes" data-attr-def-action="%s">
                    %s
                    <input id="attr-def-name" name="name" value="kinds">
                    <select id="attr-def-type" name="type"><option value="TEXT">Text</option><option value="CODE" selected>Code</option></select>
                    <select id="attr-def-codeGroup" name="codeGroup"><option value="">None</option><option value="PROJECT_KIND" selected>Kind</option></select>
                    <button type="submit" id="save">Save</button>
                  </form>
                </dialog>
                </main>
                """;
        String scenario = """
                const form = document.getElementById("attr-def-form");
                // the cursor, the opacity and whether the text is in the secondary color, of each field, light and dark
                const states = ["light", "dark"].flatMap((theme) => {
                  document.documentElement.dataset.theme = theme;
                  const probe = document.body.appendChild(document.createElement("span"));
                  probe.style.color = "var(--text-secondary)";
                  const secondary = getComputedStyle(probe).color;
                  probe.remove();
                  return [...form.querySelectorAll("input:not([type=hidden]), select")].map((field) => {
                    const style = getComputedStyle(field);
                    return [style.cursor, style.opacity, style.color === secondary].join(" "); }); });
                window.t.done({ states, open: document.getElementById("modal-attr-def").open,
                  title: document.getElementById("modal-attr-def-title").textContent,
                  name: document.getElementById("attr-def-name").readOnly,
                  type: document.getElementById("attr-def-type").disabled,
                  group: document.getElementById("attr-def-codeGroup").disabled,
                  looks: ["light", "dark"].flatMap((theme) => {
                    document.documentElement.dataset.theme = theme;
                    return [...form.querySelectorAll("input:not([type=hidden]), select")].map((field) => {
                      const style = getComputedStyle(field);
                      return [theme, field.id, style.backgroundColor, style.borderTopStyle].join(" "); }); }),
                  types: new FormData(form).getAll("type"), groups: new FormData(form).getAll("codeGroup") });
                """;
        JsonNode edited = run(page(editor.formatted("edit", "<span data-attr-def-system hidden></span>"), false), scenario,
                "1280,900");
        assertThat(edited.get("open").asBoolean()).isTrue();
        assertThat(edited.get("title").asString()).isEqualTo("Edit");
        assertThat(edited.get("name").asBoolean()).as("the name is fixed").isTrue();
        assertThat(edited.get("type").asBoolean()).as("the format is fixed").isTrue();
        assertThat(edited.get("group").asBoolean()).as("the code group is fixed").isTrue();
        assertThat(texts(edited.get("types"))).containsExactly("CODE");
        assertThat(texts(edited.get("groups"))).containsExactly("PROJECT_KIND");

        JsonNode added = run(page(editor.formatted("add", ""), false), scenario, "1280,900");
        assertThat(added.get("title").asString()).isEqualTo("Add");
        assertThat(texts(edited.get("looks"))).as("a fixed field looks different from one that can be changed, light and dark")
                .hasSize(6).doesNotContainAnyElementsOf(texts(added.get("looks")));
        assertThat(texts(edited.get("states"))).as("a fixed field refuses the pointer and is not faded")
                .hasSize(6).containsOnly("not-allowed 1 true");
        assertThat(texts(added.get("states"))).as("a free field does not refuse the pointer").hasSize(6)
                .noneMatch(state -> state.startsWith("not-allowed"));
        assertThat(added.get("name").asBoolean() || added.get("type").asBoolean() || added.get("group").asBoolean())
                .as("a new attribute is free").isFalse();
        assertThat(texts(added.get("types"))).containsExactly("CODE");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1556")
    @Test
    @DisplayName("the back button of the error page goes back only while the entry before is of this origin; otherwise, and "
            + "for a fallback of another site, it opens the start page")
    void theBackButtonStaysInTheApplication() throws Exception {
        String body = """
                <meta name="veridger-base" content="#start">
                <main id="main"><button type="button" id="back" data-go-back data-fallback="https://other.example/">Back</button></main>
                """;
        String scenario = """
                let backs = 0;
                window.history.back = () => { backs += 1; };
                const press = (canGoBack) => {
                  Object.defineProperty(window, "navigation", { value: { canGoBack }, configurable: true });
                  document.getElementById("back").click();
                  return { backs, hash: window.location.hash };
                };
                window.t.done({ inside: press(true), outside: press(false) });
                """;
        JsonNode result = run(page(body, false), scenario, "1280,900");

        assertThat(result.at("/inside/backs").asInt()).isEqualTo(1);
        assertThat(result.at("/inside/hash").asString()).isEmpty();
        assertThat(result.at("/outside/backs").asInt()).as("no step back to another site").isEqualTo(1);
        assertThat(result.at("/outside/hash").asString()).isEqualTo("#start");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1557")
    @Test
    @DisplayName("a search or a project changed in the filter sheet shows in the compact filter bar too")
    void theCompactBarFollowsTheFilterSheet() throws Exception {
        String filters = """
                <main id="main"><form class="list-filters" method="get" action="tests">
                <div class="filter-field"><label for="field">Field</label>%s</div>
                <button type="submit">Search</button></form></main>
                """;
        String scenario = """
                const source = document.getElementById("field");
                source.value = "p2";
                source.dispatchEvent(new Event("%s", { bubbles: true }));
                window.t.done({ bar: document.querySelector("[data-filter-primary] :is(select, input)").value });
                """;
        JsonNode search = run(page(filters.formatted("<input type=\"search\" id=\"field\" name=\"q\" value=\"p1\">"), false),
                scenario.formatted("input"), "390,844");
        JsonNode project = run(page(filters.formatted("<select id=\"field\" name=\"project\"><option value=\"p1\" selected>P1"
                + "</option><option value=\"p2\">P2</option></select>"), false), scenario.formatted("change"), "390,844");

        assertThat(search.get("bar").asString()).isEqualTo("p2");
        assertThat(project.get("bar").asString()).isEqualTo("p2");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1558")
    @Test
    @DisplayName("only a table with its own page links says that sorting covers the current page; once the grid is taken down "
            + "nothing points at that sentence any more, and the cells of a column shown again have their roles")
    void theSortNoticeBelongsToThePagedTable() throws Exception {
        String body = "<main id=\"main\"><section id=\"alone\">" + table() + "</section><section id=\"paged\">" + table()
                + "<nav class=\"pager\"><a rel=\"next\" href=\"#\">Next</a></nav></section></main>";
        String scenario = """
                await window.t.gridsReady();
                const grid = (id) => document.querySelector("#" + id + " .veridger-grid");
                const paged = grid("paged");
                const described = paged.getAttribute("aria-describedby") || "";
                const notice = { alone: document.querySelectorAll("#alone [data-vg-sort-note]").length,
                  aloneDescribed: grid("alone").hasAttribute("aria-describedby"),
                  paged: document.querySelectorAll("#paged [data-vg-sort-note]").length,
                  resolved: Boolean(described && document.getElementById(described)) };
                const column = window.Tabulator.findTable(paged)[0].getColumns()[4];
                column.hide();
                column.show();
                const cells = [...paged.querySelectorAll(".tabulator-cell")];
                const roleless = cells.filter((cell) => !cell.hasAttribute("role")).length;
                // the next page has no such list
                document.dispatchEvent(new Event("veridger:before-page"));
                document.querySelector("#paged .table-wrap").remove();
                document.dispatchEvent(new Event("veridger:page"));
                window.t.done({ notice, cells: cells.length, roleless,
                  left: paged.hasAttribute("aria-describedby"), notes: document.querySelectorAll("[data-vg-sort-note]").length });
                """;
        JsonNode result = runInFrames(page(body, true), scenario, "1500,1000");

        assertThat(result.at("/notice/alone").asInt()).as("the table without page links").isZero();
        assertThat(result.at("/notice/aloneDescribed").asBoolean()).isFalse();
        assertThat(result.at("/notice/paged").asInt()).isEqualTo(1);
        assertThat(result.at("/notice/resolved").asBoolean()).isTrue();
        assertThat(result.get("cells").asInt()).isPositive();
        assertThat(result.get("roleless").asInt()).isZero();
        assertThat(result.get("left").asBoolean()).as("a description that points at nothing").isFalse();
        assertThat(result.get("notes").asInt()).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1559")
    @Test
    @DisplayName("a column that did not fit when the grid was built gets the room its header needs with the sort arrow once "
            + "the grid is wide enough for it")
    void aColumnShownLaterHasRoomForItsHeader() throws Exception {
        String body = """
                <main id="main"><div id="box" style="width: 420px; max-width: 150px"><div class="table-wrap">
                <table class="adaptive-table">
                <thead><tr><th class="col-p1">Title</th><th class="col-p1">State</th><th class="col-p2">Milestone</th></tr></thead>
                <tbody><tr><td class="cell-title">The title of a record that takes all of the room there is left in its row</td>
                <td>Open</td><td>1.0</td></tr></tbody></table></div></div></main>
                """;
        String scenario = """
                await window.t.gridsReady();
                const shown = () => [...document.querySelectorAll("#box .tabulator-col")]
                  .filter((c) => c.getClientRects().length > 0).map((c) => c.textContent.trim());
                const before = shown();
                document.getElementById("box").style.maxWidth = "none";
                await window.t.frames();
                const cut = [...document.querySelectorAll("#box .tabulator-col-title")]
                  .filter((title) => title.firstElementChild.getBoundingClientRect().right > title.getBoundingClientRect().right + 1)
                  .map((title) => title.textContent.trim());
                window.t.done({ before, after: shown(), cut });
                """;
        JsonNode result = runInFrames(page(body, true), scenario, "1500,1000");

        assertThat(texts(result.get("before"))).as("the columns that fit at first").doesNotContain("Milestone");
        assertThat(texts(result.get("after"))).containsExactly("Title", "State", "Milestone");
        assertThat(texts(result.get("cut"))).as("headers that reach out of their column").isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1560")
    @Test
    @DisplayName("a column the owner resized keeps its width when the grid is laid out again, and the title column gets the "
            + "free room before the short ones")
    void theWidthTheOwnerChoseStays() throws Exception {
        String body = "<main id=\"main\"><div id=\"box\">" + table() + "</div></main>";
        String scenario = """
                await window.t.gridsReady();
                const grid = document.querySelector("#box .veridger-grid");
                const laidOut = window.t.widths(grid);
                await window.t.drag(grid.querySelectorAll(".tabulator-col")[1], -120);
                const chosen = window.t.widths(grid)[1];
                document.getElementById("box").style.width = (document.getElementById("box").clientWidth - 40) + "px";
                await window.t.frames();
                window.t.done({ laidOut, chosen, kept: window.t.widths(grid)[1] });
                """;
        JsonNode result = runInFrames(page(body, true), scenario, "1500,1000");

        List<Double> laidOut = numbers(result.get("laidOut"));
        assertThat(laidOut.get(1)).as("the title is the widest column").isEqualTo(laidOut.stream()
                .mapToDouble(Double::doubleValue).max().orElseThrow());
        assertThat(result.get("chosen").asDouble()).as("the edge follows the mouse").isBetween(laidOut.get(1) - 121, laidOut.get(1) - 119);
        assertThat(result.get("kept").asDouble()).isBetween(result.get("chosen").asDouble() - 1,
                result.get("chosen").asDouble() + 1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1561")
    @Test
    @DisplayName("in a crowded grid the words of the cells are broken before a word of a header is cut off")
    void aCrowdedGridKeepsItsHeadersWhole() throws Exception {
        String body = """
                <main id="main"><div style="width: 430px"><div class="table-wrap"><table class="adaptive-table">
                <thead><tr><th class="col-p1">Name</th><th class="col-p1">Responsibilities</th><th class="col-p1">Note</th></tr></thead>
                <tbody><tr><td>Acknowledgmentsandhandoffs</td><td>None</td><td>Communicationschecklist</td></tr></tbody>
                </table></div></div></main>
                """;
        String scenario = """
                await window.t.gridsReady();
                const asked = [...document.querySelectorAll(".tabulator-cell")].map((cell) => {
                  const range = document.createRange();
                  range.selectNodeContents(cell);
                  return new Set([...range.getClientRects()].map((r) => Math.round(r.top))).size;
                });
                const cut = [...document.querySelectorAll(".tabulator-col-title")]
                  .filter((title) => title.firstElementChild.getBoundingClientRect().right > title.getBoundingClientRect().right + 1)
                  .map((title) => title.textContent.trim());
                window.t.done({ broken: Math.max(...asked) > 1, cut,
                  columns: [...document.querySelectorAll(".tabulator-col")].filter((c) => c.getClientRects().length > 0).length });
                """;
        JsonNode result = runInFrames(page(body, true), scenario, "1500,1000");

        assertThat(result.get("columns").asInt()).as("no column collapses on a desktop").isEqualTo(3);
        assertThat(result.get("broken").asBoolean()).as("the grid is too narrow for the words of the cells").isTrue();
        assertThat(texts(result.get("cut"))).as("headers that are cut off").isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1562")
    @Test
    @DisplayName("a header that needs more lines in a narrower column is shown to its end, and the row of headers is no higher than that")
    void aHeaderOfMoreLinesIsShownToItsEnd() throws Exception {
        String body = """
                <main id="main"><div class="table-wrap"><table class="adaptive-table">
                <thead><tr><th class="col-p1">Session</th><th class="col-p1">Status</th><th class="col-p1">Last acknowledged rev</th>
                <th class="col-p2">Acknowledged at</th></tr></thead>
                <tbody><tr><td>example:admin-test-author</td><td><span class="badge">Current</span></td><td class="num">1</td>
                <td class="cell-time"><time datetime="2026-11-06T11:20:15Z">2026-11-06T11:20:15Z</time></td></tr></tbody>
                </table></div></main>
                """;
        String scenario = """
                await window.t.gridsReady();
                const titles = [...document.querySelectorAll(".tabulator-col-title")].filter((title) => title.checkVisibility());
                window.t.done({ cut: [...document.querySelectorAll(".tabulator-col")]
                  .filter((col) => col.querySelector(".tabulator-col-title").getBoundingClientRect().bottom
                    > col.getBoundingClientRect().bottom)
                  .map((col) => col.textContent.trim()),
                  header: document.querySelector(".tabulator-header").getBoundingClientRect().height,
                  title: Math.max(...titles.map((title) => title.getBoundingClientRect().height)) });
                """;
        for (int width : List.of(700, 740, 768, 820)) {
            JsonNode result = runInFrames(page(body, true), scenario, width + ",1000");
            assertThat(texts(result.get("cut"))).as("headers cut off at %s", width).isEmpty();
            assertThat(result.get("header").asDouble())
                    .as("the header is as high as its highest title and the space around it at %s", width)
                    .isLessThan(result.get("title").asDouble() + 40);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1563")
    @Test
    @DisplayName("a column the owner widens takes the room of the others also when each has only what its content asks for, and "
            + "the grid does not scroll")
    void aWidenedColumnTakesTheRoomOfTheOthers() throws Exception {
        String body = "<main id=\"main\"><div id=\"box\">" + table() + "</div></main>";
        String scenario = """
                await window.t.gridsReady();
                const grid = document.querySelector("#box .veridger-grid");
                await window.t.narrowest(document.getElementById("box"));
                const before = window.t.widths(grid)[1];
                await window.t.drag(grid.querySelectorAll(".tabulator-col")[1], 36);
                const after = window.t.widths(grid);
                const wrap = grid.closest(".table-wrap");
                window.t.done({ before, after: after[1], over: after.reduce((sum, width) => sum + width, 0) - grid.clientWidth,
                  scrolls: wrap.scrollWidth - wrap.clientWidth });
                """;
        JsonNode result = runInFrames(page(body, true), scenario, "1500,1000");

        assertThat(result.get("after").asDouble()).isEqualTo(result.get("before").asDouble() + 36);
        assertThat(result.get("over").asInt()).as("what the columns are wider than the grid").isLessThanOrEqualTo(0);
        assertThat(result.get("scrolls").asInt()).isLessThanOrEqualTo(0);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1564")
    @Test
    @DisplayName("in a narrow column the id of a verified record goes below its badge and stays inside the column")
    void theTargetOfAVerificationStaysInANarrowColumn() throws Exception {
        String body = """
                <main id="main"><div id="cell" style="width: 72px"><div class="verification-targets">
                <span class="verification-target-item verification-targets-primary"><span class="badge">Task</span>
                <a class="code" href="#">DEMO-T-0001</a></span></div></div></main>
                """;
        String scenario = """
                const range = document.createRange();
                range.selectNodeContents(document.querySelector("a.code"));
                window.t.done({ text: range.getBoundingClientRect().right,
                  cell: document.getElementById("cell").getBoundingClientRect().right });
                """;
        JsonNode result = run(page(body, false), scenario, "1500,1000");

        assertThat(result.get("text").asDouble()).isLessThanOrEqualTo(result.get("cell").asDouble() + 1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1565")
    @Test
    @DisplayName("the current item of a row of links or of a menu, the selected row of a grid and a button that is busy or "
            + "disabled keep their look under the pointer")
    void theCurrentItemKeepsItsLookUnderThePointer() throws Exception {
        String body = """
                <style>* { transition: none !important; }</style>
                <main id="main">
                <a class="tab-btn" id="tab" aria-current="page" href="#">Tab</a>
                <nav class="version-kinds"><a class="button secondary" id="kind" aria-current="page" href="#">Kind</a></nav>
                <a class="count-pill" id="pill" aria-current="true" href="#">Granted 3</a>
                <a class="button secondary" id="other" href="#">Other</a>
                <button type="button" id="primary" aria-busy="true">Save</button>
                <button type="button" class="secondary" id="secondary" aria-busy="true">Show</button>
                <button type="button" class="danger" id="danger" aria-busy="true">Delete</button>
                <button type="button" class="ghost attachment-action" id="ghost" aria-busy="true">Details</button>
                <button type="button" class="secondary danger-outline" id="outline" disabled>Revoke</button>
                <button type="button" class="project-toggle-btn" id="toggle-disabled" disabled>Alpha</button>
                <button type="button" class="project-toggle-btn" id="other-toggle">Beta</button>
                <button type="button" class="ghost attachment-action" id="ghost-disabled" disabled>Details</button>
                <a class="button" id="link-disabled" aria-disabled="true">Open</a>
                <a class="button secondary" id="link-secondary-disabled" aria-disabled="true">Open</a>
                <a class="button ghost" id="link-ghost-disabled" aria-disabled="true">Open</a>
                <a class="button danger" id="link-danger-disabled" aria-disabled="true">Open</a>
                <button type="button" class="ghost attachment-action" id="other-button">Details</button>
                <div class="veridger-grid tabulator"><div class="tabulator-table">
                  <div class="tabulator-row" id="row" data-vg-selected>Selected row</div>
                  <div class="tabulator-row" id="other-row">Other row</div></div></div>
                <aside class="sidebar"><ul class="nav-list"><li><a id="menu" aria-current="page" href="#">Issues</a></li>
                  <li><a id="other-menu" href="#">Tasks</a></li></ul></aside>
                <nav class="bottom-nav"><a class="bottom-nav-item" id="bottom" aria-current="page" href="#">Issues</a>
                  <a class="bottom-nav-item" id="other-bottom" href="#">Tasks</a></nav>
                </main>
                """;
        String scenario = """
                // no pointer can rest on an element here: every :hover of the style sheets becomes a class of the same weight,
                // and the rules for a mouse apply on a host that has none
                for (const link of [...document.querySelectorAll("link[rel='stylesheet']")]) {
                  const style = document.createElement("style");
                  style.textContent = [...link.sheet.cssRules].map((rule) => rule.cssText).join("\\n")
                      .replaceAll(":hover", ".is-hovered").replaceAll("(hover: hover) and (pointer: fine)", "all");
                  link.replaceWith(style);
                }
                const look = (id) => { const s = getComputedStyle(document.getElementById(id));
                  return [s.backgroundColor, s.color, s.borderTopColor, s.boxShadow].join(" | "); };
                const results = {};
                for (const { id } of document.querySelectorAll("#main [id]")) {
                  const before = look(id);
                  document.getElementById(id).classList.add("is-hovered");
                  results[id] = { before, hovered: look(id) };
                }
                window.t.done(results);
                """;
        JsonNode result = run(page(body, false), scenario, "1280,900");

        for (String id : List.of("tab", "kind", "pill", "row", "menu", "bottom", "primary", "secondary", "danger", "ghost",
                "outline", "toggle-disabled", "ghost-disabled", "link-disabled", "link-secondary-disabled", "link-ghost-disabled",
                "link-danger-disabled")) {
            assertThat(result.at("/" + id + "/hovered").asString()).as(id)
                    .isEqualTo(result.at("/" + id + "/before").asString());
        }
        for (String id : List.of("other", "other-row", "other-menu", "other-bottom", "other-button", "other-toggle")) {
            assertThat(result.at("/" + id + "/hovered").asString()).as("%s answers to the pointer", id)
                    .isNotEqualTo(result.at("/" + id + "/before").asString());
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1566")
    @Test
    @DisplayName("in the forced colors of a high contrast theme, where backgrounds and shadows are gone, every chosen, current, "
            + "failed, inactive or fixed item still looks different from the others, on a wide page and in the cards of a phone, "
            + "and the focus ring of each control and the bar that says the page waits have 3:1 on what is under them, whatever the "
            + "themes of the system and of the page are")
    void statesStayVisibleInForcedColors() throws Exception {
        String body = """
                <main id="main">
                <a class="count-chip" id="chip" href="#">Open 3</a><a class="count-chip" id="chip-marked" aria-current="true" href="#">Open 3</a>
                <a class="count-pill" id="pill" href="#">Granted</a><a class="count-pill" id="pill-marked" aria-current="true" href="#">Granted</a>
                <button type="button" class="filter-pill" id="filter" aria-pressed="false">All</button>
                <button type="button" class="filter-pill" id="filter-marked" aria-pressed="true">All</button>
                <a class="tab-btn" id="tab" href="#">Tab</a><a class="tab-btn" id="tab-marked" aria-current="page" href="#">Tab</a>
                <nav class="version-kinds"><a class="button secondary" id="kind" href="#">Kind</a>
                  <a class="button secondary" id="kind-marked" aria-current="page" href="#">Kind</a></nav>
                <nav class="tab-row"><a id="milestone-tab" href="#">Tasks</a>
                  <a id="milestone-tab-marked" aria-current="page" href="#">Tasks</a></nav>
                <aside class="sidebar" data-open="true"><ul class="nav-list"><li><a id="menu" href="#">Issues</a></li>
                  <li><a id="menu-marked" aria-current="page" href="#">Issues</a></li></ul></aside>
                <nav class="bottom-nav"><a class="bottom-nav-item" id="bottom" href="#">Issues</a>
                  <a class="bottom-nav-item" id="bottom-marked" aria-current="page" href="#">Issues</a>
                  <button type="button" class="bottom-nav-item" id="bottom-menu">Menu</button>
                  <button type="button" class="bottom-nav-item" id="bottom-menu-marked" aria-current="true">Menu</button></nav>
                <a class="count-pill count-pill-pass" id="dot" aria-current="true" href="#">Granted</a>
                <label class="toggle-switch"><input class="toggle-input" id="switch" type="checkbox" role="switch" checked>
                  <span class="toggle-track is-on" id="switch-track"><span class="toggle-thumb"></span></span></label>
                <span class="toggle-track" id="track"><span class="toggle-thumb" id="thumb"></span></span>
                <span class="toggle-track is-on" id="track-marked"><span class="toggle-thumb" id="thumb-marked"></span></span>
                <progress class="gate-progress" id="progress" max="4" value="2"></progress>
                <input id="field" value="a"><input id="field-marked" value="a" readonly>
                <ol class="stepper"><li class="step-done" id="step-done"><span class="step-num">1</span>Done</li>
                  <li class="step-active" id="step-active"><span class="step-num">2</span>Now</li>
                  <li id="step-next"><span class="step-num">3</span>Next</li></ol>
                <label class="scope-chip" id="scope"><input type="checkbox">Read</label>
                <label class="scope-chip" id="scope-marked"><input type="checkbox" checked>Read</label>
                <div class="table-wrap"><table class="adaptive-table verification-items"><tbody><tr id="check"><td>1</td></tr>
                  <tr class="item-failed" id="check-marked"><td>2</td></tr></tbody></table></div>
                <div class="table-wrap"><table class="adaptive-table"><tbody><tr id="project"><td>P1</td></tr>
                  <tr class="project-row-inactive" id="project-marked"><td>P2</td></tr></tbody></table></div>
                <div class="table-wrap"><table class="session-table"><tbody><tr class="session-row" id="session"><td>S1</td></tr>
                  <tr class="session-row is-selected" id="session-marked"><td>S2</td></tr></tbody></table></div>
                <div class="veridger-grid tabulator"><div class="tabulator-table"><div class="tabulator-row" id="row">R1</div>
                  <div class="tabulator-row" id="row-marked" data-vg-selected>R2</div></div></div>
                </main>
                <div class="nav-progress" id="waiting"><div class="nav-progress-bar" id="waiting-bar"></div></div>
                """;
        String scenario = COLORS + """
                // what lies under an element without a background of its own, which looks like one with the same background
                const under = (el) => { const color = getComputedStyle(el).backgroundColor;
                  return /^rgba.*, 0\\)$/.test(color) && el.parentElement ? under(el.parentElement) : color; };
                const look = (el) => { const s = getComputedStyle(el);
                  const edge = s.borderTopStyle === "none" ? "" : s.borderTopColor; // the color of no edge is not seen
                  return [s.outlineStyle, s.outlineWidth, s.borderTopStyle, s.borderTopWidth, edge, under(el)].join(" "); };
                // the ring of the focus on what is under it: the element itself when the ring is inside it, else what is around it
                const rings = [];
                for (const el of document.querySelectorAll("#main :is(a, button, input)")) {
                  if (!el.checkVisibility()) { continue; }
                  el.focus();
                  const ring = el.matches(".toggle-input") ? el.nextElementSibling : el;
                  const s = getComputedStyle(ring);
                  if (!el.matches(":focus-visible") || s.outlineStyle === "none") { rings.push([el.id || el.outerHTML, 0]); continue; }
                  const inside = parseFloat(s.outlineOffset) + parseFloat(s.outlineWidth) <= 0;
                  rings.push([el.id || el.outerHTML, ratio(parse(s.outlineColor), drawn(inside ? ring : ring.parentElement, 0))]);
                }
                document.activeElement.blur();
                const dot = parse(getComputedStyle(document.getElementById("dot"), "::before").backgroundColor);
                // an edge that is transparent elsewhere takes a color here: the tab that is not chosen has no line
                const line = parse(getComputedStyle(document.getElementById("milestone-tab")).borderBottomColor);
                const progress = getComputedStyle(document.getElementById("progress"));
                window.t.done({ forced: matchMedia("(forced-colors: active)").matches, rings,
                  dot: ratio(dot, drawn(document.getElementById("dot"), 0)),
                  line: ratio(line, drawn(document.getElementById("milestone-tab"), 0)),
                  cards: getComputedStyle(document.getElementById("project")).display !== "table-row",
                  progress: [progress.forcedColorAdjust, progress.borderTopStyle].join(" "),
                  waiting: ratio(drawn(document.getElementById("waiting-bar"), 0), drawn(document.getElementById("waiting"), 0)),
                  looks: [...document.querySelectorAll("#main [id]")].map((el) => [el.id, look(el)]) });
                """;
        // the theme of the system and the one that was chosen on the page need not be the same
        for (String themes : List.of("light light", "light dark", "dark light", "dark dark")) {
            String[] theme = themes.split(" ");
            String windowSize = Objects.equals(theme[0], theme[1]) ? "1280,900" : "390,844";
            String chosen = body + "<script>document.documentElement.dataset.theme = \"" + theme[1] + "\";</script>";
            JsonNode result = runInFrames(page(chosen, false), scenario, windowSize, page -> page.forceColors(theme[0]));

            assertThat(result.get("forced").asBoolean()).as("the browser draws in forced colors").isTrue();
            assertThat(result.get("cards").asBoolean()).as("the rows are cards at %s", windowSize)
                    .isEqualTo(windowSize.startsWith("390"));
            Map<String, String> looks = new HashMap<>();
            result.get("looks").forEach(entry -> looks.put(entry.get(0).asString(), entry.get(1).asString()));
            List<String> alike = looks.keySet().stream().filter(id -> id.endsWith("-marked")).sorted()
                    .filter(id -> Objects.equals(looks.get(id), looks.get(id.replace("-marked", "")))).toList();
            assertThat(alike).as("items that look like the others at %s in %s", windowSize, themes).isEmpty();
            assertThat(List.of(looks.get("step-done"), looks.get("step-active"), looks.get("step-next")))
                    .doesNotHaveDuplicates();
            assertThat(result.get("rings").size()).as("controls that take the focus").isGreaterThanOrEqualTo(20);
            result.get("rings").forEach(ring -> assertThat(ring.get(1).asDouble()).as("the focus ring of %s in %s", ring.get(0), themes)
                    .isGreaterThanOrEqualTo(3));
            assertThat(result.get("dot").asDouble()).as("the dot of a chosen pill in %s", themes).isGreaterThanOrEqualTo(3);
            assertThat(result.get("line").asDouble()).as("the line of a tab that is not chosen in %s", themes).isEqualTo(1);
            assertThat(result.get("progress").asString()).as("a gate keeps the colors of its bar and has an edge")
                    .isEqualTo("none solid");
            assertThat(result.get("waiting").asDouble()).as("the bar that says the page waits, on its track, in %s", themes)
                    .isGreaterThanOrEqualTo(3);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1567")
    @Test
    @DisplayName("a value of one long line (JSON, a key, an address) is broken to the width of its fold, row, path or legend and "
            + "shown to its end")
    void aValueOfOneLongLineIsShownToItsEnd() throws Exception {
        String body = """
                <main id="main"><div id="box">
                <details class="disclosure" open><summary>Preview</summary><pre><code>VALUE</code></pre></details>
                <nav class="breadcrumb"><a href="#">Specs</a><span class="code">VALUE</span></nav>
                <div class="deliverable-card-badges"><span class="badge">Rule</span><code>VALUE</code></div>
                <fieldset><legend>Project <code>VALUE</code></legend></fieldset>
                </div></main>
                """.replace("VALUE", "{&quot;kty&quot;:&quot;OKP&quot;,&quot;x&quot;:&quot;" + "a1B2c3D4".repeat(30) + "&quot;}");
        String scenario = """
                const box = document.getElementById("box");
                const over = [];
                for (const width of [940, 330]) {
                  box.style.width = width + "px";
                  const edge = box.getBoundingClientRect().right;
                  for (const shown of box.querySelectorAll("code, .code")) {
                    const range = document.createRange();
                    range.selectNodeContents(shown);
                    const right = Math.max(...[...range.getClientRects()].map((rect) => rect.right));
                    if (right > edge) { over.push(shown.parentElement.localName + " " + width + ": " + Math.round(right - edge)); }
                  }
                }
                window.t.done({ over, clipped: [...box.querySelectorAll("*")]
                  .filter((el) => getComputedStyle(el).overflowX !== "visible").map((el) => el.localName) });
                """;
        JsonNode result = run(page(body, false), scenario, "1500,1000");

        assertThat(texts(result.get("over"))).as("values wider than their box").isEmpty();
        assertThat(texts(result.get("clipped"))).as("boxes that hide what does not fit").isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1568")
    @Test
    @DisplayName("the navigation of the pages fits a window of 930px without a scroll bar, with links of 36px that are 2px apart "
            + "and groups that are 14px apart, and draws the focus of a link inside it, in the color made for the dark menu")
    void theNavigationFitsAWindowOf930Pixels() throws Exception {
        // the attributes of the template for the server mean nothing to a browser
        String fragments = new ClassPathResource("templates/fragments.html").getContentAsString(StandardCharsets.UTF_8);
        int start = fragments.indexOf("<aside id=\"sidebar\"");
        String sidebar = fragments.substring(start, fragments.indexOf("</aside>", start) + "</aside>".length());
        String scenario = """
                const sidebar = document.getElementById("sidebar");
                sidebar.style.height = "930px";
                const links = [...sidebar.querySelectorAll(".nav-list a")];
                const boxes = links.map((link) => link.getBoundingClientRect());
                links[1].href = "#";
                links[1].focus();
                const ring = getComputedStyle(links[1]);
                const token = document.createElement("span");
                token.style.color = "var(--sidebar-focus-ring)";
                sidebar.append(token);
                window.t.done({ links: links.length,
                  lowest: Math.min(...boxes.map((box) => box.height)), linkGap: boxes[1].top - boxes[0].bottom,
                  ringColor: ring.outlineColor, ringToken: getComputedStyle(token).color,
                  ringOutside: parseFloat(ring.outlineOffset) + parseFloat(ring.outlineWidth),
                  groupGap: parseFloat(getComputedStyle(sidebar.querySelector(".sidebar-nav")).rowGap),
                  shown: sidebar.clientHeight, needed: sidebar.scrollHeight });
                """;
        JsonNode result = run(page(sidebar + "<main id=\"main\"></main>", false), scenario, "1920,1100");

        assertThat(result.get("links").asInt()).as("links of the navigation").isGreaterThan(15);
        assertThat(result.get("lowest").asDouble()).as("the height of the lowest link").isGreaterThanOrEqualTo(36.0);
        assertThat(result.get("linkGap").asDouble()).as("the room between two links").isGreaterThanOrEqualTo(2.0);
        assertThat(result.get("groupGap").asDouble()).as("the room between two groups").isGreaterThanOrEqualTo(14.0);
        assertThat(result.get("ringColor").asString()).as("the color of the focus").isEqualTo(result.get("ringToken").asString());
        assertThat(result.get("ringOutside").asDouble()).as("the focus that lies outside its link").isLessThanOrEqualTo(0.0);
        assertThat(result.get("shown").asInt()).as("the height of the navigation").isBetween(900, 930);
        assertThat(result.get("needed").asInt()).as("the height the links need").isLessThanOrEqualTo(result.get("shown").asInt());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1569")
    @Test
    @DisplayName("a passkey sign-in opens the page asked for before it when that is a page of this origin, with or without the "
            + "origin in its address, and the start page when it leads elsewhere")
    void thePasskeySignInOpensOnlyAPageOfThisOrigin() throws Exception {
        Path site = signInSite();
        HttpServer server = SimpleFileServer.createFileServer(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0),
                site.toRealPath(), SimpleFileServer.OutputLevel.NONE);
        server.start();
        try {
            String page = "http://localhost:" + server.getAddress().getPort() + "/page.html";
            String target = "target.html?project=P1";
            for (Map.Entry<String, String> sent : Map.of("ORIGIN/" + target, "/" + target, "/" + target, "/" + target,
                    "http://localhost:1/elsewhere", "/", "//localhost:1/elsewhere", "/", "javascript:void(0)", "/").entrySet()) {
                assertThat(signedInTo(site, page, sent.getKey())).as(sent.getKey()).isEqualTo(sent.getValue());
            }
        } finally {
            server.stop(0);
        }
    }

    /** A folder with the sign-in page, whose button is pressed once it has loaded, and the two pages that a sign-in can open. */
    private Path signInSite() throws IOException {
        Path dir = Files.createTempDirectory(work, "site");
        StaticAssets.copy(dir, List.of(StaticAssets.GRIDS, StaticAssets.MODULES), StaticAssets.STYLES);
        String arrived = "<!DOCTYPE html><html lang=\"en\"><head><title>Arrived</title></head><body><pre id=\"results\"></pre>"
                + "<script>document.getElementById(\"results\").textContent = JSON.stringify(location.pathname + location.search);"
                + "</script></body></html>";
        Files.writeString(dir.resolve("index.html"), arrived, StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("target.html"), arrived, StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("scenario.js"),
                "window.addEventListener(\"load\", () => document.getElementById(\"passkey-signin\").click());",
                StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("page.html"), page("""
                <main id="main"><p id="passkey-status" data-failed="Failed" hidden></p>
                <button type="button" id="passkey-signin">Sign in</button></main>
                """, false), StandardCharsets.UTF_8);
        return dir;
    }

    /** The path the browser is at after a passkey sign-in on {@code page} that {@code site} answers with {@code redirect}. */
    private String signedInTo(Path site, String page, String redirect) throws Exception {
        Files.writeString(site.resolve("before.js"), """
                "use strict";
                const bytes = new Uint8Array([1, 2, 3]).buffer;
                window.PublicKeyCredential = function PublicKeyCredential() {};
                Object.defineProperty(navigator, "credentials", { value: { get: async () => ({ id: "AQID", rawId: bytes,
                  type: "public-key", authenticatorAttachment: "platform", getClientExtensionResults: () => ({}),
                  response: { authenticatorData: bytes, clientDataJSON: bytes, signature: bytes, userHandle: null } }) } });
                window.fetch = async (url) => ({ ok: true, status: 200, json: async () => String(url).endsWith("/options")
                  ? { challenge: "AQID", allowCredentials: [] }
                  : { authenticated: true, redirectUrl: "%s".replace("ORIGIN", location.origin) } });
                """.formatted(redirect), StandardCharsets.UTF_8);
        HeadlessBrowser.Dump dump = browser.dumpDom(page, 1280, 900, 5000);
        String raw = dump.results(RESULTS, "the page after the sign-in");
        assertThat(raw).as("no page was opened; log: %s", dump.log()).isNotBlank();
        return JSON.readTree(raw).asString();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1570")
    @Test
    @DisplayName("a long note in the grant matrix wraps inside its own width, and the date range of a filter shows a marker "
            + "that turns when it opens")
    void longGrantNotesWrapAndTheDateRangeShowsItsState() throws Exception {
        String body = """
                <style>*, *::after { transition: none !important; }</style>
                <main id="main">
                <div class="table-wrap"><table class="grant-matrix"><tbody><tr><th scope="row"><span class="project-pill">Project</span>
                  <span class="matrix-note muted" id="note">%s</span></th><td class="matrix-cell">All</td></tr></tbody></table></div>
                <details class="filter-disclosure" id="range"><summary><span>Date range</span></summary><p>Dates</p></details>
                </main>
                """.formatted("a note of the owner about this grant ".repeat(6));
        String scenario = """
                const note = document.getElementById("note");
                const range = document.getElementById("range");
                const marker = () => { const style = getComputedStyle(range.querySelector("summary"), "::after");
                  return [style.content, style.transform]; };
                const closed = marker();
                range.open = true;
                window.t.done({ over: note.scrollWidth - note.clientWidth, closed, open: marker() });
                """;
        JsonNode result = run(page(body, false), scenario, "1280,900");

        assertThat(result.get("over").asInt()).as("the room the note needs beyond its width").isLessThanOrEqualTo(1);
        assertThat(result.get("closed").get(0).asString()).as("the marker").isEqualTo("\"\"");
        assertThat(result.get("closed").get(1).asString()).as("the closed marker").isNotEqualTo("none")
                .isNotEqualTo(result.get("open").get(1).asString());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1571")
    @Test
    @DisplayName("the links that look like buttons, the ids and the names that are links, the page links, the buttons and the boxes, "
            + "also those in the rows of a list, are at least 24px in both directions, and 44px on a touch screen, however "
            + "short their text is")
    void shortLinksAreLargeEnoughToTouch() throws Exception {
        String body = """
                <main id="main">
                <p><a class="button" href="#">A</a> <a class="button secondary btn-sm" href="#">B</a> <a class="code" href="#">T1</a></p>
                <details><summary class="button secondary">C</summary><p>More</p></details>
                <table class="history-table"><tbody><tr><td class="cell-target"><a class="code" href="#">I1</a></td></tr></tbody></table>
                <div class="table-wrap"><table class="spec-table adaptive-table"><tbody><tr>
                  <td class="cell-id"><a class="code" href="#">1</a></td>
                  <td><button type="button" class="ghost btn-sm">.</button></td>
                  <td><a class="button ghost btn-sm" href="#">,</a></td></tr></tbody></table></div>
                <span class="oauth-id-row"><label class="check-target"><input type="checkbox" aria-label="Select"></label>
                  <a class="code" href="#"><code>a</code></a></span>
                <div class="filter-check-row"><input id="box" type="checkbox"><label for="box">x</label></div>
                <div class="table-wrap"><table class="adaptive-table"><tbody><tr><td><a href="#">2</a></td>
                  <td class="cell-title"><a href="#">3</a></td>
                  <td><div><a class="version-tag link-target" href="#">4</a></div></td></tr></tbody></table></div>
                <div class="table-wrap"><table class="session-table"><tbody><tr>
                  <td class="session-cell"><a class="session-link" href="#">5</a></td></tr></tbody></table></div>
                <dl class="facts"><dt>Project</dt><dd><a href="#">6</a></dd></dl><ul class="link-list"><li><a href="#">7</a></li></ul>
                <nav class="breadcrumb"><a href="#">8</a><span class="breadcrumb-sep">/</span></nav>
                <nav class="tab-list"><a class="tab-btn" href="#">9</a></nav><nav class="tab-row"><a href="#">a</a></nav>
                <a class="cockpit-sublink" href="#">b</a><a class="stat-pill" href="#">c</a>
                <button type="button" class="verification-targets-more">+</button><details><summary>d</summary></details>
                <nav class="pager"><a rel="prev" href="#">‹</a><a rel="next" href="#">›</a></nav>
                </main>
                """;
        String scenario = """
                window.t.done({ coarse: matchMedia("(pointer: coarse)").matches,
                  // a click on its label ticks a box, so the label is the target
                  sizes: [...document.querySelectorAll("#main :is(a, summary, button, input)")].map((el) => {
                    const box = (el.labels?.[0] ?? el).getBoundingClientRect();
                    return [el.className + " " + el.textContent, Math.min(box.width, box.height)]; }) });
                """;
        JsonNode touch = runInFrames(page(body, false), scenario, "1280,900", page -> page.setViewport(1280, 900, true));
        JsonNode phone = runInFrames(page(body, false), scenario, "390,844", page -> page.setViewport(390, 844, true));
        JsonNode desktop = run(page(body, false), scenario, "1280,900");

        assertThat(touch.get("coarse").asBoolean()).as("the pointer is a finger").isTrue();
        assertThat(desktop.get("coarse").asBoolean()).as("the pointer of a desktop").isFalse();
        assertThat(phone.get("coarse").asBoolean()).as("the pointer of a phone").isTrue();
        for (JsonNode result : List.of(touch, phone, desktop)) {
            assertThat(result.get("sizes").size()).isEqualTo(26);
            double least = result.get("coarse").asBoolean() ? 43.9 : 23.9;
            result.get("sizes").forEach(size -> assertThat(size.get(1).asDouble()).as(size.get(0).asString())
                    .isGreaterThanOrEqualTo(least));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1572")
    @Test
    @DisplayName("the text of the real combinations of the pages (current links, badges, alerts, buttons, muted text on a "
            + "selected row, an inactive project, the steps of the setup, the sidebar, the head of the overview, a fixed field) has "
            + "a contrast of at least 4.5:1 on what is drawn under it, light and dark, faded elements included; the thumb of a "
            + "switch has 3:1 on its track, the track on the page, and the dot of a badge or a pill on it")
    void theTextOfThePagesHasEnoughContrast() throws Exception {
        String body = """
                <style>* { transition: none !important; }</style>
                <aside class="sidebar"><ul class="nav-list"><li><a id="nav-current" aria-current="page" href="#">Overview</a></li>
                  <li><a id="nav" href="#">Issues</a></li></ul></aside>
                <main id="main">
                <section class="card">
                  <p class="muted" id="muted">Muted text</p><p class="hint" id="hint">Hint text</p>
                  <nav class="tab-list"><a class="tab-btn" id="tab-current" aria-current="page" href="#">Current tab</a>
                    <a class="tab-btn" id="tab" href="#">Other tab</a></nav>
                  <nav class="version-kinds"><a class="button secondary" id="kind-current" aria-current="page" href="#">Current kind</a></nav>
                  <a class="count-pill" id="count-current" aria-current="true" href="#">Granted 3</a>
                  <span class="badge" data-state="OPEN" id="badge-open">OPEN</span><span class="badge badge-PASS" id="badge-pass">PASS</span>
                  <span class="badge badge-FAIL" id="badge-fail">FAIL</span><span class="badge badge-PENDING" id="badge-pending">PENDING</span>
                  <span class="badge badge-WARNING" id="badge-warning">WARNING</span><span class="badge badge-neutral" id="badge-neutral">3 scopes</span>
                  <span class="badge" data-state="VERIFIED" id="badge-verified">VERIFIED</span><span class="badge" data-state="BLOCKED" id="badge-blocked">BLOCKED</span>
                  <p class="alert alert-danger" id="alert-danger">Danger</p><p class="alert alert-warning" id="alert-warning">Warning</p>
                  <p class="alert alert-success" id="alert-success">Saved</p><p class="alert alert-info" id="alert-info">Info</p>
                  <button type="button" id="button">Primary</button><button type="button" class="secondary" id="secondary">Secondary</button>
                  <button type="button" class="danger" id="danger">Danger</button>
                  <ol class="stepper"><li class="step-done" id="step-done"><span class="step-num" id="num-done">1</span>Done</li>
                    <li class="step-active" id="step-active"><span class="step-num" id="num-active">2</span>Now</li>
                    <li id="step-next"><span class="step-num" id="num-next">3</span>Next</li></ol>
                  <div class="form-field form-field-muted"><label id="muted-label">Direction</label></div>
                  <label class="scope-chip is-removing"><span class="scope-chip-title" id="scope-removing">Read</span></label>
                  <a class="count-pill count-pill-pass" href="#">Met 3</a><a class="count-pill count-pill-fail" href="#">Not met 1</a>
                  <a class="count-pill count-pill-waived" href="#">Waived 1</a>
                  <a class="count-pill count-pill-retracted" href="#">Retracted 1</a>
                  <span class="toggle-track" id="track-off"><span class="toggle-thumb" id="thumb-off"></span></span>
                  <span class="toggle-track is-on" id="track-on"><span class="toggle-thumb" id="thumb-on"></span></span>
                  <input id="field-fixed" value="kinds" readonly><select id="choice-fixed" disabled><option>Code</option></select>
                </section>
                <div class="page-header overview-workspace"><h1 id="overview-title">Overview</h1><p class="hint" id="overview-hint">All projects</p>
                  <span class="mcp-pill" id="overview-mcp">MCP server</span></div>
                <div class="veridger-grid tabulator"><div class="tabulator-table"><div class="tabulator-row" data-vg-selected>
                  <span id="grid-selected">Alpha</span><span class="muted" id="grid-selected-muted">2 scopes</span></div></div></div>
                <table class="session-table"><tbody><tr class="session-row is-selected"><td><span class="muted" id="session-muted">host:alpha</span></td></tr></tbody></table>
                <table><tbody><tr class="project-row-inactive"><td id="project-inactive">Archived</td>
                  <td><span class="muted" id="project-inactive-muted">2 sessions</span> <code id="project-inactive-code">DEMO</code>
                  <span class="badge badge-INACTIVE" id="project-inactive-badge">Inactive</span></td></tr></tbody></table>
                <table class="verification-items"><tbody><tr class="item-failed"><td id="failed">Acknowledgment missing</td></tr></tbody></table>
                </main>
                """;
        String scenario = COLORS + """
                const contrast = (el) => Math.min(...[0, -1].map((end) => {
                  const shape = el.matches(".toggle-thumb, .toggle-track");
                  return ratio(shape ? drawn(el, end) : drawn(el, end, parse(getComputedStyle(el).color)),
                    drawn(shape ? el.parentElement : el, end)); }));
                const ids = [...document.querySelectorAll("[id]")].map((el) => el.id).filter((id) => id !== "results" && id !== "main" && id !== "ui-toast");
                const ratios = [];
                const dots = [];
                for (const theme of ["light", "dark"]) {
                  document.documentElement.dataset.theme = theme;
                  ids.forEach((id) => ratios.push({ name: theme + " " + id, ratio: contrast(document.getElementById(id)) }));
                  document.querySelectorAll(".badge, .count-pill").forEach((el) => {
                    const dot = getComputedStyle(el, "::before");
                    if (dot.content === "none" || dot.display === "none") { return; }
                    dots.push({ name: theme + " " + el.className + " " + el.textContent,
                      ratio: ratio(parse(dot.backgroundColor), drawn(el, 0)) });
                  });
                }
                const badges = Object.fromEntries([...document.querySelectorAll(".badge")]
                  .map((el) => [el.id, getComputedStyle(el).backgroundColor]));
                window.t.done({ ratios, dots, badges });
                """;
        JsonNode result = run(page(body, false), scenario, "1280,900");

        List<String> low = new ArrayList<>();
        result.get("ratios").forEach(entry -> {
            double least = entry.get("name").asString().matches(".* (thumb|track)-.*") ? 3.0 : 4.5;
            if (entry.get("ratio").asDouble() < least) {
                low.add(entry.get("name").asString() + " = " + entry.get("ratio").asDouble());
            }
        });
        assertThat(result.get("ratios").size()).as("every combination in both themes").isEqualTo(2 * 48);
        assertThat(low).isEmpty();
        assertThat(result.get("dots").size()).as("dots of the badges and pills in both themes").isGreaterThan(2 * 12);
        result.get("dots").forEach(dot -> assertThat(dot.get("ratio").asDouble()).as("the dot of %s", dot.get("name"))
                .isGreaterThanOrEqualTo(3));
        JsonNode badges = result.get("badges");
        assertThat(List.of(badges.get("badge-open"), badges.get("badge-verified"), badges.get("badge-blocked")))
                .as("the state of a record colors its badge like the class of the same tone")
                .containsExactly(badges.get("badge-pending"), badges.get("badge-pass"), badges.get("badge-fail"))
                .doesNotHaveDuplicates().doesNotContain(badges.get("badge-neutral"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1662")
    @Test
    @DisplayName("the bar of a gate shows how far it is: the filled part has 3:1 on the empty one and on the card, light and dark")
    void theBarOfAGateShowsHowFarItIs() throws Exception {
        String body = """
                <main id="main"><section class="card">
                <progress class="gate-progress" id="bar" max="4" value="2"></progress></section></main>
                """;
        try (DevToolsBrowser page = browser.page(1280, 900)) {
            page.open(write(page(body, false), "window.t.done({});").toUri().toString());
            for (String theme : List.of("light", "dark")) {
                JsonNode points = page.evaluate("""
                        (() => {
                          document.documentElement.dataset.theme = "%s";
                          const box = document.getElementById("bar").getBoundingClientRect();
                          return [box.left + box.width / 4, box.left + box.width * 3 / 4,
                            box.top + box.height / 2, box.bottom + 4].map(Math.floor);
                        })()""".formatted(theme));
                Path picture = work.resolve("bar.png");
                page.captureViewport(picture);
                BufferedImage drawn = ImageIO.read(picture.toFile());
                int filled = drawn.getRGB(points.get(0).asInt(), points.get(2).asInt());
                int empty = drawn.getRGB(points.get(1).asInt(), points.get(2).asInt());
                int card = drawn.getRGB(points.get(0).asInt(), points.get(3).asInt());
                assertThat(contrast(filled, empty)).as("the filled on the empty part, %s", theme).isGreaterThanOrEqualTo(3);
                assertThat(contrast(filled, card)).as("the filled part on the card, %s", theme).isGreaterThanOrEqualTo(3);
            }
        }
    }

    /** The contrast of two colors of a picture (WCAG 2.2). */
    private static double contrast(int one, int other) {
        double a = luminance(new Color(one));
        double b = luminance(new Color(other));
        return (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05);
    }

    private static double luminance(Color color) {
        return 0.2126 * linear(color.getRed()) + 0.7152 * linear(color.getGreen()) + 0.0722 * linear(color.getBlue());
    }

    private static double linear(int channel) {
        double value = channel / 255.0;
        return value <= 0.04045 ? value / 12.92 : Math.pow((value + 0.055) / 1.055, 2.4);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1663")
    @Test
    @DisplayName("a grid of 500 rows asks the browser for styles and boxes as often as one of 200 rows of the same kind, when it "
            + "is built and when it gets narrower")
    void theMeasurementsDoNotGrowWithTheRows() throws Exception {
        List<JsonNode> counts = new ArrayList<>();
        for (int rows : List.of(200, 500)) {
            String body = """
                    <script>
                      window.t.asked = { styles: 0, boxes: 0 };
                      const style = window.getComputedStyle;
                      window.getComputedStyle = (...of) => { window.t.asked.styles++; return style.apply(window, of); };
                      const box = Element.prototype.getBoundingClientRect;
                      Element.prototype.getBoundingClientRect = function () { window.t.asked.boxes++; return box.call(this); };
                    </script>
                    <main id="main"><div id="box">%s</div></main>
                    """.formatted(table(rows));
            String scenario = """
                    await window.t.gridsReady();
                    const built = { ...window.t.asked };
                    document.getElementById("box").style.width = "600px";
                    // the new widths change the height of the grid, which its observer tells in one of the next frames
                    let asked;
                    do {
                      asked = window.t.asked.styles;
                      await window.t.frames();
                    } while (window.t.asked.styles !== asked);
                    window.t.done({ built, narrowed: { styles: window.t.asked.styles - built.styles,
                      boxes: window.t.asked.boxes - built.boxes },
                      rows: document.querySelectorAll(".tabulator-row").length,
                      width: document.querySelector(".tabulator-row").offsetWidth });
                    """;
            JsonNode result = runInFrames(page(body, true), scenario, "1500,1000");
            assertThat(result.get("rows").asInt()).isEqualTo(rows);
            assertThat(result.get("width").asInt()).as("the grid is laid out anew").isLessThanOrEqualTo(600);
            assertThat(result.at("/built/styles").asInt()).as("the content is measured").isPositive();
            counts.add(result);
        }
        assertThat(counts.get(1).get("built")).as("built").isEqualTo(counts.get(0).get("built"));
        assertThat(counts.get(1).get("narrowed")).as("narrowed").isEqualTo(counts.get(0).get("narrowed"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1664")
    @Test
    @DisplayName("a link of a grid that has the focus keeps it when a new width moves its cell into the list below the row and "
            + "back into its column")
    void theFocusStaysWhenTheGridIsLaidOutAnew() throws Exception {
        String body = """
                <main id="main"><div id="box"><div class="table-wrap"><table class="adaptive-table">
                <thead><tr><th class="col-p1">Title</th><th class="col-p1">State</th><th class="col-p3">Milestone</th></tr></thead>
                <tbody><tr><td class="cell-title">Communications acknowledgment checklist</td><td>Open</td>
                <td><a id="link" href="#">1.0.0</a></td></tr></tbody></table></div></div></main>
                """;
        String scenario = """
                await window.t.gridsReady();
                const link = document.getElementById("link");
                const states = [];
                const look = () => states.push({ focused: document.activeElement === link,
                  collapsed: Boolean(link.closest(".tabulator-responsive-collapse")) });
                link.focus();
                look();
                for (const width of ["180px", "700px"]) {
                  document.getElementById("box").style.width = width;
                  await window.t.frames();
                  look();
                }
                window.t.done({ states });
                """;
        JsonNode states = runInFrames(page(body, true), scenario, "900,1000").get("states");

        assertThat(states.size()).isEqualTo(3);
        states.forEach(state -> assertThat(state.get("focused").asBoolean()).isTrue());
        assertThat(states.get(1).get("collapsed").asBoolean()).as("in a narrow grid").isTrue();
        assertThat(states.get(2).get("collapsed").asBoolean()).as("in a wide grid again").isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1687")
    @Test
    @DisplayName("a word in a box of its own, such as the tag of a milestone, stays on one line in a grid that is crowded")
    void aWordInABoxStaysWhole() throws Exception {
        String body = """
                <main id="main"><div style="width:560px"><div class="table-wrap"><table class="adaptive-table">
                <thead><tr><th class="col-p1">Title</th><th class="col-p1">Release</th><th class="col-p1">Purpose</th></tr></thead>
                <tbody><tr><td class="cell-title">Communications acknowledgment checklist with the responsibilities of each crew</td>
                <td><span class="version-tags"><a id="tag" class="version-tag link-target" href="#">2026.12.31</a></span></td>
                <td class="cell-reason">Demonstrates the communications handoff and the acknowledgment of every responsibility</td></tr>
                </tbody></table></div></div></main>
                """;
        String scenario = """
                await window.t.gridsReady();
                const text = document.createRange();
                text.selectNodeContents(document.getElementById("tag"));
                window.t.done({ grids: document.querySelectorAll(".tabulator").length,
                  lines: new Set([...text.getClientRects()].map((line) => Math.round(line.top))).size });
                """;
        JsonNode result = runInFrames(page(body, true), scenario, "900,1000");

        assertThat(result.get("grids").asInt()).isEqualTo(1);
        assertThat(result.get("lines").asInt()).isEqualTo(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1665")
    @Test
    @DisplayName("in a browser that gives no canvas to measure text with, the tables of the page stay as the server sent them and "
            + "the other features of the page work")
    void withoutACanvasTheTablesStay() throws Exception {
        String body = """
                <script>HTMLCanvasElement.prototype.getContext = () => null;</script>
                <main id="main">%s
                <button type="button" id="open" data-modal-open="modal-x">Open</button>
                <dialog id="modal-x" class="modal-dialog"><div class="modal-body">
                  <button type="button" data-modal-close>Close</button></div></dialog>
                </main>
                """.formatted(table());
        String scenario = """
                await window.t.gridsReady();
                document.getElementById("open").click();
                window.t.done({ rows: [...document.querySelectorAll("#main table tbody tr")].filter((row) => row.checkVisibility()).length,
                  grids: document.querySelectorAll(".tabulator").length, open: document.getElementById("modal-x").open });
                """;
        JsonNode result = runInFrames(page(body, true), scenario, "1500,1000");

        assertThat(result.get("rows").asInt()).isEqualTo(3);
        assertThat(result.get("grids").asInt()).isZero();
        assertThat(result.get("open").asBoolean()).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1666")
    @Test
    @DisplayName("with reduced motion a width that a script sets is the width of the element at once")
    void reducedMotionMovesNothing() throws Exception {
        String scenario = """
                const box = document.getElementById("box");
                box.style.width = "100px";
                const before = box.offsetWidth;
                box.style.width = "300px";
                window.t.done({ reduced: matchMedia("(prefers-reduced-motion: reduce)").matches, before, after: box.offsetWidth });
                """;
        JsonNode result = runInFrames(page("<main id=\"main\"><div id=\"box\">Box</div></main>", false), scenario, "1280,900");

        assertThat(result.get("reduced").asBoolean()).isTrue();
        assertThat(result.get("before").asInt()).isEqualTo(100);
        assertThat(result.get("after").asInt()).isEqualTo(300);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1667")
    @Test
    @DisplayName("a syllable that is being composed keeps a dialog open; once its input is gone, or its dialog was closed, Escape "
            + "closes and Enter sends again")
    void aCompositionEndsWithItsInput() throws Exception {
        String body = """
                <main id="main">
                <button type="button" id="open" data-modal-open="modal-x">Open</button>
                <dialog id="modal-x" class="modal-dialog"><div class="modal-body"><input id="typed"><input id="kept"></div></dialog>
                <form id="form" method="post" action="codes"><input id="other"></form>
                </main>
                """;
        String scenario = """
                const dialog = document.getElementById("modal-x");
                const compose = (id) => { document.getElementById(id).focus();
                  document.getElementById(id).dispatchEvent(new CompositionEvent("compositionstart", { bubbles: true })); };
                // what Escape asks of a dialog
                const escape = () => { dialog.requestClose(); return dialog.open; };
                document.getElementById("open").click();
                compose("typed");
                const composing = escape();
                document.getElementById("typed").remove();
                const removed = escape();
                document.getElementById("open").click();
                compose("kept");
                dialog.close();
                const other = document.getElementById("other");
                other.focus();
                const enter = new KeyboardEvent("keydown", { key: "Enter", bubbles: true, cancelable: true });
                other.dispatchEvent(enter);
                window.t.done({ composing, removed, enterTaken: enter.defaultPrevented });
                """;
        JsonNode result = runInFrames(page(body, false), scenario, "1280,900");

        assertThat(result.get("composing").asBoolean()).as("open while a syllable is composed").isTrue();
        assertThat(result.get("removed").asBoolean()).as("open after the input is gone").isFalse();
        assertThat(result.get("enterTaken").asBoolean()).as("Enter in another field is held back").isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1668")
    @Test
    @DisplayName("a menu that is higher than its room in a small window (200% zoom) stays inside the window and scrolls to its last "
            + "entry, below its button and above it")
    void aHighMenuStaysInsideTheWindow() throws Exception {
        String body = """
                <main id="main"><div style="height: %%s"></div>
                <button type="button" id="button" class="secondary" popovertarget="menu" aria-haspopup="menu"
                  aria-expanded="false">Actions</button>
                <div id="menu" class="menu" role="menu" popover aria-label="Actions">%s</div><div style="height: 900px"></div></main>
                """.formatted("<button type=\"button\" role=\"menuitem\">Entry</button>".repeat(14));
        String scenario = """
                const menu = document.getElementById("menu");
                document.getElementById("button").click();
                await window.t.frames();
                const box = menu.getBoundingClientRect();
                const last = [...menu.querySelectorAll("button")].at(-1);
                last.focus();
                await window.t.frames();
                const end = last.getBoundingClientRect();
                window.t.done({ top: box.top, bottom: box.bottom, height: window.innerHeight,
                  scrolls: menu.scrollHeight > menu.clientHeight,
                  open: menu.matches(":popover-open"), reached: end.top >= box.top && end.bottom <= box.bottom,
                  above: box.bottom <= document.getElementById("button").getBoundingClientRect().top + 1 });
                """;
        for (String place : List.of("20px", "300px")) {
            JsonNode result = runInFrames(page(body.formatted(place), false), scenario, "640,400");

            assertThat(result.get("scrolls").asBoolean()).as("the menu is higher than its room").isTrue();
            assertThat(result.get("top").asDouble()).as("top, button at %s", place).isNotNegative();
            assertThat(result.get("bottom").asDouble()).as("bottom, button at %s", place)
                    .isLessThanOrEqualTo(result.get("height").asDouble());
            assertThat(result.get("open").asBoolean()).as("the menu stays while its entries scroll").isTrue();
            assertThat(result.get("reached").asBoolean()).as("the last entry is shown").isTrue();
            assertThat(result.get("above").asBoolean()).as("on the side with more room").isEqualTo(Objects.equals(place, "300px"));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1669")
    @Test
    @DisplayName("while a dialog form is sent all of its submit buttons are disabled; when the write fails each works again under its "
            + "own name")
    void everySubmitOfAFormIsLockedWhileItIsSent() throws Exception {
        String body = """
                <main id="main"><dialog id="modal-x" class="modal-dialog" open>
                <form id="form" method="post" action="milestones/status" data-send-once><input type="hidden" name="a" value="b">
                <button type="submit" id="one" data-busy-text="Sending">Save</button>
                <button type="submit" id="two" data-busy-text="Closing">Save and close</button></form></dialog></main>
                """;
        String scenario = """
                const form = document.getElementById("form");
                window.addEventListener("submit", (event) => event.preventDefault());
                const state = () => ["one", "two"].map((id) => document.getElementById(id)).map((b) => b.disabled + " " + b.textContent);
                document.getElementById("two").click();
                const sending = state();
                form.dispatchEvent(new CustomEvent("veridger:write-failed", { bubbles: true }));
                window.t.done({ sending, failed: state() });
                """;
        JsonNode result = run(page(body, false), scenario, "1280,900");

        assertThat(texts(result.get("sending"))).containsExactly("true Sending", "true Closing");
        assertThat(texts(result.get("failed"))).containsExactly("false Save", "false Save and close");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1670")
    @Test
    @DisplayName("a part of the page that cannot be connected is reported as an error of the page, and the parts after it work")
    void aBrokenPartOfThePageLeavesTheOthers() throws Exception {
        String body = """
                <main id="main">
                <button type="button" id="open" data-modal-open="modal-x">Open</button>
                <dialog id="modal-x" class="modal-dialog"><div class="modal-body"><input></div></dialog>
                </main>
                """;
        String scenario = """
                const { onElements, onPage } = await import("./js/admin/page.js");
                const connected = [];
                onElements("#main button", () => { throw new Error("a broken part"); });
                onPage(() => { connected.push("after"); });
                document.dispatchEvent(new Event("veridger:before-page"));
                document.dispatchEvent(new Event("veridger:page"));
                document.getElementById("open").click();
                window.t.done({ connected, open: document.getElementById("modal-x").open, reported: window.t.errors.splice(0) });
                """;
        JsonNode result = runInFrames(page(body, false), scenario, "1280,900");

        assertThat(texts(result.get("reported"))).singleElement().asString().contains("a broken part");
        assertThat(texts(result.get("connected"))).containsExactly("after");
        assertThat(result.get("open").asBoolean()).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1671")
    @Test
    @DisplayName("an address sent by the server is followed only when it names a path of this origin: an empty one, one with a "
            + "backslash and one of another origin lead nowhere")
    void onlyAPathOfThisOriginIsFollowed() throws Exception {
        String scenario = """
                const { internalPath } = await import("./js/admin/dom.js");
                window.t.done({ paths: ["", " ", "\\\\\\\\localhost:1/x", "/\\\\localhost:1/x", "//localhost:1/x",
                  "http://localhost:1/x", null,
                  "/issues?project=P1#a", window.location.origin + "/issues"].map((address) => String(internalPath(address))) });
                """;
        Path site = Files.createDirectories(work.resolve("paths"));
        StaticAssets.copy(site, List.of(StaticAssets.MODULES), StaticAssets.STYLES);
        Files.copy(work.resolve("before.js"), site.resolve("before.js"), StandardCopyOption.REPLACE_EXISTING);
        Files.copy(write(page("<main id=\"main\"></main>", false), scenario), site.resolve("page.html"),
                StandardCopyOption.REPLACE_EXISTING);
        Files.copy(work.resolve("scenario.js"), site.resolve("scenario.js"), StandardCopyOption.REPLACE_EXISTING);
        HttpServer server = SimpleFileServer.createFileServer(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0),
                site.toRealPath(), SimpleFileServer.OutputLevel.NONE);
        server.start();
        try {
            JsonNode result = results(browser.dumpDom("http://localhost:" + server.getAddress().getPort() + "/page.html", 1280, 900, 5000));
            assertThat(texts(result.get("paths"))).containsExactly("null", "null", "null", "null", "null", "null", "null",
                    "/issues?project=P1#a", "/issues");
        } finally {
            server.stop(0);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1672")
    @Test
    @DisplayName("a refused write says that the form is out of date only when the server refused its token: the code of the refusal "
            + "tells it, not a text of the page that looks like the code")
    void onlyTheCodeOfARefusalSaysThatAFormIsOutOfDate() throws Exception {
        String body = """
                <script>
                  window.fetch = () => Promise.resolve(window.answer);
                </script>
                <p id="navigation-status" data-write-pending="Pending." data-write-failed="Not saved."
                  data-csrf-expired="Out of date." hidden></p>
                <div class="global-alerts"></div>
                <main id="main"><h1>Codes</h1>
                <form id="save" method="post" action="codes"><input name="code" value="A">
                <button type="submit" id="send">Save</button></form>
                </main>
                """;
        String scenario = """
                const answer = (type, text) => new Response(text, { status: 403, headers: { "Content-Type": type } });
                const page = (main) => "<!DOCTYPE html><html><head><title>Refused</title></head><body><main id='main'><h1>Refused</h1>"
                  + main + "</main></body></html>";
                const told = [];
                for (const response of [answer("application/problem+json", JSON.stringify({ code: "CSRF_REJECTED" })),
                  answer("text/html", page('<span data-error-code="CSRF_REJECTED">CSRF_REJECTED</span>')),
                  answer("text/html", page("<p>The issue about CSRF_REJECTED</p>"))]) {
                  window.answer = response;
                  document.getElementById("send").click();
                  await window.t.frames();
                  told.push(document.body.innerText.includes("Out of date."));
                  document.querySelectorAll("[data-spa-write-error], [data-spa-nav-error]").forEach((el) => el.remove());
                  document.getElementById("ui-toast").replaceChildren();
                }
                window.t.done({ told });
                """;
        JsonNode result = runInFrames(page(body, false), scenario, "1280,900");

        assertThat(texts(result.get("told"))).containsExactly("true", "true", "false");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1673")
    @Test
    @DisplayName("the first gate that refused a completion takes the focus, in the order of the page")
    void theFirstRefusedGateTakesTheFocus() throws Exception {
        String body = """
                <main id="main"><div id="status-verification-refused" tabindex="-1">Not verified</div>
                <div id="status-tests-refused" tabindex="-1">Tests are missing</div>
                <div id="status-rules-refused" tabindex="-1">Rules</div></main>
                """;
        JsonNode result = run(page(body, false), "window.t.done({ focused: document.activeElement.id });", "1280,900");

        assertThat(result.get("focused").asString()).isEqualTo("status-verification-refused");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1674")
    @Test
    @DisplayName("in the open navigation of a phone, Tab on the last link that is shown goes on at the first one, whatever is hidden "
            + "after it")
    void theOpenNavigationKeepsTheFocus() throws Exception {
        String body = """
                <button type="button" id="sidebar-open" aria-expanded="false">Menu</button>
                <aside id="sidebar" class="sidebar"><button type="button" id="sidebar-close">Close</button><nav class="sidebar-nav">
                <a href="#" id="last">Issues</a><a href="#" id="hidden" hidden>Tasks</a></nav></aside><main id="main"></main>
                """;
        String scenario = """
                const tab = (id, shiftKey) => { document.getElementById(id).focus();
                  document.getElementById(id).dispatchEvent(
                    new KeyboardEvent("keydown", { key: "Tab", shiftKey, bubbles: true, cancelable: true }));
                  return document.activeElement.id; };
                document.getElementById("sidebar-open").click();
                window.t.done({ forwards: tab("last", false), backwards: tab("sidebar-close", true) });
                """;
        JsonNode result = run(page(body, false), scenario, "390,844");

        assertThat(result.get("forwards").asString()).isEqualTo("sidebar-close");
        assertThat(result.get("backwards").asString()).isEqualTo("last");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1675")
    @Test
    @DisplayName("in the list of sessions the name and the id of a session can be read to their end, and in a fold of work rules "
            + "each part and the first choice under its heading stand at least 8px apart")
    void sessionsAndRuleFormsHaveRoom() throws Exception {
        String body = """
                <main id="main"><div style="width: 374px"><div class="table-wrap session-table-wrap"><table class="session-table">
                <thead><tr><th scope="col">Session</th><th scope="col" class="num">Projects</th>
                  <th scope="col" class="col-expiry">Earliest expiry</th></tr></thead>
                <tbody><tr class="session-row"><th scope="row" class="session-cell"><a href="#" class="session-link">
                <span class="session-label">Nightly regression reviewer of the billing project</span><span class="session-origin">
                <span class="badge badge-host">Claude Code</span>
                <span class="session-id muted">claude:7b1f0c52-55aa-4d0e-9d6f-20c1a4be9e11</span></span></a></th>
                <td class="num">12</td><td class="col-expiry">2026-12-31</td></tr></tbody></table></div></div>
                <details class="disclosure" open><summary>Propose a rule</summary><p class="alert alert-danger" role="alert">Refused</p>
                <form class="form-wide"><fieldset class="attr-choices"><legend>Phases</legend>
                <label class="check"><input type="checkbox">Plan</label>
                </fieldset></form><div class="card">Linked projects</div></details></main>
                """;
        String scenario = """
                await window.t.gridsReady();
                const cell = document.querySelector(".session-label").closest(".tabulator-cell").getBoundingClientRect();
                const cut = [".session-label", ".session-id"].filter((name) => {
                  const el = document.querySelector(name);
                  const text = document.createRange();
                  text.selectNodeContents(el);
                  return el.scrollWidth > el.clientWidth + 1 && getComputedStyle(el).display !== "inline"
                    || text.getBoundingClientRect().right > cell.right || text.getBoundingClientRect().bottom > cell.bottom; });
                const parts = [...document.querySelector(".disclosure").children].map((el) => el.getBoundingClientRect());
                const gaps = parts.slice(1).map((box, i) => box.top - parts[i].bottom);
                gaps.push(document.querySelector("label.check").getBoundingClientRect().top
                  - document.querySelector("legend").getBoundingClientRect().bottom);
                window.t.done({ cut, gaps });
                """;
        for (String windowSize : List.of("1440,900", "1024,768")) {
            JsonNode result = runInFrames(page(body, true), scenario, windowSize);

            assertThat(texts(result.get("cut"))).as("cut off at %s", windowSize).isEmpty();
            assertThat(numbers(result.get("gaps"))).as("gaps at %s", windowSize).hasSize(4)
                    .allSatisfy(gap -> assertThat(gap).isGreaterThanOrEqualTo(8));
        }
    }

    /**
     * A list of four columns: a summary with long words, the two attachment buttons of a row (each in a form of its own
     * when {@code inForms}), a project and an author.
     */
    private static String attachmentTable(boolean inForms) {
        String row = """
                <tr><td class="cell-title">Communications acknowledgment checklist for the backup channel handoff</td>
                <td class="cell-tight"><span class="attachment-actions">
                %s
                </span></td>
                <td>Harbor Response Drill</td><td>codex:drill-coordinator</td></tr>
                """.formatted(attachmentButtons(inForms));
        return """
                <div class="table-wrap"><table class="adaptive-table">
                <thead><tr><th>Summary</th><th>Files</th><th>Project</th><th>Recorded by</th></tr></thead>
                <tbody>%s</tbody></table></div>
                """.formatted(row.repeat(3));
    }

    /** The download and the details button of a row, each in a form of its own when {@code inForms}. */
    private static String attachmentButtons(boolean inForms) {
        String download = "<button type=\"button\" class=\"ghost attachment-action\" aria-label=\"Download\"><svg class=\"icon\" "
                + "viewBox=\"0 0 24 24\" aria-hidden=\"true\"><path d=\"M12 3v12\"/></svg></button>";
        String details = "<button type=\"button\" class=\"ghost attachment-action\" aria-label=\"Details\"><svg class=\"icon\" "
                + "viewBox=\"0 0 24 24\" aria-hidden=\"true\"><path d=\"M2 12h20\"/></svg></button>";
        return inForms
                ? "<form method=\"post\" action=\"a\"><input type=\"hidden\" name=\"id\" value=\"1\">" + download + "</form>"
                        + "<form method=\"post\" action=\"b\"><input type=\"hidden\" name=\"id\" value=\"1\">" + details + "</form>"
                : download + "\n" + details;
    }

    /** A list of five columns: a number, a title with long words, an id, a badge and a Korean owner. */
    private static String table() {
        return table(3);
    }

    private static String table(int count) {
        StringBuilder rows = new StringBuilder();
        for (int i = 1; i <= count; i++) {
            rows.append("""
                    <tr><td class="num">%d</td>
                    <td class="cell-title">Communications acknowledgment checklist for the backup channel handoff</td>
                    <td class="cell-id"><a href="#">OPS-ISSUE-000%d</a></td>
                    <td><span class="badge" data-state="OPEN">OPEN</span></td>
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
                <html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1"><title>Test</title>
                <script src="before.js"></script>
                %s
                </head><body>
                <div id="ui-toast" popover="manual" data-stored-unreadable="%s"></div>
                %s
                <pre id="results"></pre>
                %s<script type="module" src="js/admin/main.js"></script>
                <script src="scenario.js" defer></script>
                </body></html>
                """.formatted(styles, UNREADABLE, body, grids ? "<script src=\"js/vendor/tabulator.min.js\" defer></script>\n" : "");
    }

    /** Opens the page, plays the timers of the scenario ahead and answers what it wrote. */
    private JsonNode run(String html, String scenario, String windowSize) throws Exception {
        String[] size = windowSize.split(",");
        return results(browser.dumpDom(write(html, scenario).toUri().toString(), Integer.parseInt(size[0]),
                Integer.parseInt(size[1]), 5000));
    }

    private static JsonNode results(HeadlessBrowser.Dump dump) {
        String raw = dump.results(RESULTS, "the scenario");
        assertThat(raw).as("the scenario wrote no results; log: %s", dump.log()).isNotBlank();
        return read(raw);
    }

    /**
     * {@link #run(String, String, String)} for a page with grids, whose browser keeps the time of the clock. A grid is laid
     * out with rendering frames. {@code run} plays the timers ahead but draws the frames at the pace of the clock, so on a busy
     * machine its time can be up before the frames that the scenario waits for are drawn.
     */
    private JsonNode runInFrames(String html, String scenario, String windowSize) throws Exception {
        return runInFrames(html, scenario, windowSize, _ -> { });
    }

    /** The same with {@code device} applied to the page before it opens: the forced colors or the touch screen of a device. */
    private JsonNode runInFrames(String html, String scenario, String windowSize, Consumer<DevToolsBrowser> device)
            throws Exception {
        String[] size = windowSize.split(",");
        try (DevToolsBrowser page = browser.page(Integer.parseInt(size[0]), Integer.parseInt(size[1]))) {
            device.accept(page);
            page.open(write(html, scenario).toUri().toString());
            return read(page.evaluate("window.t.finished.then(() => document.getElementById(\"results\").textContent)")
                    .asString());
        }
    }

    /** Writes the page and the scenario next to the assets of the console; returns the page. */
    private Path write(String html, String scenario) throws IOException {
        Files.writeString(work.resolve("scenario.js"), "\"use strict\";\nwindow.addEventListener(\"load\", async () => {\ntry {\n"
                + scenario + """
                } catch (failure) {
                  window.t.done({ scenarioError: String((failure && failure.stack) || failure) });
                }
                });
                """, StandardCharsets.UTF_8);
        return Files.writeString(work.resolve("page.html"), html, StandardCharsets.UTF_8);
    }

    private static JsonNode read(String raw) {
        JsonNode result = JSON.readTree(raw);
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
