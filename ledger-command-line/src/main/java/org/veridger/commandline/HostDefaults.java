// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.commandline;

import java.nio.file.FileSystem;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;

/**
 * Resolves the default host settings directory placeholders ({@code /etc/<name>} on POSIX hosts,
 * {@code C:/ProgramData/<name>/etc} on Windows hosts) supplied at lowest precedence by
 * {@link HostDefaultsEnvironmentPostProcessor}. Selects the layout directly from host layout evidence (the
 * {@code ProgramData} environment property or an existing {@code C:/ProgramData} directory when {@code /etc} is absent),
 * never from OS name sniffing or file-system ACL heuristics.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class HostDefaults {

    /** The text that comes before the instance name in the settings directory of the host. */
    public static final String SETTINGS_PREFIX = "ledger.host.settings-prefix";
    /** The text that comes after the instance name in the settings directory of the host. */
    public static final String SETTINGS_SUFFIX = "ledger.host.settings-suffix";
    /** The instance the program works for; its default is the instance name of the seed. */
    public static final String INSTANCE = "ledger.secrets.instance";

    /** The directory that holds the home of every Windows instance. */
    public static final String WINDOWS_HOME_ROOT = "C:/ProgramData";
    /** The settings directory of a Windows instance below its home. */
    public static final String WINDOWS_SETTINGS = "/etc";
    /** The directory that holds the settings directory of every Linux instance. */
    public static final String LINUX_SETTINGS_ROOT = "/etc";

    /**
     * Resolves the host settings placeholders from {@code programData} (supplied by Spring's environment) and the layout
     * directories present on {@code fileSystem}.
     */
    public static Map<String, Object> settingsPlaceholders(FileSystem fileSystem, @Nullable String programData) {
        boolean hasProgramDataEnv = programData != null && !programData.isBlank();
        boolean windowsLayout = hasProgramDataEnv || hasWindowsProgramDataRoot(fileSystem);
        return settingsPlaceholders(windowsLayout);
    }

    /** Returns the settings placeholders for Windows ({@code true}) or Linux ({@code false}) installer layouts. */
    public static Map<String, Object> settingsPlaceholders(boolean windowsLayout) {
        return windowsLayout ? Map.of(SETTINGS_PREFIX, WINDOWS_HOME_ROOT + "/", SETTINGS_SUFFIX, WINDOWS_SETTINGS)
                : Map.of(SETTINGS_PREFIX, LINUX_SETTINGS_ROOT + "/", SETTINGS_SUFFIX, "");
    }

    private static boolean hasWindowsProgramDataRoot(FileSystem fileSystem) {
        Path windowsRoot = fileSystem.getPath(WINDOWS_HOME_ROOT);
        Path posixEtc = fileSystem.getPath(LINUX_SETTINGS_ROOT);
        return Files.isDirectory(windowsRoot) && !Files.isDirectory(posixEtc);
    }
}
