// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.install;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.veridger.files.FileModes;
import org.veridger.files.PinnedDirectory;
import org.veridger.hook.Client;
import org.veridger.hook.install.HookAutostart.AutostartEntry;
import org.veridger.hook.install.HookAutostart.SchedulerKind;
import org.veridger.hook.install.HookInstallEnvironment.CommandStyle;
import org.veridger.hook.install.HookInstallEnvironment.PosixShell;
import org.veridger.hook.install.HookInstallEnvironment.SmokeResult;
import org.veridger.hook.install.HookInstallEnvironment.WindowsShells;

/**
 * Orchestrates the post-verification steps of client hook installation: placing jars safely into versioned folders,
 * stopping any running resident, merging host JSON configs with backups, starting the resident, managing login
 * autostart, installing the {@code ledger-cli} launcher wrapper, and running live smoke checks against the exact
 * stored hook commands.
 */
public final class HookInstallWorkflow {

    /** Name of the light client jar executed by host hooks. */
    public static final String HOOK_JAR_NAME = "ledger-client-hook.jar";

    /** Name of the resident Spring Boot jar placed beside the light client jar. */
    public static final String RESIDENT_JAR_NAME = "ledger-hook-resident.jar";

    /** Name of the optional CLI jar placed under {@code veridger-cli/<tag>/}. */
    public static final String CLI_JAR_NAME = "ledger-cli.jar";

    /** JVM startup flags passed to {@code java -jar ledger-client-hook.jar start}. */
    public static final List<String> JVM_FLAGS = List.of(
            "-XX:+UseSerialGC", "-XX:TieredStopAtLevel=1", "-XX:-UsePerfData", "-Xlog:disable");

    private static final long MAX_JAR_BYTES = 128L * 1024 * 1024;
    private static final Duration SMOKE_TIMEOUT = Duration.ofSeconds(120);
    private static final String FLAT_SMOKE_EVENT =
            "{\"hook_event_name\":\"PreToolUse\",\"session_id\":\"install-smoke\","
                    + "\"tool_name\":\"mcp__veridger__ledger_ledger_whoami\",\"tool_input\":{}}";
    private static final String ANTIGRAVITY_SMOKE_EVENT =
            "{\"conversationId\":\"install-smoke\","
                    + "\"toolCall\":{\"name\":\"mcp:veridger:ledger_whoami\",\"args\":{}}}";

    private HookInstallWorkflow() {
    }

    /** Outcome of a completed installation. */
    public record InstallResult(
            String status,
            Path hookJar,
            Path residentJar,
            @Nullable Path cliJar,
            @Nullable Path cliWrapper,
            List<Path> updatedConfigs,
            List<String> warnings) {

        public InstallResult {
            Objects.requireNonNull(status, "status");
            Objects.requireNonNull(hookJar, "hookJar");
            Objects.requireNonNull(residentJar, "residentJar");
            Objects.requireNonNull(updatedConfigs, "updatedConfigs");
            Objects.requireNonNull(warnings, "warnings");
            updatedConfigs = List.copyOf(updatedConfigs);
            warnings = List.copyOf(warnings);
        }
    }

    /** Runs the full post-verification installation workflow and emits progress and diagnostics via {@code output}. */
    public static InstallResult execute(
            HookInstallOptions options, HookInstallEnvironment env, HookInstallOutput output)
            throws IOException, InterruptedException {
        Objects.requireNonNull(options, "options");
        Objects.requireNonNull(env, "env");
        Objects.requireNonNull(output, "output");

        Path jarsDir = options.jarsDir();
        if (jarsDir == null) {
            throw new HookInstallException("--jars=<dir> is required for install-hook");
        }
        String tag = options.installTag();
        Path javaExe = (options.javaExecutable() != null ? options.javaExecutable() : env.javaExecutable())
                .toAbsolutePath().normalize();
        Path homeDir = (options.homeDir() != null ? options.homeDir() : env.homeDir())
                .toAbsolutePath().normalize();
        Path dataDir = (options.dataDir() != null ? options.dataDir() : env.dataDir())
                .toAbsolutePath().normalize();
        Path configDir = (options.configDir() != null ? options.configDir() : env.configDir())
                .toAbsolutePath().normalize();
        Path cliBin = (options.cliBin() != null ? options.cliBin() : env.defaultCliBin())
                .toAbsolutePath().normalize();

        Path hookDestDir = dataDir.resolve("veridger-hook").resolve(tag);
        Path hookJarDest = hookDestDir.resolve(HOOK_JAR_NAME);
        Path residentJarDest = hookDestDir.resolve(RESIDENT_JAR_NAME);
        List<String> warnings = new ArrayList<>();

        boolean hasCliJar = placeHookJars(jarsDir, hookDestDir, javaExe, hookJarDest, env, warnings, output);

        HookConfigMerger merger = new HookConfigMerger(env.jsonMapper());
        List<Path> updatedConfigs = mergeConfigs(options, env, merger, homeDir, javaExe, hookJarDest, output);

        startResident(env, homeDir, hookDestDir, javaExe, hookJarDest, updatedConfigs, output);

        configureAutostart(options, env, homeDir, configDir, hookDestDir, javaExe, hookJarDest, warnings, output);

        Path cliJarDest = null;
        Path cliWrapperPath = null;
        if (options.installCli()) {
            if (hasCliJar) {
                Path cliDestDir = dataDir.resolve("veridger-cli").resolve(tag);
                cliJarDest = placeCliJar(jarsDir, cliDestDir);
                HookWrapperWriter.WriteResult written = HookWrapperWriter.write(
                        env.wrapperKind(), env.wrapperCharset(), cliBin, tag, javaExe, cliJarDest);
                cliWrapperPath = written.path();
                if (written.backedUpExisting()) {
                    output.stdout("install-hook: kept unrecognized existing file as " + cliWrapperPath + ".backup.");
                }
                output.stdout("install-hook: installed ledger-cli command (" + cliWrapperPath
                        + ", runs " + cliJarDest + ").");
                if (!isOnPath(cliBin, env.pathEntries())) {
                    warn(warnings, output,
                            cliBin + " is not on your PATH: add it to PATH to run ledger-cli by name.");
                }
            } else {
                output.stdout("install-hook: no " + CLI_JAR_NAME + " in " + jarsDir
                        + ": the ledger-cli command is not installed.");
            }
        }

        String status;
        if (options.smoke()) {
            runSmokeChecks(options, env, merger, homeDir);
            status = "verified";
            output.stdout("install-hook: verified (" + hookJarDest + ").");
        } else {
            status = "installed";
            output.stdout("install-hook: installed (" + hookJarDest + ", smoke check skipped).");
        }
        output.stdout("install-hook: print the host key with: \"" + javaExe + "\" -jar \"" + hookJarDest
                + "\" host-key <server>");
        if (options.hosts().contains(Client.CODEX)) {
            output.stdout("install-hook: if you use Codex, run /hooks in Codex to review and trust the updated hook.");
        }
        return new InstallResult(
                status, hookJarDest, residentJarDest, cliJarDest, cliWrapperPath, updatedConfigs, warnings);
    }

    private static boolean placeHookJars(
            Path jarsDir,
            Path hookDestDir,
            Path javaExe,
            Path hookJarDest,
            HookInstallEnvironment env,
            List<String> warnings,
            HookInstallOutput output) throws IOException, InterruptedException {
        boolean hasCliJar;
        Path absoluteSource = jarsDir.toAbsolutePath();
        try (PinnedDirectory source = PinnedDirs.openExisting(absoluteSource)) {
            if (!source.isRegularFile(HOOK_JAR_NAME)) {
                throw new HookInstallException(HOOK_JAR_NAME + " not found in " + jarsDir);
            }
            if (!source.isRegularFile(RESIDENT_JAR_NAME)) {
                throw new HookInstallException(RESIDENT_JAR_NAME + " not found in " + jarsDir);
            }
            hasCliJar = source.isRegularFile(CLI_JAR_NAME);

            try (PinnedDirectory dest = PinnedDirs.openOrCreate(hookDestDir)) {
                if (dest.isRegularFile(HOOK_JAR_NAME)) {
                    tryStopResident(env, javaExe, hookJarDest, warnings, output);
                }
                tryStopResident(env, javaExe, absoluteSource.resolve(HOOK_JAR_NAME), warnings, output);

                copyPinnedJar(source, dest, HOOK_JAR_NAME);
                copyPinnedJar(source, dest, RESIDENT_JAR_NAME);
            }
        }
        FileModes.apply(hookDestDir.resolve(HOOK_JAR_NAME), FileModes.WORLD_READABLE);
        FileModes.apply(hookDestDir.resolve(RESIDENT_JAR_NAME), FileModes.WORLD_READABLE);
        return hasCliJar;
    }

    private static Path placeCliJar(Path jarsDir, Path cliDestDir) throws IOException {
        Path cliJarDest = cliDestDir.resolve(CLI_JAR_NAME);
        try (PinnedDirectory source = PinnedDirs.openExisting(jarsDir.toAbsolutePath());
                PinnedDirectory dest = PinnedDirs.openOrCreate(cliDestDir)) {
            if (!source.isRegularFile(CLI_JAR_NAME)) {
                throw new HookInstallException(CLI_JAR_NAME + " disappeared from " + jarsDir);
            }
            copyPinnedJar(source, dest, CLI_JAR_NAME);
        }
        FileModes.apply(cliJarDest, FileModes.WORLD_READABLE);
        return cliJarDest;
    }

    private static void copyPinnedJar(PinnedDirectory source, PinnedDirectory dest, String jarName)
            throws IOException {
        byte[] content = source.readAllBytes(jarName, MAX_JAR_BYTES);
        dest.writeAtomic(jarName, content);
    }

    private static void tryStopResident(
            HookInstallEnvironment env,
            Path javaExe,
            Path jarPath,
            List<String> warnings,
            HookInstallOutput output) throws InterruptedException {
        try {
            int exitCode = env.residentControl().stop(javaExe, jarPath);
            if (exitCode != 0) {
                warn(warnings, output,
                        "could not stop existing resident hook via " + jarPath + " (exit code " + exitCode + ")");
            }
        } catch (IOException stopFailure) {
            warn(warnings, output, "could not stop existing resident hook: " + stopFailure.getMessage());
        }
    }

    private static List<Path> mergeConfigs(
            HookInstallOptions options,
            HookInstallEnvironment env,
            HookConfigMerger merger,
            Path homeDir,
            Path javaExe,
            Path hookJarDest,
            HookInstallOutput output) throws IOException {
        List<Path> updated = new ArrayList<>();
        for (Client client : options.hosts()) {
            Path configPath = configPathFor(homeDir, client);
            String command = buildHookCommand(env.commandStyle(), javaExe, hookJarDest, client);
            merger.mergeHostConfig(configPath, client, command);
            updated.add(configPath);
            output.stdout("Updated " + client.argument() + " hook config: " + configPath);
        }
        return updated;
    }

    private static String buildHookCommand(CommandStyle style, Path javaExe, Path hookJarDest, Client client) {
        String java = javaExe.toString();
        String jar = hookJarDest.toString();
        return switch (style) {
            case PosixShell ignored -> HookConfigMerger.posixHookCommand(java, jar, client);
            case WindowsShells windows -> switch (client) {
                case CODEX -> HookConfigMerger.powerShellEncodedHookCommand(
                        windows.powerShellExecutable(), java, jar, Client.CODEX);
                case CLAUDE -> windows.gitBashExecutable() != null
                        ? HookConfigMerger.gitBashHookCommand(java, jar, Client.CLAUDE)
                        : HookConfigMerger.powerShellEncodedHookCommand(
                                windows.powerShellExecutable(), java, jar, Client.CLAUDE);
                case ANTIGRAVITY -> HookConfigMerger.antigravityWindowsHookCommand(
                        windows.powerShellExecutable(), java, jar);
            };
        };
    }

    private static void startResident(
            HookInstallEnvironment env,
            Path homeDir,
            Path hookDestDir,
            Path javaExe,
            Path hookJarDest,
            List<Path> updatedConfigs,
            HookInstallOutput output) throws IOException, InterruptedException {
        int exitCode = env.residentControl().start(javaExe, JVM_FLAGS, hookJarDest);
        if (exitCode == 0) {
            return;
        }
        output.stderr("install-hook: the resident hook program could not be started (exit code " + exitCode + ").");
        output.stderr("install-hook: done before the failure: hook jars installed in " + hookDestDir
                + ", host configs updated:");
        for (Path config : updatedConfigs) {
            output.stderr("  " + config);
        }
        output.stderr("install-hook: not done: login autostart, ledger-cli command and smoke check.");
        output.stderr("install-hook: check resident.log under " + homeDir.resolve(".veridger").resolve("resident")
                + " and rerun install-hook with the same options.");
        throw new HookInstallException(
                "the resident hook program could not be started (exit code " + exitCode + ")");
    }

    private static void configureAutostart(
            HookInstallOptions options,
            HookInstallEnvironment env,
            Path homeDir,
            Path configDir,
            Path hookDestDir,
            Path javaExe,
            Path hookJarDest,
            List<String> warnings,
            HookInstallOutput output) throws InterruptedException {
        HookAutostart autostart = env.autostart();
        SchedulerKind kind = autostart.kind();
        if (options.autostart()) {
            if (kind == SchedulerKind.NONE) {
                warn(warnings, output,
                        "no supported user autostart scheduler is available: the resident hook program is not "
                                + "registered to start at login.");
                return;
            }
            try {
                Path definitionFile = switch (kind) {
                    case SYSTEMD_USER -> HookAutostartFiles.writeSystemdUnit(
                            configDir, javaExe, JVM_FLAGS, hookJarDest);
                    case LAUNCHD -> HookAutostartFiles.writeLaunchdPlist(
                            homeDir, HookAutostartFiles.AUTOSTART_LABEL, javaExe, JVM_FLAGS, hookJarDest);
                    case SCHTASKS -> null;
                    case NONE -> throw new AssertionError("unreachable");
                };
                AutostartEntry entry = HookAutostartFiles.buildEntry(
                        kind, javaExe, JVM_FLAGS, hookJarDest, hookDestDir, definitionFile);
                autostart.register(entry);
                output.stdout("install-hook: registered login autostart entry " + entry.name()
                        + (definitionFile != null ? " (" + definitionFile + ")" : "") + ".");
            } catch (IOException | IllegalArgumentException | UnsupportedOperationException failure) {
                warn(warnings, output,
                        "autostart registration failed (" + failure.getMessage()
                                + "): the first host call after restart will start the resident program.");
            }
            return;
        }

        if (kind != SchedulerKind.NONE) {
            String name = HookAutostartFiles.entryName(kind);
            try {
                if (autostart.isRegistered(name)) {
                    autostart.remove(name);
                    output.stdout("install-hook: removed login autostart entry " + name + ".");
                }
            } catch (IOException | UnsupportedOperationException failure) {
                warn(warnings, output, "autostart removal failed: " + failure.getMessage());
            }
        }
        try {
            HookAutostartFiles.deleteIfExists(HookAutostartFiles.systemdUnitPath(configDir));
            HookAutostartFiles.deleteIfExists(
                    HookAutostartFiles.launchdPlistPath(homeDir, HookAutostartFiles.AUTOSTART_LABEL));
        } catch (IOException cleanupFailure) {
            warn(warnings, output, "could not remove autostart definition file: " + cleanupFailure.getMessage());
        }
    }

    private static void runSmokeChecks(
            HookInstallOptions options, HookInstallEnvironment env, HookConfigMerger merger, Path homeDir)
            throws IOException, InterruptedException {
        for (Client client : options.hosts()) {
            Path configPath = configPathFor(homeDir, client);
            String stored = merger.readStoredCommand(configPath, client)
                    .orElseThrow(() -> new HookInstallException(
                            client.argument() + ": configuration " + configPath
                                    + " holds no Veridger hook command after installation"));
            String eventJson = client == Client.ANTIGRAVITY ? ANTIGRAVITY_SMOKE_EVENT : FLAT_SMOKE_EVENT;
            String expectedAuthor = expectedSmokeAuthor(client);
            String expectedPart = Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(expectedAuthor.getBytes(StandardCharsets.UTF_8));
            SmokeResult result = env.smokeRunner().run(client, stored, eventJson, SMOKE_TIMEOUT);
            if (result.exitCode() != 0
                    || !merger.containsValidAttestation(result.stdout(), expectedPart)) {
                throw new HookInstallException(
                        client.argument() + " smoke test failed (exit code " + result.exitCode()
                                + ") for stored command in " + configPath + ": "
                                + result.stdout() + result.stderr());
            }
        }
    }

    static Path configPathFor(Path homeDir, Client client) {
        return switch (client) {
            case CODEX -> homeDir.resolve(".codex").resolve("hooks.json");
            case CLAUDE -> homeDir.resolve(".claude").resolve("settings.json");
            case ANTIGRAVITY -> homeDir.resolve(".gemini").resolve("config").resolve("hooks.json");
        };
    }

    private static String expectedSmokeAuthor(Client client) {
        return switch (client) {
            case CODEX -> "codex:install-smoke";
            case CLAUDE -> "claude:install-smoke";
            case ANTIGRAVITY -> "gemini:install-smoke";
        };
    }

    private static boolean isOnPath(Path cliBin, List<Path> pathEntries) throws IOException {
        Path target = cliBin.toAbsolutePath().normalize();
        for (Path entry : pathEntries) {
            Path normalized = entry.toAbsolutePath().normalize();
            if (Objects.equals(target, normalized)) {
                return true;
            }
            try {
                if (Files.isSameFile(target, normalized)) {
                    return true;
                }
            } catch (NoSuchFileException missing) {
                continue;
            }
        }
        return false;
    }

    private static void warn(List<String> warnings, HookInstallOutput output, String message) {
        warnings.add(message);
        output.stderr("install-hook: warning: " + message);
    }
}
