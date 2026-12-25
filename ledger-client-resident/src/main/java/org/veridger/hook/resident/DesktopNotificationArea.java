// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident;

import java.awt.AWTException;
import java.awt.SystemTray;
import java.awt.TrayIcon;
import java.io.IOException;
import java.nio.file.Path;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.veridger.files.FileKind;
import org.veridger.hook.keys.KeyStoreProperties;

/**
 * The notification area of the desktop of Windows. The JDK removes the icon when the process ends, and adds it again when the
 * taskbar starts later than the program or anew ({@link SystemTray}).
 *
 * <p>The desktops of the other systems are left alone, also where they have such an area. The desktop of Linux is a connection to
 * an X server, and the library of X ends the whole process when that connection breaks (a logout, the end of an SSH session): the
 * program must outlive the session that started it. On macOS a program that opens the desktop gets a place in the Dock. The JDK
 * opens the desktop to answer whether there is an area, so the question before it is whether the home folder is on a volume of
 * Windows.
 */
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
final class DesktopNotificationArea implements NotificationArea {

    private final KeyStoreProperties home;

    @Override
    public boolean show(String text) throws AWTException, IOException {
        if (FileKind.of(Path.of(home.userHome())) != FileKind.ACL || !SystemTray.isSupported()) {
            return false;
        }
        TrayIcon icon = new TrayIcon(ProductIcon.image(), text);
        icon.setImageAutoSize(true);
        SystemTray.getSystemTray().add(icon);
        return true;
    }
}
