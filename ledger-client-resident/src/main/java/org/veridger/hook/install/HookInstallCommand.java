// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.install;

import java.io.IOException;
import java.nio.file.InvalidPathException;
import java.util.List;
import java.util.Objects;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/**
 * Thin CLI entrypoint for {@code install-hook}, designed to run before Spring Boot initialization in
 * {@code org.veridger.hook.Main} without adding startup cost to normal hook invocations.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class HookInstallCommand {

    /** Subcommand name recognized by {@code org.veridger.hook.Main}. */
    public static final String COMMAND = "install-hook";

    private static final int EXIT_OK = 0;
    private static final int EXIT_FAILED = 1;
    private static final int EXIT_USAGE = 2;

    /**
     * Parses options after {@code install-hook} and executes {@link HookInstallWorkflow}.
     *
     * @param args arguments following {@link #COMMAND}
     * @param env host environment and capability-detected process seams
     * @param output stdout and stderr sinks
     * @return process exit code ({@code 0} on success or help, {@code 2} on option errors, {@code 1} on failure)
     */
    public static int run(List<String> args, HookInstallEnvironment env, HookInstallOutput output) {
        Objects.requireNonNull(args, "args");
        Objects.requireNonNull(env, "env");
        Objects.requireNonNull(output, "output");

        HookInstallOptions options;
        try {
            options = HookInstallOptions.parse(args);
        } catch (HookInstallException invalid) {
            output.stderr("install-hook: " + invalid.getMessage());
            output.stderr(HookInstallOptions.USAGE);
            return EXIT_USAGE;
        }
        if (options.help()) {
            output.stdout(HookInstallOptions.USAGE);
            return EXIT_OK;
        }
        try {
            HookInstallWorkflow.execute(options, env, output);
            return EXIT_OK;
        } catch (HookInstallException | IOException | InvalidPathException failure) {
            output.stderr("install-hook: " + failure.getMessage());
            return EXIT_FAILED;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            output.stderr("install-hook: interrupted");
            return EXIT_FAILED;
        }
    }
}
