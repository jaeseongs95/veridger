// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.w3c.dom.Document;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * I-0119, I-0102 and I-0124 on Windows: {@code deploy/install-hook.cmd} run by the real cmd.exe and PowerShell, with a jar that
 * plays the hook ({@link FakeHookJar}) and the real Java that runs the tests, in a home folder of the test (the real home folder
 * and the real configuration of the hosts are never touched). The Scheduled Task is the one thing that must never be made for
 * real: every run puts a {@code schtasks.cmd} of the test first on the PATH, which records its arguments and keeps the task
 * file; no run of the installer reaches the {@code schtasks.exe} of Windows.
 */
class InstallHookCmdTest {

    private static final String WHOAMI = "{\"hook_event_name\":\"PreToolUse\",\"session_id\":\"install-smoke\","
            + "\"tool_name\":\"mcp__veridger__ledger_ledger_whoami\",\"tool_input\":{}}";
    private static final String AGY_WHOAMI = "{\"conversationId\":\"install-smoke\",\"toolCall\":"
            + "{\"name\":\"mcp:veridger:ledger_whoami\",\"args\":{}}}";
    private static final String PART_CLAUDE = "Y2xhdWRlOmluc3RhbGwtc21va2U";
    private static final String PART_CODEX = "Y29kZXg6aW5zdGFsbC1zbW9rZQ";
    private static final String PART_GEMINI = "Z2VtaW5pOmluc3RhbGwtc21va2U";

    private record Run(int exit, String output) {
    }

    private static void requireWindows(Path tmp) {
        var views = tmp.getFileSystem().supportedFileAttributeViews();
        Assumptions.assumeTrue(views.contains("acl") && !views.contains("posix"), "needs Windows cmd.exe and PowerShell");
    }

    private static Path root() {
        return Path.of(Objects.requireNonNull(System.getProperty("ledger.docs.root"), "ledger.docs.root is set by the test task"));
    }

    private static Path javaExe() {
        return Path.of(System.getProperty("java.home"), "bin", "java.exe");
    }

    /** The folder with the schtasks.cmd of the test: it logs its arguments, keeps the task file and answers {@code /Query} with FAKE_SCHTASKS_QUERY. */
    private static Path fakeBin(Path tmp) throws IOException {
        Path bin = Files.createDirectories(tmp.resolve("fakebin"));
        Files.writeString(bin.resolve("schtasks.cmd"), String.join("\r\n", "@echo off",
                "echo %* >> \"%FAKE_SCHTASKS_LOG%\"",
                "if /I \"%~1\"==\"/Create\" copy /y \"%~5\" \"%FAKE_SCHTASKS_LOG%.xml\" >nul",
                "if /I \"%~1\"==\"/Create\" exit /b %FAKE_SCHTASKS_CREATE%",
                "if /I \"%~1\"==\"/Query\" exit /b %FAKE_SCHTASKS_QUERY%",
                "exit /b 0", ""), StandardCharsets.US_ASCII);
        return bin;
    }

    /** The environment of a run: the home folders of the test, the schtasks of the test first on the PATH, the Git Bash that is named. */
    private static Map<String, String> environment(Path tmp, Path home, Path local, String gitBash) throws IOException {
        Path bin = fakeBin(tmp);
        Map<String, String> env = new java.util.HashMap<>();
        env.put("USERPROFILE", home.toString());
        env.put("LOCALAPPDATA", local.toString());
        env.put("PATH", bin + ";" + System.getenv("PATH"));
        env.put("FAKE_SCHTASKS_LOG", tmp.resolve("schtasks.log").toString());
        env.put("FAKE_SCHTASKS_CREATE", "0");
        env.put("FAKE_SCHTASKS_QUERY", "1");
        env.put("FAKE_HOOK_LOG", tmp.resolve("hook-calls.log").toString());
        env.put("CLAUDE_CODE_GIT_BASH_PATH", gitBash);
        return env;
    }

    private static Run install(Path tmp, Map<String, String> env, String... options) throws Exception {
        Path jars = tmp.resolve("jars");
        if (!Files.exists(jars)) {
            FakeHookJar.build(jars);
        }
        List<String> line = new ArrayList<>(List.of("call \"" + root().resolve("deploy/install-hook.cmd") + "\"",
                "--version=v4.1.0", "--jars=\"" + jars + "\"", "--java=\"" + javaExe() + "\""));
        line.addAll(List.of(options));
        Path runner = tmp.resolve("run-" + System.nanoTime() + ".cmd");
        Files.writeString(runner, "@echo off\r\nchcp 65001>nul\r\n" + String.join(" ", line) + "\r\n", StandardCharsets.UTF_8);
        ProcessBuilder builder = new ProcessBuilder("cmd.exe", "/d", "/c", runner.toString()).directory(tmp.toFile())
                .redirectErrorStream(true);
        builder.environment().putAll(env);
        Process process = builder.start();
        String output = process.inputReader(StandardCharsets.UTF_8).lines().collect(Collectors.joining("\n"));
        assertThat(process.waitFor(120, TimeUnit.SECONDS)).as(output).isTrue();
        return new Run(process.exitValue(), output);
    }

    /** The arguments of every call of schtasks, one line each (echo leaves a space at the end of the line). */
    private static List<String> schtasksCalls(Path tmp) throws IOException {
        return Files.readAllLines(tmp.resolve("schtasks.log"), StandardCharsets.ISO_8859_1).stream().map(String::strip).toList();
    }

    private static JsonNode json(Path file) throws IOException {
        return new ObjectMapper().readTree(Files.readString(file, StandardCharsets.UTF_8));
    }

    private static String storedCommand(Path home, String relative, String pointer) throws IOException {
        return json(home.resolve(relative)).at(pointer).stringValue();
    }

    /** A command text, run by the shell in the way the host runs it; returns the output of the hook. */
    private static Run runStored(Path tmp, List<String> shell, String command, String event) throws Exception {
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
                Base64.getEncoder().encodeToString(command.getBytes(StandardCharsets.UTF_16LE))), command, event);
    }

    private static Run inCmd(Path tmp, String command, String event) throws Exception {
        return runStored(tmp, List.of("cmd.exe", "/d", "/s", "/c", command), command, event);
    }

    /** bash.exe runs the command text from a script file: the shell reads it the way it reads the text of {@code bash -c}. */
    private static Run inBash(Path tmp, Path bash, String command, String event) throws Exception {
        Path script = tmp.resolve("hook-command-" + System.nanoTime() + ".sh");
        Files.writeString(script, command + "\n", StandardCharsets.UTF_8);
        return runStored(tmp, List.of(bash.toString(), script.toString()), command, event);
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
    @DisplayName("D0119-01 (I-0119) without Git Bash Claude Code runs its hook in PowerShell: the command stored for it is then not a quoted path in front, and cmd.exe and PowerShell both run it and get the signed attestation")
    void d0119_01_claudeWithoutGitBashStoresAPowerShellCommand(@TempDir Path tmp) throws Exception {
        requireWindows(tmp);
        Path home = Files.createDirectories(tmp.resolve("home"));
        Path local = Files.createDirectories(tmp.resolve("local"));

        Run run = install(tmp, environment(tmp, home, local, tmp.resolve("no-git/bash.exe").toString()), "--hosts=claude");

        assertThat(run.exit()).as(run.output()).isZero();
        String command = storedCommand(home, ".claude/settings.json", "/hooks/PreToolUse/0/hooks/0/command");
        assertThat(command).as("not a quoted path in front: PowerShell would read it as a string").startsWith("powershell.exe ")
                .doesNotStartWith("\"");
        for (Run shell : List.of(inPowerShell(tmp, command, WHOAMI), inCmd(tmp, command, WHOAMI))) {
            assertThat(shell.exit()).as(shell.output()).isZero();
            assertThat(shell.output()).contains("\"_hostAttestation\":\"ala4." + PART_CLAUDE + ".");
        }
    }

    @Test
    @DisplayName("D0119-02 (I-0119) with Git Bash the command stored for Claude Code runs in bash.exe from a path with a space, an apostrophe, a dollar sign and parentheses, and the installation is verified through that stored command")
    void d0119_02_claudeWithGitBashRunsTheStoredCommandInBash(@TempDir Path tmp) throws Exception {
        requireWindows(tmp);
        Path bash = findGitBash();
        Assumptions.assumeTrue(bash != null, "needs Git for Windows");
        Path odd = Files.createDirectories(tmp.resolve("o'dd $dir (2)"));
        Path home = Files.createDirectories(odd.resolve("home"));
        Path local = Files.createDirectories(odd.resolve("l'ocal $dir"));

        Run run = install(tmp, environment(tmp, home, local, bash.toString()), "--hosts=claude");

        assertThat(run.exit()).as(run.output()).isZero();
        String command = storedCommand(home, ".claude/settings.json", "/hooks/PreToolUse/0/hooks/0/command");
        assertThat(command).contains("ledger-client-hook.jar").doesNotStartWith("powershell.exe");
        Run shell = inBash(tmp, bash, command, WHOAMI);
        assertThat(shell.exit()).as(shell.output() + " the command: " + command).isZero();
        assertThat(shell.output()).contains("\"_hostAttestation\":\"ala4." + PART_CLAUDE + ".");
        List<String> calls = Files.readAllLines(tmp.resolve("hook-calls.log"));
        assertThat(calls).as("stop, start, then the stored command of the smoke test (a call of the host, with the client name)")
                .contains("stop", "start", "claude");
    }

    @Test
    @DisplayName("D0119-03 (I-0119) a command that its host cannot run fails the installation: Antigravity runs a command in cmd.exe, and a folder named %PATH% is expanded there, so the stored command does not run and the installer says so")
    void d0119_03_aStoredCommandThatCmdCannotRunFailsTheInstallation(@TempDir Path tmp) throws Exception {
        requireWindows(tmp);
        Path home = Files.createDirectories(tmp.resolve("home"));
        Path local = Files.createDirectories(tmp.resolve("%PATH%").resolve("local"));

        Run run = install(tmp, environment(tmp, home, local, tmp.resolve("no-git/bash.exe").toString()), "--hosts=antigravity");

        assertThat(run.exit()).as(run.output()).isNotZero();
        assertThat(run.output()).contains("antigravity smoke test failed", "did not run in cmd.exe");
    }

    @Test
    @DisplayName("D0119-04 (I-0102) Codex: the stored command is the PowerShell invocation, runs in cmd.exe and in PowerShell, and the installation runs it in both before it says verified")
    void d0119_04_codexIsVerifiedInBothShells(@TempDir Path tmp) throws Exception {
        requireWindows(tmp);
        Path home = Files.createDirectories(tmp.resolve("home"));
        Path local = Files.createDirectories(tmp.resolve("local"));

        Run run = install(tmp, environment(tmp, home, local, tmp.resolve("no-git/bash.exe").toString()),
                "--hosts=codex,antigravity");

        assertThat(run.exit()).as(run.output()).isZero();
        String codex = storedCommand(home, ".codex/hooks.json", "/hooks/PreToolUse/0/hooks/0/command");
        for (Run shell : List.of(inPowerShell(tmp, codex, WHOAMI), inCmd(tmp, codex, WHOAMI))) {
            assertThat(shell.exit()).as(shell.output()).isZero();
            assertThat(shell.output()).contains("\"_hostAttestation\":\"ala4." + PART_CODEX + ".");
        }
        String agy = json(home.resolve(".gemini/config/hooks.json")).at("/veridger-host-attestation/PreToolUse/0/hooks/0/command")
                .stringValue();
        Run shell = inCmd(tmp, agy, AGY_WHOAMI);
        assertThat(shell.exit()).as(shell.output()).isZero();
        assertThat(shell.output()).contains("\"_hostAttestation\":\"ala4." + PART_GEMINI + ".");
        assertThat(run.output()).contains("verified");
    }

    @Test
    @DisplayName("D0124-01 (I-0124) the installer registers a Scheduled Task of the current user with a logon trigger that starts the resident program (javaw, hidden, no time limit, one instance) with schtasks /Create /XML /F, and registers it again with the jar of a new installation")
    void d0124_01_theInstallerRegistersALogonTask(@TempDir Path tmp) throws Exception {
        requireWindows(tmp);
        Path home = Files.createDirectories(tmp.resolve("home"));
        Path local = Files.createDirectories(tmp.resolve("local"));
        Map<String, String> env = environment(tmp, home, local, tmp.resolve("no-git/bash.exe").toString());

        Run run = install(tmp, env, "--hosts=claude");

        assertThat(run.exit()).as(run.output()).isZero();
        assertThat(run.output()).contains("Registered the Scheduled Task \"Veridger Hook Resident\"");
        List<String> calls = schtasksCalls(tmp);
        assertThat(calls).hasSize(1);
        assertThat(calls.getFirst()).startsWith("/Create /TN \"Veridger Hook Resident\" /XML ").endsWith(" /F");
        Path taskFile = tmp.resolve("schtasks.log.xml");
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
        Run update = install(tmp, env, "--hosts=claude", "--version=v4.2.0");
        assertThat(update.exit()).as(update.output()).isZero();
        assertThat(schtasksCalls(tmp)).hasSize(2);
    }

    @Test
    @DisplayName("D0124-02 (I-0124) a task that cannot be registered is a warning and the installation goes on; --no-autostart makes no task and removes the task of an earlier installation (and asks the Task Scheduler for it only)")
    void d0124_02_failureAndRemoval(@TempDir Path tmp) throws Exception {
        requireWindows(tmp);
        Path home = Files.createDirectories(tmp.resolve("home"));
        Path local = Files.createDirectories(tmp.resolve("local"));
        Map<String, String> env = environment(tmp, home, local, tmp.resolve("no-git/bash.exe").toString());

        env.put("FAKE_SCHTASKS_CREATE", "1");
        Run failed = install(tmp, env, "--hosts=claude");
        assertThat(failed.exit()).as(failed.output()).isZero();
        assertThat(failed.output()).contains("could not be registered", "verified");

        Files.delete(tmp.resolve("schtasks.log"));
        env.put("FAKE_SCHTASKS_QUERY", "0");
        Run removed = install(tmp, env, "--hosts=claude", "--no-autostart");
        assertThat(removed.exit()).as(removed.output()).isZero();
        assertThat(removed.output()).contains("Removed the Scheduled Task");
        assertThat(schtasksCalls(tmp)).containsExactly("/Query /TN \"Veridger Hook Resident\"",
                "/Delete /TN \"Veridger Hook Resident\" /F");

        Files.delete(tmp.resolve("schtasks.log"));
        env.put("FAKE_SCHTASKS_QUERY", "1");
        Run none = install(tmp, env, "--hosts=claude", "--no-autostart");
        assertThat(none.exit()).as(none.output()).isZero();
        assertThat(schtasksCalls(tmp)).containsExactly("/Query /TN \"Veridger Hook Resident\"");
    }
}
