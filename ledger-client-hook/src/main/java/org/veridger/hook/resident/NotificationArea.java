// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident;

import java.awt.AWTException;
import java.io.IOException;

/** The place of the desktop that shows the small icons of the programs that run; a test gives one of its own. */
@FunctionalInterface
interface NotificationArea {

    /**
     * Shows the icon of the program with this text until the process ends.
     *
     * @return false if the program has no such place here
     */
    boolean show(String text) throws AWTException, IOException;
}
