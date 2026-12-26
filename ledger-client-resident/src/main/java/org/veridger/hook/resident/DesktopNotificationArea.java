// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident;

import java.awt.AWTException;
import java.awt.SystemTray;
import java.awt.TrayIcon;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/**
 * The notification area of the desktop, where the JDK finds one ({@link SystemTray#isSupported}). The JDK removes the icon when the
 * process ends, and adds it again when the taskbar starts later than the program or anew ({@link SystemTray}).
 *
 * <p>A program that was started in a session of its own has no desktop: {@code ResidentLauncher} starts it without a screen, so the
 * answer of the JDK is no. That is so on Linux and macOS, and the icon is one of Windows.
 */
@Component
final class DesktopNotificationArea implements NotificationArea {

    @Override
    public boolean show(String text, @Nullable String warning) throws AWTException {
        if (!SystemTray.isSupported()) {
            return false;
        }
        TrayIcon icon = new TrayIcon(ProductIcon.image(), text);
        icon.setImageAutoSize(true);
        SystemTray.getSystemTray().add(icon);
        if (warning != null) {
            icon.displayMessage(text, warning, TrayIcon.MessageType.WARNING);
        }
        return true;
    }
}
