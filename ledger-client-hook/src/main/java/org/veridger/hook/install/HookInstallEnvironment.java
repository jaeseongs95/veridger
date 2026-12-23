// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.install;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import org.veridger.hook.Client;
import tools.jackson.databind.json.JsonMapper;

/**
 * Injected host environment, capability-detected command styles, and process seams for {@link HookInstallWorkflow}.
 * Supplying these values from the entry point keeps {@code org.veridger.hook.install} free of {@code System} and
 * {@code ProcessBuilder} calls outside {@link SystemHookAutostart}.
 */
public record HookInstallEnvironment(
        Path homeDir,
        Path dataDir,
        Path configDir,
        Path defaultCliBin,
        Path javaExecutable,
        CommandStyle commandStyle,
        HookWrapperWriter.WrapperKind wrapperKind,
        Charset wrapperCharset,
        List<Path> pathEntries,
        HookAutostart autostart,
        ResidentControl residentControl,
        SmokeRunner smokeRunner,
        JsonMapper jsonMapper) {

    public HookInstallEnvironment {
        Objects.requireNonNull(homeDir, "homeDir");
        Objects.requireNonNull(dataDir, "dataDir");
        Objects.requireNonNull(configDir, "configDir");
        Objects.requireNonNull(defaultCliBin, "defaultCliBin");
        Objects.requireNonNull(javaExecutable, "javaExecutable");
        Objects.requireNonNull(commandStyle, "commandStyle");
        Objects.requireNonNull(wrapperKind, "wrapperKind");
        Objects.requireNonNull(wrapperCharset, "wrapperCharset");
        Objects.requireNonNull(pathEntries, "pathEntries");
        pathEntries = List.copyOf(pathEntries);
        Objects.requireNonNull(autostart, "autostart");
        Objects.requireNonNull(residentControl, "residentControl");
        Objects.requireNonNull(smokeRunner, "smokeRunner");
        Objects.requireNonNull(jsonMapper, "jsonMapper");
    }

    /** The shells in which the hosts run a hook line, discovered by probing for an executable rather than checking OS names. */
    public enum CommandStyle {
        /** The program {@code sh} with the option {@code -c}, or the user's own shell. */
        POSIX_SHELL,
        /** PowerShell for Codex and {@code cmd.exe} for Antigravity. */
        WINDOWS_SHELLS
    }

    /** Seam for stopping and starting the resident hook process via {@code ledger-client-hook.jar}. */
    public interface ResidentControl {

        /** Stops any running resident hook process; returns the process exit code. */
        int stop(Path javaExecutable, Path hookJar) throws IOException, InterruptedException;

        /** Starts the resident hook process and waits until ready; returns the process exit code. */
        int start(Path javaExecutable, List<String> jvmFlags, Path hookJar) throws IOException, InterruptedException;
    }

    /** Seam for running the hook of one host during smoke verification: a program and its arguments, never a command line. */
    @FunctionalInterface
    public interface SmokeRunner {

        SmokeResult run(Client client, List<String> call, String eventJson, Duration timeout)
                throws IOException, InterruptedException;
    }

    /** Captured outcome of running a smoke test command for one host. */
    public record SmokeResult(int exitCode, String stdout, String stderr) {

        public SmokeResult {
            Objects.requireNonNull(stdout, "stdout");
            Objects.requireNonNull(stderr, "stderr");
        }
    }
}
