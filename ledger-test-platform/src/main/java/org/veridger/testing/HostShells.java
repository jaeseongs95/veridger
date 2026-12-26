// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testing;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;

/**
 * Direct executable capability probes for script and shell tests. Tests check whether the required executable
 * ({@code cmd.exe}, Windows {@code powershell.exe}, {@code /bin/sh}, or a tool on {@code PATH}) is actually present and
 * executable on this host instead of inferring host tools from file-system attribute views or OS names.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class HostShells {

    private static final Path POSIX_SH = Path.of("/bin/sh");
    private static final Path BASH = Path.of("/bin/bash");

    /** Locates an executable Windows {@code cmd.exe} on this host, if present. */
    public static Optional<Path> findCmdExe() {
        Optional<Path> comSpec = executableFile(System.getenv("ComSpec"));
        if (comSpec.isPresent()) {
            return comSpec;
        }
        String systemRoot = System.getenv("SystemRoot");
        if (systemRoot != null && !systemRoot.isBlank()) {
            Optional<Path> systemCmd = executableFile(Path.of(systemRoot, "System32", "cmd.exe"));
            if (systemCmd.isPresent()) {
                return systemCmd;
            }
        }
        return findOnPath("cmd.exe");
    }

    /** Locates an executable Windows PowerShell 5.1 ({@code powershell.exe}) on this host, if present. */
    public static Optional<Path> findPowerShellExe() {
        String systemRoot = System.getenv("SystemRoot");
        if (systemRoot != null && !systemRoot.isBlank()) {
            Optional<Path> systemPs = executableFile(
                    Path.of(systemRoot, "System32", "WindowsPowerShell", "v1.0", "powershell.exe"));
            if (systemPs.isPresent()) {
                return systemPs;
            }
        }
        return findOnPath("powershell.exe");
    }

    /** Locates {@code /bin/sh} on this host when it exists and is executable. */
    public static Optional<Path> findPosixShell() {
        return executableFile(POSIX_SH);
    }

    /** Locates {@code /bin/bash}, else the {@code sh} of {@code PATH}, which is a Bash where Git for Windows brings it. */
    public static Optional<Path> findBash() {
        return executableFile(BASH).or(() -> findOnPath("sh"));
    }

    /** True when an executable {@code cmd.exe} is available on this host. */
    public static boolean hasCmdExe() {
        return findCmdExe().isPresent();
    }

    /** True when {@code /bin/sh} exists and is executable on this host. */
    public static boolean hasPosixShell() {
        return findPosixShell().isPresent();
    }

    /**
     * Searches the host {@code PATH} using the standard {@link File#pathSeparator} delimiter for {@code name} (and
     * {@code name + ".exe"} when {@code name} does not already end with {@code .exe}).
     */
    public static Optional<Path> findOnPath(String name) {
        String pathEnv = System.getenv("PATH");
        if (pathEnv == null || pathEnv.isBlank()) {
            return Optional.empty();
        }
        List<String> suffixes = name.endsWith(".exe") ? List.of("") : List.of("", ".exe");
        for (String rawDir : pathEnv.split(Pattern.quote(File.pathSeparator))) {
            String trimmed = rawDir.strip();
            Path directory = trimmed.isEmpty() ? Path.of(".") : Path.of(trimmed);
            for (String suffix : suffixes) {
                Optional<Path> found = executableFile(directory.resolve(name + suffix));
                if (found.isPresent()) {
                    return found;
                }
            }
        }
        return Optional.empty();
    }

    private static Optional<Path> executableFile(@Nullable String path) {
        if (path == null || path.isBlank()) {
            return Optional.empty();
        }
        return executableFile(Path.of(path));
    }

    private static Optional<Path> executableFile(Path path) {
        return Files.isRegularFile(path) && Files.isExecutable(path) ? Optional.of(path) : Optional.empty();
    }
}
