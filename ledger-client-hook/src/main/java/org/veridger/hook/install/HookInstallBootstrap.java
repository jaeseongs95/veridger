// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.install;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.veridger.files.PathGuards;
import tools.jackson.databind.json.JsonMapper;

/**
 * Capability-probed runtime factory that wires {@link HookInstallCommand} from plain property values supplied by
 * {@code org.veridger.hook.Main}, keeping {@code java.nio.file.Path} inside {@code org.veridger.hook.install} and
 * delegating every child process launch to {@link SystemHookAutostart}.
 */
public final class HookInstallBootstrap {

    private static final Logger LOG = LoggerFactory.getLogger(HookInstallBootstrap.class);
    private static final Duration RESIDENT_CONTROL_TIMEOUT = Duration.ofSeconds(60);
    private static final List<String> POSIX_SEARCH_DIRS = List.of("/usr/bin", "/bin", "/usr/local/bin");
    private static final List<String> USER_HOME_KEYS = List.of("HOME", "USERPROFILE", "user.home");
    private static final Pattern PATH_SPLIT = Pattern.compile(Pattern.quote(File.pathSeparator));

    private HookInstallBootstrap() {
    }

    /** Executes {@code install-hook} using values read from the host environment by {@code Main}. */
    public static int runFromHost(
            List<String> args, Map<String, String> hostValues, JsonMapper jsonMapper, HookInstallOutput output) {
        HookInstallEnvironment environment = buildEnvironment(hostValues, jsonMapper);
        return HookInstallCommand.run(args, environment, output);
    }

    static HookInstallEnvironment buildEnvironment(Map<String, String> hostValues, JsonMapper jsonMapper) {
        String userHome = USER_HOME_KEYS.stream().map(key -> valueOf(hostValues, key)).filter(value -> !value.isBlank())
                .findFirst().orElseThrow(() -> new HookInstallException("user home directory is not available"));
        Path homeDir = Path.of(userHome);
        String localAppData = valueOf(hostValues, "LOCALAPPDATA");
        String systemRoot = valueOf(hostValues, "SystemRoot");
        if (systemRoot.isBlank()) {
            systemRoot = valueOf(hostValues, "WINDIR");
        }
        List<Path> pathEntries = splitPathEntries(valueOf(hostValues, "PATH"));

        String xdgData = valueOf(hostValues, "XDG_DATA_HOME");
        Path localAppDataDir = localAppData.isBlank() ? null : Path.of(localAppData);
        Path dataDir = !xdgData.isBlank()
                ? Path.of(xdgData)
                : (localAppDataDir != null
                        ? localAppDataDir.resolve("Programs")
                        : homeDir.resolve(".local").resolve("share"));
        String xdgConfig = valueOf(hostValues, "XDG_CONFIG_HOME");
        Path configDir = !xdgConfig.isBlank() ? Path.of(xdgConfig) : homeDir.resolve(".config");
        Path defaultCliBin = localAppDataDir != null
                ? localAppDataDir.resolve("Microsoft").resolve("WindowsApps")
                : homeDir.resolve(".local").resolve("bin");

        Path javaExecutable = resolveJavaExecutable(valueOf(hostValues, "java.home"));
        boolean windowsShells = hasWindowsPowerShell(systemRoot);
        HookInstallEnvironment.CommandStyle commandStyle = windowsShells
                ? HookInstallEnvironment.CommandStyle.WINDOWS_SHELLS
                : HookInstallEnvironment.CommandStyle.POSIX_SHELL;
        HookWrapperWriter.WrapperKind wrapperKind = windowsShells
                ? HookWrapperWriter.WrapperKind.WINDOWS_CMD
                : HookWrapperWriter.WrapperKind.POSIX;

        List<Path> schedulerDirs = new ArrayList<>(POSIX_SEARCH_DIRS.stream().map(Path::of).toList());
        Path systemRootDir = systemRoot.isBlank() ? null : Path.of(systemRoot);
        if (systemRootDir != null) {
            schedulerDirs.add(systemRootDir.resolve("System32"));
        }
        schedulerDirs.addAll(pathEntries);

        return new HookInstallEnvironment(
                homeDir,
                dataDir,
                configDir,
                defaultCliBin,
                javaExecutable,
                commandStyle,
                wrapperKind,
                StandardCharsets.UTF_8,
                pathEntries,
                new SystemHookAutostart(schedulerDirs),
                new ResidentRunner(),
                (_, call, eventJson, timeout) -> SystemHookAutostart.runSmokeCommand(call, eventJson, timeout),
                jsonMapper);
    }

    private static final class ResidentRunner implements HookInstallEnvironment.ResidentControl {

        @Override
        public int stop(Path javaExecutable, Path hookJar) throws IOException, InterruptedException {
            List<String> command = List.of(javaExecutable.toString(), "-jar", hookJar.toString(), "stop");
            return SystemHookAutostart.runCommand(command, RESIDENT_CONTROL_TIMEOUT, null).exitCode();
        }

        @Override
        public int start(Path javaExecutable, List<String> jvmFlags, Path hookJar)
                throws IOException, InterruptedException {
            List<String> command = new ArrayList<>();
            command.add(javaExecutable.toString());
            command.addAll(jvmFlags);
            command.add("-jar");
            command.add(hookJar.toString());
            command.add("start");
            return SystemHookAutostart.runCommand(command, RESIDENT_CONTROL_TIMEOUT, null).exitCode();
        }
    }

    private static Path resolveJavaExecutable(String javaHome) {
        Optional<String> current = ProcessHandle.current().info().command()
                .filter(command -> !command.isBlank());
        return current.map(Path::of).orElseGet(() -> {
            Path bin = Path.of(javaHome, "bin");
            Path posix = bin.resolve("java");
            return Files.isRegularFile(posix) ? posix : bin.resolve("java.exe");
        });
    }

    /** Whether this system has PowerShell in its own folder; the PATH of a Linux on Windows names the PowerShell of its host too. */
    private static boolean hasWindowsPowerShell(String systemRoot) {
        if (systemRoot.isBlank()) {
            return false;
        }
        Path powerShell = Path.of(systemRoot, "System32", "WindowsPowerShell", "v1.0", "powershell.exe");
        return Files.isRegularFile(powerShell) && Files.isExecutable(powerShell);
    }

    /**
     * The folders that {@code PATH} names. An entry that is quoted, not absolute or no path that a command would take is left out:
     * the variable belongs to the user, and one bad entry of it must not stop the installation.
     */
    static List<Path> splitPathEntries(String rawPath) {
        if (rawPath.isBlank()) {
            return List.of();
        }
        List<Path> entries = new ArrayList<>();
        for (String piece : PATH_SPLIT.split(rawPath)) {
            if (piece.indexOf('"') < 0) {
                usableEntry(piece.strip()).ifPresent(entries::add);
            }
        }
        return List.copyOf(entries);
    }

    private static Optional<Path> usableEntry(String entry) {
        try {
            return Optional.of(PathGuards.userPath(entry)).filter(Path::isAbsolute);
        } catch (InvalidPathException unusable) {
            LOG.debug("an entry of PATH is left out", unusable);
            return Optional.empty();
        }
    }

    private static String valueOf(Map<String, String> values, String key) {
        String value = values.get(key);
        return value == null ? "" : value;
    }
}
