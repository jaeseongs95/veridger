// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/**
 * Runs the two child processes required by the privileged host updater, each within a time limit: a backup or a migration that
 * hangs (a lock the DDL waits for, a connection that stops after it was made) is ended, with its process tree, and reported as a
 * failure naming its log, instead of holding the update, and the service it stopped, forever.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class HostUpdateProcess {
    private static final Set<String> JAVA_OPTIONS = Set.of("JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS", "JDK_JAVA_OPTIONS");

    static void backup(List<String> arguments, Map<String, String> environment, Path log, Duration limit)
            throws IOException, InterruptedException {
        backup(arguments, environment, log, limit, Process::waitFor);
    }

    static void backup(List<String> arguments, Map<String, String> environment, Path log, Duration limit,
            SystemHostCommands.Waiter waiter) throws IOException, InterruptedException {
        var process = new ProcessBuilder(arguments);
        process.environment().keySet().removeIf(key -> key.toUpperCase(Locale.ROOT).startsWith("PG"));
        process.environment().putAll(environment);
        execute(process, log, limit, "PostgreSQL backup failed", waiter);
    }

    static void migrate(List<String> arguments, Path directory, Path secret, Path log, Duration limit)
            throws IOException, InterruptedException {
        var process = new ProcessBuilder(arguments);
        process.directory(directory.toFile());
        process.environment().keySet().removeIf(key -> {
            String name = key.toUpperCase(Locale.ROOT);
            return name.startsWith("LEDGER_") || name.startsWith("SPRING_") || JAVA_OPTIONS.contains(name);
        });
        process.redirectInput(secret.toFile());
        execute(process, log, limit, "Database migration failed", Process::waitFor);
    }

    private static void execute(ProcessBuilder process, Path log, Duration limit, String error,
            SystemHostCommands.Waiter waiter) throws IOException, InterruptedException {
        Process running = process.redirectErrorStream(true).redirectOutput(log.toFile()).start();
        if (!SystemHostCommands.awaitExit(running, limit, false, waiter)) {
            throw new IOException(error + ": it did not finish within " + describe(limit) + " and was ended (see " + log + ")");
        }
        if (running.exitValue() != 0) {
            throw new IOException(error + " (see " + log + ")");
        }
    }

    private static String describe(Duration limit) {
        return limit.toMinutes() >= 1 && limit.toSecondsPart() == 0 ? limit.toMinutes() + " minutes" : limit.toMillis() + " ms";
    }
}
