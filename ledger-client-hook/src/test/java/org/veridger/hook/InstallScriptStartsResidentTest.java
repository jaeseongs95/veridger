// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.veridger.hookclient.ResidentAddress;
import org.veridger.testing.ChildEnvironment;
import org.veridger.testing.HostShells;
import org.veridger.testing.InstallerSandbox;

/**
 * the installation and the update start the resident program, which is a server that runs until it is stopped. The two
 * installers of {@code deploy/} run for real here, with the built jars, in a home folder of the test (the home folder of the
 * Java processes is a wrapper of the test that puts {@code -Duser.home} in front, {@code HOME}/{@code USERPROFILE}, the data
 * folder and the key folder are the test's own): the real home folder, the real settings of the hosts and the real program
 * of the user are never touched. The wrapper writes the last argument of every call of the installer to a log, so that the order
 * of the steps is seen: the old program is stopped, the new one is started, then the smoke test of each host runs. With
 * {@code --no-autostart}: the registration of the program with the system (a Scheduled Task, a systemd user service) is tested
 * with fakes of the system commands ({@code InstallHookCmdTest} and {@code InstallHookShTest} of the CLI module); this test
 * never makes one. On Windows {@code --no-autostart} still asks the Task Scheduler for the task of the user and deletes it: the
 * run takes the environment of {@link InstallerSandbox}, so that it asks a {@code schtasks.cmd} of the test and never the real
 * program.
 */
@ExtendWith(HookExtension.class)
class InstallScriptStartsResidentTest {

    private static final Path DEPLOY = Path.of(System.getProperty("ledger.deploy.dir"));

    @Test
    @DisplayName("INS-054 the installer (install-hook.cmd on Windows, install-hook.sh elsewhere) leaves the resident program running: stop, then start, then the smoke tests; an update (second run) replaces the program the same way")
    void theInstallerLeavesTheResidentProgramRunning(TestWorkspace workspace) throws Exception {
        boolean cmdAndPowerShell = HostShells.hasCmdAndPowerShell();
        Assumptions.assumeTrue(cmdAndPowerShell || HostShells.hasPosixShell(),
                "needs either cmd.exe + PowerShell or /bin/sh");
        Path home = Files.createDirectories(workspace.home());
        Path log = workspace.root().resolve("java-calls.log");
        Path jars = HookJar.JAR.getParent();
        Path wrapper = cmdAndPowerShell ? windowsWrapper(workspace, log) : posixWrapper(workspace, log);
        InstallerSandbox sandbox = InstallerSandbox.in(workspace.root());
        List<String> command = cmdAndPowerShell
                ? List.of("cmd.exe", "/d", "/c", windowsRunner(workspace, jars, wrapper, sandbox).toString())
                : List.of("sh", DEPLOY.resolve("install-hook.sh").toString(), "--hosts=codex", "--jars=" + jars,
                        "--java=" + wrapper, "--no-autostart");
        if (!cmdAndPowerShell) {
            Assumptions.assumeTrue(runs(List.of("sh", "-c", "command -v python3 >/dev/null 2>&1 && command -v base64 >/dev/null 2>&1")),
                    "needs a POSIX sh with python3 and base64");
        }

        assertThat(Residents.running(home)).as("nothing runs before the installation").isEmpty();
        String first = install(workspace, sandbox, command, cmdAndPowerShell);
        ResidentAddress installed = Residents.running(home).getFirst();
        assertThat(Residents.running(home)).as("the installation left one resident program running: %s", first).hasSize(1);
        assertThat(Residents.startsOf(home)).as("one start in all: the installer started it, the smoke test found it").isEqualTo(1);
        List<String> calls = Files.readAllLines(log);
        assertThat(calls).as("the last argument of every call of Java").contains("stop", "start", "codex");
        assertThat(calls.indexOf("start")).as("start comes after stop").isGreaterThan(calls.indexOf("stop"));
        assertThat(calls.indexOf("codex")).as("the smoke test comes after start").isGreaterThan(calls.indexOf("start"));

        String second = install(workspace, sandbox, command, cmdAndPowerShell);
        List<ResidentAddress> after = Residents.running(home);
        assertThat(after).as("the update left one resident program running: %s", second).hasSize(1);
        assertThat(after.getFirst().pid()).as("a new program: the old one was stopped").isNotEqualTo(installed.pid());
        assertThat(Residents.isLive(installed)).as("the program of the first installation has ended").isFalse();
        if (cmdAndPowerShell) {
            assertThat(sandbox.calls()).as("--no-autostart asked the schtasks of the test (and only it) for the task, once per run")
                    .containsExactly("/Query /TN \"Veridger Hook Resident\"", "/Query /TN \"Veridger Hook Resident\"");
        }
    }

    /** One run of the installer; fails the test with its output if it does not end with exit 0. */
    private static String install(TestWorkspace workspace, InstallerSandbox sandbox, List<String> command, boolean windows)
            throws Exception {
        Path out = workspace.root().resolve("install-" + System.nanoTime() + ".out");
        ProcessBuilder builder = new ProcessBuilder(command).directory(workspace.work().toFile()).redirectErrorStream(true)
                .redirectOutput(out.toFile());
        ChildEnvironment.remove(builder.environment(), ChildEnvironment.JVM_OPTION_VARIABLES);
        ChildEnvironment.put(builder.environment(), HookJar.KEY_DIR_VARIABLE, workspace.keys().toString());
        ChildEnvironment.put(builder.environment(), "LOGGING_LEVEL_ORG_VERIDGER_HOOK_RESIDENT", "INFO");
        if (windows) {
            ChildEnvironment.put(builder.environment(), "USERPROFILE", workspace.home().toString());
            ChildEnvironment.put(builder.environment(), "LOCALAPPDATA", workspace.root().resolve("local").toString());
            sandbox.apply(builder);
        } else {
            ChildEnvironment.put(builder.environment(), "HOME", workspace.home().toString());
            ChildEnvironment.put(builder.environment(), "XDG_DATA_HOME", workspace.root().resolve("data").toString());
        }
        Process process = builder.start();
        if (!process.waitFor(120, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new AssertionError("the installer did not finish in 120 s: " + Files.readString(out, StandardCharsets.UTF_8));
        }
        String text = Files.readString(out, StandardCharsets.UTF_8);
        assertThat(process.exitValue()).as(text).isZero();
        return text;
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

    /** A Java of the test: logs the last argument, then runs the real Java of the tests with the home folder of the workspace. */
    private static Path posixWrapper(TestWorkspace workspace, Path log) throws IOException {
        Path wrapper = workspace.root().resolve("java-wrapper.sh");
        Files.writeString(wrapper, "#!/bin/sh\nfor a; do last=$a; done\nprintf '%s\\n' \"$last\" >> \"" + log + "\"\nexec \""
                + HookJar.JAVA + "\" -Duser.home=\"" + workspace.home() + "\" \"$@\"\n", StandardCharsets.UTF_8);
        assertThat(wrapper.toFile().setExecutable(true)).isTrue();
        return wrapper;
    }

    private static Path windowsWrapper(TestWorkspace workspace, Path log) throws IOException {
        Path wrapper = workspace.root().resolve("java-wrapper.cmd");
        Files.writeString(wrapper, "@echo off\r\nset \"last=\"\r\nfor %%A in (%*) do set \"last=%%~A\"\r\n>>\"" + log
                + "\" echo %last%\r\n\"" + HookJar.JAVA + ".exe\" \"-Duser.home=" + workspace.home() + "\" %*\r\nexit /b %ERRORLEVEL%\r\n",
                StandardCharsets.US_ASCII);
        return wrapper;
    }

    private static Path windowsRunner(TestWorkspace workspace, Path jars, Path wrapper, InstallerSandbox sandbox)
            throws IOException {
        Path runner = workspace.root().resolve("run-install.cmd");
        Files.writeString(runner, "@echo off\r\nchcp 65001>nul\r\ncall \"" + sandbox.hookInstaller(DEPLOY.resolve("install-hook.cmd"))
                + "\" --hosts=codex --jars=\"" + jars + "\" --java=\"" + wrapper + "\" --no-autostart\r\n", StandardCharsets.UTF_8);
        return runner;
    }
}
