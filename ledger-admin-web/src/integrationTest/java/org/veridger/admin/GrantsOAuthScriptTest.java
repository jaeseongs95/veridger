// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.servlet.FlashMap;
import org.springframework.web.util.UriComponentsBuilder;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Browser.Form;
import org.veridger.admin.support.DevToolsBrowser;
import org.veridger.admin.support.FullAdminTest;
import org.veridger.admin.support.ScenarioResults;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.StaticAssets;
import org.veridger.admin.support.TestBrowser;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.application.admin.SessionAliasService;
import org.veridger.application.admin.Shown;
import org.veridger.application.oauth.OAuthAdminService;
import org.veridger.application.oauth.OAuthAdminService.DcrOutcome;
import org.veridger.application.oauth.OAuthAdminService.DcrRequest;
import org.veridger.application.oauth.OAuthAdminService.ManualClientCommand;
import org.veridger.domain.model.SessionGrant;
import org.veridger.domain.rule.OAuthClientAuthMethod;
import org.veridger.testing.TestOwners;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * GRX-10 to GRX-13: the session grants page and the OAuth console as a browser lays them out and runs their scripts, at a
 * desktop width (1280 by 800) and at a phone width (390 by 844). The page is rendered by the application (MockMvc, an owner
 * session), saved with the scripts and styles of the application, and shown in a frame of that size inside a page that a
 * headless Chrome or Edge opens from the disk ({@link DevToolsBrowser}); a headless window is never narrower than 500 pixels,
 * the frame is. A scenario of the test runs in the frame after the scripts of the page and sends its results to the outer page,
 * which the browser prints ({@code --dump-dom}). Nothing is sent to a server: {@code fetch} answers only the pages the test
 * gave it, and a form the scripts let through is stopped and recorded.
 */
@VeridgerKind("INT")
@FullAdminTest
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@RequiredArgsConstructor
class GrantsOAuthScriptTest {

    private static final List<String> SCRIPTS = List.of(StaticAssets.THEME, StaticAssets.MODULES);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final AtomicInteger SEQUENCE = new AtomicInteger();

    /** Runs in the frame before every script of the page: records what would be sent, and gives the scenario its helpers. */
    private static final String BEFORE = """
            "use strict";
            window.awm = { posts: [], errors: [], pushed: [], focusLog: [] };
            document.addEventListener("focusin", (event) => {
              window.awm.focusLog.push((event.target.id || event.target.tagName) + " " + event.target.className + " "
                + (event.target.textContent || "").trim().slice(0, 30));
            }, true);
            window.addEventListener("error", (event) => { window.awm.errors.push(String(event.message)); });
            window.fetch = (url, options) => {
              const target = new URL(String(url), window.location.href);
              // a page opened from the disk of a Windows PC resolves "/grants" to "/D:/grants": the path is without the drive
              const key = target.pathname.replace(/^[/][A-Za-z]:/, "") + target.search;
              const body = options && options.body ? [...new URLSearchParams(options.body).entries()] : [];
              window.awm.posts.push({ via: "fetch", method: (options && options.method) || "GET", path: key,
                fields: body.map(([name, value]) => name + "=" + value) });
              const page = window.awm.pages[key];
              return page === undefined ? new Promise(() => {})
                : Promise.resolve(new Response(page, { status: 200, headers: { "Content-Type": "text/html" } }));
            };
            window.history.pushState = (state, title, url) => { window.awm.pushed.push(String(url)); };
            window.addEventListener("submit", (event) => {
              if (event.defaultPrevented) { return; }
              event.preventDefault();
              const form = event.target;
              window.awm.posts.push({ via: "form", method: form.method, path: new URL(form.action).pathname,
                fields: [...new FormData(form, event.submitter)].map(([k, v]) => k + "=" + v) });
            });
            window.awm.q = (selector) => document.querySelector(selector);
            window.awm.focused = () => {
              const element = document.activeElement;
              return element ? (element.id || element.textContent.trim() || element.tagName) : null;
            };
            // drawn: laid out, not hidden, and not in the folded part of a details element (whose content the browser skips)
            window.awm.shown = (element) => Boolean(element) && element.getClientRects().length > 0
              && element.checkVisibility({ visibilityProperty: true });
            // what Tab reaches in the content, in its order: the controls that take the focus and are drawn
            window.awm.tabStops = () => [...document.querySelectorAll(
              "#main a[href], #main button, #main input, #main select, #main textarea, #main summary, #main [tabindex]")]
              .filter((element) => element.tabIndex >= 0 && !element.disabled && !element.closest("dialog")
                && window.awm.shown(element));
            // a short name of an element for the messages of a failed assertion
            window.awm.describe = (element) => element.tagName.toLowerCase() + (element.id ? "#" + element.id : "")
              + (typeof element.className === "string" && element.className.trim()
                ? "." + element.className.trim().split(/\\s+/).join(".") : "");
            window.awm.layout = () => {
              const rows = [...document.querySelectorAll("tr[data-session-id], .oauth-table tbody tr")];
              // the elements that reach past the right edge of the page, not counting what a region scrolls on its own
              const scrolled = (element) => {
                for (let parent = element.parentElement; parent && parent !== document.body; parent = parent.parentElement) {
                  if (["auto", "scroll", "hidden"].includes(getComputedStyle(parent).overflowX)) { return true; }
                }
                return false;
              };
              const wide = [...document.querySelectorAll("body *")].filter((element) => !element.closest("dialog")
                && window.awm.shown(element) && !scrolled(element)
                && element.getBoundingClientRect().right > document.documentElement.clientWidth + 0.5).map(window.awm.describe)
                .concat([...document.querySelectorAll("body, body *")].filter((element) => !element.closest("dialog")
                  && getComputedStyle(element).overflowX === "visible" && element.clientWidth > 0
                  && element.scrollWidth > element.clientWidth + 1)
                  .map((element) => "spills " + window.awm.describe(element) + " " + element.scrollWidth + ">"
                    + element.clientWidth));
              return { width: window.innerWidth, overflow: document.documentElement.scrollWidth - document.documentElement.clientWidth,
                wide: wide.slice(0, 8),
                rowsOnFirstScreen: rows.filter((row) => window.awm.shown(row)
                  && row.getBoundingClientRect().bottom <= window.innerHeight).length,
                rowTops: rows.filter(window.awm.shown).slice(0, 2).map((row) => Math.round(row.getBoundingClientRect().top)) };
            };
            // Wait for queued tasks (such as the answer of a fetch) to run; when a predicate is supplied, poll briefly.
            // Never for the close event of a dialog: Chromium fires it with a rendering frame, and a headless browser on
            // virtual time draws frames at the pace of the wall clock, not of the timers, so no number of polls bounds it.
            window.awm.settle = async (predicate) => {
              if (typeof predicate === "function") {
                for (let tries = 0; tries < 50; tries++) {
                  if (predicate()) { return; }
                  await new Promise((resolve) => { window.setTimeout(resolve, 10); });
                }
                return;
              }
              await new Promise((resolve) => { window.setTimeout(resolve, 0); });
            };
            window.awm.type = (input, text) => {
              input.value = text;
              input.dispatchEvent(new Event("input", { bubbles: true }));
            };
            window.awm.done = (results) => {
              window.parent.postMessage(JSON.stringify(Object.assign({ pageErrors: window.awm.errors,
                posts: window.awm.posts, pushed: window.awm.pushed, focusLog: window.awm.focusLog }, results)), "*");
            };
            """;

    /** The outer page: a frame of the size of the screen and the results the frame sends. */
    private static final String OUTER = """
            <!DOCTYPE html><html><head><meta charset="utf-8"><script src="outer.js"></script></head><body style="margin:0">
            <iframe id="screen" src="page.html" style="border:0;width:%dpx;height:%dpx"></iframe>
            </body></html>
            """;
    private static final String OUTER_SCRIPT = """
            "use strict";
            window.addEventListener("message", (event) => {
              const out = document.createElement("pre");
              out.id = "awm-results";
              out.textContent = event.data;
              document.body.appendChild(out);
            });
            """;

    private final MockMvc mvc;
    private final Seeds seeds;
    private final GrantService grants;
    private final SessionAliasService aliases;
    private final OAuthAdminService oauthAdmin;

    /** Its folder holds the scripts and styles of the console and the page of the test that runs, which each test writes anew. */
    @RegisterExtension
    private final TestBrowser browser = TestBrowser.ofFiles(SCRIPTS);

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7699")
    @Test
    @DisplayName("GRX-10: at 1280 by 800 the list and the detail of the selected session sit side by side without a horizontal scroll, ten rows are on the first screen and Tab reaches the second session within twelve stops; the focus is on the title of the detail; the dangerous actions are in the folded danger zone")
    void grx10_desktopLayoutAndKeyboard() throws Exception {
        Fixture fixture = sessions(12);
        Browser owner = Browser.signedIn(mvc);
        String page = render(owner, "/grants?host=" + fixture.host() + "&session=" + fixture.named());

        JsonNode result = run(page, 1280, 800, Map.of(), """
                const awm = window.awm;
                const list = awm.q(".grants-list").getBoundingClientRect();
                const detail = awm.q(".grants-detail").getBoundingClientRect();
                const stops = awm.tabStops();
                const links = stops.filter((element) => element.matches("[data-session-link]"));
                const zone = awm.q("[data-danger-zone]");
                const tops = {};
                for (const selector of [".topbar", "h1", ".page-header", ".list-summary", ".grants-filters",
                  "#sessions-directory-title", ".session-table thead"]) {
                  const found = awm.q(selector);
                  tops[selector] = found ? Math.round(found.getBoundingClientRect().top) + "+"
                    + Math.round(found.getBoundingClientRect().height) : null;
                }
                const cut = [...document.querySelectorAll(".session-label")].filter((label) => label.scrollWidth > label.clientWidth)
                  .map((label) => label.textContent + " " + label.scrollWidth + ">" + label.clientWidth);
                awm.done({ tops, cut, layout: awm.layout(), sideBySide: list.width > 0 && detail.width > 0 && list.right <= detail.left,
                  focused: awm.focused(), tabsToSecondSession: stops.indexOf(links[1]) + 1,
                  stops: stops.slice(0, stops.indexOf(links[1]) + 1).map(awm.describe),
                  current: awm.q("tr[aria-current='true']").dataset.sessionId,
                  zoneOpen: zone.open, deleteShown: awm.shown(awm.q("[data-modal-open='modal-delete-session']")),
                  revokeAllShown: awm.shown(awm.q("[data-modal-open='modal-confirm-revoke']")),
                  confirmClass: awm.q("#modal-delete-session [data-confirm-submit]").className,
                  revokeClass: awm.q("#revoke-submit").className });
                """);

        assertThat(result.get("layout").get("width").asInt()).isEqualTo(1280);
        assertThat(result.get("layout").get("overflow").asInt()).as("no horizontal scroll: %s", result.get("layout").get("wide"))
                .isLessThanOrEqualTo(0);
        assertThat(result.get("layout").get("rowsOnFirstScreen").asInt()).as("the first rows at %s below %s",
                result.get("layout").get("rowTops"), result.get("tops")).isGreaterThanOrEqualTo(10);
        assertThat(result.get("cut")).as("names of sessions that are cut off").isEmpty();
        assertThat(result.get("sideBySide").asBoolean()).isTrue();
        assertThat(result.get("focused").asString()).isEqualTo("session-detail-title");
        assertThat(result.get("tabsToSecondSession").asInt()).as("%s", result.get("stops")).isBetween(1, 12);
        assertThat(result.get("current").asString()).isEqualTo(fixture.named());
        assertThat(result.get("zoneOpen").asBoolean()).isFalse();
        assertThat(result.get("deleteShown").asBoolean()).as("folded away").isFalse();
        assertThat(result.get("revokeAllShown").asBoolean()).as("folded away").isFalse();
        assertThat(result.get("confirmClass").asString()).contains("danger");
        assertThat(result.get("revokeClass").asString()).contains("danger");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7700")
    @Test
    @DisplayName("GRX-11: the deletion of a session asks again in a dialog whose focus starts on Cancel; the confirm button stays off until the name of the session is typed, also while a Korean IME composes it (Enter is held back), and the form sends the name and the page to come back to; Cancel gives the focus back to the button; the editor of a project gives its first input the focus, goes to the revocation of the project and back")
    void grx11_dialogsAndTypedConfirmation() throws Exception {
        Fixture fixture = sessions(3);
        Browser owner = Browser.signedIn(mvc);
        String page = render(owner, "/grants?host=" + fixture.host() + "&session=" + fixture.named());

        JsonNode result = run(page, 1280, 800, Map.of(), """
                const awm = window.awm;
                const r = {};
                awm.q("[data-danger-zone]").open = true;
                const trigger = awm.q("[data-modal-open='modal-delete-session']");
                trigger.click();
                const dialog = awm.q("#modal-delete-session");
                const input = awm.q("#delete-session-confirm");
                const submit = awm.q("#modal-delete-session [data-confirm-submit]");
                r.open = dialog.open;
                r.focusOnOpen = awm.focused();
                r.cancelFocused = document.activeElement.hasAttribute("data-initial-focus");
                r.expected = awm.q("#delete-session-expected-name").textContent;
                r.offAtFirst = submit.disabled;
                awm.type(input, "Another name");
                r.offForAnotherName = submit.disabled;
                input.dispatchEvent(new CompositionEvent("compositionstart", { bubbles: true }));
                awm.type(input, r.expected);
                r.offWhileComposing = submit.disabled;
                const enter = new KeyboardEvent("keydown", { key: "Enter", bubbles: true, cancelable: true, isComposing: true });
                input.dispatchEvent(enter);
                r.enterHeldBack = enter.defaultPrevented;
                input.dispatchEvent(new CompositionEvent("compositionend", { bubbles: true, data: r.expected }));
                r.onWhenTyped = !submit.disabled;
                dialog.querySelector("button.secondary[data-modal-close]").click();
                r.closed = !dialog.open;
                // read in the task of the click: the focus must not wait for the close event, which Chromium fires with a
                // rendering frame that a headless browser on virtual time may never draw
                r.focusAfterCancel = document.activeElement === trigger;
                r.focusAfterCancelOn = awm.focused();
                trigger.click();
                awm.type(input, r.expected);
                submit.click();
                // the shell sends the form (recorded, never answered); the page would go on to the list, the dialog stays
                dialog.close();
                await awm.settle();

                // the session has grants in two projects, listed by id: the editor of the project of the fixture is named
                const edit = document.getElementById("edit-scopes-%s");
                edit.click();
                r.editorOpen = awm.q("#modal-edit-scopes").open;
                r.editorFocus = awm.focused();
                awm.q("[data-revoke-project-from-editor]").click();
                r.editorClosed = !awm.q("#modal-edit-scopes").open;
                r.revokeOpen = awm.q("#modal-confirm-revoke").open;
                r.revokeTitle = awm.q("#modal-confirm-revoke-title").textContent;
                r.revokeProject = awm.q("#revoke-project").value;
                r.revokeFocus = document.activeElement.hasAttribute("data-initial-focus");
                awm.q("#modal-confirm-revoke button.secondary[data-modal-close]").click();
                r.focusBackOnEdit = document.activeElement === edit;
                r.focusBackOn = awm.focused();
                // with an unsaved edit the editor asks first, and the revocation does not open on top of it
                edit.click();
                const box = awm.q("#modal-edit-scopes input[type='checkbox']");
                box.checked = !box.checked;
                box.dispatchEvent(new Event("change", { bubbles: true }));
                awm.q("[data-revoke-project-from-editor]").click();
                r.dirtyEditorOpen = awm.q("#modal-edit-scopes").open;
                r.dirtyQuestion = Boolean(awm.q("#modal-edit-scopes [data-dirty-confirm]"));
                r.dirtyRevokeOpen = awm.q("#modal-confirm-revoke").open;
                awm.done(r);
                """.formatted(fixture.project()));

        assertThat(result.get("open").asBoolean()).isTrue();
        assertThat(result.get("cancelFocused").asBoolean()).as("focus on %s", result.get("focusOnOpen")).isTrue();
        assertThat(result.get("expected").asString()).isEqualTo("Named " + fixture.host());
        assertThat(result.get("offAtFirst").asBoolean()).isTrue();
        assertThat(result.get("offForAnotherName").asBoolean()).isTrue();
        assertThat(result.get("offWhileComposing").asBoolean()).isTrue();
        assertThat(result.get("enterHeldBack").asBoolean()).isTrue();
        assertThat(result.get("onWhenTyped").asBoolean()).isTrue();
        assertThat(result.get("closed").asBoolean()).isTrue();
        assertThat(result.get("focusAfterCancel").asBoolean()).as("focus on %s; focus moves %s",
                result.get("focusAfterCancelOn"), result.get("focusLog")).isTrue();
        List<JsonNode> forms = new ArrayList<>();
        result.get("posts").forEach(post -> {
            if ("POST".equalsIgnoreCase(post.get("method").asString())) {
                forms.add(post);
            }
        });
        assertThat(forms).as("%s", result.get("posts")).hasSize(1);
        assertThat(forms.getFirst().get("path").asString()).isEqualTo("/grants/session/delete");
        assertThat(texts(forms.getFirst().get("fields"))).contains("author=" + fixture.named(),
                "confirmName=Named " + fixture.host(),
                "returnTo=/grants?host=" + fixture.host() + "&session=" + fixture.named() + "&limit=50");
        assertThat(result.get("editorOpen").asBoolean()).isTrue();
        assertThat(result.get("editorFocus").asString()).as("the first input of the editor").isNotEmpty()
                .isNotEqualTo("BODY");
        assertThat(result.get("editorClosed").asBoolean()).isTrue();
        assertThat(result.get("revokeOpen").asBoolean()).isTrue();
        assertThat(result.get("revokeTitle").asString()).contains("Named " + fixture.host());
        assertThat(result.get("revokeProject").asString()).isEqualTo(fixture.project());
        assertThat(result.get("revokeFocus").asBoolean()).isTrue();
        assertThat(result.get("dirtyEditorOpen").asBoolean()).as("the editor with an unsaved edit stays").isTrue();
        assertThat(result.get("dirtyQuestion").asBoolean()).as("it asks about the unsaved edit").isTrue();
        assertThat(result.get("dirtyRevokeOpen").asBoolean()).as("no second dialog on top of it").isFalse();
        assertThat(result.get("focusBackOnEdit").asBoolean()).as("focus on %s; focus moves %s",
                result.get("focusBackOn"), result.get("focusLog")).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7701")
    @Test
    @DisplayName("GRX-12: at 390 by 844 the list is one column without a horizontal scroll, five rows are on the first screen and Tab reaches the second session within twelve stops; a selected session shows its detail in place of the list, and the link back to the list brings the same narrowing back with the focus on the row of that session")
    void grx12_phoneListDetailAndBack() throws Exception {
        Fixture fixture = sessions(8);
        Browser owner = Browser.signedIn(mvc);
        String listPath = "/grants?host=" + fixture.host() + "&limit=50";
        String list = render(owner, listPath);
        String detail = render(owner, "/grants?host=" + fixture.host() + "&session=" + fixture.named());

        JsonNode onList = run(list, 390, 844, Map.of(), """
                const awm = window.awm;
                const stops = awm.tabStops();
                const links = stops.filter((element) => element.matches("[data-session-link]"));
                awm.done({ layout: awm.layout(), tabsToSecondSession: stops.indexOf(links[1]) + 1,
                  stops: stops.slice(0, stops.indexOf(links[1]) + 1).map(awm.describe),
                  detailShown: awm.shown(awm.q(".grants-detail")), listShown: awm.shown(awm.q(".grants-list")) });
                """);
        assertThat(onList.get("layout").get("width").asInt()).isEqualTo(390);
        assertThat(onList.get("layout").get("overflow").asInt()).as("%s", onList.get("layout").get("wide"))
                .isLessThanOrEqualTo(0);
        assertThat(onList.get("layout").get("rowsOnFirstScreen").asInt()).isGreaterThanOrEqualTo(5);
        assertThat(onList.get("tabsToSecondSession").asInt()).as("%s", onList.get("stops")).isBetween(1, 12);
        assertThat(onList.get("listShown").asBoolean()).isTrue();
        assertThat(onList.get("detailShown").asBoolean()).isFalse();

        JsonNode back = run(detail, 390, 844, Map.of(listPath, list), """
                const awm = window.awm;
                const r = { layout: awm.layout(), listShown: awm.shown(awm.q(".grants-list")),
                  detailShown: awm.shown(awm.q(".grants-detail")), filtersShown: awm.shown(awm.q(".grants-filters")),
                  focused: awm.focused(), backHref: awm.q("[data-grants-back]").getAttribute("href"),
                  diag: { hasFocus: document.hasFocus(), titleShown: awm.shown(awm.q("#session-detail-title")),
                    marked: [...document.querySelectorAll("#main [data-grants-focus]")].map(awm.describe) } };
                document.getElementById("main").dataset.awmShown = "detail";
                awm.q("[data-grants-back]").click();
                // the list page comes from the stubbed fetch; wait for the shell to put it in place (at most a second)
                for (let tries = 0; tries < 50 && document.getElementById("main").dataset.awmShown; tries++) {
                  await new Promise((resolve) => { window.setTimeout(resolve, 20); });
                }
                await awm.settle(() => Boolean(document.activeElement && document.activeElement.dataset.author));
                r.focusAfterBack = document.activeElement && document.activeElement.dataset.author || awm.focused();
                r.listShownAfterBack = awm.shown(awm.q(".grants-list"));
                r.detailShownAfterBack = awm.shown(awm.q(".grants-detail"));
                r.hostAfterBack = awm.q("#grant-host-filter").value;
                awm.done(r);
                """);
        assertThat(back.get("layout").get("overflow").asInt()).as("%s", back.get("layout").get("wide"))
                .isLessThanOrEqualTo(0);
        assertThat(back.get("listShown").asBoolean()).isFalse();
        assertThat(back.get("detailShown").asBoolean()).isTrue();
        assertThat(back.get("filtersShown").asBoolean()).isFalse();
        assertThat(back.get("focused").asString()).as("focus moves %s %s", back.get("focusLog"), back.get("diag"))
                .isEqualTo("session-detail-title");
        assertThat(back.get("backHref").asString()).isEqualTo(listPath);
        assertThat(texts(back.get("pushed"))).singleElement().asString().endsWith(listPath);
        assertThat(back.get("focusAfterBack").asString()).as("%s", back.get("posts")).isEqualTo(fixture.named());
        assertThat(back.get("listShownAfterBack").asBoolean()).isTrue();
        assertThat(back.get("detailShownAfterBack").asBoolean()).isFalse();
        assertThat(back.get("hostAfterBack").asString()).isEqualTo(fixture.host());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7702")
    @Test
    @DisplayName("GRX-13: the OAuth console at 1280 and at 390: no horizontal scroll; the credentials of a new confidential client take the focus and close only once the secret is stored, then the focus is on the client list; the revocation of a client asks again with the focus on Cancel and stays off until the name of the client is typed")
    void grx13_oauthConsoleSecretAndRevocation() throws Exception {
        String name = "Script client " + SEQUENCE.incrementAndGet();
        Browser owner = Browser.signedIn(mvc);
        FlashMap flash = owner.perform(owner.form("/oauth/clients", Form.of("clientName", name, "redirectUrisText",
                        "https://script.example.test/cb", "authMethod", "client_secret_post"), owner.csrfOf("/oauth")))
                .andExpect(status().is3xxRedirection()).andReturn().getFlashMap();
        String page = mvc.perform(owner.get("/oauth").flashAttrs(flash)).andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();

        for (int width : new int[] {1280, 390}) {
            JsonNode result = run(page, width, width == 390 ? 844 : 800, Map.of(), """
                    const awm = window.awm;
                    const r = { layout: awm.layout(), focusAtLoad: awm.focused() };
                    const close = awm.q("[data-secret-close]");
                    r.closeOffAtFirst = close.disabled;
                    close.click();
                    r.stillShown = Boolean(awm.q("[data-secret-once]"));
                    awm.q("[data-secret-saved]").click();
                    r.closeOnWhenSaved = !close.disabled;
                    close.click();
                    r.panelGone = !awm.q("[data-secret-once]");
                    r.focusAfterClose = awm.focused();
                    const trigger = [...document.querySelectorAll("[data-modal-open='modal-revoke-client']")]
                      .find((button) => button.dataset.clientName === awm.name);
                    trigger.click();
                    const submit = awm.q("#modal-revoke-client [data-confirm-submit]");
                    r.revokeOpen = awm.q("#modal-revoke-client").open;
                    r.revokeCancelFocused = document.activeElement.hasAttribute("data-initial-focus");
                    r.revokeTitle = awm.q("#revoke-client-title").textContent;
                    r.revokeOff = submit.disabled;
                    awm.type(awm.q("#revoke-client-confirm"), awm.name.toUpperCase());
                    r.revokeOffForOtherCase = submit.disabled;
                    awm.type(awm.q("#revoke-client-confirm"), awm.name);
                    r.revokeOn = !submit.disabled;
                    r.registerShown = awm.shown(awm.q("[data-modal-open='modal-register-client']"));
                    awm.done(r);
                    """.replace("awm.name", JSON.writeValueAsString(name)));

            assertThat(result.get("layout").get("width").asInt()).isEqualTo(width);
            assertThat(result.get("layout").get("overflow").asInt()).as("width %d: %s", width,
                    result.get("layout").get("wide")).isLessThanOrEqualTo(0);
            assertThat(result.get("focusAtLoad").asString()).isEqualTo("oauth-created-heading");
            assertThat(result.get("closeOffAtFirst").asBoolean()).isTrue();
            assertThat(result.get("stillShown").asBoolean()).isTrue();
            assertThat(result.get("closeOnWhenSaved").asBoolean()).isTrue();
            assertThat(result.get("panelGone").asBoolean()).isTrue();
            assertThat(result.get("focusAfterClose").asString()).isEqualTo("oauth-clients-heading");
            assertThat(result.get("revokeOpen").asBoolean()).isTrue();
            assertThat(result.get("revokeCancelFocused").asBoolean()).isTrue();
            assertThat(result.get("revokeTitle").asString()).contains(name);
            assertThat(result.get("revokeOff").asBoolean()).isTrue();
            assertThat(result.get("revokeOffForOtherCase").asBoolean()).isTrue();
            assertThat(result.get("revokeOn").asBoolean()).isTrue();
            assertThat(result.get("registerShown").asBoolean()).isTrue();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7703")
    @Test
    @DisplayName("Reopening #modal-edit-client after 400 recovery clears stale error banners, field errors, aria-invalid, and -error aria-describedby tokens; focus returns to trigger once or falls back when disabled")
    void oauthEditModalClearsRecoveryErrorsOnReopenAndRestoresFocusOnce() throws Exception {
        String firstName = "Edit Alpha " + SEQUENCE.incrementAndGet();
        String secondName = "Edit Beta " + SEQUENCE.incrementAndGet();
        String secondUri = "https://beta.example.test/oauth/callback";
        Browser owner = Browser.signedIn(mvc);
        String csrf = owner.csrfOf("/oauth");

        owner.perform(owner.form("/oauth/clients", Form.of("clientName", firstName, "redirectUrisText",
                        "https://alpha.example.test/cb", "authMethod", "none"), csrf))
                .andExpect(status().is3xxRedirection());
        owner.perform(owner.form("/oauth/clients", Form.of("clientName", secondName, "redirectUrisText",
                        secondUri, "authMethod", "none"), csrf))
                .andExpect(status().is3xxRedirection());

        String listHtml = render(owner, "/oauth");
        Matcher idMatcher = Pattern.compile("data-edit-client-id=\"([^\"]+)\"[^>]*data-client-name=\""
                + Pattern.quote(firstName) + "\"").matcher(listHtml);
        assertThat(idMatcher.find()).as("edit button for %s", firstName).isTrue();
        String firstClientId = idMatcher.group(1);

        // Trigger 400 validation recovery on #modal-edit-client
        String recoveryHtml = owner.perform(owner.form("/oauth/clients/edit", Form.of(
                        "clientId", firstClientId,
                        "clientName", firstName,
                        "redirectUrisText", "https://oauth-redirect.googleusercontent.com/*"), csrf))
                .andExpect(status().isBadRequest()).andReturn().getResponse().getContentAsString();
        assertThat(recoveryHtml)
                .contains("id=\"modal-edit-client\"")
                .contains("data-open-on-load=\"true\"")
                .contains("id=\"oauth-edit-redirects-error\"");

        String scenario = """
                const awm = window.awm;
                const dialog = awm.q("#modal-edit-client");
                const redirects = awm.q("#edit-redirect-uris");
                const nameInput = awm.q("#edit-client-name");
                const form = awm.q("#oauth-edit-client-form");
                const spaErr = document.createElement("p");
                spaErr.className = "alert alert-danger";
                spaErr.setAttribute("data-spa-write-error", "");
                spaErr.textContent = "Simulated SPA error";
                form.prepend(spaErr);

                const initial = {
                  open: dialog.open,
                  alerts: dialog.querySelectorAll(".alert-danger:not([data-modal-status])").length,
                  fieldErrors: dialog.querySelectorAll(".field-error").length,
                  spaErrors: dialog.querySelectorAll("[data-spa-write-error]").length,
                  ariaInvalid: dialog.querySelectorAll("[aria-invalid]").length,
                  describedBy: redirects.getAttribute("aria-describedby") || ""
                };

                dialog.querySelector("button.secondary[data-modal-close]").click();

                const betaTrigger = [...document.querySelectorAll("[data-modal-open='modal-edit-client']")]
                  .find((btn) => btn.dataset.clientName === __SECOND_NAME__);
                let betaFocusCount = 0;
                const origFocus = HTMLElement.prototype.focus;
                HTMLElement.prototype.focus = function (...args) {
                  if (this === betaTrigger) { betaFocusCount += 1; }
                  return origFocus.apply(this, args);
                };
                let reopened;
                let focusAfterNormalClose;
                let focusAfterDisabledClose;
                try {
                  betaTrigger.click();

                  reopened = {
                    open: dialog.open,
                    alerts: dialog.querySelectorAll(".alert-danger:not([data-modal-status])").length,
                    fieldErrors: dialog.querySelectorAll(".field-error").length,
                    spaErrors: dialog.querySelectorAll("[data-spa-write-error]").length,
                    ariaInvalid: dialog.querySelectorAll("[aria-invalid]").length,
                    describedBy: redirects.getAttribute("aria-describedby") || "",
                    clientId: awm.q("#edit-client-id").value,
                    clientIdLabel: awm.q("#edit-client-id-label").textContent.trim(),
                    clientName: nameInput.value,
                    redirectUris: redirects.value
                  };

                  // Close via closeModal and wait for the async native close event: trigger focus() must be invoked
                  // exactly once (removing dialogTriggerMap.delete(dialog) causes a second focus() call on close).
                  betaFocusCount = 0;
                  const nativeCloseFired = new Promise((resolve) => {
                    dialog.addEventListener("close", () => resolve(true), { once: true });
                  });
                  dialog.querySelector("button.secondary[data-modal-close]").click();
                  await nativeCloseFired;
                  await new Promise((resolve) => window.requestAnimationFrame(() => window.setTimeout(resolve, 0)));
                  await awm.settle();
                  focusAfterNormalClose = {
                    activeIsTrigger: document.activeElement === betaTrigger,
                    betaFocusCount
                  };

                  // Reopen, disable trigger, then close: focus falls back inside #main rather than dropping to body
                  betaTrigger.click();
                  betaTrigger.disabled = true;
                  dialog.querySelector("button.secondary[data-modal-close]").click();
                  focusAfterDisabledClose = {
                    notBody: document.activeElement !== document.body,
                    insideMain: Boolean(document.activeElement && document.activeElement.closest("#main")),
                    activeTag: document.activeElement ? document.activeElement.tagName : ""
                  };
                } finally {
                  HTMLElement.prototype.focus = origFocus;
                }

                awm.done({ initial, reopened, focusAfterNormalClose, focusAfterDisabledClose });
                """.replace("__SECOND_NAME__", JSON.writeValueAsString(secondName));

        JsonNode result = run(recoveryHtml, 1280, 800, Map.of(), scenario);

        assertThat(result.get("initial").get("open").asBoolean()).isTrue();
        assertThat(result.get("initial").get("alerts").asInt()).isGreaterThanOrEqualTo(2);
        assertThat(result.get("initial").get("fieldErrors").asInt()).isGreaterThanOrEqualTo(1);
        assertThat(result.get("initial").get("spaErrors").asInt()).isEqualTo(1);
        assertThat(result.get("initial").get("ariaInvalid").asInt()).isGreaterThanOrEqualTo(1);
        assertThat(result.get("initial").get("describedBy").asString()).contains("oauth-edit-redirects-error");

        assertThat(result.get("reopened").get("open").asBoolean()).isTrue();
        assertThat(result.get("reopened").get("alerts").asInt()).isZero();
        assertThat(result.get("reopened").get("fieldErrors").asInt()).isZero();
        assertThat(result.get("reopened").get("spaErrors").asInt()).isZero();
        assertThat(result.get("reopened").get("ariaInvalid").asInt()).isZero();
        assertThat(result.get("reopened").get("describedBy").asString()).isEqualTo("oauth-edit-redirects-hint");
        assertThat(result.get("reopened").get("clientId").asString()).isNotEqualTo(firstClientId).startsWith("oc_");
        assertThat(result.get("reopened").get("clientIdLabel").asString())
                .isEqualTo(result.get("reopened").get("clientId").asString());
        assertThat(result.get("reopened").get("clientName").asString()).isEqualTo(secondName);
        assertThat(result.get("reopened").get("redirectUris").asString()).isEqualTo(secondUri);

        assertThat(result.get("focusAfterNormalClose").get("activeIsTrigger").asBoolean()).isTrue();
        assertThat(result.get("focusAfterNormalClose").get("betaFocusCount").asInt()).isEqualTo(1);
        assertThat(result.get("focusAfterDisabledClose").get("notBody").asBoolean()).isTrue();
        assertThat(result.get("focusAfterDisabledClose").get("insideMain").asBoolean()).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9747")
    @Test
    @DisplayName("The author preset of the grants page clears pre-checked verify, rule_publish, and rule_propose while keeping read and regular scopes checked")
    void authorPresetUnchecksTheScopesItDoesNotHave() throws Exception {
        Browser owner = Browser.signedIn(mvc);
        String html = render(owner, "/grants");
        JsonNode result = run(html, 1280, 800, Map.of(), """
                const awm = window.awm;
                const form = awm.q("#add-project-form");
                const byValue = (v) => form.querySelector('input[name="scopes"][value="' + v + '"]');
                const excluded = ["verify", "rule_publish", "rule_propose"];
                form.querySelector('[data-scope-preset="all"]').click();
                const preChecked = excluded.every((v) => byValue(v).checked);
                form.querySelector('[data-scope-preset="author"]').click();
                const excludedAfter = Object.fromEntries(excluded.map((v) => [v, byValue(v).checked]));
                const readChecked = byValue("read").checked;
                const issueCreateChecked = byValue("issue_create").checked;
                const taskUpdateChecked = byValue("task_update").checked;
                awm.done({ preChecked, excludedAfter, readChecked, issueCreateChecked, taskUpdateChecked });
                """);
        assertThat(result.get("preChecked").asBoolean()).isTrue();
        assertThat(result.get("excludedAfter").get("verify").asBoolean()).isFalse();
        assertThat(result.get("excludedAfter").get("rule_publish").asBoolean()).isFalse();
        assertThat(result.get("excludedAfter").get("rule_propose").asBoolean()).isFalse();
        assertThat(result.get("readChecked").asBoolean()).isTrue();
        assertThat(result.get("issueCreateChecked").asBoolean()).isTrue();
        assertThat(result.get("taskUpdateChecked").asBoolean()).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9748")
    @Test
    @DisplayName("the forms name the choice as it is made: the provided preset that is exactly the checked permissions, the"
            + " number of them after one more is checked, and that nothing is chosen; the consent page does it in each project")
    void theFormsNameTheChoice() throws Exception {
        Browser owner = Browser.signedIn(mvc);
        // the consent page has permissions to choose only while there is a project
        seeds.project();
        String scenario = """
                const awm = window.awm;
                const form = awm.q(%s);
                const line = form.querySelector("[data-preset-choice]");
                const press = (preset) => { form.querySelector('[data-scope-preset="' + preset + '"]').click(); return line.textContent; };
                const names = { initial: line.textContent, author: press("author"), review: press("review"), view: press("view") };
                [...form.querySelectorAll('input[type="checkbox"]')].find((box) => box.value.endsWith("test_sync")).click();
                names.changed = line.textContent;
                [...form.querySelectorAll('input[type="checkbox"]')].find((box) => box.value.endsWith("test_sync")).click();
                names.back = line.textContent;
                names.none = press("none");
                awm.done({ names, role: line.getAttribute("role") });
                """;
        for (var page : List.of(Map.entry(render(owner, "/grants"), "\"#add-project-form\""),
                Map.entry(render(owner, consentPath("Choice client")), "\"details.oauth-project-scopes\""))) {
            JsonNode result = run(page.getKey(), 1280, 800, Map.of(), scenario.formatted(page.getValue()));
            JsonNode names = result.get("names");
            assertThat(names.get("initial").asString()).isEqualTo("no permission");
            assertThat(names.get("author").asString()).isEqualTo("Author");
            assertThat(names.get("review").asString()).isEqualTo("Review");
            assertThat(names.get("view").asString()).isEqualTo("View");
            assertThat(names.get("changed").asString()).isEqualTo("Custom · 2");
            assertThat(names.get("back").asString()).isEqualTo("View");
            assertThat(names.get("none").asString()).isEqualTo("no permission");
            assertThat(result.get("role").asString()).isEqualTo("status");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9749")
    @Test
    @DisplayName("the permission editor says that a changed expiry or note is not saved yet, also when no permission changed, and"
            + " that nothing changed once it is typed back")
    void theEditorTellsOfAChangedExpiryOrNote() throws Exception {
        Browser owner = Browser.signedIn(mvc);
        Fixture fixture = sessions(1);
        String html = render(owner, "/grants?q=" + fixture.named() + "&session=" + fixture.named());
        JsonNode result = run(html, 1280, 800, Map.of(), """
                const awm = window.awm;
                awm.q('[data-modal-open="modal-edit-scopes"]').click();
                const status = awm.q("[data-matrix-status]");
                const type = (id, value) => {
                  const input = awm.q(id);
                  input.value = value;
                  input.dispatchEvent(new Event("input", { bubbles: true }));
                  return status.textContent;
                };
                const texts = [status.textContent, type("#edit-scopes-note", "until the release"), type("#edit-scopes-note", ""),
                  type("#edit-scopes-expires", "2030-01-01T00:00:00Z")];
                awm.q('#edit-scopes-form [data-expiry-days=""]').click();
                texts.push(status.textContent);
                awm.done({ texts, undoHidden: awm.q("[data-scope-reset]").hidden });
                """);
        assertThat(texts(result.get("texts"))).containsExactly("No changes", "Pending: expiry or note", "No changes",
                "Pending: expiry or note", "No changes");
        assertThat(result.get("undoHidden").asBoolean()).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10075")
    @Test
    @DisplayName("the permission editor sends back which grants of its project it was opened from, for whichever project it is"
            + " opened")
    void theEditorNamesTheGrantsItWasOpenedFrom() throws Exception {
        Browser owner = Browser.signedIn(mvc);
        Fixture fixture = sessions(1);
        JsonNode result = run(render(owner, "/grants?q=" + fixture.named() + "&session=" + fixture.named()), 1280, 800, Map.of(),
                """
                const awm = window.awm;
                const sent = [...document.querySelectorAll('[data-modal-open="modal-edit-scopes"]')].map((edit) => {
                  edit.click();
                  const form = new FormData(awm.q("#edit-scopes-form"));
                  awm.q("#modal-edit-scopes").close();
                  return form.get("project") + "=" + form.get("shownGrants");
                });
                awm.done({ sent });
                """);
        Map<String, String> live = grants.live(fixture.named()).stream().sorted(Comparator.comparing(SessionGrant::id))
                .collect(Collectors.groupingBy(grant -> grant.projectId().value(),
                        Collectors.mapping(grant -> String.valueOf(grant.id()), Collectors.joining(","))));
        assertThat(live).hasSize(2);
        assertThat(texts(result.get("sent"))).containsExactlyInAnyOrderElementsOf(
                live.entrySet().stream().map(shown -> shown.getKey() + "=" + shown.getValue()).toList());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9750")
    @Test
    @DisplayName("saving the choice of a project of the consent page as a preset sends everything typed and chosen on the page along,"
            + " and Enter in the name sends that form, not the approval")
    void savingAConsentPresetSendsTheConsentFormAlong() throws Exception {
        Browser owner = Browser.signedIn(mvc);
        seeds.project();
        JsonNode result = run(render(owner, consentPath("Preset client")), 1280, 800, Map.of(), """
                const awm = window.awm;
                awm.q("#oauth-note").value = "typed note";
                const group = awm.q("details.oauth-project-scopes");
                group.open = true;
                group.querySelector('[data-scope-preset="view"]').click();
                group.querySelector('[data-modal-open="modal-consent-preset"]').click();
                const form = awm.q("#consent-preset-form");
                awm.q("#consent-preset-name").value = "From the consent";
                const fields = [...new FormData(form)].map(([name, value]) => name + "=" + value);
                awm.done({ fields, open: awm.q("#modal-consent-preset").open, formOfName: awm.q("#consent-preset-name").form.id,
                  approvesFrom: awm.q("#oauth-approve").form.id,
                  project: group.querySelector('[name="projectScopes"]').value.split(":")[0] });
                """);
        String project = result.get("project").asString();
        List<String> fields = texts(result.get("fields"));
        assertThat(fields).contains("decision=preset", "presetName=From the consent", "presetProject=" + project,
                "projectScopes=" + project + ":read", "note=typed note").doesNotContain("decision=approve");
        assertThat(fields).filteredOn(field -> field.startsWith("_csrf=")).hasSize(1);
        assertThat(result.get("open").asBoolean()).isTrue();
        assertThat(result.get("formOfName").asString()).isEqualTo("consent-preset-form");
        assertThat(result.get("approvesFrom").asString()).isEqualTo("oauth-consent-form");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10139")
    @Test
    @DisplayName("a dialog of a list sends back what the page showed of the row whose button opened it: the name of a session in the rename and in the project dialog, the values of an OAuth client, and the version of a common code in its editor and in the change of its state, whose code cannot be changed to another; the dialog that adds one, opened after an edit, carries none")
    void theDialogsSendWhatThePageShowedOfTheirRow() throws Exception {
        Fixture fixture = sessions(2);
        // a project the session holds no permission on: only then does its detail offer to add one
        seeds.project();
        oauthAdmin.registerManualClient(new ManualClientCommand("Shown " + SEQUENCE.incrementAndGet(),
                List.of("https://shown.example.test/cb"), OAuthClientAuthMethod.NONE), TestOwners.OWNER);
        Browser owner = Browser.signedIn(mvc);
        String openAndRead = """
                const awm = window.awm;
                const open = (selector, field) => {
                  const trigger = awm.q(selector);
                  trigger.click();
                  const value = awm.q(field).value;
                  document.querySelector("dialog[open]").close();
                  return { row: trigger.dataset.shownAlias ?? trigger.dataset.shown ?? trigger.dataset.version, value };
                };
                """;

        JsonNode sessions = run(render(owner, "/grants?host=" + fixture.host() + "&session=" + fixture.named()), 1280, 800,
                Map.of(), openAndRead + """
                awm.done({ rename: open("[data-modal-open='modal-session-alias']", "#session-alias-shown"),
                  project: open("[data-modal-open='modal-add-project'][data-author]", "#enrolled-shown-alias"),
                  session: open("[data-modal-open='modal-add-project']:not([data-author])", "#enrolled-shown-alias") });
                """);
        JsonNode clients = run(render(owner, "/oauth"), 1280, 800, Map.of(), openAndRead + """
                awm.done({ edit: open("[data-modal-open='modal-edit-client']", "#edit-client-shown") });
                """);
        JsonNode codes = run(render(owner, "/codes"), 1280, 800, Map.of(), openAndRead + """
                const edit = open("[data-modal-open='modal-code-editor'][data-code-action='edit']", "#code-version");
                const locked = awm.q("#code").readOnly;
                const add = open("[data-modal-open='modal-code-editor'][data-code-action='add']", "#code-version");
                awm.done({ edit, locked, add, free: !awm.q("#code").readOnly,
                  state: open("[data-modal-open='modal-code-state']", "#code-state-version") });
                """);

        String name = Shown.of(aliases.sessionsFor(List.of(fixture.named())).getLast().alias());
        assertThat(sessions.at("/rename/value").asString()).isEqualTo(name);
        assertThat(sessions.at("/project/value").asString()).isEqualTo(name);
        assertThat(sessions.at("/session/value").asString()).as("a session that is not listed").isEqualTo(Form.UNNAMED);
        assertThat(clients.at("/edit/value").asString()).isNotEmpty().isEqualTo(clients.at("/edit/row").asString());
        assertThat(codes.at("/edit/value").asString()).isNotEmpty().isEqualTo(codes.at("/edit/row").asString());
        assertThat(codes.at("/state/value").asString()).isNotEmpty().isEqualTo(codes.at("/state/row").asString());
        assertThat(codes.at("/locked").asBoolean()).isTrue();
        assertThat(codes.at("/add/value").asString()).isEmpty();
        assertThat(codes.at("/free").asBoolean()).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10246")
    @Test
    @DisplayName("the dialog that adds a project to a session, opened again by a refusal, is still the dialog of that session: its title names it so and the host and the session are locked; closing it asks first, because what it holds was not saved")
    void aRefusedDialogIsTheOneThatWasSent() throws Exception {
        Fixture fixture = sessions(2);
        Browser owner = Browser.signedIn(mvc);
        String refused = owner.perform(owner.form("/grants/author", Form.of("author", fixture.named(), "alias", "Named", "shownAlias",
                        Shown.of(aliases.sessionsFor(List.of(fixture.named())).getLast().alias()), "project", fixture.project(),
                        "scopes", "task_create"), owner.csrfOf("/grants")))
                .andExpect(status().isBadRequest()).andReturn().getResponse().getContentAsString();

        JsonNode result = run(refused, 1280, 800, Map.of(), """
                const awm = window.awm;
                const dialog = awm.q("#modal-add-project");
                const title = awm.q("#modal-add-project-title");
                const r = { open: dialog.open, titleOfSession: title.textContent === title.dataset.titleSession,
                  author: awm.q("#enrolled-author").value,
                  locked: awm.q("#enrolled-host").disabled && awm.q("#enrolled-session-id").readOnly };
                dialog.querySelector(".modal-close").click();
                r.openAfterClose = dialog.open;
                r.asked = Boolean(dialog.querySelector("[data-dirty-confirm]"));
                r.focusKeeps = document.activeElement === dialog.querySelector("[data-dirty-confirm] .secondary");
                dialog.querySelector("[data-dirty-confirm] .danger").click();
                r.openAfterDiscard = dialog.open;
                awm.done(r);
                """);

        assertThat(result.get("open").asBoolean()).isTrue();
        assertThat(result.get("titleOfSession").asBoolean()).isTrue();
        assertThat(result.get("author").asString()).isEqualTo(fixture.named());
        assertThat(result.get("locked").asBoolean()).isTrue();
        assertThat(result.get("openAfterClose").asBoolean()).isTrue();
        assertThat(result.get("asked").asBoolean()).isTrue();
        assertThat(result.get("focusKeeps").asBoolean()).as("Enter pressed once more keeps what was typed").isTrue();
        assertThat(result.get("openAfterDiscard").asBoolean()).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10247")
    @Test
    @DisplayName("a form that is sent while another one is being sent is refused with a notice, and the notice goes away when the first one has been answered")
    void theNoticeOfAFormBeingSentEndsWithIt() throws Exception {
        Fixture fixture = sessions(2);
        String path = "/grants?host=" + fixture.host() + "&session=" + fixture.named();

        JsonNode result = run(render(Browser.signedIn(mvc), path), 1280, 800, Map.of(), """
                const awm = window.awm;
                const page = "<!DOCTYPE html>" + document.documentElement.outerHTML;
                let answer;
                let requests = 0;
                window.fetch = () => {
                  requests += 1;
                  return new Promise((resolve) => { answer = resolve; });
                };
                const toasts = () => document.querySelectorAll("#ui-toast .toast").length;
                const form = awm.q("#modal-session-alias form");
                form.noValidate = true;
                form.requestSubmit();
                const r = { before: toasts() };
                form.requestSubmit();
                r.during = toasts();
                r.requests = requests;
                const replaced = new Promise((resolve) => document.addEventListener("veridger:page",
                  () => window.setTimeout(resolve, 0), { once: true }));
                answer({ url: window.location.href, status: 200, redirected: true, text: () => Promise.resolve(page) });
                await replaced;
                r.after = toasts();
                awm.done(r);
                """);

        assertThat(result.get("before").asInt()).isZero();
        assertThat(result.get("during").asInt()).isEqualTo(1);
        assertThat(result.get("requests").asInt()).isEqualTo(1);
        assertThat(result.get("after").asInt()).isZero();
    }

    /** The address of the consent page for a request of a new client. */
    private String consentPath(String clientName) {
        String callback = "http://127.0.0.1:54321/callback";
        DcrOutcome outcome = oauthAdmin.registerDynamicClient(new DcrRequest(clientName, List.of(callback),
                List.of("authorization_code", "refresh_token"), List.of("code"), "none"), Integer.MAX_VALUE);
        assertThat(outcome).isInstanceOf(DcrOutcome.Registered.class);
        return UriComponentsBuilder.fromPath("/oauth/authorize/consent")
                .queryParam("client_id", ((DcrOutcome.Registered) outcome).client().client().clientId())
                .queryParam("redirect_uri", callback)
                .queryParam("response_type", "code")
                .queryParam("state", "choice")
                .queryParam("code_challenge", "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM")
                .queryParam("code_challenge_method", "S256")
                .queryParam("resource", "http://127.0.0.1:8765/mcp")
                .queryParam("scope", "mcp:tools offline_access")
                .build().toUriString();
    }

    /** Sessions of a new host: {@code count - 1} without a name and one named one with two projects, the last in the list. */
    private Fixture sessions(int count) {
        Seeded project = seeds.project();
        Seeded other = seeds.project();
        String host = "gbx" + SEQUENCE.incrementAndGet();
        for (int i = 1; i < count; i++) {
            grants.grant(new GrantCommand(host + ":s" + String.format("%02d", i), project.project(), List.of("issue_create"), null,
                    null), TestOwners.OWNER);
        }
        String named = host + ":zz-named";
        aliases.grant(new GrantCommand(named, project.project(), List.of("issue_create", "verify"), null, null), "Named " + host,
                Shown.of((Object) null), TestOwners.OWNER);
        grants.grant(new GrantCommand(named, other.project(), List.of("task_create"), null, null), TestOwners.OWNER);
        return new Fixture(host, named, project.project());
    }

    private record Fixture(String host, String named, String project) {
    }

    private String render(Browser owner, String path) throws Exception {
        return owner.perform(owner.get(path)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    /**
     * Shows the page in a frame of {@code width} by {@code height}, runs the scenario in it and answers its results; {@code pages}
     * are the pages {@code fetch} answers, by path and query.
     */
    private JsonNode run(String html, int width, int height, Map<String, String> pages, String scenario) throws Exception {
        Files.writeString(browser.folder().resolve("before.js"), BEFORE + "window.awm.pages = "
                + JSON.writeValueAsString(new LinkedHashMap<>(pages)) + ";\n");
        Files.writeString(browser.folder().resolve("scenario.js"), "\"use strict\";\n(async () => {\n" + scenario + """
                })().catch((failure) => {
                  window.awm.done({ scenarioError: String((failure && failure.stack) || failure) });
                });
                """);
        String page = StaticAssets.relative(html)
                .replaceFirst("<head>", "<head><script src=\"before.js\"></script>")
                .replace("</body>", "<script src=\"scenario.js\" defer></script></body>");
        assertThat(page).contains("type=\"module\" src=\"js/admin/main.js\"", "src=\"before.js\"", "src=\"scenario.js\"");
        Files.writeString(browser.folder().resolve("page.html"), page);
        Files.writeString(browser.folder().resolve("outer.js"), OUTER_SCRIPT);
        Path outer = browser.folder().resolve("outer.html");
        Files.writeString(outer, OUTER.formatted(width, height));
        return ScenarioResults.of(browser.get(), outer, "awm-results", "the scenario", 1400, 1000);
    }

    private static List<String> texts(JsonNode array) {
        List<String> values = new ArrayList<>();
        array.forEach(node -> values.add(node.asString()));
        return values;
    }
}
