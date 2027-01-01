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
import org.veridger.admin.support.Seeds;
import org.veridger.testing.browser.DevToolsBrowser;
import org.veridger.testing.browser.DevToolsBrowser.Device;
import org.veridger.testing.browser.TestBrowser;
import tools.jackson.databind.JsonNode;

/**
 * Sizes and borders that only the layout of a browser can tell: the edge of a button in the forced colors of a high contrast
 * theme, the link that skips to the content, and the heads of columns that were made as narrow as they get.
 */
@VeridgerKind("INT")
@AdminServerTest
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@RequiredArgsConstructor
class NarrowAndForcedColorsInTheBrowserTest {

    /** The least width and height of a thing that a pointer presses (WCAG 2.2, 2.5.8). */
    private static final double LEAST_TARGET = 24;
    /** The height of a thing that a finger presses. */
    private static final double LEAST_TOUCH_TARGET = 44;

    /**
     * Keeps a width of 120 for every column of the list and of 56 for a column that sorts, which it puts last; gives the
     * key of that column.
     */
    private static final String NARROW_LAST_COLUMN = """
            (() => {
              const heads = [...document.querySelectorAll('th[data-column]')];
              const narrow = heads.findLast((head) => head.querySelector('a')).dataset.column;
              const others = heads.map((head) => head.dataset.column).filter((key) => key !== narrow);
              localStorage.setItem('veridger.columns.issues', [...others.map((key) => key + '~120'), narrow + '~56'].join('.'));
              return narrow;
            })()""";

    @LocalServerPort
    private int port;

    private final Seeds seeds;

    @RegisterExtension
    private final TestBrowser chrome = TestBrowser.ofPages(1366, 768);

    private String base() {
        return "http://127.0.0.1:" + port;
    }

    /** A list of issues with one row, in a project of its own. */
    private String issues() {
        Seeds.Seeded project = seeds.project();
        seeds.issue(project, "An issue of a narrow column");
        return base() + "/issues?project=" + project.project();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-NEWH01")
    @Test
    @DisplayName("in the forced colors of a high contrast theme a filled button keeps a border that shows")
    void aFilledButtonKeepsAnEdgeInForcedColors() throws Exception {
        try (DevToolsBrowser browser = chrome.get().page(1366, 768)) {
            ConsolePages.signIn(browser, base(), Device.DESKTOP);
            browser.forceColors("light");
            browser.open(base() + "/projects", 1366, 768, Device.DESKTOP);
            ConsolePages.drawn(browser);
            String button = "[...document.querySelectorAll('button')].find((one) => one.textContent.trim() === 'Add a project')";
            browser.until(button);
            JsonNode edge = browser.evaluate("((style) => ({ width: parseFloat(style.borderTopWidth), color: style.borderTopColor }))"
                    + "(getComputedStyle(" + button + "))");
            assertThat(edge.path("width").asDouble()).isGreaterThanOrEqualTo(1);
            assertThat(edge.path("color").asString()).isNotEqualTo("rgba(0, 0, 0, 0)");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-NEWH02")
    @Test
    @DisplayName("the link that skips to the content is high enough for a pointer and a finger when it has the focus")
    void theFocusedSkipLinkIsLargeEnoughToPress() throws Exception {
        String list = issues();
        try (DevToolsBrowser browser = chrome.get().page(1366, 768)) {
            for (Device device : new Device[] {Device.DESKTOP, Device.TABLET}) {
                ConsolePages.signIn(browser, base(), device);
                browser.open(list, 1366, 768, device);
                ConsolePages.drawn(browser);
                browser.press(DevToolsBrowser.Key.TAB);
                assertThat(browser.evaluate("document.activeElement.getAttribute('href')").asString()).isEqualTo("#main");
                assertThat(browser.evaluate("document.activeElement.getBoundingClientRect().height").asDouble())
                        .as("the height on a %s", device)
                        .isGreaterThanOrEqualTo(device == Device.DESKTOP ? LEAST_TARGET : LEAST_TOUCH_TARGET);
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-NEWH03")
    @Test
    @DisplayName("the last column of a list made as narrow as it gets keeps a link to sort it that a pointer can press")
    void theNarrowestLastColumnKeepsItsSortLink() throws Exception {
        String list = issues();
        try (DevToolsBrowser browser = chrome.get().page(1366, 768)) {
            ConsolePages.signIn(browser, base(), Device.DESKTOP);
            browser.open(list, 1366, 768, Device.DESKTOP);
            ConsolePages.drawn(browser);
            String narrow = browser.evaluate(NARROW_LAST_COLUMN).asString();
            String head = "document.querySelector('th[data-column=\"" + narrow + "\"]')";
            browser.open(list, 1366, 768, Device.DESKTOP);
            ConsolePages.drawn(browser);
            browser.settleRequests();
            assertThat(browser.evaluate(head + ".getBoundingClientRect().width").asDouble()).as("the column is narrow")
                    .isLessThan(57);
            JsonNode link = browser.evaluate(head + ".querySelector('a').getBoundingClientRect().toJSON()");
            assertThat(link.path("width").asDouble()).isGreaterThanOrEqualTo(LEAST_TARGET);
            assertThat(link.path("height").asDouble()).isGreaterThanOrEqualTo(LEAST_TARGET);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-NEWH04")
    @Test
    @DisplayName("the column of the button of the columns is wider than the button where chosen widths scroll and hide columns")
    void theColumnOfTheButtonHoldsTheWordsOfTheHiddenColumns() throws Exception {
        String list = issues();
        try (DevToolsBrowser browser = chrome.get().page(1366, 768)) {
            ConsolePages.signIn(browser, base(), Device.DESKTOP);
            browser.open(list, 1366, 768, Device.DESKTOP);
            ConsolePages.drawn(browser);
            // a title wider than the window: every column that can be left out goes, and the list still scrolls
            browser.evaluate("localStorage.setItem('veridger.columns.issues', 'title~1600')");
            browser.open(list, 1366, 768, Device.DESKTOP);
            ConsolePages.drawn(browser);
            browser.settleRequests();
            String button = "document.querySelector('th:not([data-column]) button[aria-label^=\"Column settings,\"]')";
            browser.until(button);
            assertThat(browser.evaluate(button + ".closest('th').getBoundingClientRect().width").asDouble())
                    .isGreaterThan(browser.evaluate(button + ".getBoundingClientRect().width").asDouble());
        }
    }
}
