// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident;

import java.awt.AWTException;
import org.jspecify.annotations.Nullable;

/** The place of the desktop that shows the small icons of the programs that run; a test gives one of its own. */
@FunctionalInterface
interface NotificationArea {

    /**
     * Shows the icon of the program with this text until the process ends.
     *
     * @param warning what the user has to know at once, or {@code null}
     * @return false if the program has no such place here
     */
    boolean show(String text, @Nullable String warning) throws AWTException;
}
