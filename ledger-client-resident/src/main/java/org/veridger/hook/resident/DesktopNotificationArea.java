// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident;

import java.awt.AWTException;
import java.awt.SystemTray;
import java.awt.TrayIcon;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.stereotype.Component;

/**
 * The notification area of the desktop, where the JDK finds one ({@link SystemTray#isSupported}). The icon is removed when the
 * application closes. The JDK adds it again when the taskbar starts later than the program or anew ({@link SystemTray}).
 *
 * <p>A program that was started in a session of its own has no desktop: {@code ResidentLauncher} starts it without a screen, so the
 * answer of the JDK is no. That is so on Linux and macOS, and the icon is one of Windows.
 */
@Component
@Slf4j
final class DesktopNotificationArea implements NotificationArea, DisposableBean {

    /** The icon that the area has. */
    private @Nullable TrayIcon shown;
    /** The application closes: an icon that came now would stay until the process ends. */
    private boolean closed;

    @Override
    public synchronized boolean show(String text, @Nullable String warning) throws AWTException {
        if (closed || !SystemTray.isSupported()) {
            return false;
        }
        TrayIcon icon = new TrayIcon(ProductIcon.image(), text);
        icon.setImageAutoSize(true);
        SystemTray.getSystemTray().add(icon);
        shown = icon;
        if (warning != null) {
            icon.displayMessage(text, warning, TrayIcon.MessageType.WARNING);
        }
        return true;
    }

    @Override
    public synchronized void destroy() {
        closed = true;
        TrayIcon icon = shown;
        if (icon != null) {
            SystemTray.getSystemTray().remove(icon);
            shown = null;
            LOG.info("the icon was removed from the notification area");
        }
    }
}
