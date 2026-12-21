// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.install;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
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

    /** Shell invocation style discovered by probing available host executables rather than checking OS names. */
    public sealed interface CommandStyle permits PosixShell, WindowsShells {
    }

    /** POSIX shell command style ({@code sh -c} with single-quoted shell words). */
    public record PosixShell() implements CommandStyle {
    }

    /**
     * Windows host shell style. Codex uses encoded PowerShell; Claude Code uses Git Bash when found or encoded
     * PowerShell otherwise; Antigravity uses {@code cmd.exe} unless paths contain {@code %} or {@code "}.
     */
    public record WindowsShells(String powerShellExecutable, @Nullable String gitBashExecutable)
            implements CommandStyle {

        public WindowsShells {
            PinnedDirs.rejectControlBreaks(powerShellExecutable, "powerShellExecutable");
            if (gitBashExecutable != null) {
                PinnedDirs.rejectControlBreaks(gitBashExecutable, "gitBashExecutable");
            }
        }
    }

    /** Seam for stopping and starting the resident hook process via {@code ledger-client-hook.jar}. */
    public interface ResidentControl {

        /** Stops any running resident hook process; returns the process exit code. */
        int stop(Path javaExecutable, Path hookJar) throws IOException, InterruptedException;

        /** Starts the resident hook process and waits until ready; returns the process exit code. */
        int start(Path javaExecutable, List<String> jvmFlags, Path hookJar) throws IOException, InterruptedException;
    }

    /** Seam for executing the stored host hook command inside the host's shell during smoke verification. */
    @FunctionalInterface
    public interface SmokeRunner {

        SmokeResult run(Client client, String storedCommand, String eventJson, Duration timeout)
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
