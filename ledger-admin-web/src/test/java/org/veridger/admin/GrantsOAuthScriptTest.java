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
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.servlet.FlashMap;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Browser.Form;
import org.veridger.admin.support.HeadlessBrowser;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.application.admin.SessionAliasService;
import org.veridger.testing.TestOwners;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * GRX-10 .. GRX-13: the session grants page and the OAuth console as a browser lays them out and runs their scripts, at a
 * desktop width (1280 by 800) and at a phone width (390 by 844). The page is rendered by the application (MockMvc, an owner
 * session), saved with the scripts and styles of the application, and shown in a frame of that size inside a page that a
 * headless Chrome or Edge opens from the disk ({@link HeadlessBrowser}); a headless window is never narrower than 500 pixels,
 * the frame is. A scenario of the test runs in the frame after the scripts of the page and sends its results to the outer page,
 * which the browser prints ({@code --dump-dom}). Nothing is sent to a server: {@code fetch} answers only the pages the test
 * gave it, and a form the scripts let through is stopped and recorded.
 */
@AdminTest
class GrantsOAuthScriptTest {

    private static final List<String> SCRIPTS = List.of("theme-init.js", "local-time.js", "passkey.js", "admin-shell.js",
            "admin-ui.js", "admin-navigation.js");
    private static final List<String> STYLES = List.of("tokens.css", "base.css", "layout.css", "components.css", "pages.css",
            "utilities.css");
    private static final Pattern RESULTS = Pattern.compile("<pre id=\"awm-results\">(.*?)</pre>", Pattern.DOTALL);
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
                && element.getBoundingClientRect().right > window.innerWidth + 0.5).map(window.awm.describe)
                .concat([...document.querySelectorAll("body, body *")].filter((element) => !element.closest("dialog")
                  && getComputedStyle(element).overflowX === "visible" && element.clientWidth > 0
                  && element.scrollWidth > element.clientWidth + 1)
                  .map((element) => "spills " + window.awm.describe(element) + " " + element.scrollWidth + ">"
                    + element.clientWidth));
              return { width: window.innerWidth, overflow: document.documentElement.scrollWidth - window.innerWidth,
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

    @Autowired
    private MockMvc mvc;
    @Autowired
    private Seeds seeds;
    @Autowired
    private GrantService grants;
    @Autowired
    private SessionAliasService aliases;

    @TempDir
    private Path work;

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
                awm.done({ tops, layout: awm.layout(), sideBySide: list.width > 0 && detail.width > 0 && list.right <= detail.left,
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

                const edit = document.querySelector("[id^='edit-scopes-']");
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
                awm.done(r);
                """);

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
        assertThat(result.get("focusBackOnEdit").asBoolean()).as("focus on %s; focus moves %s",
                result.get("focusBackOn"), result.get("focusLog")).isTrue();
    }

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
                  alerts: dialog.querySelectorAll(".alert-danger:not([data-modal-status]):not([data-project-edit-error])").length,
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
                    alerts: dialog.querySelectorAll(".alert-danger:not([data-modal-status]):not([data-project-edit-error])").length,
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

    @Test
    @DisplayName("Grants Standard preset clears pre-checked test_review, verify, rule_publish, and rule_propose while keeping read and regular scopes checked")
    void grantsStandardPresetUnchecksAllExcludedSensitiveScopes() throws Exception {
        Browser owner = Browser.signedIn(mvc);
        String html = render(owner, "/grants");
        JsonNode result = run(html, 1280, 800, Map.of(), """
                const awm = window.awm;
                const form = awm.q("#add-project-form");
                const byValue = (v) => form.querySelector('input[name="scopes"][value="' + v + '"]');
                const excluded = ["verify", "test_review", "rule_publish", "rule_propose"];
                form.querySelector('[data-scope-preset="all"]').click();
                const preChecked = excluded.every((v) => byValue(v).checked);
                form.querySelector('[data-scope-preset="standard"]').click();
                const excludedAfter = Object.fromEntries(excluded.map((v) => [v, byValue(v).checked]));
                const readChecked = byValue("read").checked;
                const issueCreateChecked = byValue("issue_create").checked;
                const taskUpdateChecked = byValue("task_update").checked;
                awm.done({ preChecked, excludedAfter, readChecked, issueCreateChecked, taskUpdateChecked });
                """);
        assertThat(result.get("preChecked").asBoolean()).isTrue();
        assertThat(result.get("excludedAfter").get("verify").asBoolean()).isFalse();
        assertThat(result.get("excludedAfter").get("test_review").asBoolean()).isFalse();
        assertThat(result.get("excludedAfter").get("rule_publish").asBoolean()).isFalse();
        assertThat(result.get("excludedAfter").get("rule_propose").asBoolean()).isFalse();
        assertThat(result.get("readChecked").asBoolean()).isTrue();
        assertThat(result.get("issueCreateChecked").asBoolean()).isTrue();
        assertThat(result.get("taskUpdateChecked").asBoolean()).isTrue();
    }

    /** Sessions of a new host: {@code count - 1} without a name and one named one with two projects, the last in the list. */
    private Fixture sessions(int count) {
        Seeded project = seeds.project();
        Seeded other = seeds.project();
        String host = "gbx" + SEQUENCE.incrementAndGet();
        for (int i = 1; i < count; i++) {
            grants.grant(new GrantCommand(host + ":s" + String.format("%02d", i), project.project(), List.of("issue"), null,
                    null), TestOwners.OWNER);
        }
        String named = host + ":zz-named";
        aliases.grant(new GrantCommand(named, project.project(), List.of("issue", "verify"), null, null), "Named " + host,
                TestOwners.OWNER);
        grants.grant(new GrantCommand(named, other.project(), List.of("task"), null, null), TestOwners.OWNER);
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
        Path dir = Files.createDirectories(work.resolve("run" + SEQUENCE.incrementAndGet()));
        Files.createDirectories(dir.resolve("js"));
        Files.createDirectories(dir.resolve("css"));
        for (String script : SCRIPTS) {
            copy("static/js/" + script, dir.resolve("js").resolve(script));
        }
        for (String style : STYLES) {
            copy("static/css/" + style, dir.resolve("css").resolve(style));
        }
        Files.writeString(dir.resolve("before.js"), BEFORE + "window.awm.pages = "
                + JSON.writeValueAsString(new LinkedHashMap<>(pages)) + ";\n");
        Files.writeString(dir.resolve("scenario.js"), "\"use strict\";\n(async () => {\n" + scenario + """
                })().catch((failure) => {
                  window.awm.done({ scenarioError: String((failure && failure.stack) || failure) });
                });
                """);
        String page = html.replace("=\"/js/", "=\"js/").replace("=\"/css/", "=\"css/")
                .replaceFirst("<head>", "<head><script src=\"before.js\"></script>")
                .replace("</body>", "<script src=\"scenario.js\" defer></script></body>");
        assertThat(page).contains("src=\"js/admin-ui.js\"", "src=\"before.js\"", "src=\"scenario.js\"");
        Files.writeString(dir.resolve("page.html"), page);
        Files.writeString(dir.resolve("outer.js"), OUTER_SCRIPT);
        Path outer = dir.resolve("outer.html");
        Files.writeString(outer, OUTER.formatted(width, height));
        JsonNode results = JSON.readTree(results(dir, outer));
        assertThat(results.path("scenarioError").isMissingNode()).as("the scenario ran to its end: %s",
                results.path("scenarioError")).isTrue();
        assertThat(texts(results.get("pageErrors"))).as("errors of the scripts of the page").isEmpty();
        return results;
    }

    private static String results(Path dir, Path page) throws IOException, InterruptedException {
        Path out = dir.resolve("dom.html");
        Path err = dir.resolve("browser.log");
        // --no-sandbox: the page is the test's own file, and the sandbox of a headless browser is not available on every
        // runner (unprivileged user namespaces); nothing from the network is loaded.
        HeadlessBrowser.run(List.of(HeadlessBrowser.executable(), "--headless=new", "--no-sandbox", "--disable-gpu",
                "--no-first-run", "--no-default-browser-check", "--disable-extensions", "--disable-background-networking",
                "--window-size=1400,1000", "--user-data-dir=" + dir.resolve("profile"), "--virtual-time-budget=5000",
                "--dump-dom", page.toUri().toString()), out, err, dir.resolve("profile"), Duration.ofSeconds(120));
        String dom = Files.readString(out, StandardCharsets.UTF_8);
        Matcher matcher = RESULTS.matcher(dom);
        boolean found = matcher.find();
        assertThat(found).as("the results of the scenario (log %s)", Files.readString(err, StandardCharsets.UTF_8))
                .isTrue();
        return matcher.group(1).replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&amp;", "&");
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
}
