// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.testing.ChildEnvironment;
import org.veridger.testing.InstallerSandbox;

/**
 * the installers of the client hook ({@code deploy/install-hook.sh} on Linux and macOS,
 * {@code deploy/install-hook.cmd} on Windows) put the {@code ledger-cli} command on the PC, because the files of an attachment travel
 * with {@code ledger-cli attachments-upload} and {@code attachments-download} and a client PC had no such command. The jars are fakes
 * ({@link FakeHookJar}, {@link FakeCliJar}) run by the real Java of the tests, in a home folder and a command folder of the test: the
 * real home, the real {@code PATH}, the real settings of the hosts and the real registrations with the system are never touched
 * ({@code --no-autostart} registers nothing, and on Windows every run takes its environment from {@link InstallerSandbox}).
 */
class InstallHookCliCommandTest {

    private record Run(int exit, String output) {
    }

    private static Path root() {
        return Path.of(Objects.requireNonNull(System.getProperty("ledger.docs.root"), "ledger.docs.root is set by the test task"));
    }

    private static boolean runs(List<String> command) {
        try {
            Process process = new ProcessBuilder(command).redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            return process.waitFor(20, TimeUnit.SECONDS) && process.exitValue() == 0;
        } catch (IOException | InterruptedException unavailable) {
            if (unavailable instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return false;
        }
    }

    private static void requirePosix(Path tmp) {
        Assumptions.assumeTrue(org.veridger.testing.HostShells.hasPosixShell(), "needs a POSIX shell");
        Assumptions.assumeTrue(runs(List.of("sh", "-c", "command -v python3 >/dev/null 2>&1 && command -v base64 >/dev/null 2>&1")),
                "needs a POSIX sh with python3 and base64");
    }

    private static void requireWindows(Path tmp) {
        Assumptions.assumeTrue(org.veridger.testing.HostShells.hasCmdAndPowerShell(), "needs Windows cmd.exe and PowerShell");
    }

    /** A directory of release files of your own: the fake hook jars and, when asked, the fake jar of the command. */
    private static Path jars(Path tmp, String name, boolean withCli) throws IOException {
        Path jars = tmp.resolve(name);
        FakeHookJar.build(jars);
        if (withCli) {
            FakeCliJar.build(jars);
        }
        return jars;
    }

    private static List<String> lines(String output) {
        return output.lines().map(String::strip).toList();
    }

    // ------------------------------------------------------------------ Linux and macOS

    private static Run installSh(Path tmp, Path base, Path jars, String... options) throws Exception {
        List<String> command = new ArrayList<>(List.of("sh", root().resolve("deploy/install-hook.sh").toString(), "--version=v4.1.0",
                "--jars=" + jars, "--java=" + Path.of(System.getProperty("java.home"), "bin", "java"), "--hosts=claude",
                "--no-autostart"));
        command.addAll(List.of(options));
        ProcessBuilder builder = new ProcessBuilder(command).directory(tmp.toFile()).redirectErrorStream(true);
        ChildEnvironment.remove(builder.environment(), ChildEnvironment.JVM_OPTION_VARIABLES);
        ChildEnvironment.put(builder.environment(), "HOME", base.resolve("home").toString());
        ChildEnvironment.put(builder.environment(), "XDG_DATA_HOME", base.resolve("data").toString());
        ChildEnvironment.put(builder.environment(), "XDG_CONFIG_HOME", base.resolve("config").toString());
        Process process = builder.start();
        String output;
        try (BufferedReader processReader = process.inputReader(StandardCharsets.UTF_8)) {
            output = processReader.lines().collect(Collectors.joining("\n"));
        }
        assertThat(process.waitFor(120, TimeUnit.SECONDS)).as(output).isTrue();
        return new Run(process.exitValue(), output);
    }

    private static Run runCommand(Path command, String... arguments) throws Exception {
        List<String> line = new ArrayList<>(List.of(command.toString()));
        line.addAll(List.of(arguments));
        Process process = new ProcessBuilder(line).redirectErrorStream(true).start();
        String output;
        try (BufferedReader processReader = process.inputReader(StandardCharsets.UTF_8)) {
            output = processReader.lines().collect(Collectors.joining("\n"));
        }
        assertThat(process.waitFor(60, TimeUnit.SECONDS)).as(output).isTrue();
        return new Run(process.exitValue(), output);
    }

    @Test
    @DisplayName("install-hook.sh puts ledger-cli.jar in the folder of its version and a ledger-cli command in the command folder (from a path with a space, an apostrophe and a dollar sign) that runs the jar with the Java of the installation and passes every argument on; an update writes it again, a file of another origin is kept as .backup, and a directory of your own jars without ledger-cli.jar installs no command")
    void installShWritesTheCommand(@TempDir Path tmp) throws Exception {
        requirePosix(tmp);
        Path base = Files.createDirectories(tmp.resolve("o'dd $dir (2)"));
        Path bin = base.resolve("bin");
        Path command = bin.resolve("ledger-cli");
        Path jars = jars(tmp, "jars", true);
        Files.createDirectories(bin);
        Files.writeString(command, "#!/bin/sh\necho mine\n");

        Run first = installSh(tmp, base, jars, "--cli-bin=" + bin);

        assertThat(first.exit()).as(first.output()).isZero();
        Path installed = base.resolve("data/veridger-cli/4.1.0/ledger-cli.jar");
        assertThat(installed).isRegularFile().hasSameBinaryContentAs(jars.resolve("ledger-cli.jar"));
        assertThat(command).isRegularFile().isExecutable();
        assertThat(Files.readString(bin.resolve("ledger-cli.backup"))).as("the file of another origin is kept").contains("echo mine");
        String quotedJar = "'" + installed.toString().replace("'", "'\\''") + "'";
        assertThat(Files.readString(command)).startsWith("#!/bin/sh\n# Written by deploy/install-hook.sh")
                .contains("-jar " + quotedJar);
        assertThat(first.output()).contains("installed the ledger-cli command", "kept as");
        Run called = runCommand(command, "attachments-upload", "plan", "--operation-key=it's a $key", "--file-list=a b.txt");
        assertThat(called.exit()).as(called.output()).isZero();
        assertThat(lines(called.output())).containsExactly("ledger-cli:", "[attachments-upload]", "[plan]",
                "[--operation-key=it's a $key]", "[--file-list=a b.txt]");

        Run update = installSh(tmp, base, jars, "--cli-bin=" + bin);
        assertThat(update.exit()).as(update.output()).isZero();
        assertThat(update.output()).doesNotContain("kept as");
        assertThat(Files.readString(bin.resolve("ledger-cli.backup"))).as("an update does not touch the file kept").contains("echo mine");
        assertThat(lines(runCommand(command, "attachments-download").output())).containsExactly("ledger-cli:", "[attachments-download]");

        Path ownJars = jars(tmp, "own-jars", false);
        Path otherBin = base.resolve("other-bin");
        Run none = installSh(tmp, base, ownJars, "--cli-bin=" + otherBin);
        assertThat(none.exit()).as(none.output()).isZero();
        assertThat(none.output()).contains("no ledger-cli.jar in", "the ledger-cli command is not installed");
        assertThat(otherBin.resolve("ledger-cli")).doesNotExist();
    }

    @Test
    @DisplayName("without --cli-bin the command goes to .local/bin of the home folder, and a command folder that is not on the PATH is a warning that names it, not a failure")
    void theDefaultCommandFolder(@TempDir Path tmp) throws Exception {
        requirePosix(tmp);
        Path base = Files.createDirectories(tmp.resolve("base"));
        Path jars = jars(tmp, "jars", true);

        Run run = installSh(tmp, base, jars);

        assertThat(run.exit()).as(run.output()).isZero();
        Path command = base.resolve("home/.local/bin/ledger-cli");
        assertThat(command).isRegularFile().isExecutable();
        assertThat(run.output()).contains("warning: " + base.resolve("home/.local/bin") + " is not on your PATH");
        assertThat(lines(runCommand(command, "mcp-check").output())).containsExactly("ledger-cli:", "[mcp-check]");
    }

    // ------------------------------------------------------------------ Windows

    private static Run installCmd(Path tmp, InstallerSandbox sandbox, Path home, Path local, Path jars, String... options)
            throws Exception {
        List<String> line = new ArrayList<>(List.of("call \"" + sandbox.hookInstaller(root().resolve("deploy/install-hook.cmd")) + "\"",
                "--version=v4.1.0", "--jars=\"" + jars + "\"", "--java=\"" + Path.of(System.getProperty("java.home"), "bin", "java.exe") + "\"",
                "--hosts=antigravity", "--no-autostart"));
        line.addAll(List.of(options));
        Path runner = tmp.resolve("run-" + System.nanoTime() + ".cmd");
        Files.writeString(runner, "@echo off\r\nchcp 65001>nul\r\n" + String.join(" ", line) + "\r\n", StandardCharsets.UTF_8);
        ProcessBuilder builder = new ProcessBuilder("cmd.exe", "/d", "/c", runner.toString()).directory(tmp.toFile())
                .redirectErrorStream(true);
        Map<String, String> env = new HashMap<>();
        env.put("USERPROFILE", home.toString());
        env.put("LOCALAPPDATA", local.toString());
        env.put("FAKE_HOOK_LOG", tmp.resolve("hook-calls.log").toString());
        ChildEnvironment.putAll(builder.environment(), env);
        sandbox.apply(builder);
        Process process = builder.start();
        String output;
        try (BufferedReader processReader = process.inputReader(StandardCharsets.UTF_8)) {
            output = processReader.lines().collect(Collectors.joining("\n"));
        }
        assertThat(process.waitFor(120, TimeUnit.SECONDS)).as(output).isTrue();
        return new Run(process.exitValue(), output);
    }

    /** The output of the command file run by cmd.exe with these arguments (a runner file, so that the arguments are those of the batch file). */
    private static Run runCmd(Path tmp, Path command, String arguments) throws Exception {
        Path runner = tmp.resolve("call-" + System.nanoTime() + ".cmd");
        Files.writeString(runner, "@echo off\r\ncall \"" + command + "\" " + arguments + "\r\n", StandardCharsets.UTF_8);
        Process process = new ProcessBuilder("cmd.exe", "/d", "/c", runner.toString()).redirectErrorStream(true).start();
        String output;
        try (BufferedReader processReader = process.inputReader(Charset.defaultCharset())) {
            output = processReader.lines().collect(Collectors.joining("\n"));
        }
        assertThat(process.waitFor(60, TimeUnit.SECONDS)).as(output).isTrue();
        return new Run(process.exitValue(), output);
    }

    @Test
    @DisplayName("install-hook.cmd puts ledger-cli.jar in Programs\\veridger-cli of its version and a ledger-cli.cmd in the command folder (by default Microsoft\\WindowsApps of the user, so no PATH is edited) that runs the jar with the Java of the installation, passes every argument on and the exit code back; an update writes it again, a file of another origin is kept as .backup, and a directory of your own jars without ledger-cli.jar installs no command")
    void installCmdWritesTheCommand(@TempDir Path tmp) throws Exception {
        requireWindows(tmp);
        Path home = Files.createDirectories(tmp.resolve("home dir"));
        Path local = Files.createDirectories(tmp.resolve("local app"));
        Path jars = jars(tmp, "jars", true);
        InstallerSandbox sandbox = InstallerSandbox.in(tmp);

        Run first = installCmd(tmp, sandbox, home, local, jars);

        assertThat(first.exit()).as(first.output()).isZero();
        Path installed = local.resolve("Programs/veridger-cli/4.1.0/ledger-cli.jar");
        Path command = local.resolve("Microsoft/WindowsApps/ledger-cli.cmd");
        assertThat(installed).isRegularFile().hasSameBinaryContentAs(jars.resolve("ledger-cli.jar"));
        assertThat(command).isRegularFile();
        List<String> text = Files.readAllLines(command, StandardCharsets.ISO_8859_1);
        assertThat(text.get(0)).isEqualTo("@echo off");
        assertThat(text.get(1)).startsWith("rem Written by deploy\\install-hook.cmd");
        assertThat(text).contains("\"" + Path.of(System.getProperty("java.home"), "bin", "java.exe") + "\" -jar \"" + installed + "\" %*",
                "exit /b %ERRORLEVEL%");
        assertThat(first.output()).contains("Installed the ledger-cli command");
        Run called = runCmd(tmp, command, "attachments-upload plan \"--operation-key=a key\" \"--file-list=a b.txt\"");
        assertThat(called.exit()).as(called.output()).isZero();
        assertThat(lines(called.output())).containsExactly("ledger-cli:", "[attachments-upload]", "[plan]", "[--operation-key=a key]",
                "[--file-list=a b.txt]");

        Run update = installCmd(tmp, sandbox, home, local, jars);
        assertThat(update.exit()).as(update.output()).isZero();
        assertThat(Files.readString(command)).contains("-jar \"" + installed + "\"");
        assertThat(local.resolve("Microsoft/WindowsApps/ledger-cli.cmd.backup")).as("our own file is replaced, not kept").doesNotExist();

        Path bin = Files.createDirectories(tmp.resolve("bin"));
        Files.writeString(bin.resolve("ledger-cli.cmd"), "@echo mine\r\n");
        Run other = installCmd(tmp, sandbox, home, local, jars, "--cli-bin=\"" + bin + "\"");
        assertThat(other.exit()).as(other.output()).isZero();
        assertThat(Files.readString(bin.resolve("ledger-cli.cmd.backup"))).contains("@echo mine");
        assertThat(lines(runCmd(tmp, bin.resolve("ledger-cli.cmd"), "mcp-check").output())).containsExactly("ledger-cli:", "[mcp-check]");

        Path ownJars = jars(tmp, "own-jars", false);
        Path emptyBin = tmp.resolve("empty-bin");
        Run none = installCmd(tmp, sandbox, home, local, ownJars, "--cli-bin=\"" + emptyBin + "\"");
        assertThat(none.exit()).as(none.output()).isZero();
        assertThat(none.output()).contains("no ledger-cli.jar in", "the ledger-cli command is not installed");
        assertThat(emptyBin.resolve("ledger-cli.cmd")).doesNotExist();
    }
}
