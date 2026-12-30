// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;

import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.AdminServerTest;
import org.veridger.admin.support.ConsolePages;
import org.veridger.testing.browser.DevToolsBrowser;
import org.veridger.testing.browser.DevToolsBrowser.Device;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.testing.browser.TestBrowser;

/**
 * What a person keeps while the console brings new data, in a real browser: the document and what is not redrawn in it, the page
 * itself while it waits, the address and the way back, the scroll, the focus and what is typed, and the loading bar.
 */
@VeridgerKind("INT")
@AdminServerTest
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@RequiredArgsConstructor
class PartialUpdatesInTheBrowserTest {

    /** More than the smallest page of a list holds, so that it has a second one and the window scrolls. */
    private static final int ISSUES = 12;

    /**
     * Marks the menu, the head and the box of the search, which no update of the list has to draw anew, and watches that the
     * page is never without its content from now on.
     */
    private static final String MARK = """
            (() => {
              window.__same = true;
              for (const [name, selector] of [["menu", "nav"], ["head", "main h1"], ["search", "main input[enterkeyhint=search]"]]) {
                const found = document.querySelector(selector);
                if (found) found.__mark = name;
              }
              new MutationObserver(() => {
                const main = document.querySelector("main");
                if (!main || !main.textContent.trim()) window.__blank = true;
              }).observe(document.getElementById("app"), { subtree: true, childList: true, characterData: true });
              return true;
            })()""";

    /** What is left of the marks: the names of the marked elements that are still in the page. */
    private static final String MARKS = """
            [...document.querySelectorAll("*")].filter((one) => one.__mark).map((one) => one.__mark).sort().join()""";

    /** The first cell of each row of the list. */
    private static final String ROWS = "[...document.querySelectorAll('main tbody tr')].map((row) => row.cells[0].textContent).join()";

    /** Holds back the requests of the page while {@code __holding}, until {@code __release()} sends them. */
    private static final String HOLD = """
            (() => {
              const send = XMLHttpRequest.prototype.send;
              const held = [];
              XMLHttpRequest.prototype.send = function (body) {
                if (window.__holding) held.push(() => send.call(this, body)); else send.call(this, body);
              };
              window.__release = () => { window.__holding = false; held.splice(0).forEach((one) => one()); };
              window.__waiting = () => held.length;
              return true;
            })()""";

    private static final String BAR = "Boolean(document.querySelector('#nprogress .bar'))";

    /** Notes whether the loading bar was away at any moment from now on, however short. */
    private static final String WATCH_THE_BAR = """
            (() => {
              window.__barLeft = false;
              new MutationObserver((records, observer) => {
                if (!document.querySelector('#nprogress .bar')) { window.__barLeft = true; observer.disconnect(); }
              }).observe(document.documentElement, { childList: true, subtree: true });
              return true;
            })()""";

    @LocalServerPort
    private int port;

    private final Seeds seeds;

    @RegisterExtension
    private final TestBrowser chrome = TestBrowser.ofPages(1366, 500);

    private String base() {
        return "http://127.0.0.1:" + port;
    }

    private Seeded projectOfTwoPages() {
        Seeded project = seeds.project();
        for (int number = 1; number <= ISSUES; number++) {
            seeds.issue(project, "Issue number " + number);
        }
        return project;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10693")
    @Test
    @DisplayName("turning the page, sorting, searching and saving redraw what changes and keep the rest of the page, which is never "
            + "empty; the address, the way back, a reload, the scroll, the focus and the typed words are right after it")
    void anUpdateKeepsWhatItDoesNotChange() throws Exception {
        Seeded project = projectOfTwoPages();
        String list = base() + "/issues?project=" + project.project() + "&limit=10";
        try (DevToolsBrowser browser = chrome.get().page(1366, 500)) {
            ConsolePages.signIn(browser, base(), Device.DESKTOP);
            browser.open(list, 1366, 500, Device.DESKTOP);
            ConsolePages.drawn(browser);
            browser.settleRequests();
            browser.evaluate(MARK);
            String marked = browser.evaluate(MARKS).asString();
            assertThat(marked).isEqualTo("head,menu,search");
            String first = browser.evaluate(ROWS).asString();

            // the next page of the list
            follow(browser, "document.querySelector('a[rel=next]')");
            String second = browser.evaluate(ROWS).asString();
            assertThat(second).isNotEqualTo(first);
            assertThat(browser.evaluate("location.search").asString()).contains("cursor=");
            kept(browser, marked, "the next page");

            // the way back, and a reload of where it leads
            browser.evaluate("history.back()");
            browser.until(ROWS + " === " + quoted(first));
            assertThat(browser.evaluate("location.href").asString()).isEqualTo(list);
            // the way back draws the page of the list anew, inside the same document and the same frame
            kept(browser, "menu", "the way back");
            browser.evaluate(MARK);

            // a sort keeps the place that the window was scrolled to
            browser.evaluate("scrollTo(0, 100)");
            follow(browser, "document.querySelector('th a[href*=sort]')");
            assertThat(browser.evaluate("scrollY").asInt()).as("the scroll after a sort").isEqualTo(100);
            assertThat(browser.evaluate("location.search").asString()).contains("sort=");
            kept(browser, marked, "a sort");

            // a search keeps the focus and the words in its box
            browser.evaluate("document.querySelector('main input[enterkeyhint=search]').focus()");
            browser.type("number 7");
            browser.press(DevToolsBrowser.Key.ENTER);
            browser.until("document.querySelectorAll('main tbody tr').length === 1");
            browser.settleRequests();
            assertThat(browser.evaluate("document.activeElement === document.querySelector('main input[enterkeyhint=search]')").asBoolean())
                    .as("the focus stays in the search").isTrue();
            assertThat(browser.evaluate("document.activeElement.value").asString()).isEqualTo("number 7");
            kept(browser, marked, "a search");

            String searched = browser.evaluate("location.href").asString();
            browser.open(searched, 1366, 500, Device.DESKTOP);
            ConsolePages.drawn(browser);
            assertThat(browser.evaluate("document.querySelectorAll('main tbody tr').length").asInt()).as("after a reload").isOne();

            // a form that is saved
            browser.open(base() + "/sessions", 1366, 500, Device.DESKTOP);
            ConsolePages.drawn(browser);
            browser.settleRequests();
            browser.evaluate(MARK);
            String onSessions = browser.evaluate(MARKS).asString();
            follow(browser, button("Set the expiry"));
            browser.until("Boolean(document.querySelector('[role=dialog] form'))");
            follow(browser, button("Save policy"));
            browser.until("!document.querySelector('[role=dialog]')");
            kept(browser, onSessions, "a saved form");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10694")
    @Test
    @DisplayName("the loading bar is there while a page is waited for, stays until the last of two requests has ended and goes after "
            + "an answer, a failure and the way back; the page under it stays as it was")
    void theLoadingBarStaysAsLongAsAnythingIsOnItsWay() throws Exception {
        Seeded project = projectOfTwoPages();
        try (DevToolsBrowser browser = chrome.get().page(1366, 500)) {
            ConsolePages.signIn(browser, base(), Device.DESKTOP);
            browser.open(base() + "/?project=" + project.project(), 1366, 500, Device.DESKTOP);
            ConsolePages.drawn(browser);
            String list = "document.querySelector('nav a[href^=\"/issues\"]')";
            follow(browser, list);
            browser.until("location.pathname === '/issues'");
            browser.evaluate(HOLD);
            browser.evaluate(MARK);
            String marked = browser.evaluate(MARKS).asString();
            String rows = browser.evaluate(ROWS).asString();

            // a slow answer
            held(browser, "document.querySelector('a[rel=next]') ?? document.querySelector('th a[href*=sort]')");
            assertThat(browser.evaluate(ROWS).asString()).as("the list while it is waited for").isEqualTo(rows);
            release(browser);
            kept(browser, marked, "a slow answer");

            // a second request takes the place of the first
            held(browser, "document.querySelector('th a[href*=sort]')");
            browser.evaluate(WATCH_THE_BAR);
            browser.evaluate("document.querySelector('nav a[href^=\"/issues\"]').click()");
            browser.until("window.__waiting() === 2 && " + BAR);
            assertThat(browser.evaluate("window.__barLeft").asBoolean()).as("the bar while the second request is waited for")
                    .isFalse();
            release(browser);
            // the menu leads to the page as to a new one: its frame stays
            kept(browser, "menu", "two requests");

            // the way back ends what is on its way
            held(browser, "document.querySelector('th a[href*=sort]')");
            browser.evaluate("history.back()");
            browser.until("!" + BAR);
            browser.evaluate("window.__release()");
            browser.settleRequests();
            assertThat(browser.evaluate(BAR).asBoolean()).isFalse();

            // a request that fails: the page stays, the bar goes and the failure is told
            browser.evaluate(MARK);
            String before = browser.evaluate(ROWS).asString();
            held(browser, "document.querySelector('th a[href*=sort]')");
            browser.offline(true);
            browser.evaluate("window.__release()");
            browser.until("Boolean(document.querySelector('[role=alert]'))");
            browser.until("!" + BAR);
            assertThat(browser.evaluate(ROWS).asString()).isEqualTo(before);
            assertThat(browser.evaluate("Boolean(window.__blank)").asBoolean()).isFalse();
            browser.offline(false);
        }
    }

    /** Presses what the script finds and waits until what it asks the server for has come and is drawn. */
    private static void follow(DevToolsBrowser browser, String target) {
        browser.until("Boolean(" + target + ")");
        browser.evaluate("(" + target + ").click()");
        browser.settle();
        browser.settleRequests();
    }

    /** Presses what the script finds with its request held back, until the loading bar shows. */
    private static void held(DevToolsBrowser browser, String target) {
        browser.until("Boolean(" + target + ")");
        browser.evaluate("window.__holding = true");
        browser.evaluate("(" + target + ").click()");
        browser.until(BAR);
    }

    private static void release(DevToolsBrowser browser) {
        browser.evaluate("window.__release()");
        browser.until("!" + BAR);
        browser.settleRequests();
    }

    /** The document is the one that was marked, what was marked is still there, and the page was never empty. */
    private static void kept(DevToolsBrowser browser, String marked, String after) {
        browser.settle();
        assertThat(browser.evaluate("Boolean(window.__same)").asBoolean()).as("no load of the document after %s", after).isTrue();
        assertThat(browser.evaluate(MARKS).asString()).as("what is kept after %s", after).isEqualTo(marked);
        assertThat(browser.evaluate("Boolean(window.__blank)").asBoolean()).as("an empty page during %s", after).isFalse();
    }

    private static String button(String name) {
        return "[...document.querySelectorAll('button')].find((one) => one.checkVisibility() && one.textContent.trim() === "
                + quoted(name) + ")";
    }

    private static String quoted(String text) {
        return "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }
}
