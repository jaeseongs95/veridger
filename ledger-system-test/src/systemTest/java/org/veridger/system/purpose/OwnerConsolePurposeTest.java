// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.system.purpose;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.system.InstalledProduct;
import org.veridger.testing.browser.DevToolsBrowser;
import org.veridger.testing.browser.DevToolsBrowser.Key;
import org.veridger.testing.browser.TestBrowser;

/**
 * The owner handles the work of the agents in the admin web on the device at hand. The pages are used as a person uses them: what
 * is pressed is found by its role and name, as a screen reader finds it. The browser is Chrome or Edge alone.
 */
@VeridgerKind("E2E")
@ShowsPurpose(Purpose.OWNER_CONSOLE)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(SharedInstallation.class)
class OwnerConsolePurposeTest {

    private static final String SHOP = "console";
    private static final String DELIVERED = "The total subtracts the discount";
    private static final String RETURNED_BECAUSE = "The total of a discounted cart is still wrong";

    @RegisterExtension
    static final TestBrowser BROWSER = TestBrowser.ofPages(1440, 900);

    @AutoClose
    private final Ledger ledger;
    private final Session agent;

    OwnerConsolePurposeTest(InstalledProduct product) {
        ledger = Ledger.of(product);
        ledger.project(SHOP, Map.of());
        ledger.withoutChecks(SHOP);
        agent = ledger.session(SHOP, Ledger.WORK);
    }

    /** The texts of the pages that a person goes by, in the language of the browser. */
    private record Words(String token, String deliverables, String changeState, String newState, String reason, String mainNav,
            String openMenu, String menu) {

        private static final Words ENGLISH = new Words("Admin token", "Deliverables", "Change state", "New state", "Reason",
                "Main navigation", "Open navigation menu", "Menu");
        private static final Words KOREAN = new Words("관리자 토큰", "산출물", "상태 변경", "새 상태", "사유", "주 메뉴", "메뉴 열기", "메뉴");
    }

    private enum Hand {
        PHONE(390, 844, DevToolsBrowser.Device.PHONE, "en-US", Words.ENGLISH),
        TABLET(820, 1180, DevToolsBrowser.Device.TABLET, "ko-KR", Words.KOREAN),
        /** The owner of the desktop uses no pointer. */
        DESKTOP(1440, 900, DevToolsBrowser.Device.DESKTOP, "en-US", Words.ENGLISH);

        private final int width;
        private final int height;
        private final DevToolsBrowser.Device device;
        private final String locale;
        private final Words words;

        Hand(int width, int height, DevToolsBrowser.Device device, String locale, Words words) {
            this.width = width;
            this.height = height;
            this.device = device;
            this.locale = locale;
            this.words = words;
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0129")
    @ParameterizedTest
    @EnumSource
    @DisplayName("the owner signs in on a phone, a Korean tablet and a desktop without a pointer, reads what was delivered, approves "
            + "one task and returns another with a reason, and the agent reads both")
    void theOwnerJudgesReportedWorkOnTheDeviceAtHand(Hand hand) throws Exception {
        String approved = reported("Approve on " + hand);
        String returned = reported("Return from " + hand);
        try (DevToolsBrowser page = page(hand)) {
            page.open(ledger.product().adminAddress() + "/tasks/detail?id=" + approved);
            assertThat(page.evaluate("location.pathname").asString()).as("without a sign-in").isEqualTo("/login");
            signIn(page, hand);
            assertDeviceShown(page, hand);

            openTask(page, hand, "Approve on " + hand);
            readDeliverable(page, hand);
            change(page, hand, "VERIFIED", "The cart shows the lower total");
            page.until("!document.querySelector('[role=dialog]')");
            assertThat(agent.state(approved)).isEqualTo("VERIFIED");

            openTask(page, hand, "Return from " + hand);
            change(page, hand, "ACTIVE", "wrong");
            page.until("document.querySelector('[role=dialog] [aria-invalid=true]')");
            assertThat(agent.state(returned)).as("after a reason that is too short").isEqualTo("COMPLETED");
            // the browser reports the refusal of the server as an error of the page: it is the one that was asked for
            page.clearObservedErrors();
            reason(page, hand, ": " + RETURNED_BECAUSE);
            press(page, hand, "button", hand.words.changeState::equals);
            page.until("!document.querySelector('[role=dialog]')");

            assertThat(agent.state(returned)).isEqualTo("ACTIVE");
            for (String task : List.of(approved, returned)) {
                assertThat(agent.history(task).valueStream().toList().getLast().path("author_id").asString()).isEqualTo("user:owner");
            }
            assertThat(agent.history(returned).valueStream().toList().getLast().path("reason").asString())
                    .isEqualTo("wrong: " + RETURNED_BECAUSE);
            assertThat(page.consoleErrors()).isEmpty();
            assertThat(page.runtimeExceptions()).isEmpty();
            assertThat(page.cspViolations()).isEmpty();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0130")
    @Test
    @DisplayName("a column that the owner moved and made wider than 1200 pixels is so again the next time, on a desktop and a tablet, "
            + "until the columns are restored")
    void theChosenColumnsAreThereTheNextTime() throws Exception {
        reported("A task in the list");
        for (Hand hand : List.of(Hand.DESKTOP, Hand.TABLET)) {
            try (DevToolsBrowser page = page(hand)) {
                page.open(ledger.product().adminAddress() + "/login");
                signIn(page, hand);
                chooseColumns(page, hand);
            }
        }
    }

    private void chooseColumns(DevToolsBrowser page, Hand hand) {
        boolean korean = hand.words == Words.KOREAN;
        String tasks = ledger.product().adminAddress() + "/tasks?project=" + SHOP;
        String settings = korean ? "열 설정" : "Column settings";
        String forward = korean ? "앞으로" : "forward";
        String restore = korean ? "기본값으로 되돌리기" : "Restore defaults";
        page.open(tasks);
        page.settleRequests();
        List<String> usual = columns(page);
        page.tap("button", name -> name.startsWith(settings));
        List<String> movers = page.names("button").stream().filter(name -> name.contains(forward)).toList();
        page.tap("button", movers.getLast()::equals);
        page.press(Key.ESCAPE);
        List<String> moved = columns(page);
        assertThat(moved).as("the columns after a move").isNotEqualTo(usual);

        String widened = moved.getFirst();
        widen(page, widened, 1400);
        assertThat(width(page, widened)).isGreaterThan(1300);
        List<String> chosen = columns(page);

        page.open(tasks);
        page.settleRequests();
        assertThat(columns(page)).as("the columns the next time").isEqualTo(chosen);
        assertThat(width(page, widened)).as("the width the next time").isGreaterThan(1300);

        page.tap("button", name -> name.startsWith(settings));
        page.tap("button", restore::equals);
        page.press(Key.ESCAPE);
        page.open(tasks);
        page.settleRequests();
        assertThat(columns(page)).isEqualTo(usual);
        assertThat(width(page, widened)).isLessThan(1300);
        assertThat(page.consoleErrors()).isEmpty();
    }

    /** The names of the resize edges of the columns, in the order of the columns: what a screen reader goes through. */
    private static List<String> columns(DevToolsBrowser page) {
        // the page draws its table after its requests: names read before that would be none
        page.until("document.querySelector('th input[type=range]') !== null");
        return page.names("slider");
    }

    private static String headOf(String edge) {
        return "[...document.querySelectorAll('input[type=range]')].find((edge) => edge.getAttribute('aria-label') === '"
                + edge.replace("'", "\\'") + "')";
    }

    private static void widen(DevToolsBrowser page, String edge, int by) {
        double x = page.evaluate(headOf(edge) + ".getBoundingClientRect().x + 12").asDouble();
        double y = page.evaluate(headOf(edge) + ".getBoundingClientRect().y + 8").asDouble();
        page.drag(x, y, x + by, y);
    }

    private static double width(DevToolsBrowser page, String edge) {
        return page.evaluate(headOf(edge) + ".closest('th').getBoundingClientRect().width").asDouble();
    }

    /** A task of the agent that is reported as done with what was delivered; answers its id. */
    private String reported(String title) {
        String task = agent.does(Unit.TASK.saveTool(), Session.with(Unit.TASK.fields(),
                Map.of("title", title, "project_id", SHOP, "reason", Session.REASON))).path("id").asString();
        agent.delivers(Unit.TASK, task, Map.of("attachment_id", agent.evidence(), "summary", DELIVERED)).data();
        return task;
    }

    private static DevToolsBrowser page(Hand hand) throws Exception {
        DevToolsBrowser page = BROWSER.get().page(hand.width, hand.height);
        page.setViewport(hand.width, hand.height, hand.device);
        page.setLanguage(hand.locale, hand.locale + "," + hand.locale.substring(0, 2) + ";q=0.9");
        return page;
    }

    private static void press(DevToolsBrowser page, Hand hand, String role, Predicate<String> name) {
        if (hand == Hand.DESKTOP) {
            page.tabTo(role, name);
            page.press(Key.ENTER);
        } else {
            page.tap(role, name);
        }
    }

    private static void write(DevToolsBrowser page, Hand hand, Predicate<String> field, String text) {
        if (hand == Hand.DESKTOP) {
            page.tabTo("textbox", field);
        } else {
            page.tap("textbox", field);
        }
        page.type(text);
    }

    private void signIn(DevToolsBrowser page, Hand hand) {
        write(page, hand, name -> name.startsWith(hand.words.token), ledger.product().adminToken());
        if (hand == Hand.DESKTOP) {
            page.press(Key.ENTER);
        } else {
            page.tap("button", name -> name.startsWith(hand == Hand.TABLET ? "로그인" : "Sign in"));
        }
        page.until("location.pathname !== '/login'");
        page.settleRequests();
    }

    /** What tells the three devices apart on the screen: the bar at the bottom, the button of the menu, the menu at the side. */
    private static void assertDeviceShown(DevToolsBrowser page, Hand hand) {
        assertThat(page.names("button").contains(hand.words.menu)).as("the menu of the bottom bar").isEqualTo(hand == Hand.PHONE);
        assertThat(page.names("button").contains(hand.words.openMenu)).as("the button of the menu").isEqualTo(hand == Hand.TABLET);
        assertThat(page.names("navigation").contains(hand.words.mainNav)).as("the menu at the side").isEqualTo(hand == Hand.DESKTOP);
    }

    private void openTask(DevToolsBrowser page, Hand hand, String title) {
        page.open(ledger.product().adminAddress() + "/tasks?project=" + SHOP);
        page.settleRequests();
        press(page, hand, "link", name -> name.contains(title));
        page.until("location.pathname === '/tasks/detail'");
        page.settleRequests();
    }

    private static void readDeliverable(DevToolsBrowser page, Hand hand) {
        if (hand == Hand.DESKTOP) {
            page.tabTo("tab", "Content"::equals);
            page.press(Key.ARROW_RIGHT);
            page.press(Key.ENTER);
        } else {
            page.tap("tab", name -> name.startsWith(hand.words.deliverables));
        }
        page.until("document.querySelector('main').innerText.includes('" + DELIVERED + "')");
    }

    private static void change(DevToolsBrowser page, Hand hand, String state, String reason) {
        press(page, hand, "button", hand.words.changeState::equals);
        page.until("document.querySelector('[role=dialog] select')");
        Predicate<String> choice = name -> name.startsWith(hand.words.newState);
        if (hand == Hand.DESKTOP) {
            page.tabTo("combobox", choice);
        } else {
            page.focus("combobox", choice);
        }
        int states = page.evaluate("document.activeElement.options.length").asInt();
        for (int step = 0; step < states && !state.equals(page.evaluate("document.activeElement.value").asString()); step++) {
            page.press(Key.ARROW_DOWN);
        }
        assertThat(page.evaluate("document.activeElement.value").asString()).isEqualTo(state);
        reason(page, hand, reason);
        press(page, hand, "button", hand.words.changeState::equals);
    }

    private static void reason(DevToolsBrowser page, Hand hand, String text) {
        write(page, hand, name -> name.startsWith(hand.words.reason), text);
    }
}
