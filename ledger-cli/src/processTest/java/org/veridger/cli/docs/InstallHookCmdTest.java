// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.testing.ChildEnvironment;
import org.veridger.testing.HostShells;
import org.veridger.testing.InstallerSandbox;
import org.veridger.testing.ShellBatch;
import org.w3c.dom.Document;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * and on Windows: {@code deploy/install-hook.cmd} run by the real cmd.exe and PowerShell, with a jar that
 * plays the hook ({@link FakeHookJar}) and the real Java that runs the tests, in a home folder of the test (the real home folder
 * and the real configuration of the hosts are never touched). The Scheduled Task is the one thing that must never be made for
 * real: every run takes its environment from {@link InstallerSandbox} (a {@code schtasks.cmd} of the test first on the one PATH
 * variable, which records its arguments and keeps the task file); no run of the installer reaches the {@code schtasks.exe} of
 * Windows.
 *
 * <p>The commands that the installer stores for a host run as the host runs them, each in a process of its own: the command
 * line is what they check. A function of the installer that is checked on its own ({@code Find-GitBash}) runs in the one
 * Windows PowerShell of the class ({@link ShellBatch}).
 */
class InstallHookCmdTest {

    @RegisterExtension
    static final ShellBatch POWER_SHELL = ShellBatch.powerShell();

    private static final String WHOAMI = "{\"hook_event_name\":\"PreToolUse\",\"session_id\":\"install-smoke\","
            + "\"tool_name\":\"mcp__veridger__ledger_ledger_whoami\",\"tool_input\":{}}";
    private static final String AGY_WHOAMI = "{\"conversationId\":\"install-smoke\",\"toolCall\":"
            + "{\"name\":\"mcp:veridger:ledger_whoami\",\"args\":{}}}";
    private static final String PART_CLAUDE = "Y2xhdWRlOmluc3RhbGwtc21va2U";
    private static final String PART_CODEX = "Y29kZXg6aW5zdGFsbC1zbW9rZQ";
    private static final String PART_GEMINI = "Z2VtaW5pOmluc3RhbGwtc21va2U";

    private record Run(int exit, String output) {
    }

    private static void requireWindows() {
        Assumptions.assumeTrue(HostShells.hasCmdAndPowerShell(), "needs Windows cmd.exe and PowerShell");
    }

    private static Path root() {
        return Path.of(Objects.requireNonNull(System.getProperty("ledger.docs.root"), "ledger.docs.root is set by the test task"));
    }

    private static Path javaExe() {
        return Path.of(System.getProperty("java.home"), "bin", "java.exe");
    }

    private static String systemPowerShellPrefix() {
        return Path.of(System.getenv("SystemRoot"), "System32", "WindowsPowerShell", "v1.0", "powershell.exe")
                + " -NoProfile -NonInteractive -EncodedCommand ";
    }

    /** The variables of a run: the home folders of the test and the Git Bash that is named (the PATH and the schtasks are the sandbox's). */
    private static Map<String, String> environment(Path tmp, Path home, Path local, String gitBash) {
        Map<String, String> env = new java.util.HashMap<>();
        env.put("USERPROFILE", home.toString());
        env.put("LOCALAPPDATA", local.toString());
        env.put("FAKE_HOOK_LOG", tmp.resolve("hook-calls.log").toString());
        env.put("CLAUDE_CODE_GIT_BASH_PATH", gitBash);
        return env;
    }

    private static Run install(Path tmp, InstallerSandbox sandbox, Map<String, String> env, String... options) throws Exception {
        return install(tmp, sandbox, env, List.of(), options);
    }

    /** A run of the installer whose PATH has these folders in front of the PATH of the sandbox. */
    private static Run install(Path tmp, InstallerSandbox sandbox, Map<String, String> env, List<Path> pathFront, String... options)
            throws Exception {
        Path jars = tmp.resolve("jars");
        if (!Files.exists(jars)) {
            FakeHookJar.build(jars);
        }
        List<String> line = new ArrayList<>(List.of("call \"" + sandbox.hookInstaller(root().resolve("deploy/install-hook.cmd")) + "\"",
                "--version=v4.1.0", "--jars=\"" + jars + "\"", "--java=\"" + javaExe() + "\""));
        line.addAll(List.of(options));
        Path runner = tmp.resolve("run-" + System.nanoTime() + ".cmd");
        Files.writeString(runner, "@echo off\r\nchcp 65001>nul\r\n" + String.join(" ", line) + "\r\n", StandardCharsets.UTF_8);
        ProcessBuilder builder = new ProcessBuilder("cmd.exe", "/d", "/c", runner.toString()).directory(tmp.toFile())
                .redirectErrorStream(true);
        ChildEnvironment.putAll(builder.environment(), env);
        sandbox.apply(builder);
        if (!pathFront.isEmpty()) {
            String pathKey = builder.environment().keySet().stream().filter("PATH"::equalsIgnoreCase).findFirst().orElseThrow();
            List<String> folders = new ArrayList<>(pathFront.stream().map(Path::toString).toList());
            folders.add(builder.environment().get(pathKey));
            ChildEnvironment.put(builder.environment(), pathKey, String.join(";", folders));
        }
        // a variable that names no bash.exe is ignored: the Git of this PC must not be found in its place
        GitBashIsolation.apply(builder, tmp);
        Process process = builder.start();
        String output;
        try (BufferedReader processReader = process.inputReader(StandardCharsets.UTF_8)) {
            output = processReader.lines().collect(Collectors.joining("\n"));
        }
        assertThat(process.waitFor(120, TimeUnit.SECONDS)).as(output).isTrue();
        return new Run(process.exitValue(), output);
    }

    private static JsonNode json(Path file) throws IOException {
        return new ObjectMapper().readTree(Files.readString(file, StandardCharsets.UTF_8));
    }

    /** The command stored for Claude Code. */
    private static String claudeCommand(Path home) throws IOException {
        return json(home.resolve(".claude/settings.json")).at("/hooks/PreToolUse/0/hooks/0/command").stringValue();
    }

    /** A command text, run by the shell in the way the host runs it; returns the output of the hook. */
    private static Run runStored(Path tmp, List<String> shell, String event) throws Exception {
        Path in = tmp.resolve("hook-in-" + System.nanoTime() + ".json");
        Path out = tmp.resolve("hook-out-" + System.nanoTime() + ".txt");
        Files.writeString(in, event, StandardCharsets.UTF_8);
        Process process = new ProcessBuilder(shell).redirectInput(in.toFile()).redirectErrorStream(true)
                .redirectOutput(out.toFile()).start();
        assertThat(process.waitFor(60, TimeUnit.SECONDS)).isTrue();
        // the console of the child writes in the code page of the machine; what is asserted is ASCII
        return new Run(process.exitValue(), Files.readString(out, StandardCharsets.ISO_8859_1));
    }

    private static Run inPowerShell(Path tmp, String command, String event) throws Exception {
        return runStored(tmp, List.of("powershell.exe", "-NoProfile", "-NonInteractive", "-EncodedCommand",
                Base64.getEncoder().encodeToString(command.getBytes(StandardCharsets.UTF_16LE))), event);
    }

    private static Run inCmd(Path tmp, String command, String event) throws Exception {
        return runStored(tmp, List.of("cmd.exe", "/d", "/s", "/c", command), event);
    }

    /** bash.exe runs the command text from a script file: the shell reads it the way it reads the text of {@code bash -c}. */
    private static Run inBash(Path tmp, Path bash, String command) throws Exception {
        Path script = tmp.resolve("hook-command-" + System.nanoTime() + ".sh");
        Files.writeString(script, command + "\n", StandardCharsets.UTF_8);
        return runStored(tmp, List.of(bash.toString(), script.toString()), WHOAMI);
    }

    private static Path findGitBash() {
        List<String> bases = new ArrayList<>();
        for (String variable : List.of("ProgramFiles", "ProgramFiles(x86)")) {
            if (System.getenv(variable) != null) {
                bases.add(System.getenv(variable));
            }
        }
        if (System.getenv("LOCALAPPDATA") != null) {
            bases.add(System.getenv("LOCALAPPDATA") + "\\Programs");
        }
        return bases.stream().map(base -> Path.of(base, "Git", "bin", "bash.exe")).filter(Files::isRegularFile).findFirst()
                .orElse(null);
    }

    @Test
    @DisplayName("with Git Bash the command stored for Claude Code runs in bash.exe from a path with a space, an apostrophe, a dollar sign and parentheses, and the installation is verified through that stored command")
    void claudeWithGitBashRunsTheStoredCommandInBash(@TempDir Path tmp) throws Exception {
        requireWindows();
        Path bash = findGitBash();
        Assumptions.assumeTrue(bash != null, "needs Git for Windows");
        Path odd = Files.createDirectories(tmp.resolve("o'dd $dir (2)"));
        Path home = Files.createDirectories(odd.resolve("home"));
        Path local = Files.createDirectories(odd.resolve("l'ocal $dir"));

        InstallerSandbox sandbox = InstallerSandbox.in(tmp);

        Run run = install(tmp, sandbox, environment(tmp, home, local, bash.toString()), "--hosts=claude");

        assertThat(run.exit()).as(run.output()).isZero();
        String command = claudeCommand(home);
        assertThat(command).contains("ledger-client-hook.jar").doesNotContain("-EncodedCommand");
        Run shell = inBash(tmp, bash, command);
        assertThat(shell.exit()).as(shell.output() + " the command: " + command).isZero();
        assertThat(shell.output()).contains("\"_hostAttestation\":\"ala5.MTUuMC4w." + PART_CLAUDE + ".");
        List<String> calls = Files.readAllLines(tmp.resolve("hook-calls.log"));
        assertThat(calls).as("stop, start, then the stored command of the smoke test (a call of the host, with the client name)")
                .contains("stop", "start", "claude");
    }

    @Test
    @DisplayName("a command that its host cannot run fails the installation and reports the smoke test failure; non-object host config JSON is rejected without overwriting")
    void aStoredCommandThatCmdCannotRunFailsTheInstallation(@TempDir Path tmp) throws Exception {
        requireWindows();
        Path home = Files.createDirectories(tmp.resolve("home"));
        Path local = Files.createDirectories(tmp.resolve("local"));
        InstallerSandbox sandbox = InstallerSandbox.in(tmp);

        Map<String, String> env = environment(tmp, home, local, tmp.resolve("no-git/bash.exe").toString());
        env.put("FAKE_HOOK_SMOKE_EXIT", "7");
        Run run = install(tmp, sandbox, env, "--hosts=antigravity");
        assertThat(run.exit()).as(run.output()).isNotZero();
        assertThat(run.output()).contains("antigravity smoke test failed", "did not run in cmd.exe");

        Path codexConfig = Files.createDirectories(home.resolve(".codex")).resolve("hooks.json");
        Files.writeString(codexConfig, "[1, 2, 3]\n", StandardCharsets.UTF_8);
        Map<String, String> env2 = environment(tmp, home, local, tmp.resolve("no-git/bash.exe").toString());
        Run nonObject = install(tmp, sandbox, env2, "--hosts=codex");
        assertThat(nonObject.exit()).as(nonObject.output()).isNotZero();
        assertThat(nonObject.output()).contains("expected top-level JSON object");
        assertThat(Files.readString(codexConfig, StandardCharsets.UTF_8)).isEqualTo("[1, 2, 3]\n");
    }

    @Test
    @DisplayName("a host configuration whose \"hooks\" is no object, or whose \"hooks.PreToolUse\" is no array (null stays no value), is refused with a message that names the field; the file stays as it was and no backup is written")
    void aConfigurationWithHooksOfAnotherShapeIsRefused(@TempDir Path tmp) throws Exception {
        requireWindows();
        Path home = Files.createDirectories(tmp.resolve("home"));
        Path local = Files.createDirectories(tmp.resolve("local"));
        InstallerSandbox sandbox = InstallerSandbox.in(tmp);
        Path config = Files.createDirectories(home.resolve(".codex")).resolve("hooks.json");
        RefusedHookShapes.assertEachIsRefused(config, () -> {
            Run run = install(tmp, sandbox, environment(tmp, home, local, tmp.resolve("no-git/bash.exe").toString()),
                    "--hosts=codex", "--no-autostart");
            return new RefusedHookShapes.Outcome(run.exit(), run.output());
        });
    }

    @Test
    @DisplayName("an entry of the user whose encoded PowerShell command is no base64 neither stops the installation nor the search of the smoke test for the stored command: a warning names it, the entry stays, and the installation is verified")
    void anUnreadableEncodedCommandIsSkippedWithAWarning(@TempDir Path tmp) throws Exception {
        requireWindows();
        Path home = Files.createDirectories(tmp.resolve("home"));
        Path local = Files.createDirectories(tmp.resolve("local"));
        InstallerSandbox sandbox = InstallerSandbox.in(tmp);
        String unreadable = "powershell.exe -NoProfile -NonInteractive -EncodedCommand NOTVALID===";
        Path config = Files.createDirectories(home.resolve(".codex")).resolve("hooks.json");
        Files.writeString(config, "{\"hooks\":{\"PreToolUse\":[{\"matcher\":\"echo\",\"hooks\":[{\"type\":\"command\",\"command\":\""
                + unreadable + "\"}]}]}}\n", StandardCharsets.UTF_8);

        Run run = install(tmp, sandbox, environment(tmp, home, local, tmp.resolve("no-git/bash.exe").toString()),
                "--hosts=codex", "--no-autostart");

        assertThat(run.exit()).as(run.output()).isZero();
        assertThat(run.output()).contains("skipped unreadable encoded hook command", "verified");
        JsonNode entries = json(config).at("/hooks/PreToolUse");
        assertThat(entries.size()).isEqualTo(2);
        assertThat(entries.get(0).at("/hooks/0/command").stringValue()).isEqualTo(unreadable);
        assertThat(entries.get(1).at("/hooks/0/command").stringValue()).startsWithIgnoringCase(systemPowerShellPrefix());
    }

    @Test
    @DisplayName("one run for Codex and Antigravity from a folder whose path holds %PATH%, over a Codex configuration with an entry of the user and a bare-PowerShell entry of an earlier installation, with a schtasks of the caller in front of the PATH and a Task Scheduler that refuses the task: the run goes on (the task is a warning), says verified and never starts the schtasks of the PATH; the entry of the user stays and the old entry is replaced; the Codex command is the System32 PowerShell, runs in cmd.exe, in PowerShell and as Codex starts it (-Command with the lines that map the exit code), and signs whether or not cmd.exe searches the current folder, while the same command with a bare powershell.exe runs the decoy of the folder; the Antigravity command is the encoded System32 PowerShell (cmd.exe never expands the % of the path) and signs in cmd.exe")
    void codexAndAntigravityAreVerified(@TempDir Path tmp) throws Exception {
        requireWindows();
        Path home = Files.createDirectories(tmp.resolve("home"));
        Path local = Files.createDirectories(tmp.resolve("%PATH%").resolve("local"));
        // an entry of the user and the bare-PowerShell entry of an earlier installation
        Path codexDir = Files.createDirectories(home.resolve(".codex"));
        String legacyPayload = "& 'C:/java.exe' -jar 'C:/old/ledger-client-hook.jar' codex; exit $LASTEXITCODE";
        String legacyCommand = "powershell.exe -NoProfile -NonInteractive -EncodedCommand "
                + Base64.getEncoder().encodeToString(legacyPayload.getBytes(StandardCharsets.UTF_16LE));
        Files.writeString(codexDir.resolve("hooks.json"), "{\"hooks\":{\"PreToolUse\":["
                + "{\"matcher\":\"echo\",\"hooks\":[{\"type\":\"command\",\"command\":\"echo keep-unrelated\"}]},"
                + "{\"matcher\":\"mcp__veridger__.*\",\"hooks\":[{\"type\":\"command\",\"command\":\""
                + legacyCommand + "\",\"timeout\":10}]}"
                + "]}}\n", StandardCharsets.UTF_8);
        // a schtasks of the caller in front of the PATH (the schtasks of the run is the one of the sandbox copy; SYF-02 checks
        // that the shipped script names the one of the system)
        Path decoyDir = Files.createDirectories(tmp.resolve("decoy-path"));
        Path decoyLog = tmp.resolve("decoy-schtasks.log");
        Files.writeString(decoyDir.resolve("schtasks.cmd"),
                "@echo DECOY_HIT %*>> \"" + decoyLog + "\"\r\n@exit /b 99\r\n", StandardCharsets.US_ASCII);
        InstallerSandbox sandbox = InstallerSandbox.in(tmp).createExitCode(1);

        Run run = install(tmp, sandbox, environment(tmp, home, local, tmp.resolve("no-git/bash.exe").toString()), List.of(decoyDir),
                "--hosts=codex,antigravity");

        assertThat(run.exit()).as(run.output()).isZero();
        assertThat(run.output()).contains("could not be registered", "verified");
        assertThat(decoyLog).doesNotExist();
        assertThat(sandbox.calls()).hasSize(1);

        JsonNode entries = json(home.resolve(".codex/hooks.json")).at("/hooks/PreToolUse");
        assertThat(entries.size()).isEqualTo(2);
        assertThat(entries.get(0).at("/hooks/0/command").stringValue()).isEqualTo("echo keep-unrelated");
        String codex = entries.get(1).at("/hooks/0/command").stringValue();
        assertThat(codex).startsWithIgnoringCase(systemPowerShellPrefix());
        for (Run shell : List.of(inPowerShell(tmp, codex, WHOAMI), inCmd(tmp, codex, WHOAMI))) {
            assertThat(shell.exit()).as(shell.output()).isZero();
            assertThat(shell.output()).contains("\"_hostAttestation\":\"ala5.MTUuMC4w." + PART_CODEX + ".");
        }
        // build_command of codex-rs/hooks/src/engine/command_runner.rs: the command, then the lines of the exit code
        String script = codex + "\nif ($?) { exit 0 }\nif ($LASTEXITCODE) { exit $LASTEXITCODE }\nexit 1";
        Run asCodex = runStored(tmp, List.of("powershell.exe", "-NoProfile", "-Command", script), WHOAMI);
        assertThat(asCodex.exit()).as(asCodex.output()).isZero();
        assertThat(asCodex.output()).contains("\"_hostAttestation\":\"ala5.MTUuMC4w." + PART_CODEX + ".");
        assertResistsCurrentFolderPlanting(tmp, codex);

        String agy = json(home.resolve(".gemini/config/hooks.json")).at("/veridger-host-attestation/PreToolUse/0/hooks/0/command")
                .stringValue();
        assertThat(agy).startsWithIgnoringCase(systemPowerShellPrefix()).doesNotContain("%PATH%");
        Run shell = inCmd(tmp, agy, AGY_WHOAMI);
        assertThat(shell.exit()).as(shell.output()).isZero();
        assertThat(shell.output()).contains("\"_hostAttestation\":\"ala5.MTUuMC4w." + PART_GEMINI + ".");
    }

    @Test
    @DisplayName("one run for Claude Code on a PC without Git, with CLAUDE_CODE_GIT_BASH_PATH naming a file that is not a bash or sh: the run goes on with a warning that names the variable and says verified; the stored command is the System32 PowerShell (no quoted path in front) and signs in PowerShell and in cmd.exe; jars of your own without ledger-cli.jar install no ledger-cli command; the installer registers a Scheduled Task of the current user with a logon trigger that starts the resident program (javaw, hidden, no time limit, one instance) with schtasks /Create /XML /F, and registers it again with the jar of a new installation")
    void claudeWithoutGitBashAndTheLogonTask(@TempDir Path tmp) throws Exception {
        requireWindows();
        Path home = Files.createDirectories(tmp.resolve("home"));
        Path local = Files.createDirectories(tmp.resolve("local"));
        Path other = Files.writeString(tmp.resolve("git-bash-wrapper.cmd"), "@exit /b 0\r\n", StandardCharsets.US_ASCII);
        Map<String, String> env = environment(tmp, home, local, other.toString());
        InstallerSandbox sandbox = InstallerSandbox.in(tmp);

        Run run = install(tmp, sandbox, env, "--hosts=claude");

        assertThat(run.exit()).as(run.output()).isZero();
        assertThat(run.output()).contains("CLAUDE_CODE_GIT_BASH_PATH", "verified", "Registered the Scheduled Task \"Veridger Hook Resident\"",
                "no ledger-cli.jar in", "the ledger-cli command is not installed");
        assertThat(local.resolve("Microsoft/WindowsApps/ledger-cli.cmd")).doesNotExist();
        String stored = claudeCommand(home);
        assertThat(stored).as("absolute System32 PowerShell path without leading quote")
                .startsWithIgnoringCase(systemPowerShellPrefix()).doesNotStartWith("\"");
        for (Run shell : List.of(inPowerShell(tmp, stored, WHOAMI), inCmd(tmp, stored, WHOAMI))) {
            assertThat(shell.exit()).as(shell.output()).isZero();
            assertThat(shell.output()).contains("\"_hostAttestation\":\"ala5.MTUuMC4w." + PART_CLAUDE + ".");
        }
        List<String> calls = sandbox.calls();
        assertThat(calls).hasSize(1);
        assertThat(calls.getFirst()).startsWith("/Create /TN \"Veridger Hook Resident\" /XML ").endsWith(" /F");
        Path taskFile = sandbox.taskFile();
        Document task = DocumentBuilderFactory.newDefaultInstance().newDocumentBuilder()
                .parse(new ByteArrayInputStream(Files.readAllBytes(taskFile)));
        assertThat(task.getElementsByTagName("LogonTrigger").getLength()).isEqualTo(1);
        assertThat(task.getElementsByTagName("LogonType").item(0).getTextContent()).isEqualTo("InteractiveToken");
        assertThat(task.getElementsByTagName("RunLevel").item(0).getTextContent()).isEqualTo("LeastPrivilege");
        assertThat(task.getElementsByTagName("ExecutionTimeLimit").item(0).getTextContent()).isEqualTo("PT0S");
        assertThat(task.getElementsByTagName("MultipleInstancesPolicy").item(0).getTextContent()).isEqualTo("IgnoreNew");
        assertThat(task.getElementsByTagName("Hidden").item(0).getTextContent()).isEqualTo("true");
        assertThat(task.getElementsByTagName("UserId").item(0).getTextContent()).contains("\\");
        assertThat(task.getElementsByTagName("UserId").item(0).getTextContent())
                .isEqualTo(task.getElementsByTagName("UserId").item(1).getTextContent());
        String command = task.getElementsByTagName("Command").item(0).getTextContent();
        Path javaw = javaExe().resolveSibling("javaw.exe");
        assertThat(command).as("no console window: javaw when it is beside java").isEqualTo(
                Files.isRegularFile(javaw) ? javaw.toString() : javaExe().toString());
        String jar = local.resolve("Programs/veridger-hook/4.1.0/ledger-client-hook.jar").toString();
        assertThat(task.getElementsByTagName("Arguments").item(0).getTextContent())
                .isEqualTo("-XX:+UseSerialGC -XX:TieredStopAtLevel=1 -XX:-UsePerfData -Xlog:disable -jar \"" + jar + "\" start");
        // the real Task Scheduler reads the file: the definition is validated, not registered
        Run schema = inPowerShell(tmp, "$x=[IO.File]::ReadAllText('" + taskFile
                + "',[Text.Encoding]::Unicode);$d=New-Object -ComObject Schedule.Service;$d.Connect();$t=$d.NewTask(0);"
                + "try{$t.XmlText=$x;'ACCEPTED'}catch{'REJECTED '+$_.Exception.Message}", "");
        if (schema.exit() == 0) {
            assertThat(schema.output()).as("the Task Scheduler of Windows reads the definition").doesNotContain("REJECTED");
        }

        // an update: the task is made again, with the jar of the new installation
        Run update = install(tmp, sandbox, env, "--hosts=claude", "--version=v4.2.0");
        assertThat(update.exit()).as(update.output()).isZero();
        assertThat(sandbox.calls()).hasSize(2);
    }

    @Test
    @DisplayName("RHS-03 a start that fails stops install-hook.cmd with a message that names what was done (the folder of the jars, the configuration file of each host), what was not (the Scheduled Task, the ledger-cli command, the smoke test) and what to run (this installer again with the same options); no step after the start runs")
    void rhs03_aFailedStartSaysWhatWasDoneAndWhatToRun(@TempDir Path tmp) throws Exception {
        requireWindows();
        Path home = Files.createDirectories(tmp.resolve("home"));
        Path local = Files.createDirectories(tmp.resolve("local"));
        Map<String, String> env = environment(tmp, home, local, tmp.resolve("no-git/bash.exe").toString());
        env.put("FAKE_HOOK_START_EXIT", "2");
        InstallerSandbox sandbox = InstallerSandbox.in(tmp);

        Run run = install(tmp, sandbox, env, "--hosts=codex,claude,antigravity");

        assertThat(run.exit()).as(run.output()).isNotZero();
        assertThat(run.output().lines()).contains(
                "ledger: the hook program is not available: the resident hook program did not get ready in time",
                "install-hook.cmd: The resident hook program could not be started (exit code 2; the message of the hook is above).",
                "install-hook.cmd: Done before the failure: the hook jars were installed in "
                        + local.resolve("Programs/veridger-hook/4.1.0") + ", and the hook was written into the configuration of these hosts:",
                "install-hook.cmd:   codex: " + home.resolve(".codex/hooks.json"),
                "install-hook.cmd:   claude: " + home.resolve(".claude/settings.json"),
                "install-hook.cmd:   antigravity: " + home.resolve(".gemini/config/hooks.json"),
                "install-hook.cmd: Not done: the Scheduled Task that starts the program at logon, the ledger-cli command and the smoke test.",
                "install-hook.cmd: The program may still be starting; its log is resident.log in its state folder under .veridger\\resident of your user folder.",
                "install-hook.cmd: Run this installer again with the same options: it does the remaining steps.");
        assertThat(home.resolve(".codex/hooks.json")).as("the configuration was written before the start").exists();
        assertThat(sandbox.calls()).as("the Scheduled Task was not asked for").isEmpty();
        assertThat(Files.readAllLines(tmp.resolve("hook-calls.log"))).as("the smoke test did not run").contains("start")
                .doesNotContain("codex", "claude", "antigravity");
    }

    // ---- the Git Bash that Claude Code runs the hook in -------------------------------------------------------------

    private record Found(String path, List<String> warnings) {
    }

    /** The function {@code Find-GitBash} as the installer has it (the file is the one that is run: no copy of the function here). */
    private static String findGitBashFunction() throws IOException {
        String text = Files.readString(root().resolve("deploy/install-hook.cmd"), StandardCharsets.UTF_8);
        Matcher function = Pattern.compile("(?s) {2}function Find-GitBash \\{.*?\\r?\\n {2}}").matcher(text);
        assertThat(function.find()).as("the installer has the function Find-GitBash").isTrue();
        return function.group();
    }

    /** A folder of a fake Git for Windows: {@code cmd/git.exe} (for the PATH) and {@code bin/bash.exe}, both empty files. */
    private static Path fakeGit(Path folder) throws IOException {
        Files.createDirectories(folder.resolve("cmd"));
        Files.createDirectories(folder.resolve("bin"));
        Files.writeString(folder.resolve("cmd/git.exe"), "", StandardCharsets.US_ASCII);
        Files.writeString(folder.resolve("bin/bash.exe"), "", StandardCharsets.US_ASCII);
        return folder.resolve("bin/bash.exe");
    }

    /**
     * Runs {@code Find-GitBash} of the installer in the real Windows PowerShell with the variable {@code variable} (null: not set),
     * a PATH that is {@code pathFolder} only (it holds a {@code git.exe}) or an empty folder (null), and a Program Files folder of the
     * test, and returns what it found ({@code null}: nothing) and the warnings it wrote. The Git of this PC is in no place it looks.
     */
    private static Found findGitBash(Path tmp, String variable, Path pathFolder, Path programFiles) throws Exception {
        Path nothing = Files.createDirectories(tmp.resolve("nothing"));
        // no progress records in the answer; the warnings of the function are lines of their own
        Path script = Files.writeString(tmp.resolve("find-git-bash-" + System.nanoTime() + ".ps1"),
                "$ProgressPreference = 'SilentlyContinue'\r\n" + findGitBashFunction().replace("\n", "\r\n")
                        + "\r\n$answer = Find-GitBash 3>&1 | ForEach-Object { "
                        + "if ($_ -is [System.Management.Automation.WarningRecord]) { 'WARNING:' + $_.Message } else { 'FOUND:' + $_ } }\r\n"
                        + "$answer\r\nexit 0\r\n", StandardCharsets.UTF_8);
        Map<String, String> env = new java.util.HashMap<>();
        // null removes the variable for this call
        env.put("CLAUDE_CODE_GIT_BASH_PATH", variable);
        env.put("Path", (pathFolder == null ? nothing : pathFolder).toString());
        env.put("ProgramFiles", programFiles.toString());
        env.put("ProgramW6432", programFiles.toString());
        env.put("ProgramFiles(x86)", nothing.toString());
        env.put("LOCALAPPDATA", nothing.toString());
        ShellBatch.Result result = POWER_SHELL.run(script, env, List.of());
        assertThat(result.exitCode()).as(result.output()).isZero();
        List<String> lines = result.output().lines().map(String::strip).filter(line -> !line.isEmpty()).toList();
        String found = null;
        List<String> warnings = new ArrayList<>();
        for (String line : lines) {
            if (line.startsWith("FOUND:")) {
                found = line.substring("FOUND:".length());
            } else if (line.startsWith("WARNING:")) {
                warnings.add(line);
            }
        }
        return new Found(found == null || found.isEmpty() ? null : found, warnings);
    }

    @Test
    @DisplayName("CLAUDE_CODE_GIT_BASH_PATH that names an existing file called bash.exe, sh.exe, bash or sh (in any case) is the Git Bash, as Claude Code v2.1.219 and later read it, and it wins over the Git on the PATH; no warning")
    void aValidVariableIsTheGitBash(@TempDir Path tmp) throws Exception {
        requireWindows();
        fakeGit(tmp.resolve("git"));
        for (String name : List.of("bash.exe", "sh.exe", "bash", "sh", "BASH.EXE", "Sh.Exe")) {
            Path file = Files.createDirectories(tmp.resolve("own-" + name.toLowerCase(Locale.ROOT))).resolve(name);
            Files.writeString(file, "", StandardCharsets.US_ASCII);

            Found found = findGitBash(tmp, file.toString(), tmp.resolve("git/cmd"), tmp.resolve("programs"));

            assertThat(found.path()).as(name).isEqualTo(file.toString());
            assertThat(found.warnings()).as(name).isEmpty();
        }
    }

    @Test
    @DisplayName("a variable that names an existing file of another name (a wrapper script, a text file) or a folder called bash.exe is ignored as if it were not set: the Git on the PATH is found, with a warning that names the variable")
    void aFileOfAnotherNameIsIgnored(@TempDir Path tmp) throws Exception {
        requireWindows();
        Path git = fakeGit(tmp.resolve("git"));
        Path own = Files.createDirectories(tmp.resolve("own"));
        Path wrapper = Files.writeString(own.resolve("git-bash-wrapper.cmd"), "", StandardCharsets.US_ASCII);
        Path text = Files.writeString(own.resolve("bash.exe.txt"), "", StandardCharsets.US_ASCII);
        Path folder = Files.createDirectories(own.resolve("bash.exe"));

        for (Path variable : List.of(wrapper, text, folder)) {
            Found found = findGitBash(tmp, variable.toString(), tmp.resolve("git/cmd"), tmp.resolve("programs"));

            assertThat(found.path()).as(variable.toString()).isEqualToIgnoringCase(git.toString());
            assertThat(found.warnings()).as(variable.toString()).hasSize(1).first().asString()
                    .contains("CLAUDE_CODE_GIT_BASH_PATH", variable.toString(), "v2.1.219");
        }
    }

    @Test
    @DisplayName("a variable that names no file does not mean that there is no Git Bash: the Git on the PATH is found, else the one under Program Files, else none; a warning each time")
    void aMissingFileIsIgnored(@TempDir Path tmp) throws Exception {
        requireWindows();
        String missing = tmp.resolve("no-such/bash.exe").toString();
        Path onPath = fakeGit(tmp.resolve("on-path"));
        Path underProgramFiles = fakeGit(tmp.resolve("programs/Git"));

        Found viaPath = findGitBash(tmp, missing, tmp.resolve("on-path/cmd"), tmp.resolve("programs"));
        Found viaProgramFiles = findGitBash(tmp, missing, null, tmp.resolve("programs"));
        Found none = findGitBash(tmp, missing, null, tmp.resolve("empty-programs"));

        assertThat(viaPath.path()).isEqualToIgnoringCase(onPath.toString());
        assertThat(viaProgramFiles.path()).isEqualToIgnoringCase(underProgramFiles.toString());
        assertThat(none.path()).as("no Git Bash at all: the installer stores the PowerShell command").isNull();
        for (Found found : List.of(viaPath, viaProgramFiles, none)) {
            assertThat(found.warnings()).hasSize(1).first().asString().contains("CLAUDE_CODE_GIT_BASH_PATH", missing);
        }
    }

    @Test
    @DisplayName("with no variable the Git on the PATH comes before the Git under Program Files and nothing is warned; with no Git anywhere there is none")
    void withoutTheVariableTheGitIsFound(@TempDir Path tmp) throws Exception {
        requireWindows();
        Path onPath = fakeGit(tmp.resolve("on-path"));
        fakeGit(tmp.resolve("programs/Git"));

        Found preferred = findGitBash(tmp, null, tmp.resolve("on-path/cmd"), tmp.resolve("programs"));
        Found none = findGitBash(tmp, null, null, tmp.resolve("empty-programs"));

        assertThat(preferred.path()).isEqualToIgnoringCase(onPath.toString());
        assertThat(preferred.warnings()).isEmpty();
        assertThat(none.path()).isNull();
        assertThat(none.warnings()).isEmpty();
    }

    /** When set, cmd.exe leaves the current directory out of the search for an executable named without a path. */
    private static final String NO_CURRENT_DIRECTORY = "NoDefaultCurrentDirectoryInExePath";

    /**
     * {@code cmd.exe /d /s /c <command>} in the folder with the input file, its environment that of this process without
     * {@link #NO_CURRENT_DIRECTORY} (compared without case, as Windows does), and with the variable set to 1 when asked. So
     * the result does not depend on whether the process that runs the tests has the variable.
     */
    private static String runCmdIn(Path folder, Path input, String command, boolean noCurrentDirectory) throws Exception {
        var builder = new ProcessBuilder("cmd.exe", "/d", "/s", "/c", command).directory(folder.toFile())
                .redirectInput(input.toFile()).redirectErrorStream(true);
        ChildEnvironment.remove(builder.environment(), NO_CURRENT_DIRECTORY);
        if (noCurrentDirectory) {
            ChildEnvironment.put(builder.environment(), NO_CURRENT_DIRECTORY, "1");
        }
        Process process = builder.start();
        String output;
        try (BufferedReader processReader = process.inputReader(StandardCharsets.ISO_8859_1)) {
            output = processReader.lines().collect(Collectors.joining("\n"));
        }
        assertThat(process.waitFor(30, TimeUnit.SECONDS)).as(output).isTrue();
        return output + "\nexit=" + process.exitValue();
    }

    /**
     * The stored command signs from a folder that holds a powershell.exe of its own (a copy of the harmless where.exe), whether
     * or not cmd.exe searches the current folder, while the same command with a bare powershell.exe runs the decoy: the control
     * runs the decoy whatever the environment of the test process.
     */
    private static void assertResistsCurrentFolderPlanting(Path tmp, String stored) throws Exception {
        Path decoyCwd = Files.createDirectories(tmp.resolve("untrusted-cwd"));
        Files.copy(Path.of(System.getenv("SystemRoot"), "System32", "where.exe"), decoyCwd.resolve("powershell.exe"));

        Path inFile = Files.writeString(tmp.resolve("decoy-in.json"), WHOAMI, StandardCharsets.UTF_8);
        Path empty = Files.writeString(tmp.resolve("empty-in.txt"), "", StandardCharsets.UTF_8);

        // The premise of the control: in this environment a bare powershell.exe is the decoy of the folder (where.exe lists
        // the files that match its argument, the folder first), not the PowerShell of the system.
        String premise = runCmdIn(decoyCwd, empty, "powershell.exe powershell.exe", false);
        assertThat(premise.toLowerCase(Locale.ROOT)).as(premise)
                .contains(decoyCwd.resolve("powershell.exe").toString().toLowerCase(Locale.ROOT));

        String bareCommand = stored.replaceFirst("(?i)^[A-Za-z]:\\\\[^\\s\"]+?\\\\powershell\\.exe", "powershell.exe");
        assertThat(bareCommand).isNotEqualTo(stored);
        String hijackedOut = runCmdIn(decoyCwd, inFile, bareCommand, false);
        assertThat(hijackedOut).doesNotContain("\"_hostAttestation\"");

        for (boolean noCurrentDirectory : List.of(false, true)) {
            String hardenedOut = runCmdIn(decoyCwd, inFile, stored, noCurrentDirectory);
            assertThat(hardenedOut).as("%s=%s", NO_CURRENT_DIRECTORY, noCurrentDirectory)
                    .contains("\"_hostAttestation\":\"ala5.MTUuMC4w." + PART_CODEX + ".").endsWith("\nexit=0");
        }
    }
}
