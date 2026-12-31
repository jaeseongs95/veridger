// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.install;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Capability-selected boundary for registering, querying, and removing a per-user autostart entry for the hook
 * resident process without relying on shell scripts or operating-system name checks.
 */
public interface HookAutostart {

    /** Pattern enforcing safe scheduler entry identifiers: no path separators, and neither a dash nor a space in front. */
    Pattern SAFE_NAME = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9 ._-]{0,63}$");

    /** User-level scheduler discovered by probing executable availability. */
    enum SchedulerKind {
        SCHTASKS,
        SYSTEMD_USER,
        LAUNCHD,
        NONE
    }

    /**
     * Specification of a user autostart entry.
     *
     * @param name safe identifier matching {@link #SAFE_NAME}
     * @param command executable and arguments to invoke on logon
     * @param workingDirectory working directory for the entry
     * @param description human-readable entry description
     * @param definitionFile optional scheduler definition file (required when registering with {@link SchedulerKind#LAUNCHD})
     */
    record AutostartEntry(
            String name,
            List<String> command,
            Path workingDirectory,
            String description,
            @Nullable Path definitionFile) {

        public static AutostartEntry of(String name, List<String> command, Path workingDirectory, String description) {
            return new AutostartEntry(name, command, workingDirectory, description, null);
        }

        public AutostartEntry {
            validateName(name);
            Objects.requireNonNull(command, "command");
            if (command.isEmpty()) {
                throw new IllegalArgumentException("command must not be empty");
            }
            for (String argument : command) {
                Objects.requireNonNull(argument, "command argument");
                if (argument.isBlank() || containsLineBreakOrNul(argument)) {
                    throw new IllegalArgumentException("command argument must not be blank or contain control breaks");
                }
            }
            command = List.copyOf(command);
            Objects.requireNonNull(workingDirectory, "workingDirectory");
            Objects.requireNonNull(description, "description");
            if (containsLineBreakOrNul(description)) {
                throw new IllegalArgumentException("description must not contain line breaks or NUL");
            }
        }

        private static boolean containsLineBreakOrNul(String text) {
            for (int i = 0; i < text.length(); i++) {
                char c = text.charAt(i);
                if (c == '\0' || c == '\r' || c == '\n') {
                    return true;
                }
            }
            return false;
        }
    }

    /** Validates that {@code name} matches {@link #SAFE_NAME} and cannot inject options or path segments. */
    static void validateName(String name) {
        Objects.requireNonNull(name, "name");
        if (!SAFE_NAME.matcher(name).matches()) {
            throw new IllegalArgumentException("autostart entry name must match " + SAFE_NAME.pattern());
        }
    }

    /** Returns the scheduler detected on this host, or {@link SchedulerKind#NONE} when none is available. */
    SchedulerKind kind();

    /** Registers or updates the autostart entry. */
    void register(AutostartEntry entry) throws IOException, InterruptedException;

    /** Removes the autostart entry identified by {@code name}. */
    void remove(String name) throws IOException, InterruptedException;

    /** Returns {@code true} when an entry identified by {@code name} is currently registered. */
    boolean isRegistered(String name) throws IOException, InterruptedException;
}
