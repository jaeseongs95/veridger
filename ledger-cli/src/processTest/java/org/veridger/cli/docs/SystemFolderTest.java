// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.testing.ChildEnvironment;
import org.veridger.testing.HostShells;
import org.veridger.testing.InstallerSandbox;

/**
 * SYF-01 to SYF-04: the Windows scripts of {@code deploy/} run the programs of Windows (Windows PowerShell, schtasks, sc,
 * ssh-keygen, cmd) from the system folder that Windows names, and no variable of the environment of their caller changes which
 * program runs: not {@code SystemRoot}, not the {@code PATH}, and no variable of a test. The batch part takes the folder of the
 * cmd.exe that runs it; the PowerShell part asks Windows ({@code [Environment]::SystemDirectory}).
 */
class SystemFolderTest {

    /** The prefix of the variables of each script (VH_SYS32, VI_SYS32, VU_SYS32). */
    private static final Map<String, String> PREFIXES = Map.of("deploy/install-hook.cmd", "VH", "deploy/install.cmd", "VI",
            "deploy/veridger-updater.cmd", "VU");

    /** A quoted powershell.exe, sc.exe or schtasks.exe below the folder of a variable of the batch part. */
    private static final Pattern QUOTED_PROGRAM = Pattern.compile(
            "(?i)\"%(\\w+)%\\\\(?:WindowsPowerShell\\\\v1\\.0\\\\powershell|sc|schtasks)\\.exe\"");

    private static void requireWindows(Path tmp) {
        Assumptions.assumeTrue(HostShells.hasCmdAndPowerShell(), "needs Windows cmd.exe and PowerShell");
    }

    /** The system folder of this machine as the environment of the test names it (the test trusts its own environment). */
    private static Path system32() {
        return Path.of(System.getenv("SystemRoot"), "System32");
    }

    /** A Windows folder of the caller: a System32 with a powershell.exe, a schtasks.exe and an OpenSSH\ssh-keygen.exe that are where.exe. */
    private static Path decoyRoot(Path tmp) throws Exception {
        Path root = tmp.resolve("decoy-root");
        Path system = Files.createDirectories(root.resolve("System32"));
        Path where = system32().resolve("where.exe");
        Files.copy(where, Files.createDirectories(system.resolve("WindowsPowerShell/v1.0")).resolve("powershell.exe"));
        Files.copy(where, system.resolve("schtasks.exe"));
        Files.copy(where, system.resolve("sc.exe"));
        Files.copy(where, Files.createDirectories(system.resolve("OpenSSH")).resolve("ssh-keygen.exe"));
        return root;
    }

    private static String run(ProcessBuilder builder) throws Exception {
        Process process = builder.redirectErrorStream(true).start();
        String output;
        try (BufferedReader processReader = process.inputReader(StandardCharsets.ISO_8859_1)) {
            output = processReader.lines().collect(Collectors.joining("\n"));
        }
        assertThat(process.waitFor(120, TimeUnit.SECONDS)).as(output).isTrue();
        return process.exitValue() + " " + output;
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({ "deploy/install-hook.cmd, #__VERIDGER_HOOK_PS__, ''",
            "deploy/install.cmd, #__VERIDGER_INSTALL_PS__, jars winsw.exe driver.jar org.postgresql.Driver owner app jdbc:x",
            "deploy/veridger-updater.cmd, #__VERIDGER_UPDATER_PS__, ''" })
    @DisplayName("SYF-01 each Windows script started with SystemRoot and windir naming a folder of the caller (whose System32 has a powershell.exe of its own) runs the Windows PowerShell of the system folder, and gives it the Windows folder of the system")
    void theBatchPartStartsThePowerShellOfTheSystem(String script, String marker, String arguments, @TempDir Path tmp)
            throws Exception {
        requireWindows(tmp);
        String text = Repository.read(script);
        int at = text.indexOf("\r\n" + marker + "\r\n");
        assertThat(at).as(script).isPositive();
        Path copy = Files.writeString(tmp.resolve(Path.of(script).getFileName()), text.substring(0, at) + "\r\n" + marker + "\r\n"
                + "Write-Output ('PSHOME=' + $PSHOME)\r\nWrite-Output ('ROOT=' + $env:SystemRoot)\r\nexit 0\r\n",
                StandardCharsets.UTF_8);
        Path decoy = decoyRoot(tmp);
        List<String> command = new ArrayList<>(List.of(system32().resolve("cmd.exe").toString(), "/d", "/c", copy.toString()));
        if (!arguments.isEmpty()) {
            command.addAll(List.of(arguments.split(" ")));
        }
        ProcessBuilder builder = new ProcessBuilder(command).directory(tmp.toFile());
        ChildEnvironment.put(builder.environment(), "SystemRoot", decoy.toString());
        ChildEnvironment.put(builder.environment(), "windir", decoy.toString());
        ChildEnvironment.put(builder.environment(), "__APPDIR__", decoy.resolve("System32") + "\\");
        ChildEnvironment.remove(builder.environment(), "PSModulePath");
        InstallerSandbox.in(tmp.resolve("sandbox")).apply(builder);

        String output = run(builder).toLowerCase(Locale.ROOT);

        assertThat(output).as(script).contains(("pshome=" + system32().resolve("WindowsPowerShell\\v1.0")).toLowerCase(Locale.ROOT))
                .contains(("root=" + system32().getParent()).toLowerCase(Locale.ROOT))
                .doesNotContain(decoy.toString().toLowerCase(Locale.ROOT));
    }

    @Test
    @DisplayName("SYF-02 the schtasks of install-hook.cmd, run as the script runs it, is the schtasks.exe of the system folder even when SystemRoot names a folder of the caller and a variable of a test and the PATH name a schtasks of the caller")
    void theSchtasksOfTheHookInstallerIsTheOneOfTheSystem(@TempDir Path tmp) throws Exception {
        requireWindows(tmp);
        Path decoy = decoyRoot(tmp);
        Path decoyLog = tmp.resolve("decoy.log");
        Path decoyCmd = Files.writeString(Files.createDirectories(tmp.resolve("decoy-path")).resolve("schtasks.cmd"),
                "@echo DECOY %*>> \"" + decoyLog + "\"\r\n@exit /b 0\r\n", StandardCharsets.US_ASCII);
        String script = Repository.read("deploy/install-hook.cmd");
        Matcher block = Pattern.compile("(?ms)^  \\$schtasksExe = .*?(?=^  function Register-HookAutostart)").matcher(script);
        assertThat(block.find()).isTrue();
        String probe = "$env:SystemRoot = '" + decoy + "'\n$env:VERIDGER_TEST_SCHTASKS = '" + decoyCmd + "'\n"
                + "$env:Path = '" + decoyCmd.getParent() + ";' + $env:Path\n" + block.group()
                + "\nWrite-Output ('EXE=' + $schtasksExe)\n$res = Invoke-Schtasks @('/?')\nWrite-Output ('EXIT=' + $res.ExitCode)\n"
                + "Write-Output $res.Text\n";
        ProcessBuilder builder = new ProcessBuilder(system32().resolve("WindowsPowerShell\\v1.0\\powershell.exe").toString(),
                "-NoProfile", "-NonInteractive", "-EncodedCommand",
                Base64.getEncoder().encodeToString(probe.getBytes(StandardCharsets.UTF_16LE)));
        ChildEnvironment.remove(builder.environment(), "PSModulePath");

        String output = run(builder);

        assertThat(output.toLowerCase(Locale.ROOT)).contains(("exe=" + system32().resolve("schtasks.exe")).toLowerCase(Locale.ROOT));
        assertThat(output).startsWith("0 ").contains("EXIT=0").contains("SCHTASKS");
        assertThat(decoyLog).doesNotExist();
    }

    @ParameterizedTest
    @ValueSource(strings = { "deploy/install-hook.cmd", "deploy/install.cmd", "deploy/veridger-updater.cmd" })
    @DisplayName("SYF-03 the code of each Windows script names no program of Windows through SystemRoot, windir or a variable of a test, and the batch part starts PowerShell, sc and schtasks only from the system folder it took from cmd.exe")
    void noVariableNamesAProgram(String script) {
        String text = Repository.read(script);
        List<String> code = text.lines().filter(line -> !line.strip().toLowerCase(Locale.ROOT).startsWith("rem ")
                && !line.strip().startsWith("#")).toList();
        String prefix = PREFIXES.get(script);
        assertThat(code).as(script).noneMatch(line -> line.contains("$env:SystemRoot") || line.contains("$env:windir")
                || line.contains("VERIDGER_TEST_"));
        assertThat(code).as(script).filteredOn(line -> line.contains("%SystemRoot%"))
                .allMatch(line -> "set \"windir=%SystemRoot%\"".equals(line.strip()));
        assertThat(text).as(script).contains("set \"__APPDIR__=\"\r\nset \"" + prefix + "_SYS32=%__APPDIR__:~0,-1%\"\r\n");
        for (String line : code) {
            Matcher program = QUOTED_PROGRAM.matcher(line);
            while (program.find()) {
                assertThat(program.group(1)).as(line).isEqualTo(prefix + "_SYS32");
            }
        }
        assertThat(String.join("\n", code)).as(script).contains("Join-Path ([Environment]::SystemDirectory) 'OpenSSH\\ssh-keygen.exe'");
    }

    @Test
    @DisplayName("SYF-04 a hook installer of the sandbox names the schtasks of the sandbox in place of the one of the system, and a script without exactly one line that names the program is refused")
    void theSandboxCopy(@TempDir Path tmp) throws Exception {
        InstallerSandbox sandbox = InstallerSandbox.in(tmp);
        Path copy = sandbox.hookInstaller(Repository.resolve("deploy/install-hook.cmd"));
        String text = Files.readString(copy, StandardCharsets.UTF_8);
        assertThat(text).doesNotContain("Join-Path ([Environment]::SystemDirectory) 'schtasks.exe'")
                .contains("  $schtasksExe = '" + sandbox.folder().resolve("schtasks.cmd") + "'\r\n");
        assertThat(text.replace("  $schtasksExe = '" + sandbox.folder().resolve("schtasks.cmd") + "'", ""))
                .isEqualTo(Repository.read("deploy/install-hook.cmd").replace(InstallerSandbox.SCHTASKS_LINE, ""));

        Path none = Files.writeString(tmp.resolve("none.cmd"), "@echo off\r\n", StandardCharsets.US_ASCII);
        Path two = Files.writeString(tmp.resolve("two.cmd"), InstallerSandbox.SCHTASKS_LINE + "\r\n" + InstallerSandbox.SCHTASKS_LINE
                + "\r\n", StandardCharsets.US_ASCII);
        for (Path refused : List.of(none, two)) {
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> sandbox.hookInstaller(refused))
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining("schtasks");
        }
    }
}
