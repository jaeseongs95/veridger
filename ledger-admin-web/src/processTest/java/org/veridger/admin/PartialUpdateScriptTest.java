// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.veridger.admin.support.Scenario.texts;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.DevToolsBrowser;
import org.veridger.admin.support.Scenario;
import org.veridger.admin.support.StaticAssets;
import tools.jackson.databind.JsonNode;

/**
 * What a page of the console keeps while data arrives for it, in a real browser engine: a list page of the test, whose answers
 * the scenario gives when it wants, so that it sees the page while it waits. Only the parts that the answer changes are
 * replaced; what is typed, open, scrolled and focused stays, and the loading bar shows as long as an answer is awaited.
 */
@VeridgerKind("CLI")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PartialUpdateScriptTest {

    /**
     * {@code t.html(shown)} is the page as the server sends it, {@code t.asked} the requests that wait for their answer
     * ({@code answer(shown)}, {@code showAgain(shown)}, {@code refuse(status)}, {@code errorPage(status, detail)},
     * {@code toSignIn()}, {@code fail()}); with {@code t.answersLate} one that the page gave up still gets it.
     */
    private static final String BEFORE = """
            "use strict";
            window.t = { errors: [], asked: [], token: 0 };
            window.addEventListener("error", (e) => window.t.errors.push(String(e.message)));
            window.addEventListener("unhandledrejection", (e) => window.t.errors.push(String(e.reason)));
            window.t.until = async (met) => { while (!met()) { await new Promise((done) => setTimeout(done, 10)); } };
            window.t.pause = (ms) => new Promise((done) => setTimeout(done, ms));
            window.t.gridsReady = () => window.t.until(() => document.documentElement.dataset.vgGridsReady === "true");
            // every page has tokens of its own, as the pages of the server do
            window.t.html = ({ q = "", rows = ["alpha", "beta"], message = "", refused = "", name = "" } = {}) => {
              const token = "token-" + (++window.t.token);
              const hidden = `<input type="hidden" name="_csrf" value="${token}"><input type="hidden" name="operationKey" value="${token}">`;
              return `<head><title>List ${q}</title><meta name="_csrf" content="${token}"><meta name="_csrf_header" content="X"></head><body>
                <div id="nav-progress" class="nav-progress" popover="manual" hidden aria-hidden="true"><div class="nav-progress-bar"></div></div>
                <aside id="sidebar"><nav class="sidebar-nav"><a href="page.html">List</a></nav></aside>
                <p id="navigation-status" class="sr-only" role="status" data-loading="Loading" data-load-failed="Could not load it."
                   data-write-failed="Not saved." data-session-expired="Your session is over."></p>
                <div class="global-alerts">${message ? `<p class="alert alert-success" role="status">${message}</p>` : ""}</div>
                <main id="main">
                <div class="page-header"><h1>List</h1><button type="button" id="add" data-modal-open="modal-add">Add</button></div>
                <form method="get" action="page.html" class="list-filters"><label for="q">Text</label>
                  <input id="q" name="q" type="text" value="${q}"><button type="submit">Search</button></form>
                <details id="more"><summary>More</summary><form id="note-form" method="post" action="page.html">${hidden}
                  <input id="note" name="note"><button type="submit">Save the note</button></form></details>
                <div style="height: 1200px"></div>
                <div class="record-detail" data-parts><section id="facts"><p>Facts</p></section>
                  <section id="rows"><ul>${rows.map((row) => `<li>${row}</li>`).join("")}</ul>
                    <a id="next" href="page.html?q=${q}&amp;page=2">Next</a></section></div>
                <dialog id="modal-add" class="modal-dialog" ${refused ? 'data-open-on-load="true"' : ""}><div class="modal-body">
                  ${refused ? `<div data-form-result><p class="alert alert-danger" role="alert" data-refusal>${refused}</p></div>` : ""}
                  <form id="add-form" method="post" action="page.html" data-spa-preserve-scroll data-send-once>${hidden}
                  <input id="name" name="name" value="${name}"><button type="submit">Save</button></form></div></dialog>
                <div style="height: 1200px"></div>
                </main></body>`;
            };
            // puts the page as the server sends it where the script stands, parsed as data: nothing of the text runs as code
            window.t.show = (here, html) => {
              const page = new DOMParser().parseFromString("<!DOCTYPE html><html>" + html + "</html>", "text/html");
              here.before(...page.head.childNodes, ...page.body.childNodes);
            };
            window.t.serve = () => {
              window.fetch = (url, { method = "GET", body, signal } = {}) => new Promise((resolve, reject) => {
                const reply = (status, html, redirected = false, answered = url) => resolve({ ok: status < 400, status, redirected,
                  url: String(answered), headers: new Headers({ "content-type": "text/html" }), text: async () => html });
                const call = { url: String(url), method, body: body && Object.fromEntries(body), ended: false,
                  answer: (shown) => reply(200, "<!DOCTYPE html><html lang='en'>" + window.t.html(shown) + "</html>", method === "POST"),
                  refuse: (status) => reply(status, "{}"), fail: () => reject(new TypeError("connection lost")),
                  // the page of a refused form, which the server draws again with what was sent
                  showAgain: (shown) => reply(403, "<!DOCTYPE html><html lang='en'>" + window.t.html(shown) + "</html>"),
                  // the error page of the console, and the sign-in page that a browser is sent to when nobody is signed in
                  errorPage: (status, detail) => reply(status, `<!DOCTYPE html><html lang="en"><body><p id="navigation-status"></p>
                    <main id="main" data-error-page><h1>Something went wrong</h1><p role="alert">${detail}</p></main></body></html>`),
                  toSignIn: () => reply(200, "<!DOCTYPE html><html lang='en'><body><main id='main'><h1>Sign in</h1></main></body></html>",
                    true, new URL("login", new URL("/", window.location.href))) };
                signal?.addEventListener("abort", () => { call.ended = true;
                  if (!window.t.answersLate) { reject(signal.reason); } });
                window.t.asked.push(call);
              });
            };
            window.t.settled = () => window.t.until(() => document.getElementById("main").getAttribute("aria-busy") === "false");
            window.t.rows = () => [...document.querySelectorAll("#rows li")].map((li) => li.textContent);
            // the search field of the compact bar, sent with Enter
            window.t.search = (text) => {
              const field = document.querySelector("[data-filter-primary] input");
              field.focus({ preventScroll: true });
              field.value = text;
              field.dispatchEvent(new Event("input", { bubbles: true }));
              field.dispatchEvent(new KeyboardEvent("keydown", { key: "Enter", bubbles: true, cancelable: true }));
            };
            """;

    /** The page of the test, in the state its answers have by default. */
    private static final String LIST = "<script>window.t.show(document.currentScript, window.t.html()); window.t.serve();</script>";

    /** The assets of the console and the page of the test that runs, which each test writes anew. */
    private final Path work;
    /** The one browser of the tests, narrow enough for the compact bar of the filters; each page has cookies, storage and a cache of its own in it. */
    @AutoClose
    private final DevToolsBrowser browser;

    PartialUpdateScriptTest(@TempDir Path work) throws Exception {
        this.work = work;
        StaticAssets.copy(work, List.of(StaticAssets.THEME, StaticAssets.GRIDS, StaticAssets.MODULES), StaticAssets.STYLES);
        Files.writeString(work.resolve("before.js"), BEFORE, StandardCharsets.UTF_8);
        browser = DevToolsBrowser.startForFiles(work.resolve("browser"), 560, 900);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1691")
    @Test
    @DisplayName("a filter replaces only the rows and the filter: the rest keeps its elements, what is typed and open in them, the "
            + "scroll position and the focus with its caret; the old rows stay until the answer is there, and back shows them again")
    void aFilterReplacesOnlyWhatChanges() throws Exception {
        JsonNode result = run(LIST, """
                // the bar with the search box is part of the view for phones
                document.documentElement.dataset.viewMode = "mobile";
                const at = (id) => document.getElementById(id);
                const before = ["facts", "more", "note", "modal-add"].map(at);
                const h1 = document.querySelector("h1");
                at("more").open = true;
                at("note").value = "typed";
                window.scrollTo(0, 40);
                window.t.search("beta");
                document.querySelector("[data-filter-primary] input").setSelectionRange(1, 3);
                const waiting = window.t.rows();
                window.t.asked[0].answer({ q: "beta", rows: ["beta"] });
                await window.t.settled();
                const field = document.querySelector("[data-filter-primary] input");
                const shown = { rows: window.t.rows(), kept: ["facts", "more", "note", "modal-add"].every((id, i) => at(id) === before[i])
                    && document.querySelector("h1") === h1,
                  note: at("note").value, open: at("more").open, scroll: window.scrollY, focused: document.activeElement === field,
                  caret: [field.selectionStart, field.selectionEnd], bars: document.querySelectorAll("[data-filter-compact-bar]").length,
                  sheets: document.querySelectorAll("[data-filter-sheet]").length, chips: document.querySelectorAll("[data-filter-chip]").length,
                  address: window.location.search, title: document.title };
                // the next rows are asked for below the list: the list is shown from its start
                at("next").focus();
                at("next").scrollIntoView({ block: "start" });
                window.scrollBy(0, 200);
                at("next").click();
                window.t.asked[1].answer({ q: "beta", rows: ["beta two"] });
                await window.t.settled();
                const next = { rows: window.t.rows(), top: at("rows").getBoundingClientRect().top, inside: at("rows").contains(document.activeElement) };
                window.history.back();
                await window.t.until(() => window.t.asked.length === 3);
                window.t.asked[2].answer({ q: "beta", rows: ["beta"] });
                await window.t.settled();
                return { waiting, shown, next, back: { rows: window.t.rows(), address: window.location.search, note: at("note").value } };
                """);

        assertThat(texts(result.get("waiting"))).as("the rows while the answer is awaited").containsExactly("alpha", "beta");
        JsonNode shown = result.get("shown");
        assertThat(texts(shown.get("rows"))).containsExactly("beta");
        assertThat(shown.get("kept").asBoolean()).as("the other parts are the same elements").isTrue();
        assertThat(shown.get("note").asString()).isEqualTo("typed");
        assertThat(shown.get("open").asBoolean()).isTrue();
        assertThat(shown.get("scroll").asInt()).isEqualTo(40);
        assertThat(shown.get("focused").asBoolean()).isTrue();
        assertThat(texts(shown.get("caret"))).containsExactly("1", "3");
        assertThat(shown.get("bars").asInt()).isEqualTo(1);
        assertThat(shown.get("sheets").asInt()).isEqualTo(1);
        assertThat(shown.get("chips").asInt()).isEqualTo(1);
        assertThat(shown.get("address").asString()).isEqualTo("?q=beta");
        assertThat(shown.get("title").asString()).isEqualTo("List beta");
        assertThat(texts(result.at("/next/rows"))).containsExactly("beta two");
        assertThat(result.at("/next/top").asDouble()).as("the start of the new rows").isBetween(0.0, 900.0);
        assertThat(result.at("/next/inside").asBoolean()).isTrue();
        assertThat(texts(result.at("/back/rows"))).containsExactly("beta");
        assertThat(result.at("/back/address").asString()).isEqualTo("?q=beta");
        assertThat(result.at("/back/note").asString()).isEqualTo("typed");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1716")
    @Test
    @DisplayName("back to a page as far back as the scroll positions are kept shows it where it was left; an older one shows it from "
            + "the top, so a long visit keeps no growing list")
    void onlyTheNearerScrollPositionsAreKept() throws Exception {
        JsonNode result = run(LIST, """
                document.documentElement.dataset.viewMode = "mobile";
                const { KEPT_POSITIONS } = await import(new URL("js/admin/navigation.js", window.location.href));
                const visit = async (q) => {
                  const asked = window.t.asked.length;
                  window.t.search(q);
                  await window.t.until(() => window.t.asked.length > asked);
                  window.t.asked[asked].answer({ q, rows: [q] });
                  await window.t.settled();
                };
                const back = async (steps) => {
                  const asked = window.t.asked.length;
                  window.history.go(-steps);
                  await window.t.until(() => window.t.asked.length > asked);
                  const q = new URLSearchParams(window.location.search).get("q") || "";
                  window.t.asked[asked].answer({ q, rows: [q || "alpha"] });
                  await window.t.settled();
                  return window.scrollY;
                };
                window.scrollTo(0, 40);
                await visit("first");
                window.scrollTo(0, 30);
                for (let n = 0; n < KEPT_POSITIONS; n++) {
                  await visit("q" + n);
                }
                const kept = await back(KEPT_POSITIONS);
                const dropped = await back(1);
                return { kept, dropped };
                """);

        assertThat(result.get("kept").asInt()).as("the entry as far back as positions are kept").isEqualTo(30);
        assertThat(result.get("dropped").asInt()).as("the entry before it").isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1692")
    @Test
    @DisplayName("a saved dialog replaces the rows it changed and its own form: the form beside it keeps what is typed and takes the "
            + "new token, the window stays where it was, the focus goes back to the button that opened the dialog, and it is told")
    void aSavedChangeReplacesOnlyWhatChanges() throws Exception {
        JsonNode result = run(LIST, """
                const at = (id) => document.getElementById(id);
                const facts = at("facts");
                const add = at("add");
                at("more").open = true;
                at("note").value = "typed";
                const oldToken = document.querySelector("#note-form [name=_csrf]").value;
                window.scrollTo(0, 60);
                add.click();
                at("name").value = "gamma";
                at("add-form").requestSubmit();
                const sent = window.t.asked[0].body.name;
                window.t.asked[0].answer({ rows: ["alpha", "beta", "gamma"], message: "Saved." });
                await window.t.settled();
                const token = document.querySelector("#note-form [name=_csrf]").value;
                const saved = { rows: window.t.rows(), kept: at("facts") === facts && at("add") === add, note: at("note").value,
                  scroll: window.scrollY, focus: document.activeElement.id, dialog: at("modal-add").open,
                  token: token !== oldToken && token === document.querySelector('meta[name="_csrf"]').content,
                  toasts: [...document.querySelectorAll(".toast")].map((toast) => toast.textContent) };
                add.click();
                const again = { open: at("modal-add").open, name: at("name").value,
                  locked: document.querySelector("#add-form button").disabled };
                return { sent, saved, again };
                """);

        assertThat(result.get("sent").asString()).isEqualTo("gamma");
        JsonNode saved = result.get("saved");
        assertThat(texts(saved.get("rows"))).containsExactly("alpha", "beta", "gamma");
        assertThat(saved.get("kept").asBoolean()).isTrue();
        assertThat(saved.get("note").asString()).isEqualTo("typed");
        assertThat(saved.get("scroll").asInt()).isEqualTo(60);
        assertThat(saved.get("focus").asString()).isEqualTo("add");
        assertThat(saved.get("dialog").asBoolean()).isFalse();
        assertThat(saved.get("token").asBoolean()).as("the form that stayed has the token of the answer").isTrue();
        assertThat(texts(saved.get("toasts"))).containsExactly("Saved.");
        assertThat(result.at("/again/open").asBoolean()).isTrue();
        assertThat(result.at("/again/name").asString()).as("the sent form is a new one").isEmpty();
        assertThat(result.at("/again/locked").asBoolean()).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1693")
    @Test
    @DisplayName("an answer that comes after that of a later request changes nothing")
    void aLateAnswerChangesNothing() throws Exception {
        JsonNode result = run(LIST, """
                window.t.answersLate = true;
                window.t.search("al");
                window.t.search("be");
                const ended = window.t.asked.map((call) => call.ended);
                window.t.asked[1].answer({ q: "be", rows: ["beta"] });
                await window.t.settled();
                window.t.asked[0].answer({ q: "al", rows: ["alpha"] });
                await window.t.pause(50);
                return { ended, rows: window.t.rows(), address: window.location.search,
                  alerts: document.querySelectorAll('[role="alert"]').length };
                """);

        assertThat(texts(result.get("ended"))).containsExactly("true", "false");
        assertThat(texts(result.get("rows"))).containsExactly("beta");
        assertThat(result.get("address").asString()).isEqualTo("?q=be");
        assertThat(result.get("alerts").asInt()).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1694")
    @Test
    @DisplayName("the loading bar shows while a page or a part of one is awaited, above an open dialog, without moving or blocking "
            + "anything, and is said to a screen reader; it goes after an answer, a failure and a request that was replaced, and "
            + "stays until the last of several requests has ended")
    void theLoadingBarShowsWhileThePageWaits() throws Exception {
        JsonNode result = run(LIST + """
                <script type="module">
                  import { whileWaiting } from "./js/admin/progress.js";
                  window.t.whileWaiting = whileWaiting;
                </script>
                """, """
                const bar = document.getElementById("nav-progress");
                const said = () => document.getElementById("navigation-status").textContent;
                const drawn = () => bar.getBoundingClientRect().height > 0;
                const place = () => document.querySelector("h1").getBoundingClientRect().top;
                const state = () => ({ shown: drawn(), said: said() });
                const results = { idle: state() };
                const top = place();
                window.t.search("be");
                await window.t.until(drawn);
                const line = bar.getBoundingClientRect();
                results.waiting = { ...state(), moved: place() - top, atTop: line.top === 0 && line.width === document.documentElement.clientWidth,
                  blocks: document.elementFromPoint(line.width / 2, 1) === bar || bar.contains(document.elementFromPoint(line.width / 2, 1)),
                  still: getComputedStyle(bar.firstElementChild).animationName,
                  full: bar.firstElementChild.getBoundingClientRect().width === document.documentElement.clientWidth };
                window.t.asked[0].answer({ q: "be", rows: ["beta"] });
                await window.t.settled();
                results.answered = state();

                window.t.search("x");
                await window.t.until(drawn);
                window.t.search("xy");
                await window.t.pause(20);
                results.replaced = state();
                console.error = () => {};
                window.t.asked[2].fail();
                await window.t.settled();
                results.failed = state();

                // two parts at once, over an open dialog
                document.getElementById("add").click();
                const ends = [];
                const wait = () => window.t.whileWaiting(() => new Promise((done, fail) => ends.push({ done, fail })));
                const first = wait();
                const second = wait().catch(() => {});
                await window.t.until(drawn);
                results.overDialog = bar.matches(":popover-open") && document.getElementById("modal-add").open;
                ends[0].done();
                await first;
                results.oneLeft = state();
                ends[1].fail(new Error("refused"));
                await second;
                results.noneLeft = state();
                return results;
                """);

        assertBar(result.get("idle"), false);
        assertBar(result.get("waiting"), true);
        assertThat(result.at("/waiting/moved").asDouble()).as("the bar moves nothing").isZero();
        assertThat(result.at("/waiting/atTop").asBoolean()).isTrue();
        assertThat(result.at("/waiting/blocks").asBoolean()).as("a click goes through the bar").isFalse();
        assertThat(result.at("/waiting/still").asString()).as("the browser of the tests asks for reduced motion").isEqualTo("none");
        assertThat(result.at("/waiting/full").asBoolean()).isTrue();
        assertBar(result.get("answered"), false);
        assertBar(result.get("replaced"), true);
        assertBar(result.get("failed"), false);
        assertThat(result.get("overDialog").asBoolean()).isTrue();
        assertBar(result.get("oneLeft"), true);
        assertBar(result.get("noneLeft"), false);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1695")
    @Test
    @DisplayName("a session that ended is told where the data was asked for, on the page and in the attachment dialog; what was "
            + "shown and the address stay")
    void theEndOfTheSessionIsToldInPlace() throws Exception {
        JsonNode result = run(LIST + """
                <a id="file" href="#" data-attachment-url="attachments/1" data-attachment-details>Details</a>
                <dialog id="modal-history-attachment" class="modal-dialog" data-loading="Loading" data-error="Could not load it."
                        data-detail-title="File" data-download-title="Download"><h2>File</h2><div data-attachment-body></div>
                  <button type="button" data-modal-close>Close</button></dialog>
                """, """
                console.error = () => {};
                window.t.search("be");
                window.t.asked[0].refuse(401);
                await window.t.settled();
                const page = { told: document.querySelector("[data-spa-nav-error] span").textContent, rows: window.t.rows(),
                  address: window.location.search };
                document.getElementById("file").click();
                window.t.asked[1].refuse(401);
                const alert = () => document.querySelector('#modal-history-attachment [role="alert"]');
                await window.t.until(alert);
                return { page, dialog: alert().textContent };
                """);

        assertThat(result.at("/page/told").asString()).isEqualTo("Your session is over.");
        assertThat(texts(result.at("/page/rows"))).containsExactly("alpha", "beta");
        assertThat(result.at("/page/address").asString()).isEmpty();
        assertThat(result.get("dialog").asString()).isEqualTo("Your session is over.");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1698")
    @Test
    @DisplayName("a write that the server fails, refuses as outdated or answers with the sign-in page is told on its form: the "
            + "page, the dialog and what is typed stay, the loading bar goes and the form can be sent again")
    void aFailedWriteKeepsItsForm() throws Exception {
        JsonNode result = run(LIST, """
                console.error = () => {};
                const at = (id) => document.getElementById(id);
                const [form, address] = [at("add-form"), window.location.href];
                at("add").click();
                at("name").value = "gamma";
                const told = [];
                for (const answer of [(call) => call.errorPage(500, "The server failed."),
                  (call) => call.errorPage(409, "The content changed."), (call) => call.toSignIn()]) {
                  form.requestSubmit();
                  await window.t.until(() => !at("nav-progress").hidden);
                  answer(window.t.asked.at(-1));
                  await window.t.settled();
                  told.push({ alerts: [...form.querySelectorAll('[role="alert"]')].map((alert) => alert.textContent),
                    kept: at("add-form") === form && at("modal-add").open && at("name").value === "gamma",
                    rows: window.t.rows(), same: window.location.href === address,
                    locked: form.querySelector("button").disabled, waiting: !at("nav-progress").hidden });
                }
                return { told };
                """);

        JsonNode told = result.get("told");
        assertThat(told.values()).extracting(answer -> texts(answer.get("alerts")))
                .containsExactly(List.of("The server failed. Not saved."), List.of("The content changed."),
                        List.of("Your session is over."));
        for (JsonNode answer : told.values()) {
            assertThat(answer.get("kept").asBoolean()).as("the form, its dialog and what is typed").isTrue();
            assertThat(texts(answer.get("rows"))).containsExactly("alpha", "beta");
            assertThat(answer.get("same").asBoolean()).isTrue();
            assertThat(answer.get("locked").asBoolean()).isFalse();
            assertThat(answer.get("waiting").asBoolean()).isFalse();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1707")
    @Test
    @DisplayName("a part asked for after the session ended, which is answered with the sign-in page, is not shown: the end of the "
            + "session is told, and the parts, the address and what is typed stay")
    void theSignInPageIsNotShownAsAPart() throws Exception {
        JsonNode result = run(LIST, """
                const at = (id) => document.getElementById(id);
                const [main, rows, note] = [at("main"), at("rows"), at("note")];
                at("more").open = true;
                note.value = "typed";
                window.t.search("be");
                window.t.asked[0].toSignIn();
                await window.t.settled();
                return { told: document.querySelector('[data-spa-nav-error][role="alert"] span').textContent,
                  kept: at("main") === main && at("rows") === rows && at("note") === note,
                  heading: document.querySelector("h1").textContent, rows: window.t.rows(), note: note.value, open: at("more").open,
                  field: document.querySelector("[data-filter-primary] input").value, address: window.location.search,
                  waiting: !at("nav-progress").hidden };
                """);

        assertThat(result.get("told").asString()).isEqualTo("Your session is over.");
        assertThat(result.get("kept").asBoolean()).as("the page and its parts are the same elements").isTrue();
        assertThat(result.get("heading").asString()).isEqualTo("List");
        assertThat(texts(result.get("rows"))).containsExactly("alpha", "beta");
        assertThat(result.get("note").asString()).isEqualTo("typed");
        assertThat(result.get("open").asBoolean()).isTrue();
        assertThat(result.get("field").asString()).isEqualTo("be");
        assertThat(result.get("address").asString()).isEmpty();
        assertThat(result.get("waiting").asBoolean()).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1708")
    @Test
    @DisplayName("a write refused because it needs a re-authentication is told in its dialog, which stays open with what was sent; "
            + "the parts beside it and what is typed in them stay, and the form can be sent again")
    void aWriteThatNeedsAReauthenticationIsToldInItsDialog() throws Exception {
        JsonNode result = run(LIST, """
                const at = (id) => document.getElementById(id);
                const [facts, note, address] = [at("facts"), at("note"), window.location.href];
                at("more").open = true;
                note.value = "typed";
                at("add").click();
                at("name").value = "gamma";
                at("add-form").requestSubmit();
                window.t.asked[0].showAgain({ refused: "Authenticate again.", name: window.t.asked[0].body.name });
                await window.t.settled();
                return { told: [...document.querySelectorAll('#modal-add [role="alert"]')].map((alert) => alert.textContent),
                  open: at("modal-add").matches(":modal"), name: at("name").value,
                  locked: document.querySelector("#add-form button").disabled,
                  kept: at("facts") === facts && at("note") === note, note: note.value, more: at("more").open,
                  rows: window.t.rows(), same: window.location.href === address, asked: window.t.asked.length,
                  waiting: !at("nav-progress").hidden };
                """);

        assertThat(texts(result.get("told"))).containsExactly("Authenticate again.");
        assertThat(result.get("open").asBoolean()).isTrue();
        assertThat(result.get("name").asString()).isEqualTo("gamma");
        assertThat(result.get("locked").asBoolean()).isFalse();
        assertThat(result.get("kept").asBoolean()).as("the parts beside the dialog are the same elements").isTrue();
        assertThat(result.get("note").asString()).isEqualTo("typed");
        assertThat(result.get("more").asBoolean()).isTrue();
        assertThat(texts(result.get("rows"))).containsExactly("alpha", "beta");
        assertThat(result.get("same").asBoolean()).isTrue();
        assertThat(result.get("asked").asInt()).isEqualTo(1);
        assertThat(result.get("waiting").asBoolean()).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1696")
    @Test
    @DisplayName("a search box that stays filters the grid that came anew, a grid that stays is the same grid, and what a kept part "
            + "does on a click happens once")
    void aKeptPartGoesOnWithTheNewOnes() throws Exception {
        String lists = """
                <script>
                  const plain = window.t.html;
                  const list = (id, names) => `<div class="table-wrap" data-table-wrap="${id}"><table><thead><tr><th>Name</th></tr></thead>
                    <tbody id="${id}">${names.map((name) => `<tr data-search-item data-search-text="${name}"><td>${name}</td></tr>`).join("")}
                    </tbody></table></div>`;
                  window.t.html = (shown = {}) => plain(shown).replace("<main id=\\"main\\">", `<main id="main">
                    <div class="list-toolbar"><input id="find" type="search" data-table-search="people">
                      <button type="button" id="copy" data-copy="text">Copy</button><span data-search-count="people"></span></div>
                    ${list("people", shown.people ?? ["ann", "bob"])}${list("places", ["here"])}`);
                </script>
                """;
        JsonNode result = run(lists + LIST, """
                const copied = [];
                Object.defineProperty(navigator, "clipboard", { value: { writeText: async (text) => { copied.push(text); } } });
                await window.t.gridsReady();
                const find = document.getElementById("find");
                const grid = (id) => document.querySelector(`[data-vg-target="${id}"]`);
                const [people, places] = [grid("people"), grid("places")];
                find.value = "ann";
                find.dispatchEvent(new Event("input", { bubbles: true }));
                window.t.search("x");
                window.t.asked[0].answer({ q: "x", people: ["ann", "anna", "cid"] });
                await window.t.settled();
                await window.t.gridsReady();
                const names = () => [...grid("people").querySelectorAll(".tabulator-row")].map((row) => row.textContent.trim());
                await window.t.until(() => names().length > 0);
                document.getElementById("copy").click();
                return { sameSearch: document.getElementById("find") === find && find.value === "ann", names: names(),
                  count: document.querySelector("[data-search-count]").textContent, newPeople: grid("people") !== people,
                  samePlaces: grid("places") === places && places.textContent.includes("here"), copied };
                """);

        assertThat(result.get("sameSearch").asBoolean()).isTrue();
        assertThat(result.get("newPeople").asBoolean()).isTrue();
        assertThat(texts(result.get("names"))).containsExactly("ann", "anna");
        assertThat(result.get("count").asString()).isEqualTo("Showing 2 of 3");
        assertThat(result.get("samePlaces").asBoolean()).isTrue();
        assertThat(texts(result.get("copied"))).containsExactly("text");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1711")
    @Test
    @DisplayName("the page of another record at the same address is another page: none of its tabs, its scroll position or its "
            + "focus is kept from the record before, while the same record keeps its tab")
    void anotherRecordIsAnotherPage() throws Exception {
        String tabs = """
                <script>
                  const plain = window.t.html;
                  window.t.html = (shown = {}) => plain(shown).replace('<div class="record-detail" data-parts>',
                    `<div data-tabs="Parts"><section id="first" data-tab-label="First"><p>One</p></section>
                     <section id="second" data-tab-label="Second"><p>Two</p></section></div>
                     <a id="other" href="page.html?id=${shown.other ?? "B"}">Other</a>
                     <a id="same" href="page.html?id=C&amp;page=2">More of C</a><div class="record-detail" data-parts>`);
                </script>
                """;
        JsonNode result = run(tabs + LIST, """
                const at = (id) => document.getElementById(id);
                at("other").click();
                window.t.asked[0].answer({ other: "C" });
                await window.t.settled();
                at("second-tab").click();
                window.scrollTo(0, 480);
                at("other").focus();
                at("other").click();
                window.t.asked[1].answer({ other: "C" });
                await window.t.settled();
                const other = { address: window.location.search, second: !at("second").hidden, scroll: window.scrollY,
                  focused: document.activeElement === document.querySelector("h1") };
                at("second-tab").click();
                at("same").click();
                window.t.asked[2].answer({ other: "B" });
                await window.t.settled();
                return { other, same: { second: !at("second").hidden } };
                """);

        assertThat(result.at("/other/address").asString()).isEqualTo("?id=C");
        assertThat(result.at("/other/second").asBoolean()).as("the tab chosen on the record before").isFalse();
        assertThat(result.at("/other/scroll").asInt()).as("the page is shown from its start").isZero();
        assertThat(result.at("/other/focused").asBoolean()).as("the heading of the new record has the focus").isTrue();
        assertThat(result.at("/same/second").asBoolean()).as("the same record keeps the chosen tab").isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1712")
    @Test
    @DisplayName("a write that fails takes the focus to what its form says about it and shows it, also when the form is far down "
            + "the page")
    void aFailedWriteTakesTheFocusToItsAlert() throws Exception {
        JsonNode result = run(LIST, """
                const at = (id) => document.getElementById(id);
                at("more").open = true;
                at("note").value = "typed";
                window.scrollTo(0, 1500);
                at("note-form").requestSubmit();
                window.t.asked[0].refuse(500);
                await window.t.settled();
                const alert = document.querySelector("#note-form [data-spa-write-error]");
                const box = alert.getBoundingClientRect();
                return { focused: document.activeElement === alert, top: box.top, bottom: box.bottom, height: window.innerHeight,
                  said: alert.textContent };
                """);

        assertThat(result.get("focused").asBoolean()).isTrue();
        assertThat(result.get("said").asString()).isEqualTo("Not saved.");
        assertThat(result.get("top").asDouble()).as("the alert is in the window").isGreaterThanOrEqualTo(0);
        assertThat(result.get("bottom").asDouble()).isLessThanOrEqualTo(result.get("height").asDouble());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1713")
    @Test
    @DisplayName("closing the dialog of an attachment while its view is awaited ends the request: the loading bar goes, the link "
            + "is no longer busy and opens the dialog again")
    void closingTheAttachmentDialogEndsItsRequest() throws Exception {
        JsonNode result = run(LIST + """
                <a id="file" href="#" data-attachment-url="attachments/1" data-attachment-details>Details</a>
                <dialog id="modal-history-attachment" class="modal-dialog" data-loading="Loading" data-error="Could not load it."
                        data-detail-title="File" data-download-title="Download"><h2>File</h2><div data-attachment-body></div>
                  <button type="button" id="close" data-modal-close>Close</button></dialog>
                """, """
                const at = (id) => document.getElementById(id);
                at("file").click();
                await window.t.until(() => !at("nav-progress").hidden);
                const busy = at("file").getAttribute("aria-busy");
                at("close").click();
                await window.t.until(() => window.t.asked[0].ended);
                await window.t.until(() => at("nav-progress").hidden);
                const after = { busy: at("file").hasAttribute("aria-busy"), open: at("modal-history-attachment").open };
                at("file").click();
                return { busy, after, again: window.t.asked.length, open: at("modal-history-attachment").open };
                """);

        assertThat(result.get("busy").asString()).isEqualTo("true");
        assertThat(result.at("/after/busy").asBoolean()).isFalse();
        assertThat(result.at("/after/open").asBoolean()).isFalse();
        assertThat(result.get("again").asInt()).as("the link asks again").isEqualTo(2);
        assertThat(result.get("open").asBoolean()).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1717")
    @Test
    @DisplayName("a browser without the methods that are newer than the oldest supported one shows a filtered list and "
            + "asks for an attachment, and closing its dialog ends the request")
    void theListAndTheAttachmentWorkWithoutNewerMethods() throws Exception {
        JsonNode result = run(LIST + """
                <a id="file" href="attachments/1/view" data-attachment-url="attachments/1" data-attachment-details>Details</a>
                <dialog id="modal-history-attachment" class="modal-dialog" data-loading="Loading" data-error="Could not load it."
                        data-detail-title="File" data-download-title="Download"><h2>File</h2><div data-attachment-body></div>
                  <button type="button" id="close" data-modal-close>Close</button></dialog>
                """, """
                delete AbortSignal.any;
                delete URL.canParse;
                delete Map.groupBy;
                delete Element.prototype.checkVisibility;
                const at = (id) => document.getElementById(id);
                window.t.search("beta");
                await window.t.until(() => window.t.asked.length === 1);
                window.t.asked[0].answer({ q: "beta", rows: ["beta"] });
                await window.t.settled();
                const rows = window.t.rows();
                at("file").click();
                await window.t.until(() => window.t.asked.length === 2);
                at("close").click();
                await window.t.until(() => window.t.asked[1].ended);
                return { rows, errors: window.t.errors };
                """);

        assertThat(texts(result.get("rows"))).containsExactly("beta");
        assertThat(texts(result.get("errors"))).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1718")
    @Test
    @DisplayName("after many steps back and on to another page, the page before the current one is still shown where it was left")
    void aScrollPositionSurvivesManyStepsBack() throws Exception {
        JsonNode result = run(LIST, """
                document.documentElement.dataset.viewMode = "mobile";
                const { KEPT_POSITIONS } = await import(new URL("js/admin/navigation.js", window.location.href));
                const visit = async (q) => {
                  const asked = window.t.asked.length;
                  window.t.search(q);
                  await window.t.until(() => window.t.asked.length > asked);
                  window.t.asked[asked].answer({ q, rows: [q] });
                  await window.t.settled();
                };
                const back = async (steps) => {
                  const asked = window.t.asked.length;
                  window.history.go(-steps);
                  await window.t.until(() => window.t.asked.length > asked);
                  const q = new URLSearchParams(window.location.search).get("q") || "";
                  window.t.asked[asked].answer({ q, rows: [q || "alpha"] });
                  await window.t.settled();
                  return window.scrollY;
                };
                await visit("first");
                window.scrollTo(0, 30);
                for (let n = 0; n < KEPT_POSITIONS; n++) {
                  await visit("branch" + n);
                  await back(1);
                  window.scrollTo(0, 30);
                }
                await visit("second");
                await visit("third");
                return { top: await back(2) };
                """);

        assertThat(result.get("top").asInt()).as("two entries behind the current one").isEqualTo(30);
    }

    private static void assertBar(JsonNode state, boolean shown) {
        assertThat(state.get("shown").asBoolean()).isEqualTo(shown);
        assertThat(state.get("said").asString()).isEqualTo(shown ? "Loading" : "");
    }

    /** Opens a page with {@code body} and answers what {@code scenario} returns, in a browser that keeps the time of the clock. */
    private JsonNode run(String body, String scenario) throws Exception {
        return Scenario.run(browser, write(body).toUri().toString(), scenario);
    }

    private Path write(String body) throws IOException {
        StringBuilder styles = new StringBuilder();
        for (String style : StaticAssets.STYLES) {
            styles.append("<link rel=\"stylesheet\" href=\"css/").append(style).append("\">");
        }
        return Files.writeString(work.resolve("page.html"), """
                <!DOCTYPE html>
                <html lang="en"><head><meta charset="utf-8"><title>Test</title><script src="before.js"></script>%s</head><body>
                <div id="ui-toast" popover="manual"></div>
                %s
                <script src="js/vendor/tabulator.min.js" defer></script>
                <script type="module" src="js/admin/main.js"></script>
                </body></html>
                """.formatted(styles, body), StandardCharsets.UTF_8);
    }
}
