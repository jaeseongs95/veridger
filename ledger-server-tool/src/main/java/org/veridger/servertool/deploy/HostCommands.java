// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

/**
 * Injectable boundary for launching external host commands from deployment, installation, and host-update workflows.
 *
 * <p>Implementations pass argument lists directly without shell interpolation, remove requested environment variable
 * prefixes case-insensitively, bound captured output in memory, and terminate the full child process tree on timeout
 * or interruption.
 */
@FunctionalInterface
public interface HostCommands {

    /**
     * Executes the process described by {@code spec} and returns its bounded outcome.
     *
     * @throws IOException when the process cannot be started or redirected streams fail
     * @throws InterruptedException when the calling thread is interrupted while waiting (the child tree is terminated)
     */
    CommandResult run(CommandSpec spec) throws IOException, InterruptedException;

    /**
     * Specification of a single subprocess invocation.
     *
     * @param arguments executable and arguments passed verbatim without shell interpretation
     * @param workingDirectory working directory for the child process
     * @param environmentOverrides variables set in the child environment after prefix stripping (case-insensitive)
     * @param strippedEnvPrefixes uppercase prefixes of inherited environment variables to remove before overrides
     * @param timeout maximum duration to wait before terminating the child process tree
     * @param maxOutputBytes maximum number of bytes retained from each captured stream (stdout and stderr)
     * @param logFile optional file receiving merged stdout and stderr; when {@code null}, streams are captured in memory
     * @param stdinFile optional file connected to the child process standard input
     */
    record CommandSpec(
            List<String> arguments,
            Path workingDirectory,
            Map<String, String> environmentOverrides,
            Set<String> strippedEnvPrefixes,
            Duration timeout,
            long maxOutputBytes,
            @Nullable Path logFile,
            @Nullable Path stdinFile) {

        /**
         * Environment variables that put code of the caller's choice into any program. {@code LD_LIBRARY_PATH} is none of them: the
         * operator of a host can need it for a {@code pg_dump} that is installed in a folder of its own.
         */
        public static final Set<String> INJECTION_PREFIXES = Set.of("LD_PRELOAD", "LD_AUDIT", "DYLD_INSERT_LIBRARIES");

        /** Environment variables through which JVM options or classes can be injected into child Java processes. */
        public static final Set<String> JAVA_OPTION_PREFIXES = union(INJECTION_PREFIXES,
                Set.of("JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS", "JDK_JAVA_OPTIONS", "CLASSPATH"));

        /** Environment variable prefixes stripped before running database migration subprocesses. */
        public static final Set<String> MIGRATION_STRIPPED_PREFIXES = union(JAVA_OPTION_PREFIXES, Set.of("LEDGER_", "SPRING_"));

        static Set<String> union(Set<String> some, Set<String> others) {
            return Stream.concat(some.stream(), others.stream()).collect(Collectors.toUnmodifiableSet());
        }

        public CommandSpec {
            Objects.requireNonNull(arguments, "arguments");
            if (arguments.isEmpty()) {
                throw new IllegalArgumentException("arguments must not be empty");
            }
            for (String argument : arguments) {
                if (argument.indexOf('\0') >= 0) {
                    throw new IllegalArgumentException("command argument must not contain NUL");
                }
            }
            if (arguments.getFirst().isBlank()) {
                throw new IllegalArgumentException("executable argument must not be blank");
            }
            arguments = List.copyOf(arguments);

            Objects.requireNonNull(workingDirectory, "workingDirectory");

            Objects.requireNonNull(environmentOverrides, "environmentOverrides");
            environmentOverrides.forEach((key, value) -> {
                if (key.isBlank() || key.indexOf('=') >= 0 || key.indexOf('\0') >= 0) {
                    throw new IllegalArgumentException("environment variable name is invalid");
                }
                if (value.indexOf('\0') >= 0) {
                    throw new IllegalArgumentException("environment variable value must not contain NUL");
                }
            });
            environmentOverrides = Map.copyOf(environmentOverrides);
            // Windows takes two names that differ in case only for one variable: which value won would be left to chance
            Set<String> overriddenNames = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
            for (String key : environmentOverrides.keySet()) {
                if (!overriddenNames.add(key)) {
                    throw new IllegalArgumentException("environment variable is given twice in different case: " + key);
                }
            }

            Objects.requireNonNull(strippedEnvPrefixes, "strippedEnvPrefixes");
            Set<String> normalized = new LinkedHashSet<>();
            for (String prefix : strippedEnvPrefixes) {
                if (prefix.isBlank() || prefix.indexOf('\0') >= 0) {
                    throw new IllegalArgumentException("stripped environment prefix must not be blank or contain NUL");
                }
                normalized.add(prefix.toUpperCase(Locale.ROOT));
            }
            strippedEnvPrefixes = Set.copyOf(normalized);

            Objects.requireNonNull(timeout, "timeout");
            if (timeout.isZero() || timeout.isNegative()) {
                throw new IllegalArgumentException("timeout must be positive");
            }
            if (maxOutputBytes < 0) {
                throw new IllegalArgumentException("maxOutputBytes must not be negative");
            }
        }

        /** Builds a spec for a child Java process with JVM option injection variables stripped. */
        public static CommandSpec forJava(List<String> arguments, Path workingDirectory, Duration timeout,
                long maxOutputBytes) {
            return new CommandSpec(arguments, workingDirectory, Map.of(), JAVA_OPTION_PREFIXES,
                    timeout, maxOutputBytes, null, null);
        }

        /** Builds a spec for a migration command with application, Spring, and JVM option variables stripped. */
        public static CommandSpec forMigration(List<String> arguments, Path workingDirectory, Path stdinFile,
                Duration timeout, long maxOutputBytes, @Nullable Path logFile) {
            Objects.requireNonNull(stdinFile, "stdinFile");
            return new CommandSpec(arguments, workingDirectory, Map.of(), MIGRATION_STRIPPED_PREFIXES,
                    timeout, maxOutputBytes, logFile, stdinFile);
        }
    }

    /**
     * Outcome of a completed or timed-out host command.
     *
     * @param exitCode child process exit status, or {@code -1} when {@code timedOut} is {@code true}
     * @param stdout captured standard output (empty when redirected to a log file), bounded by {@code maxOutputBytes}
     * @param stderr captured standard error (empty when redirected to a log file), bounded by {@code maxOutputBytes}
     * @param timedOut {@code true} if the process exceeded its timeout and was terminated
     */
    record CommandResult(int exitCode, String stdout, String stderr, boolean timedOut) {

        public CommandResult {
            Objects.requireNonNull(stdout, "stdout");
            Objects.requireNonNull(stderr, "stderr");
        }

        /** Whether the command finished before its timeout with exit code zero. */
        public boolean succeeded() {
            return !timedOut && exitCode == 0;
        }
    }
}
