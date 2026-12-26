// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.veridger.servertool.deploy.HostCommands.CommandSpec;

/**
 * Runs the two child processes required by the privileged host updater, each within a time limit: a backup or a migration that
 * hangs (a lock the DDL waits for, a connection that stops after it was made) is ended, with its process tree, and reported as a
 * failure naming its log, instead of holding the update, and the service it stopped, forever.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class HostUpdateProcess {
    /** A backup asks the server and the account that its arguments name, whatever the variables of libpq say. */
    private static final Set<String> BACKUP_STRIPPED_PREFIXES = CommandSpec.union(CommandSpec.INJECTION_PREFIXES, Set.of("PG"));

    static void backup(List<String> arguments, Map<String, String> environment, Path log, Duration limit)
            throws IOException, InterruptedException {
        backup(arguments, environment, log, limit, Process::waitFor);
    }

    static void backup(List<String> arguments, Map<String, String> environment, Path log, Duration limit,
            SystemHostCommands.Waiter waiter) throws IOException, InterruptedException {
        var process = new ProcessBuilder(arguments);
        SystemHostCommands.sanitizeEnvironment(process.environment(), BACKUP_STRIPPED_PREFIXES, environment);
        execute(process, log, limit, "PostgreSQL backup failed", true, waiter);
    }

    static void migrate(List<String> arguments, Path directory, Path secret, Path log, Duration limit)
            throws IOException, InterruptedException {
        var process = new ProcessBuilder(arguments);
        process.directory(directory.toFile());
        SystemHostCommands.sanitizeEnvironment(process.environment(), CommandSpec.MIGRATION_STRIPPED_PREFIXES, Map.of());
        process.redirectInput(secret.toFile());
        execute(process, log, limit, "Database migration failed", false, Process::waitFor);
    }

    private static void execute(ProcessBuilder process, Path log, Duration limit, String error,
            boolean closeStdin, SystemHostCommands.Waiter waiter) throws IOException, InterruptedException {
        Process running = process.redirectErrorStream(true).redirectOutput(log.toFile()).start();
        if (!SystemHostCommands.awaitExit(running, limit, closeStdin, waiter)) {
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
