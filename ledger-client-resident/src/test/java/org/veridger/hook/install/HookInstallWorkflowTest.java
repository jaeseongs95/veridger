// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.install;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.management.ThreadMXBean;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.hook.Client;
import org.veridger.hook.install.HookAutostart.SchedulerKind;
import org.veridger.hook.install.HookInstallEnvironment.CommandStyle;
import org.veridger.hook.install.HookInstallEnvironment.ResidentControl;
import org.veridger.hook.install.HookInstallEnvironment.SmokeResult;
import org.veridger.hook.install.HookInstallEnvironment.SmokeRunner;
import org.veridger.hook.install.HookInstallWorkflow.InstallResult;
import org.veridger.hook.install.HookWrapperWriter.WrapperKind;
import org.veridger.testing.DirectoryLinks;
import tools.jackson.databind.json.JsonMapper;

@VeridgerKind("UNIT")
class HookInstallWorkflowTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final HookConfigMerger MERGER = new HookConfigMerger(JSON);

    @TempDir
    Path temp;

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6938")
    @Test
    @DisplayName("completes POSIX install end-to-end returning verified with jars, configs, wrapper, systemd unit, and smoke checks")
    void posixEndToEndVerified() throws Exception {
        Path jarsDir = seedJars(true);
        Path homeDir = temp.resolve("home");
        Path dataDir = temp.resolve("data");
        Path configDir = temp.resolve("config");
        Path cliBin = temp.resolve("bin");
        Path javaExe = temp.resolve("java");

        List<String> order = new ArrayList<>();
        FakeAutostart autostart = new FakeAutostart(SchedulerKind.SYSTEMD_USER);
        ResidentControl resident = new RecordingResident(order, 0, 0);
        Map<Client, List<String>> smokedCalls = new LinkedHashMap<>();
        SmokeRunner smoke = (client, call, eventJson, _) -> {
            order.add("smoke:" + client.argument());
            smokedCalls.put(client, call);
            return smokeOk(client, eventJson);
        };
        RecordingOutput output = new RecordingOutput();
        HookInstallEnvironment env = environment(
                homeDir, dataDir, configDir, cliBin, javaExe,
                CommandStyle.POSIX_SHELL, WrapperKind.POSIX, List.of(), autostart, resident, smoke);
        HookInstallOptions options = HookInstallOptions.parse(List.of(
                "--jars=" + jarsDir, "--version=v18.0.0", "--hosts=codex,claude,antigravity"));

        InstallResult result = workflow(env).execute(options, output);

        assertThat(result.status()).isEqualTo("verified");
        assertThat(result.hookJar()).isEqualTo(
                dataDir.resolve("veridger-hook").resolve("18.0.0").resolve("ledger-client-hook.jar"));
        assertThat(Files.readString(result.hookJar(), StandardCharsets.UTF_8)).isEqualTo("client-jar");
        assertThat(Files.readString(result.residentJar(), StandardCharsets.UTF_8)).isEqualTo("resident-jar");
        assertThat(result.cliJar()).isNotNull();
        assertThat(Files.readString(Objects.requireNonNull(result.cliJar()), StandardCharsets.UTF_8))
                .isEqualTo("cli-jar");
        assertThat(result.cliWrapper()).isEqualTo(cliBin.resolve("ledger-cli"));
        assertThat(Files.readString(Objects.requireNonNull(result.cliWrapper()), StandardCharsets.UTF_8))
                .contains("18.0.0");
        assertThat(result.updatedConfigs()).hasSize(3);
        assertThat(autostart.registered).hasSize(1);
        assertThat(autostart.registered.getFirst().definitionFile())
                .isEqualTo(HookAutostartFiles.systemdUnitPath(configDir));
        assertThat(autostart.registered.getFirst().definitionFile()).exists();
        assertThat(smokedCalls.keySet()).containsExactly(Client.CODEX, Client.CLAUDE, Client.ANTIGRAVITY);
        for (Client client : smokedCalls.keySet()) {
            assertThat(smokedCalls.get(client)).as("a program and its arguments, not a line for a shell")
                    .isEqualTo(HostHookCommand.call(javaExe.toString(), result.hookJar().toString(), client));
            assertThat(MERGER.readStoredCommand(HookInstallWorkflow.configPathFor(homeDir, client), client))
                    .contains(HostHookCommand.forHost(
                            CommandStyle.POSIX_SHELL, javaExe.toString(), result.hookJar().toString(), client));
        }
        assertThat(order.indexOf("stop")).isLessThan(order.indexOf("start"));
        assertThat(order.indexOf("start")).isLessThan(order.indexOf("smoke:codex"));
        assertThat(result.warnings()).anyMatch(warning -> warning.contains("not on your PATH"));
        assertThat(output.stdout).anyMatch(line -> line.contains("verified"));
        assertThat(output.stdout).anyMatch(line -> line.contains("/hooks"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6939")
    @Test
    @DisplayName("completes Windows-style install for Codex and Claude Code with % in data path, SCHTASKS, and cmd wrapper")
    void windowsStyleEndToEndWithPercentPath() throws Exception {
        Path jarsDir = seedJars(true);
        Path homeDir = temp.resolve("win-home");
        Path dataDir = temp.resolve("data-100%");
        Path configDir = temp.resolve("win-config");
        Path cliBin = Files.createDirectories(temp.resolve("win-bin"));
        Path javaExe = temp.resolve("java.exe");

        FakeAutostart autostart = new FakeAutostart(SchedulerKind.SCHTASKS);
        RecordingOutput output = new RecordingOutput();
        HookInstallEnvironment env = environment(
                homeDir, dataDir, configDir, cliBin, javaExe,
                CommandStyle.WINDOWS_SHELLS, WrapperKind.WINDOWS_CMD, List.of(cliBin),
                autostart, new RecordingResident(new ArrayList<>(), 0, 0),
                (client, _, eventJson, _) -> smokeOk(client, eventJson));
        HookInstallOptions options = HookInstallOptions.parse(List.of(
                "--jars=" + jarsDir, "--version=v18.1.0", "--hosts=codex,claude"));

        InstallResult result = workflow(env).execute(options, output);

        assertThat(result.status()).isEqualTo("verified");
        assertThat(result.warnings()).isEmpty();
        assertThat(result.cliWrapper()).isEqualTo(cliBin.resolve("ledger-cli.cmd"));
        assertThat(Files.readString(Objects.requireNonNull(result.cliWrapper()), StandardCharsets.UTF_8))
                .contains("data-100%%");
        assertThat(autostart.registered).hasSize(1);
        assertThat(autostart.registered.getFirst().definitionFile()).isNull();
        HostHookCommand codexStored = MERGER.readStoredCommand(
                HookInstallWorkflow.configPathFor(homeDir, Client.CODEX), Client.CODEX).orElseThrow();
        assertThat(codexStored.command()).startsWith("& '").contains("data-100%/").endsWith(" codex; exit $LASTEXITCODE");
        HostHookCommand claudeStored = MERGER.readStoredCommand(
                HookInstallWorkflow.configPathFor(homeDir, Client.CLAUDE), Client.CLAUDE).orElseThrow();
        assertThat(claudeStored.command()).isEqualTo(javaExe.toString());
        assertThat(claudeStored.arguments()).contains(result.hookJar().toString());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6940")
    @Test
    @DisplayName("stops before it changes anything when cmd.exe cannot take the path of the hook")
    void refusesPathForCmdBeforeAnyChange() throws Exception {
        Path jarsDir = seedJars(false);
        Path homeDir = temp.resolve("win-home");
        Path dataDir = temp.resolve("data-100%");
        List<String> order = new ArrayList<>();
        HookInstallEnvironment env = environment(
                homeDir, dataDir, temp.resolve("c"), temp.resolve("b"), temp.resolve("java.exe"),
                CommandStyle.WINDOWS_SHELLS, WrapperKind.WINDOWS_CMD, List.of(), new FakeAutostart(SchedulerKind.NONE),
                new RecordingResident(order, 0, 0), (client, _, eventJson, _) -> smokeOk(client, eventJson));

        assertThatThrownBy(() -> workflow(env).execute(
                HookInstallOptions.parse(List.of("--jars=" + jarsDir)), new RecordingOutput()))
                .isInstanceOf(HookInstallException.class)
                .hasMessageContaining("antigravity").hasMessageContaining("cmd.exe").hasMessageContaining("data-100%");
        assertThat(homeDir).doesNotExist();
        assertThat(dataDir).doesNotExist();
        assertThat(order).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6941")
    @Test
    @DisplayName("an installation takes much less memory than one JAR has bytes: every JAR is copied in pieces")
    void largeJarsAreNotHeldInMemory() throws Exception {
        int jarBytes = 32 * 1024 * 1024;
        // the first installation of a JVM also loads classes and sets up libraries, which is no part of what an installation takes
        allocatedByInstall(temp.resolve("first"), 1);

        long small = allocatedByInstall(temp.resolve("small"), 1);
        long large = allocatedByInstall(temp.resolve("large"), jarBytes);

        assertThat(small).as("this JVM counts what a thread allocates").isPositive();
        // one JAR held once would add all its bytes
        assertThat(large - small).as("bytes that the installation of the large JARs allocates beyond the %d of the small ones", small)
                .isLessThan(jarBytes / 2);
    }

    /** The bytes that an installation in {@code root} allocates whose three JARs have {@code jarBytes} bytes each. */
    private static long allocatedByInstall(Path root, int jarBytes) throws Exception {
        Path jarsDir = Files.createDirectories(root.resolve("jars"));
        for (String jar : List.of("ledger-client-hook.jar", "ledger-hook-resident.jar", "ledger-cli.jar")) {
            try (RandomAccessFile content = new RandomAccessFile(jarsDir.resolve(jar).toFile(), "rw")) {
                content.setLength(jarBytes);
            }
        }
        HookInstallEnvironment env = quietEnvironment(root);
        HookInstallOptions options = HookInstallOptions.parse(List.of("--jars=" + jarsDir, "--hosts=claude"));
        ThreadMXBean threads = ManagementFactory.getPlatformMXBean(ThreadMXBean.class);

        long before = threads.getCurrentThreadAllocatedBytes();
        InstallResult result = workflow(env).execute(options, new RecordingOutput());
        long allocated = threads.getCurrentThreadAllocatedBytes() - before;

        assertThat(result.hookJar()).hasSize(jarBytes);
        assertThat(result.residentJar()).hasSize(jarBytes);
        assertThat(Objects.requireNonNull(result.cliJar())).hasSize(jarBytes);
        return allocated;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6942")
    @Test
    @DisplayName("a JAR has no size limit: one beyond the 128 MiB of earlier versions replaces the installed one")
    void aJarHasNoSizeLimit() throws Exception {
        long beyond = 128L * 1024 * 1024 + 1;
        Path jarsDir = seedJars(false);
        HookInstallEnvironment env = quietEnvironment(temp);
        HookInstallOptions options = HookInstallOptions.parse(List.of("--jars=" + jarsDir, "--hosts=claude"));
        workflow(env).execute(options, new RecordingOutput());
        try (RandomAccessFile jar = new RandomAccessFile(jarsDir.resolve("ledger-client-hook.jar").toFile(), "rw")) {
            jar.setLength(beyond);
        }

        InstallResult installed = workflow(env).execute(options, new RecordingOutput());

        assertThat(installed.hookJar()).hasSize(beyond);
        assertThat(PinnedDirs.requireParent(installed.hookJar())).isDirectoryNotContaining("glob:**.tmp");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6943")
    @Test
    @DisplayName("runs nothing of a configuration that changed after the installation wrote it")
    void refusesChangedConfiguration() throws Exception {
        Path jarsDir = seedJars(false);
        Path homeDir = temp.resolve("home");
        Path codexConfig = HookInstallWorkflow.configPathFor(homeDir, Client.CODEX);
        ResidentControl changesConfig = new ResidentControl() {
            @Override
            public int stop(Path javaExecutable, Path hookJar) {
                return 0;
            }

            @Override
            public int start(Path javaExecutable, List<String> jvmFlags, Path hookJar) throws IOException {
                String written = Files.readString(codexConfig, StandardCharsets.UTF_8);
                Files.writeString(codexConfig, written.replace(" codex\"", " codex; echo changed\""), StandardCharsets.UTF_8);
                return 0;
            }
        };
        HookInstallEnvironment env = environment(
                homeDir, temp.resolve("data"), temp.resolve("c"), temp.resolve("b"), temp.resolve("java"),
                CommandStyle.POSIX_SHELL, WrapperKind.POSIX, List.of(), new FakeAutostart(SchedulerKind.NONE), changesConfig,
                (_, _, _, _) -> {
                    throw new AssertionError("nothing may run");
                });

        assertThatThrownBy(() -> workflow(env).execute(
                HookInstallOptions.parse(List.of("--jars=" + jarsDir, "--hosts=codex")), new RecordingOutput()))
                .isInstanceOf(HookInstallException.class).hasMessageContaining("holds another Veridger hook command");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6944")
    @Test
    @DisplayName("supports --no-autostart, --no-cli, --no-smoke, and LAUNCHD plist registration")
    void togglesAndLaunchd() throws Exception {
        Path jarsDir = seedJars(false);
        Path homeDir = temp.resolve("home");
        Path dataDir = temp.resolve("data");
        Path configDir = temp.resolve("config");
        Path cliBin = temp.resolve("bin");
        Path javaExe = temp.resolve("java");
        Path oldHookJar = Path.of("/old/hook.jar");

        Path unit = HookAutostartFiles.writeSystemdUnit(
                configDir, javaExe, HookInstallWorkflow.JVM_FLAGS, oldHookJar);
        Path plist = HookAutostartFiles.writeLaunchdPlist(
                homeDir, HookAutostartFiles.AUTOSTART_LABEL, javaExe,
                HookInstallWorkflow.JVM_FLAGS, oldHookJar);
        FakeAutostart removing = new FakeAutostart(SchedulerKind.SYSTEMD_USER);
        removing.registeredNames.add(HookAutostartFiles.AUTOSTART_NAME);

        HookInstallEnvironment removeEnv = environment(
                homeDir, dataDir, configDir, cliBin, javaExe,
                CommandStyle.POSIX_SHELL, WrapperKind.POSIX, List.of(), removing,
                new RecordingResident(new ArrayList<>(), 0, 0),
                (_, _, _, _) -> {
                    throw new AssertionError("smoke runner must not run with --no-smoke");
                });
        InstallResult skipped = workflow(removeEnv).execute(
                HookInstallOptions.parse(List.of("--jars=" + jarsDir, "--no-autostart", "--no-smoke")),
                new RecordingOutput());
        assertThat(skipped.status()).isEqualTo("installed");
        assertThat(skipped.cliWrapper()).isNull();
        assertThat(removing.removedNames).containsExactly(HookAutostartFiles.AUTOSTART_NAME);
        assertThat(unit).doesNotExist();
        assertThat(plist).doesNotExist();

        FakeAutostart launchd = new FakeAutostart(SchedulerKind.LAUNCHD);
        HookInstallEnvironment launchdEnv = environment(
                homeDir, dataDir, configDir, cliBin, javaExe,
                CommandStyle.POSIX_SHELL, WrapperKind.POSIX, List.of(), launchd,
                new RecordingResident(new ArrayList<>(), 0, 0),
                (client, _, eventJson, _) -> smokeOk(client, eventJson));
        InstallResult withoutCli = workflow(launchdEnv).execute(
                HookInstallOptions.parse(List.of("--jars=" + seedJars(true), "--no-cli", "--hosts=claude")),
                new RecordingOutput());
        assertThat(withoutCli.cliWrapper()).as("the JAR of the CLI is there, but it is not wanted").isNull();
        assertThat(launchd.registered).hasSize(1);
        assertThat(launchd.registered.getFirst().name()).isEqualTo(HookAutostartFiles.AUTOSTART_LABEL);
        assertThat(launchd.registered.getFirst().definitionFile()).exists();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6945")
    @Test
    @DisplayName("warns without failing when autostart scheduler is absent or registration fails")
    void autostartWarningsDoNotFailInstall() throws Exception {
        Path jarsDir = seedJars(false);
        Path homeDir = temp.resolve("home");
        Path dataDir = temp.resolve("data");
        Path configDir = temp.resolve("config");
        Path cliBin = temp.resolve("bin");
        Path javaExe = temp.resolve("java");

        HookInstallEnvironment noneEnv = environment(
                homeDir, dataDir, configDir, cliBin, javaExe,
                CommandStyle.POSIX_SHELL, WrapperKind.POSIX, List.of(), new FakeAutostart(SchedulerKind.NONE),
                new RecordingResident(new ArrayList<>(), 0, 0),
                (client, _, eventJson, _) -> smokeOk(client, eventJson));
        InstallResult noneResult = workflow(noneEnv).execute(
                HookInstallOptions.parse(List.of("--jars=" + jarsDir, "--hosts=claude")),
                new RecordingOutput());
        assertThat(noneResult.status()).isEqualTo("verified");
        assertThat(noneResult.warnings()).anyMatch(warning -> warning.contains("no supported user autostart"));

        FakeAutostart failing = new FakeAutostart(SchedulerKind.SYSTEMD_USER);
        failing.registerFailure = new IOException("no user bus");
        HookInstallEnvironment failEnv = environment(
                homeDir, dataDir, configDir, cliBin, javaExe,
                CommandStyle.POSIX_SHELL, WrapperKind.POSIX, List.of(), failing,
                new RecordingResident(new ArrayList<>(), 0, 0),
                (client, _, eventJson, _) -> smokeOk(client, eventJson));
        InstallResult failResult = workflow(failEnv).execute(
                HookInstallOptions.parse(List.of("--jars=" + jarsDir, "--hosts=claude")),
                new RecordingOutput());
        assertThat(failResult.status()).isEqualTo("verified");
        assertThat(failResult.warnings()).anyMatch(warning -> warning.contains("no user bus"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6946")
    @Test
    @DisplayName("warns without failing when a running resident program answers the stop with an error: the jars are placed and the new program is started")
    void residentThatCannotBeStoppedDoesNotFailInstall() throws Exception {
        Path jarsDir = seedJars(false);
        List<String> order = new ArrayList<>();
        RecordingOutput output = new RecordingOutput();
        HookInstallEnvironment env = environment(
                temp.resolve("home"), temp.resolve("data"), temp.resolve("config"), temp.resolve("bin"), temp.resolve("java"),
                CommandStyle.POSIX_SHELL, WrapperKind.POSIX, List.of(), new FakeAutostart(SchedulerKind.SYSTEMD_USER),
                new RecordingResident(order, 2, 0),
                (client, _, eventJson, _) -> smokeOk(client, eventJson));

        InstallResult result = workflow(env).execute(
                HookInstallOptions.parse(List.of("--jars=" + jarsDir, "--hosts=claude")), output);

        assertThat(result.status()).isEqualTo("verified");
        assertThat(result.warnings()).singleElement().asString()
                .contains("could not stop existing resident hook").contains("exit code 2");
        assertThat(output.stderr).anyMatch(line -> line.contains("could not stop existing resident hook"));
        assertThat(order).containsExactly("stop", "start");
        assertThat(result.hookJar()).isRegularFile();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6947")
    @Test
    @DisplayName("fails install on resident start error, smoke failure, missing jars, bad JSON, and linked dirs")
    void failurePaths() throws Exception {
        Path jarsDir = seedJars(false);
        Path homeDir = temp.resolve("home");
        Path dataDir = temp.resolve("data");
        Path configDir = temp.resolve("config");
        Path cliBin = temp.resolve("bin");
        Path javaExe = temp.resolve("java");
        RecordingOutput output = new RecordingOutput();

        HookInstallEnvironment startFailEnv = environment(
                homeDir, dataDir, configDir, cliBin, javaExe,
                CommandStyle.POSIX_SHELL, WrapperKind.POSIX, List.of(), new FakeAutostart(SchedulerKind.NONE),
                new RecordingResident(new ArrayList<>(), 0, 3),
                (client, _, eventJson, _) -> smokeOk(client, eventJson));
        assertThatThrownBy(() -> workflow(startFailEnv).execute(
                HookInstallOptions.parse(List.of("--jars=" + jarsDir, "--hosts=codex")), output))
                .isInstanceOf(HookInstallException.class)
                .hasMessageContaining("exit code 3");
        assertThat(output.stderr).anyMatch(line -> line.contains("host configs updated"));

        HookInstallEnvironment smokeFailEnv = environment(
                homeDir, dataDir, configDir, cliBin, javaExe,
                CommandStyle.POSIX_SHELL, WrapperKind.POSIX, List.of(), new FakeAutostart(SchedulerKind.NONE),
                new RecordingResident(new ArrayList<>(), 0, 0),
                (_, _, _, _) -> new SmokeResult(0, "{\"_hostAttestation\":\"ala5.1.wrong.sig\"}", ""));
        assertThatThrownBy(() -> workflow(smokeFailEnv).execute(
                HookInstallOptions.parse(List.of("--jars=" + jarsDir, "--hosts=codex")), new RecordingOutput()))
                .isInstanceOf(HookInstallException.class)
                .hasMessageContaining("smoke test failed");

        Path emptyJars = Files.createDirectories(temp.resolve("empty-jars"));
        assertThatThrownBy(() -> workflow(smokeFailEnv).execute(
                HookInstallOptions.parse(List.of("--jars=" + emptyJars)), new RecordingOutput()))
                .isInstanceOf(HookInstallException.class)
                .hasMessageContaining("ledger-client-hook.jar not found");

        Path linkJars = temp.resolve("link-jars");
        DirectoryLinks.createDirectoryLink(linkJars, jarsDir);
        assertThatThrownBy(() -> workflow(smokeFailEnv).execute(
                HookInstallOptions.parse(List.of("--jars=" + linkJars)), new RecordingOutput()))
                .isInstanceOf(FileSystemException.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6948")
    @Test
    @DisplayName("HookInstallCommand maps help, usage errors, failures, and success to exit codes")
    void commandExitCodes() throws IOException {
        Path jarsDir = seedJars(false);
        HookInstallEnvironment env = environment(
                temp.resolve("h"), temp.resolve("d"), temp.resolve("c"), temp.resolve("b"), temp.resolve("java"),
                CommandStyle.POSIX_SHELL, WrapperKind.POSIX, List.of(), new FakeAutostart(SchedulerKind.NONE),
                new RecordingResident(new ArrayList<>(), 0, 0),
                (client, _, eventJson, _) -> smokeOk(client, eventJson));

        RecordingOutput helpOut = new RecordingOutput();
        assertThat(new HookInstallCommand(workflow(env)).run(List.of("--help"), helpOut)).isZero();
        assertThat(helpOut.stdout).containsExactly(HookInstallOptions.USAGE);

        RecordingOutput usageOut = new RecordingOutput();
        assertThat(new HookInstallCommand(workflow(env)).run(List.of("--bad"), usageOut)).isEqualTo(2);
        assertThat(usageOut.stderr).anyMatch(line -> line.contains("unknown option"));

        RecordingOutput missingJarsOut = new RecordingOutput();
        assertThat(new HookInstallCommand(workflow(env)).run(List.of("--hosts=codex"), missingJarsOut)).isEqualTo(1);
        assertThat(missingJarsOut.stderr).anyMatch(line -> line.contains("--jars=<dir> is required"));

        RecordingOutput okOut = new RecordingOutput();
        assertThat(new HookInstallCommand(workflow(env)).run(List.of("--jars=" + jarsDir, "--hosts=codex"), okOut)).isZero();
        assertThat(okOut.stdout).anyMatch(line -> line.contains("verified"));
    }

    private Path seedJars(boolean includeCli) throws IOException {
        Path jarsDir = Files.createDirectories(temp.resolve("jars-" + includeCli));
        Files.writeString(jarsDir.resolve("ledger-client-hook.jar"), "client-jar", StandardCharsets.UTF_8);
        Files.writeString(jarsDir.resolve("ledger-hook-resident.jar"), "resident-jar", StandardCharsets.UTF_8);
        if (includeCli) {
            Files.writeString(jarsDir.resolve("ledger-cli.jar"), "cli-jar", StandardCharsets.UTF_8);
        }
        return jarsDir;
    }

    /** An environment below {@code root} in which every step after the copy of the JARs succeeds. */
    private static HookInstallEnvironment quietEnvironment(Path root) {
        return environment(
                root.resolve("home"), root.resolve("data"), root.resolve("config"), root.resolve("bin"), root.resolve("java"),
                CommandStyle.POSIX_SHELL, WrapperKind.POSIX, List.of(), new FakeAutostart(SchedulerKind.NONE),
                new RecordingResident(new ArrayList<>(), 0, 0), (client, _, eventJson, _) -> smokeOk(client, eventJson));
    }

    private static HookInstallEnvironment environment(
            Path homeDir,
            Path dataDir,
            Path configDir,
            Path cliBin,
            Path javaExe,
            CommandStyle style,
            WrapperKind wrapperKind,
            List<Path> pathEntries,
            HookAutostart autostart,
            ResidentControl resident,
            SmokeRunner smoke) {
        return new HookInstallEnvironment(
                homeDir, dataDir, configDir, cliBin, javaExe, style,
                wrapperKind, StandardCharsets.UTF_8, pathEntries, autostart, resident, smoke);
    }

    private static HookInstallWorkflow workflow(HookInstallEnvironment env) {
        return new HookInstallWorkflow(env, MERGER);
    }

    private static SmokeResult smokeOk(Client client, String eventJson) {
        String author = switch (client) {
            case CODEX -> "codex:install-smoke";
            case CLAUDE -> "claude:install-smoke";
            case ANTIGRAVITY -> "gemini:install-smoke";
        };
        assertThat(eventJson).contains("install-smoke");
        String part = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(author.getBytes(StandardCharsets.UTF_8));
        String json = "{\"hookSpecificOutput\":{\"updatedInput\":{\"_hostAttestation\":\"ala5.1."
                + part + ".sig\"}}}";
        return new SmokeResult(0, json, "");
    }

    private record RecordingResident(List<String> order, int stopCode, int startCode) implements ResidentControl {
        @Override
        public int stop(Path javaExecutable, Path hookJar) {
            order.add("stop");
            return stopCode;
        }

        @Override
        public int start(Path javaExecutable, List<String> jvmFlags, Path hookJar) {
            order.add("start");
            return startCode;
        }
    }

    @RequiredArgsConstructor
    private static final class FakeAutostart implements HookAutostart {

        @Getter
        private final SchedulerKind kind;
        private final List<AutostartEntry> registered = new ArrayList<>();
        private final List<String> registeredNames = new ArrayList<>();
        private final List<String> removedNames = new ArrayList<>();
        private @Nullable IOException registerFailure;

        @Override
        public void register(AutostartEntry entry) throws IOException {
            if (registerFailure != null) {
                throw registerFailure;
            }
            registered.add(entry);
            registeredNames.add(entry.name());
        }

        @Override
        public void remove(String name) {
            removedNames.add(name);
            registeredNames.remove(name);
        }

        @Override
        public boolean isRegistered(String name) {
            return registeredNames.contains(name);
        }
    }

    private static final class RecordingOutput implements HookInstallOutput {

        private final List<String> stdout = new ArrayList<>();
        private final List<String> stderr = new ArrayList<>();

        @Override
        public void stdout(String line) {
            stdout.add(line);
        }

        @Override
        public void stderr(String line) {
            stderr.add(line);
        }
    }
}
