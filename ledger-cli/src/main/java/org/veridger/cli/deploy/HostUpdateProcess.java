// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.deploy;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Runs the two child processes required by the privileged host updater, each within a time limit: a backup or a migration that
 * hangs (a lock the DDL waits for, a connection that stops after it was made) is ended, with its process tree, and reported as a
 * failure naming its log, instead of holding the update, and the service it stopped, forever.
 */
final class HostUpdateProcess {
    private static final Set<String> JAVA_OPTIONS = Set.of("JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS", "JDK_JAVA_OPTIONS");
    /** How long a child asked to end is given before it is ended forcibly. */
    private static final Duration GRACE = Duration.ofSeconds(10);

    private HostUpdateProcess() {
    }

    /** Waits for a running child up to {@code limit}; returns {@code false} when the limit expires. */
    @FunctionalInterface
    interface Waiter {
        boolean await(Process running, Duration limit) throws IOException, InterruptedException;
    }

    static void backup(List<String> arguments, Map<String, String> environment, Path log, Duration limit)
            throws IOException, InterruptedException {
        backup(arguments, environment, log, limit,
                (running, time) -> running.waitFor(time.toMillis(), TimeUnit.MILLISECONDS));
    }

    static void backup(List<String> arguments, Map<String, String> environment, Path log, Duration limit, Waiter waiter)
            throws IOException, InterruptedException {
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
        execute(process, log, limit, "Database migration failed",
                (running, time) -> running.waitFor(time.toMillis(), TimeUnit.MILLISECONDS));
    }

    private static void execute(ProcessBuilder process, Path log, Duration limit, String error, Waiter waiter)
            throws IOException, InterruptedException {
        Process running = process.redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try {
            if (!waiter.await(running, limit)) {
                // the finally below ends it, with what it started
                throw new IOException(error + ": it did not finish within " + describe(limit) + " and was ended (see " + log + ")");
            }
            if (running.exitValue() != 0) {
                throw new IOException(error + " (see " + log + ")");
            }
        } finally {
            if (running.isAlive()) {
                end(running);
            }
        }
    }

    /**
     * Asks the child and what it started to end, then ends what is left after the grace. An interrupt does not stop the end: what
     * is left is then ended forcibly at once, and the interrupt is kept for the caller, so the failure that made the child end is
     * the one that is reported.
     */
    private static void end(Process running) {
        Set<ProcessHandle> tree = new LinkedHashSet<>(running.descendants().toList());
        tree.forEach(ProcessHandle::destroy);
        running.destroy();
        boolean interrupted = false;
        try {
            if (!running.waitFor(GRACE.toMillis(), TimeUnit.MILLISECONDS)) {
                tree.addAll(running.descendants().toList());
                running.destroyForcibly();
            }
        } catch (InterruptedException stop) {
            Thread.currentThread().interrupt();
            interrupted = true;
            tree.addAll(running.descendants().toList());
            running.destroyForcibly();
        }
        tree.addAll(running.descendants().toList());
        tree.stream().filter(ProcessHandle::isAlive).forEach(ProcessHandle::destroyForcibly);
        if (!interrupted) {
            try {
                running.waitFor(GRACE.toMillis(), TimeUnit.MILLISECONDS);
            } catch (InterruptedException stop) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static String describe(Duration limit) {
        return limit.toMinutes() >= 1 && limit.toSecondsPart() == 0 ? limit.toMinutes() + " minutes" : limit.toMillis() + " ms";
    }
}
