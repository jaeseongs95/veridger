// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.install;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.veridger.hook.Client;
import tools.jackson.databind.json.JsonMapper;

/**
 * Capability-probed runtime factory that wires {@link HookInstallCommand} from plain property values supplied by
 * {@code org.veridger.hook.Main}, keeping {@code java.nio.file.Path} inside {@code org.veridger.hook.install} and
 * delegating every child process launch to {@link SystemHookAutostart}.
 */
public final class HookInstallBootstrap {

    private static final Duration RESIDENT_CONTROL_TIMEOUT = Duration.ofSeconds(60);
    private static final List<String> POSIX_SEARCH_DIRS = List.of("/usr/bin", "/bin", "/usr/local/bin");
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
        String userHome = firstPresent(hostValues, "HOME", "USERPROFILE", "user.home");
        if (userHome.isBlank()) {
            throw new HookInstallException("user home directory is not available");
        }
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
        Optional<Path> powerShell = findPowerShell(systemRoot, pathEntries);
        HookInstallEnvironment.CommandStyle commandStyle = powerShell
                .map(ps -> (HookInstallEnvironment.CommandStyle) new HookInstallEnvironment.WindowsShells(
                        ps.toString(), findGitBash(hostValues, pathEntries)))
                .orElseGet(HookInstallEnvironment.PosixShell::new);
        HookWrapperWriter.WrapperKind wrapperKind = powerShell.map(ignored -> HookWrapperWriter.WrapperKind.WINDOWS_CMD)
                .orElse(HookWrapperWriter.WrapperKind.POSIX);

        List<Path> schedulerDirs = new ArrayList<>(POSIX_SEARCH_DIRS.stream().map(Path::of).toList());
        Path systemRootDir = systemRoot.isBlank() ? null : Path.of(systemRoot);
        if (systemRootDir != null) {
            schedulerDirs.add(systemRootDir.resolve("System32"));
        }
        schedulerDirs.addAll(pathEntries);

        String shellExecutable = firstPresent(hostValues, "SHELL");
        String cmdExecutable = systemRootDir == null ? "cmd.exe"
                : systemRootDir.resolve("System32").resolve("cmd.exe").toString();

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
                (client, storedCommand, eventJson, timeout) -> runSmoke(
                        client, storedCommand, eventJson, timeout, commandStyle, shellExecutable, cmdExecutable),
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

    private static HookInstallEnvironment.SmokeResult runSmoke(
            Client client,
            String storedCommand,
            String eventJson,
            Duration timeout,
            HookInstallEnvironment.CommandStyle commandStyle,
            String shellExecutable,
            String cmdExecutable) throws IOException, InterruptedException {
        List<String> shellCommand = switch (commandStyle) {
            case HookInstallEnvironment.PosixShell ignored -> {
                String shell = client == Client.CODEX && !shellExecutable.isBlank() ? shellExecutable : "/bin/sh";
                yield List.of(shell, "-c", storedCommand);
            }
            case HookInstallEnvironment.WindowsShells windows -> {
                if (client == Client.ANTIGRAVITY) {
                    yield List.of(cmdExecutable, "/d", "/s", "/c", storedCommand);
                }
                String gitBash = windows.gitBashExecutable();
                if (client == Client.CLAUDE && gitBash != null) {
                    yield List.of(gitBash, "-c", storedCommand);
                }
                yield List.of(windows.powerShellExecutable(), "-NoLogo", "-NoProfile", "-NonInteractive",
                        "-Command", storedCommand);
            }
        };
        return SystemHookAutostart.runSmokeCommand(shellCommand, eventJson, timeout);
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

    private static Optional<Path> findPowerShell(String systemRoot, List<Path> pathEntries) {
        if (!systemRoot.isBlank()) {
            Path candidate = Path.of(systemRoot).resolve("System32")
                    .resolve("WindowsPowerShell").resolve("v1.0").resolve("powershell.exe");
            if (Files.isRegularFile(candidate) && Files.isExecutable(candidate)) {
                return Optional.of(candidate);
            }
        }
        for (Path entry : pathEntries) {
            Path candidate = entry.resolve("powershell.exe");
            if (Files.isRegularFile(candidate) && Files.isExecutable(candidate)) {
                return Optional.of(candidate);
            }
        }
        return Optional.empty();
    }

    private static @Nullable String findGitBash(Map<String, String> hostValues, List<Path> pathEntries) {
        String configured = valueOf(hostValues, "CLAUDE_CODE_GIT_BASH_PATH");
        if (!configured.isBlank()) {
            Path candidate = Path.of(configured);
            if (Files.isRegularFile(candidate) && Files.isExecutable(candidate)) {
                return candidate.toString();
            }
        }
        for (Path entry : pathEntries) {
            Path candidate = entry.resolve("bash.exe");
            if (Files.isRegularFile(candidate) && Files.isExecutable(candidate)) {
                return candidate.toString();
            }
        }
        return null;
    }

    private static List<Path> splitPathEntries(String rawPath) {
        if (rawPath.isBlank()) {
            return List.of();
        }
        List<Path> entries = new ArrayList<>();
        for (String piece : PATH_SPLIT.split(rawPath)) {
            String trimmed = piece.strip();
            if (!trimmed.isEmpty()) {
                entries.add(Path.of(trimmed));
            }
        }
        return List.copyOf(entries);
    }

    private static String firstPresent(Map<String, String> values, String... keys) {
        for (String key : keys) {
            String value = valueOf(values, key);
            if (!value.isBlank()) {
                return value;
            }
        }
        return "";
    }

    private static String valueOf(Map<String, String> values, String key) {
        String value = values.get(key);
        return value == null ? "" : value;
    }
}
