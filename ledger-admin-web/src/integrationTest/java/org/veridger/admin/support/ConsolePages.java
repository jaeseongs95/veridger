// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.support;

import org.veridger.testing.browser.DevToolsBrowser;
import org.veridger.testing.browser.DevToolsBrowser.Device;

/** The steps of a person that the tests of the console in a browser share. */
public final class ConsolePages {

    private ConsolePages() {
    }

    /** Waits until React has drawn the page. */
    public static void drawn(DevToolsBrowser browser) {
        browser.until("document.getElementById('app').childElementCount > 0");
        browser.settle();
    }

    /** Signs in with the token as the device: a session belongs to the browser that made it. */
    public static void signIn(DevToolsBrowser browser, String base, Device device) {
        browser.setViewport(1440, 900, device);
        browser.open(base + "/login");
        drawn(browser);
        browser.evaluate("document.getElementById('token').focus()");
        browser.type(AdminTestSettings.TOKEN);
        browser.press(DevToolsBrowser.Key.ENTER);
        browser.until("location.pathname !== '/login'");
        browser.settle();
        browser.clearObservedErrors();
    }
}
