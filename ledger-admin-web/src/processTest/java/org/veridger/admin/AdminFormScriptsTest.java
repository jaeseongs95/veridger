// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.veridger.admin.support.Scenario.texts;

import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.SimpleFileServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.DevToolsBrowser;
import org.veridger.admin.support.Scenario;
import org.veridger.admin.support.StaticAssets;
import tools.jackson.databind.JsonNode;

/**
 * The scripts of the forms and of the attention card in a real browser engine, on small pages of the test (no server, no
 * database), one after another in one browser: a request that fails leaves the card as it was, a form is sent only with something
 * to send, and a dialog leaves its form and the focus as it found them.
 */
@VeridgerKind("CLI")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AdminFormScriptsTest {

    private static final String BEFORE = """
            "use strict";
            window.t = { errors: [] };
            window.addEventListener("error", (e) => window.t.errors.push(String(e.message)));
            window.addEventListener("unhandledrejection", (e) => window.t.errors.push(String(e.reason)));
            window.t.gridsReady = () => document.documentElement.dataset.vgGridsReady === "false"
              ? new Promise((done) => document.addEventListener("veridger:grids-ready", done, { once: true }))
              : Promise.resolve();
            window.t.until = async (met) => { while (!met()) { await new Promise((done) => setTimeout(done, 10)); } };
            window.t.answer = (data) => ({ ok: true, status: 200, redirected: false,
              headers: new Headers({ "content-type": "application/json" }), json: async () => data });
            """;

    private static final String ATTENTION = """
            <main id="main"><h1>Overview</h1>
            <div id="navigation-status" data-load-failed="Could not load it." hidden></div>
            <section id="attention" data-attention-api="api/attention" data-attention-project="p1"
                     data-row-count-pattern="{0} records">
              <span id="attention-row-count">1 records</span>
              <a href="#attention" data-attention-chip data-attention-kind="OPEN_NO_OWNER">No owner</a>
              <a href="#attention" data-attention-chip data-attention-kind="TASK_UNKNOWN">Unknown</a>
              <div id="attention-filter-toolbar" hidden><strong id="attention-filter-label"></strong>
                <a id="attention-filter-reset" href="#attention">All</a><a id="attention-filter-open-list" href="#">List</a></div>
              <div id="attention-table-wrap" class="table-wrap">
                <table class="attention-table"><thead><tr><th>Kind</th><th>Title</th><th>ID</th><th>Entity</th><th>Owner</th>
                  <th>Updated</th></tr></thead>
                  <tbody><tr><td>First</td><td>First title</td><td>I-1</td><td>Issue</td><td>-</td><td>-</td></tr></tbody></table>
              </div>
            </section></main>
            """;
    /** What the reader sees of the card: the rows, the mark of the chips, the toolbar, the address and the errors. */
    private static final String CARD = """
            const section = document.getElementById("attention");
            const chips = [...section.querySelectorAll("[data-attention-chip]")];
            const wrap = document.getElementById("attention-table-wrap");
            const grid = () => Tabulator.findTable(wrap.querySelector(".veridger-grid"))[0];
            const items = (id) => [{ kind: "K", kindLabel: "Kind", title: id + " title", id, entity: "issue", entityLabel: "Issue",
              itemHref: "/issues/" + id }];
            const settled = () => window.t.until(() => !wrap.hasAttribute("aria-busy"));
            const card = () => ({ text: wrap.textContent, count: document.getElementById("attention-row-count").textContent,
              current: chips.filter((chip) => chip.getAttribute("aria-current") === "true").map((chip) => chip.dataset.attentionKind),
              toolbar: !document.getElementById("attention-filter-toolbar").hidden,
              kind: new URL(window.location.href).searchParams.get("attentionKind"),
              alerts: [...document.querySelectorAll('[role="alert"], .toast')].filter((el) => !el.hidden)
                .map((el) => el.textContent.trim()).filter(Boolean) });
            """;

    /** The assets of the console and the page of the test that runs, which each test writes anew. */
    private final Path work;
    /** The one browser of the tests; each page has cookies, storage and a cache of its own in it. */
    @AutoClose
    private final DevToolsBrowser browser;

    AdminFormScriptsTest(@TempDir Path work) throws Exception {
        this.work = work;
        StaticAssets.copy(work, List.of(StaticAssets.THEME, StaticAssets.GRIDS, StaticAssets.MODULES), StaticAssets.STYLES);
        Files.writeString(work.resolve("before.js"), BEFORE, StandardCharsets.UTF_8);
        browser = DevToolsBrowser.startForFiles(work.resolve("browser"), 1280, 900);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1523")
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "the grid refuses the rows | grid().replaceData = () => Promise.reject(new Error(\"refused\"));",
        "something else aborts the request | window.fetch = () => Promise.reject(new DOMException(\"gone\", \"AbortError\"));",
        "the server fails | window.fetch = async () => ({ ok: false, status: 500, headers: new Headers() });"
    })
    @DisplayName("when the rows of an attention kind cannot be shown, the rows, the marked chip, the toolbar and the address stay "
            + "as they were and the reader is told once")
    void aFailedAttentionKindLeavesTheCardAsItWas(String cause, String fault) throws Exception {
        JsonNode result = run(ATTENTION, CARD + """
                window.fetch = async () => window.t.answer({ kind: "OPEN_NO_OWNER", kindLabel: "No owner", items: items("I-2") });
                await window.t.gridsReady();
                chips[0].click();
                await settled();
                const before = card();
                window.fetch = async () => window.t.answer({ kind: "TASK_UNKNOWN", kindLabel: "Unknown", items: items("I-3") });
                %s
                chips[1].click();
                await settled();
                return { before, after: card() };
                """.formatted(fault));

        assertThat(texts(result.at("/before/current"))).as(cause).containsExactly("OPEN_NO_OWNER");
        assertThat(result.at("/before/text").asString()).contains("I-2");
        assertThat(texts(result.at("/after/alerts"))).as(cause).containsExactly("Could not load it.");
        for (String part : List.of("text", "count", "current", "toolbar", "kind")) {
            assertThat(result.at("/after/" + part)).as("%s: %s", cause, part).isEqualTo(result.at("/before/" + part));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1524")
    @Test
    @DisplayName("the chip and the address follow an attention kind only once the grid has taken its rows, and a kind that a later "
            + "click replaced raises no error")
    void theCardFollowsTheRowsOfTheGrid() throws Exception {
        JsonNode result = run(ATTENTION, CARD + """
                await window.t.gridsReady();
                const asked = [];
                window.fetch = (url, { signal }) => {
                  asked.push(new URL(url, window.location.href).searchParams.get("kind"));
                  return asked.length > 1
                    ? Promise.resolve(window.t.answer({ kind: "TASK_UNKNOWN", kindLabel: "Unknown", items: items("I-3") }))
                    : new Promise((_, refuse) => signal.addEventListener("abort", () => refuse(signal.reason)));
                };
                const take = grid().replaceData.bind(grid());
                let release;
                grid().replaceData = (rows) => new Promise((done) => { release = () => done(take(rows)); });
                chips[0].click();
                chips[1].click();
                await window.t.until(() => release);
                const waiting = card();
                release();
                await settled();
                return { asked, waiting, after: card() };
                """);

        assertThat(texts(result.get("asked"))).containsExactly("OPEN_NO_OWNER", "TASK_UNKNOWN");
        assertThat(result.at("/waiting/current")).as("the chips before the grid has the rows").isEmpty();
        assertThat(result.at("/waiting/kind").isNull()).isTrue();
        assertThat(texts(result.at("/after/current"))).containsExactly("TASK_UNKNOWN");
        assertThat(result.at("/after/kind").asString()).isEqualTo("TASK_UNKNOWN");
        assertThat(result.at("/after/text").asString()).contains("I-3");
        assertThat(result.at("/after/alerts")).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1525")
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "the grid takes the rows late | done()",
        "the grid refuses the rows late | refuse(new Error(\"refused\"))"
    })
    @DisplayName("an attention kind that a later click replaced while the grid was taking its rows changes nothing of the card "
            + "and raises no error, however it ends")
    void aReplacedAttentionKindLeavesTheCardOfTheLaterOne(String cause, String end) throws Exception {
        JsonNode result = run(ATTENTION, CARD + """
                await window.t.gridsReady();
                window.fetch = async (url) => {
                  const kind = new URL(url, window.location.href).searchParams.get("kind");
                  return window.t.answer({ kind, kindLabel: kind, items: items(kind === "TASK_UNKNOWN" ? "I-3" : "I-2") });
                };
                const take = grid().replaceData.bind(grid());
                let finish;
                grid().replaceData = () => new Promise((done, refuse) => { finish = () => %s; });
                chips[0].click();
                await window.t.until(() => finish);
                grid().replaceData = take;
                chips[1].click();
                await settled();
                const before = card();
                finish();
                await new Promise((done) => setTimeout(done));
                return { before, after: card() };
                """.formatted(end));

        assertThat(result.at("/before/text").asString()).contains("I-3");
        assertThat(texts(result.at("/before/current"))).containsExactly("TASK_UNKNOWN");
        assertThat(result.at("/before/kind").asString()).isEqualTo("TASK_UNKNOWN");
        assertThat(result.at("/before/alerts")).isEmpty();
        assertThat(result.get("after")).as(cause).isEqualTo(result.get("before"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1526")
    @Test
    @DisplayName("an attention kind that a later click replaced before the grid was built never reaches the grid")
    void aKindReplacedBeforeTheGridIsBuiltNeverReachesIt() throws Exception {
        JsonNode result = run(ATTENTION, """
                await window.t.gridsReady();
                const { connectGrids, replaceAttentionRows } = await import(new URL("js/admin/grid.js", window.location.href));
                const main = document.getElementById("main");
                main.insertAdjacentHTML("beforeend", '<div id="later" class="table-wrap"><table><thead><tr><th>Kind</th>'
                  + '<th>Title</th><th>ID</th><th>Entity</th><th>Owner</th><th>Updated</th></tr></thead><tbody><tr><td>K</td>'
                  + '<td>First title</td><td>I-1</td><td>Issue</td><td>-</td><td>-</td></tr></tbody></table></div>');
                const later = document.getElementById("later");
                connectGrids(new AbortController().signal);
                const replaced = new AbortController();
                const rows = (id) => [{ title: id + " title", id }];
                const first = replaceAttentionRows(later, rows("I-2"), replaced.signal);
                const second = replaceAttentionRows(later, rows("I-3"), new AbortController().signal);
                replaced.abort();
                return { first: await first, second: await second, text: later.textContent };
                """);

        assertThat(result.get("first").asBoolean()).isFalse();
        assertThat(result.get("second").asBoolean()).isTrue();
        assertThat(result.get("text").asString()).contains("I-3").doesNotContain("I-2");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1715")
    @Test
    @DisplayName("an attention grid that takes rows with longer IDs lays its columns out again, so a long ID stays on one line")
    void newAttentionRowsAreLaidOutAgain() throws Exception {
        JsonNode result = run(ATTENTION, """
                await window.t.gridsReady();
                const { connectGrids, replaceAttentionRows } = await import(new URL("js/admin/grid.js", window.location.href));
                const main = document.getElementById("main");
                main.insertAdjacentHTML("beforeend", '<div id="later" class="table-wrap"><table><thead><tr><th>Kind</th>'
                  + '<th>Title</th><th>ID</th><th>Entity</th><th>Owner</th><th>Updated</th></tr></thead><tbody><tr><td>K</td>'
                  + '<td>T</td><td>I-1</td><td>Issue</td><td>-</td><td>-</td></tr></tbody></table></div>');
                const later = document.getElementById("later");
                connectGrids(new AbortController().signal);
                const id = "PG_LEDGER_MCP-I-12345";
                const taken = await replaceAttentionRows(later, [{ title: "T", id }], new AbortController().signal);
                await new Promise((done) => requestAnimationFrame(() => requestAnimationFrame(done)));
                const cell = [...later.querySelectorAll(".tabulator-cell")].find((c) => c.textContent.trim() === id);
                const range = document.createRange();
                range.selectNodeContents(cell);
                const lines = new Set([...range.getClientRects()].filter((r) => r.width > 0).map((r) => Math.round(r.top))).size;
                return { taken, lines };
                """);

        assertThat(result.get("taken").asBoolean()).isTrue();
        assertThat(result.get("lines").asInt()).as("lines of the long ID").isEqualTo(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1626")
    @Test
    @DisplayName("in the mobile shell, whose lists are no grids, an attention chip and the reset link open the page of their address")
    void withoutAGridTheAttentionLinksOpenTheirPage() throws Exception {
        String mobile = "<script>document.documentElement.setAttribute('data-view-mode', 'mobile')</script>";
        JsonNode result = run(mobile + ATTENTION, CARD + """
                window.fetch = async () => window.t.answer({ kind: "TASK_UNKNOWN", kindLabel: "Unknown", items: items("I-3") });
                const followed = [];
                section.addEventListener("click", (event) => {
                  const kind = new URL(event.target.href).searchParams.get("attentionKind");
                  followed.push([event.target.id, !event.defaultPrevented, kind].join("|"));
                  event.preventDefault();
                });
                chips[1].click();
                document.getElementById("attention-filter-reset").click();
                await settled();
                return { followed, alerts: card().alerts };
                """);

        assertThat(texts(result.get("followed"))).containsExactly("|true|TASK_UNKNOWN", "attention-filter-reset|true|");
        assertThat(result.get("alerts")).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1527")
    @Test
    @DisplayName("the rule enforcement note names the hook version of the page and the authors to wait for, follows the choice, and "
            + "without a version keeps the sentence of the server")
    void theRuleEnforcementNoteNamesNoMissingVersion() throws Exception {
        String field = """
                <dialog id="%s" class="modal-dialog" data-verify-required="%s" data-unacked-count="3"><form><div data-project-attributes>
                  <div data-attr-name="rules_enforce"><select><option value="NONE">None</option>
                    <option value="ACK">Ack</option><option value="CHECK">Check</option></select>
                    <div data-rules-enforce-info data-msg-pattern="Hook {0}, waiting {1}" %s hidden>
                      <p data-rules-enforce-summary>From the server</p><p data-rules-check-guard hidden>Guard</p></div>
                  </div></div></form></dialog>
                """;
        JsonNode result = run("<main id=\"main\"><h1>Projects</h1>" + field.formatted("full", "true", "data-min-hook=\"18.0.0\"")
                + field.formatted("unversioned", "true", "") + field.formatted("blank", "true", "data-min-hook=\"  \"") + field.formatted("unverified", "false", "data-min-hook=\"18.0.0\"")
                + "</main>", """
                const shown = {};
                for (const dialog of document.querySelectorAll("dialog[data-verify-required]")) {
                  const select = dialog.querySelector("select");
                  for (const choice of ["NONE", "ACK", "CHECK"]) {
                    select.value = choice;
                    select.dispatchEvent(new Event("change", { bubbles: true }));
                    const note = dialog.querySelector("[data-rules-enforce-info]");
                    shown[dialog.id + choice] = [select.value, note.hidden ? "hidden"
                      : note.querySelector("[data-rules-enforce-summary]").textContent,
                      note.querySelector("[data-rules-check-guard]").hidden ? "" : "guard"].join("|");
                  }
                }
                return shown;
                """);

        assertThat(result.get("fullNONE").asString()).isEqualTo("NONE|hidden|");
        assertThat(result.get("fullACK").asString()).isEqualTo("ACK|Hook 18.0.0, waiting 3|");
        assertThat(result.get("fullCHECK").asString()).isEqualTo("CHECK|Hook 18.0.0, waiting 3|");
        assertThat(result.get("unversionedACK").asString()).isEqualTo("ACK|From the server|");
        assertThat(result.get("blankACK").asString()).isEqualTo("ACK|From the server|");
        assertThat(result.get("unverifiedCHECK").asString()).as("without verification records CHECK cannot be chosen")
                .isEqualTo("NONE|Hook 18.0.0, waiting 3|guard");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1528")
    @Test
    @DisplayName("revoking selected connections asks for its confirmation only while a connection is selected")
    void revokingAsksOnlyWithASelection() throws Exception {
        JsonNode result = run("""
                <main id="main"><h1>OAuth</h1>
                <form id="oauth-revoke-selected-form" method="post" action="revoke" data-confirm-title="Revoke?"
                      data-confirm-body="Sure?" data-confirm-submit="Revoke"><button type="submit">Revoke selected</button></form>
                <div class="table-wrap"><table><thead><tr><th>Select</th><th>Connection</th></tr></thead>
                  <tbody><tr><td><input type="checkbox" name="familyIds" value="f1" form="oauth-revoke-selected-form"></td>
                    <td>One</td></tr></tbody></table></div>
                <dialog id="modal-confirm-action" class="modal-dialog"><h2 id="modal-confirm-action-title"></h2><p id="modal-confirm-action-body"></p>
                  <button type="button" data-modal-close data-confirm-cancel>Cancel</button>
                  <button type="button" data-confirm-accept>Confirm</button></dialog></main>
                """, """
                await window.t.gridsReady();
                const button = document.querySelector("#oauth-revoke-selected-form button");
                const dialog = document.getElementById("modal-confirm-action");
                const box = document.querySelector('input[name="familyIds"]');
                const press = () => { button.click(); const opened = dialog.open; dialog.close(); return opened; };
                const none = press();
                box.click();
                const one = press();
                box.click();
                const again = press();
                // a page that the browser shows again from its back/forward cache: the box is ticked, and no change tells it
                box.checked = true;
                window.dispatchEvent(new PageTransitionEvent("pageshow", { persisted: true }));
                return { none, one, again, shownAgain: press() };
                """);

        assertThat(result.get("none").asBoolean()).as("nothing selected").isFalse();
        assertThat(result.get("one").asBoolean()).as("one selected").isTrue();
        assertThat(result.get("again").asBoolean()).as("the selection taken back").isFalse();
        assertThat(result.get("shownAgain").asBoolean()).as("shown again with a ticked box").isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1529")
    @ParameterizedTest
    @CsvSource({"cancel button", "escape"})
    @DisplayName("a dialog that the page opened by itself gives the focus to the button that opens it when it is closed, and its "
            + "form goes back to what the page sent")
    void aClosedDialogResetsItsFormAndReturnsTheFocus(String way) throws Exception {
        JsonNode result = run("""
                <main id="main"><h1>Case</h1><button type="button" id="open" data-modal-open="modal-edit">Edit</button>
                <dialog id="modal-edit" class="modal-dialog" data-reset-on-close data-open-on-load="true"><form method="post" action="edit">
                  <input id="title" name="title" value="From the server">
                  <button type="button" id="cancel" data-modal-close>Cancel</button></form></dialog></main>
                """, """
                const dialog = document.getElementById("modal-edit");
                const title = document.getElementById("title");
                const opened = dialog.open;
                title.value = "Typed";
                if (%s) { document.getElementById("cancel").click(); } else { dialog.requestClose(); }
                await window.t.until(() => document.activeElement.id === "open");
                return { opened, open: dialog.open, title: title.value, focus: document.activeElement.id };
                """.formatted("cancel button".equals(way)));

        assertThat(result.get("opened").asBoolean()).as("opened with the page").isTrue();
        assertThat(result.get("open").asBoolean()).isFalse();
        assertThat(result.get("title").asString()).isEqualTo("From the server");
        assertThat(result.get("focus").asString()).isEqualTo("open");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1690")
    @Test
    @DisplayName("a dialog that opens again because its form was refused gives the focus back to the button of the row it was opened from")
    void aRefusedDialogReturnsTheFocusToItsRow() throws Exception {
        JsonNode result = run("""
                <div id="navigation-status" data-write-failed="Failed." hidden></div>
                <main id="main"><h1>Codes</h1><button type="button" id="add" data-modal-open="modal-edit">Add</button>
                <button type="button" id="one" data-modal-open="modal-edit" aria-label="Edit: ONE">Edit</button>
                <button type="button" id="two" data-modal-open="modal-edit" aria-label="Edit: TWO">Edit</button>
                <dialog id="modal-edit" class="modal-dialog"><form method="post" action="page.html"><input id="title" name="title">
                  <button type="button" id="cancel" data-modal-close>Cancel</button><button type="submit" id="save">Save</button>
                </form></dialog></main>
                """, """
                const next = document.documentElement.outerHTML.replace('id="modal-edit" class="modal-dialog"',
                  'id="modal-edit" class="modal-dialog" data-open-on-load="true" data-shown-again');
                window.fetch = async () => ({ ok: false, status: 409, redirected: false, url: window.location.href,
                  headers: new Headers({ "content-type": "text/html" }), text: async () => next });
                document.getElementById("two").click();
                document.getElementById("save").click();
                await window.t.until(() => document.querySelector("dialog[data-shown-again][open]"));
                document.getElementById("cancel").click();
                await window.t.until(() => !document.querySelector("dialog[open]"));
                return { focus: document.activeElement.id };
                """);

        assertThat(result.get("focus").asString()).isEqualTo("two");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1531")
    @Test
    @DisplayName("a form that keeps the scroll position tells its result in a toast, where the reader is")
    void aFormThatKeepsThePositionTellsItsResultInAToast() throws Exception {
        JsonNode result = run("""
                <div id="navigation-status" data-write-failed="Failed." hidden></div><div class="global-alerts"></div>
                <main id="main"><h1>Waivers</h1><form id="decide" method="post" action="page.html" data-spa-preserve-scroll>
                  <button type="submit">Approve</button></form><div style="height: 3000px"></div></main>
                """, """
                window.scrollTo(0, 200);
                const next = document.documentElement.outerHTML.replace('<div class="global-alerts">',
                  '<div class="global-alerts"><p class="alert alert-success" role="status">Waiver approved.</p>');
                window.fetch = async () => ({ ok: true, status: 200, redirected: true, url: window.location.href,
                  headers: new Headers({ "content-type": "text/html" }), text: async () => next });
                document.querySelector("#decide button").click();
                await window.t.until(() => document.querySelector(".global-alerts .alert-success"));
                const region = document.getElementById("ui-toast");
                return { toast: region.textContent.trim(), shown: region.matches(":popover-open"), scroll: window.scrollY };
                """);

        assertThat(result.get("toast").asString()).isEqualTo("Waiver approved.");
        assertThat(result.get("shown").asBoolean()).as("the toast is on the screen").isTrue();
        assertThat(result.get("scroll").asInt()).as("the reader stays where they were").isEqualTo(200);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1651")
    @Test
    @DisplayName("a row of the attention card links its title and its id to the record, and links nothing when the address leads "
            + "out of the console")
    void anAttentionRowLinksOnlyInsideTheConsole() throws Exception {
        write(ATTENTION);
        // the origin of a page decides which address is inside the console, and a file has none
        HttpServer server = SimpleFileServer.createFileServer(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0),
                work.toRealPath(), SimpleFileServer.OutputLevel.NONE);
        server.start();
        try {
            JsonNode result = Scenario.run(browser, "http://localhost:" + server.getAddress().getPort() + "/page.html", CARD + """
                    await window.t.gridsReady();
                    const outside = { ...items("I-9")[0], itemHref: "//elsewhere.example/issues/I-9" };
                    window.fetch = async () => window.t.answer({ kind: "OPEN_NO_OWNER", kindLabel: "No owner",
                      items: [...items("I-2"), outside] });
                    chips[0].click();
                    await settled();
                    return { text: wrap.textContent,
                      links: [...wrap.querySelectorAll("a")].map((a) => a.textContent + " " + a.getAttribute("href")) };
                    """);

            assertThat(result.get("text").asString()).contains("I-9 title");
            assertThat(texts(result.get("links"))).containsExactlyInAnyOrder("I-2 title /issues/I-2", "I-2 /issues/I-2");
        } finally {
            server.stop(0);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1652")
    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
        "a storage that the browser refuses | Object.defineProperty(window, name, { get: refuse(\"SecurityError\") }) | 0",
        "a storage that is full | Storage.prototype.setItem = refuse(\"QuotaExceededError\") | 0",
        "a draft that cannot be read | window[name].setItem(\"veridger:draft:\" + window.location.pathname, '{\"title\": \"x') | 1"
    })
    @DisplayName("without a storage to use, or with a damaged draft in it, the pages work on: the theme is set and changes, the form "
            + "of a write stays as the server sent it, and its project can be switched; only the damaged draft is logged")
    void thePagesWorkWithoutTheirStorage(String cause, String fault, int logged) throws Exception {
        JsonNode result = run("""
                <script>
                  window.localStorage.clear();
                  window.sessionStorage.clear();
                  window.logged = [];
                  for (const level of ["error", "warn"]) { console[level] = (...parts) => window.logged.push(parts.map(String).join(" ")); }
                  const refuse = (kind) => () => { throw new DOMException("refused", kind); };
                  for (const name of ["localStorage", "sessionStorage"]) { %s; }
                </script>
                <script src="js/theme-init.js"></script>
                <button type="button" id="theme-toggle" data-system="System" data-light="Light" data-dark="Dark">
                  <span data-theme-text></span></button>
                <main id="main"><form method="post" action="tests">
                  <select name="project" data-project-reload="#switched"><option value="p1" selected>P1</option></select>
                  <button type="button" id="switch" data-project-reload-trigger>Switch</button>
                  <input id="title" name="title" value=""></form></main>
                """.formatted(fault), """
                const root = document.documentElement;
                const start = root.dataset.theme;
                document.getElementById("theme-toggle").click();
                const light = [root.dataset.theme, document.querySelector("[data-theme-text]").textContent].join(" ");
                document.getElementById("theme-toggle").click();
                const dark = [root.dataset.theme, document.querySelector("[data-theme-text]").textContent].join(" ");
                const title = document.getElementById("title").value;
                // the switch opens an address: with the project in it already, only its fragment is new and this page stays
                window.history.replaceState(null, "", "?project=p1");
                document.getElementById("switch").click();
                return { start, light, dark, title, hash: window.location.hash, logged: window.logged };
                """);

        assertThat(result.get("start").asString()).as(cause).isIn("light", "dark");
        assertThat(result.get("light").asString()).as(cause).isEqualTo("light Light");
        assertThat(result.get("dark").asString()).as(cause).isEqualTo("dark Dark");
        assertThat(result.get("title").asString()).as(cause).isEmpty();
        assertThat(result.get("hash").asString()).as(cause).isEqualTo("#switched");
        assertThat(texts(result.get("logged"))).as(cause).hasSize(logged)
                .allSatisfy(message -> assertThat(message).contains("Failed to parse the JSON of a form draft"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1653")
    @Test
    @DisplayName("in a browser without popovers a toast is still shown and removed, and the keys on the button of a menu raise no error")
    void withoutPopoversToastsAndMenusRaiseNoError() throws Exception {
        JsonNode result = run("""
                <script>
                  delete HTMLElement.prototype.showPopover;
                  delete HTMLElement.prototype.hidePopover;
                  delete HTMLElement.prototype.togglePopover;
                </script>
                <main id="main"><button type="button" id="menu-button" popovertarget="menu" aria-haspopup="menu">Actions</button>
                <div id="menu" role="menu" popover><button type="button" role="menuitem">Edit</button></div></main>
                """, """
                const { showToast, removeToast } = await import(new URL("js/admin/dom.js", window.location.href));
                const region = document.getElementById("ui-toast");
                const toast = showToast("Saved.");
                const shown = region.textContent;
                removeToast(toast);
                document.getElementById("menu-button")
                  .dispatchEvent(new KeyboardEvent("keydown", { key: "ArrowDown", bubbles: true, cancelable: true }));
                document.querySelector('[role="menuitem"]').click();
                return { shown, left: region.children.length };
                """);

        assertThat(result.get("shown").asString()).isEqualTo("Saved.");
        assertThat(result.get("left").asInt()).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1654")
    @Test
    @DisplayName("a page that was left asks and fills nothing more: its running request for milestones ends without an error, its "
            + "filter asks no new one, and its link dialog is not filled by the dialog of the next page")
    void aPageThatWasLeftAsksNothingMore() throws Exception {
        JsonNode result = run("""
                <main id="main">
                <form><select id="source" data-milestone-source><option value="">All</option><option value="p1">P1</option>
                    <option value="p2">P2</option></select>
                  <select data-options-url="milestones/options" data-any="Any" data-unscoped="All"></select></form>
                <dialog id="modal-link" class="modal-dialog"><form data-link-form data-candidates-url="milestones/candidates">
                  <input id="search" data-link-search><p data-link-status></p><div data-link-results></div>
                  <button type="submit" data-link-submit>Link</button></form></dialog>
                </main>
                """, """
                const logged = [];
                console.error = (...parts) => logged.push(parts.map(String).join(" "));
                const asked = [];
                window.fetch = (url, { signal } = {}) => {
                  const call = { project: new URL(url).searchParams.get("project"), ended: false };
                  asked.push(call);
                  return new Promise((_, refuse) => signal?.addEventListener("abort", () => { call.ended = true; refuse(signal.reason); }));
                };
                const source = document.getElementById("source");
                const search = document.getElementById("search");
                const choose = (project) => { source.value = project; source.dispatchEvent(new Event("change", { bubbles: true })); };
                choose("p1");
                choose("p2");
                const replaced = asked.map((call) => call.project + " " + call.ended);
                document.dispatchEvent(new Event("veridger:before-page"));
                const left = asked.map((call) => call.project + " " + call.ended);
                choose("p1");
                search.value = "typed";
                document.getElementById("main").innerHTML = '<button type="button" id="open" data-modal-open="modal-link">Open</button>'
                  + '<dialog id="modal-link" class="modal-dialog"><p>Next page</p></dialog>';
                document.dispatchEvent(new Event("veridger:page"));
                document.getElementById("open").click();
                await new Promise((done) => setTimeout(done));
                return { replaced, left, asked: asked.length, search: search.value, logged,
                  open: document.getElementById("modal-link").open };
                """);

        assertThat(texts(result.get("replaced"))).as("a later choice ends the request before").containsExactly("p1 true", "p2 false");
        assertThat(texts(result.get("left"))).containsExactly("p1 true", "p2 true");
        assertThat(result.get("asked").asInt()).as("requests, none by the page that was left").isEqualTo(2);
        assertThat(result.get("open").asBoolean()).isTrue();
        assertThat(result.get("search").asString()).as("the search of the page that was left").isEqualTo("typed");
        assertThat(texts(result.get("logged"))).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1655")
    @Test
    @DisplayName("a list whose choices may be cut off tells its whole choice in the line under it, also after another choice")
    void aListTellsItsWholeChoice() throws Exception {
        JsonNode result = run("""
                <main id="main"><select id="place" data-choice-text="chosen">
                  <option value="/srv/files/one">In use: /srv/files/one</option><option value="/srv/files/two">/srv/files/two</option>
                </select><p id="chosen"></p></main>
                """, """
                const place = document.getElementById("place");
                const chosen = document.getElementById("chosen");
                const first = chosen.textContent;
                place.value = "/srv/files/two";
                place.dispatchEvent(new Event("change", { bubbles: true }));
                return { first, second: chosen.textContent };
                """);

        assertThat(result.get("first").asString()).isEqualTo("/srv/files/one");
        assertThat(result.get("second").asString()).isEqualTo("/srv/files/two");
    }

    /** Opens a page with {@code body} and answers what {@code scenario} returns, in a browser that keeps the time of the clock. */
    private JsonNode run(String body, String scenario) throws Exception {
        return Scenario.run(browser, write(body).toUri().toString(), scenario);
    }

    private Path write(String body) throws IOException {
        return Files.writeString(work.resolve("page.html"), """
                <!DOCTYPE html>
                <html lang="en"><head><meta charset="utf-8"><title>Test</title><script src="before.js"></script></head><body>
                <div id="ui-toast" popover="manual"></div>
                %s
                <script src="js/vendor/tabulator.min.js" defer></script>
                <script type="module" src="js/admin/main.js"></script>
                </body></html>
                """.formatted(body), StandardCharsets.UTF_8);
    }
}
