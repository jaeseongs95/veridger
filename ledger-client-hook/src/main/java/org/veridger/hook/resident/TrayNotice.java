// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident;

import java.awt.AWTError;
import java.awt.AWTException;
import java.awt.HeadlessException;
import java.io.IOException;
import java.text.MessageFormat;
import java.util.Locale;
import java.util.ResourceBundle;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.veridger.attestation.ProductVersion;

/**
 * Lets the person at the PC see that the program runs: an icon in the notification area with the name and the version. The
 * program works the same without it, so nothing waits for the desktop and no failure of it goes further than the log.
 */
@Component
@Slf4j
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
final class TrayNotice {

    private static final ResourceBundle.Control NO_OTHER_LANGUAGE =
            ResourceBundle.Control.getNoFallbackControl(ResourceBundle.Control.FORMAT_PROPERTIES);

    private final NotificationArea area;

    /** Asks for the icon and returns at once. */
    void show() {
        // a thread of its own: the desktop takes long to open and may hang. As a daemon it does not keep the process either.
        Thread.ofPlatform().daemon().name("tray-notice").start(this::ask);
    }

    private void ask() {
        String text = text(Locale.getDefault(Locale.Category.DISPLAY));
        try {
            if (area.show(text)) {
                LOG.info("the icon was given to the notification area: {}", text);
            } else {
                LOG.info("there is no notification area for the icon of the program");
            }
        } catch (AWTException | IOException | HeadlessException | AWTError | LinkageError failure) {
            LOG.warn("the program runs without its icon in the notification area", failure);
        }
    }

    /** What the icon says to a user of this language: Korean, or English for every other one. */
    static String text(Locale language) {
        return MessageFormat.format(ResourceBundle.getBundle("messages/tray", language, NO_OTHER_LANGUAGE).getString("running"),
                ProductVersion.current().text());
    }
}
