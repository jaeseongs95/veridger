// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident;

import java.awt.AWTError;
import java.awt.AWTException;
import java.text.MessageFormat;
import java.util.Locale;
import java.util.ResourceBundle;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Component;
import org.veridger.attestation.ProductVersion;

/**
 * Lets the person at the PC see that the program runs: an icon in the notification area with the name and the version. The
 * program works the same without it, so nothing waits for the desktop and no failure of it goes further than the log: a desktop without
 * an area, a screen, a toolkit or the native library of one. Any other error is one of the program and is not hidden.
 */
@Component
@Slf4j
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
final class TrayNotice {

    private static final ResourceBundle.Control NO_OTHER_LANGUAGE =
            ResourceBundle.Control.getNoFallbackControl(ResourceBundle.Control.FORMAT_PROPERTIES);

    private final NotificationArea area;
    @Qualifier("trayExecutor")
    private final TaskExecutor executor;

    /**
     * Asks for the icon and returns at once.
     *
     * @param agentsAreCutOff whether the agents of this PC have lost their connection, which only the user can make again
     */
    void show(boolean agentsAreCutOff) {
        executor.execute(() -> ask(agentsAreCutOff));
    }

    private void ask(boolean agentsAreCutOff) {
        Locale language = Locale.getDefault(Locale.Category.DISPLAY);
        String text = text(language);
        try {
            if (area.show(text, agentsAreCutOff ? texts(language).getString("agents-cut-off") : null)) {
                LOG.info("the icon was given to the notification area: {}", text);
            } else {
                LOG.info("there is no notification area for the icon of the program");
            }
        } catch (AWTException | UnsupportedOperationException | AWTError | UnsatisfiedLinkError failure) {
            LOG.warn("the program runs without its icon in the notification area", failure);
        }
    }

    /** What the icon says to a user of this language: Korean, or English for every other one. */
    static String text(Locale language) {
        return MessageFormat.format(texts(language).getString("running"), ProductVersion.current().text());
    }

    private static ResourceBundle texts(Locale language) {
        return ResourceBundle.getBundle("messages/tray", language, NO_OTHER_LANGUAGE);
    }
}
