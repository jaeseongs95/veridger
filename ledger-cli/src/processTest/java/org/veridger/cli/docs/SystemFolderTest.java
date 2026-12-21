// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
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
 *
 * <p>PSM-01: a caller that is PowerShell 7 hands down a module path of its own, in which Windows PowerShell 5.1 cannot load its
 * built-in modules (so {@code Get-FileHash} is missing). The scripts start 5.1 without the module path of the caller. SYF-01 and
 * PSM-01 are checked in one run of each script: its batch part as it is and a PowerShell part of the test.
 */
class SystemFolderTest {

    /** The prefix of the variables of each script (VH_SYS32, VI_SYS32, VU_SYS32). */
    private static final Map<String, String> PREFIXES = Map.of("deploy/install-hook.cmd", "VH", "deploy/install.cmd", "VI",
            "deploy/veridger-updater.cmd", "VU");

    /** The PowerShell part of the test: the folder of the PowerShell that runs it, the Windows folder it got, a hash, exit 7. */
    private static final String PROBE = """
            Write-Output ('PSHOME=' + $PSHOME)\r
            Write-Output ('ROOT=' + $env:SystemRoot)\r
            $h = (Get-FileHash -LiteralPath $env:PSM_PROBE -Algorithm SHA256).Hash\r
            Write-Output ('HASH=' + $h)\r
            exit 7\r
            """;

    /** The PowerShell part of SYF-05: the access list of the folder it runs from, one line each, then exit 7. */
    private static final String FOLDER_PROBE = """
            $acl = Get-Acl -LiteralPath $PSScriptRoot\r
            Write-Output ('PROTECTED=' + $acl.AreAccessRulesProtected)\r
            $owner = $acl.GetOwner([System.Security.Principal.SecurityIdentifier]).Value\r
            Write-Output ('OWNER=' + $owner)\r
            foreach ($r in $acl.GetAccessRules($true, $true, [System.Security.Principal.SecurityIdentifier])) { Write-Output ('RULE=' + $r.IdentityReference.Value + ' inherited=' + $r.IsInherited + ' ' + $r.AccessControlType) }\r
            exit 7\r
            """;

    /** A quoted powershell.exe, sc.exe or schtasks.exe below the folder of a variable of the batch part. */
    private static final Pattern QUOTED_PROGRAM = Pattern.compile(
            "(?i)\"%(\\w+)%\\\\(?:WindowsPowerShell\\\\v1\\.0\\\\powershell|sc|schtasks)\\.exe\"");

    private static void requireWindows() {
        Assumptions.assumeTrue(HostShells.hasCmdAndPowerShell(), "needs Windows cmd.exe and PowerShell");
    }

    private record Result(int exit, String output) {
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

    /** A module folder whose Microsoft.PowerShell.Utility is one of PowerShell 7 (Windows PowerShell 5.1 cannot load it). */
    private static Path modulesOfPowerShell7(Path tmp) throws Exception {
        Path module = Files.createDirectories(tmp.resolve("ps7-modules").resolve("Microsoft.PowerShell.Utility"));
        Files.writeString(module.resolve("Microsoft.PowerShell.Utility.psd1"), String.join("\r\n", "@{",
                "  ModuleVersion = '7.0.0.0'", "  GUID = '1da87e53-152b-403e-98dc-74d7b4d63d59'",
                "  CompatiblePSEditions = @('Core')", "  PowerShellVersion = '7.0'",
                "  NestedModules = @('Microsoft.PowerShell.Commands.Utility.dll')", "  CmdletsToExport = @('Get-FileHash')", "}",
                ""), StandardCharsets.US_ASCII);
        return module.getParent();
    }

    private static Result run(ProcessBuilder builder) throws Exception {
        Process process = builder.redirectErrorStream(true).start();
        String output;
        try (BufferedReader processReader = process.inputReader(StandardCharsets.ISO_8859_1)) {
            output = processReader.lines().collect(Collectors.joining("\n"));
        }
        assertThat(process.waitFor(120, TimeUnit.SECONDS)).as(output).isTrue();
        return new Result(process.exitValue(), output);
    }

    /**
     * The start of a run of a copy of the script whose PowerShell part is {@code part}: cmd.exe of the system folder with the
     * copy and the arguments (words separated by a space), in {@code tmp}, with the environment of the sandbox of the test.
     */
    private static ProcessBuilder withPowerShellPart(String script, String marker, String part, String arguments, Path tmp)
            throws Exception {
        String text = Repository.read(script);
        int at = text.indexOf("\r\n" + marker + "\r\n");
        assertThat(at).as(script).isPositive();
        Path copy = Files.writeString(tmp.resolve(Path.of(script).getFileName()),
                text.substring(0, at) + "\r\n" + marker + "\r\n" + part, StandardCharsets.UTF_8);
        List<String> command = new ArrayList<>(List.of(system32().resolve("cmd.exe").toString(), "/d", "/c", copy.toString()));
        if (!arguments.isEmpty()) {
            command.addAll(List.of(arguments.split(" ")));
        }
        ProcessBuilder builder = new ProcessBuilder(command).directory(tmp.toFile());
        InstallerSandbox.in(tmp.resolve("sandbox")).apply(builder);
        return builder;
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({ "deploy/install-hook.cmd, #__VERIDGER_HOOK_PS__, 7, ''",
            "deploy/install.cmd, #__VERIDGER_INSTALL_PS__, 1, jars winsw.exe driver.jar org.postgresql.Driver owner app jdbc:x",
            "deploy/veridger-updater.cmd, #__VERIDGER_UPDATER_PS__, 7, ''" })
    @DisplayName("SYF-01 / PSM-01 each Windows script started with SystemRoot and windir naming a folder of the caller (whose System32 has a powershell.exe of its own) and with the module path of PowerShell 7 runs the Windows PowerShell of the system folder and gives it the Windows folder of the system; that PowerShell loads its own modules (Get-FileHash hashes a file, no command is unknown) and the script ends with its exit code for the exit 7 of its PowerShell part (7, and 1 for install.cmd)")
    void theBatchPartStartsThePowerShellOfTheSystemWithItsOwnModules(String script, String marker, int exit, String arguments,
            @TempDir Path tmp) throws Exception {
        requireWindows();
        Path probe = Files.writeString(tmp.resolve("probe.txt"), "the file of the probe\n", StandardCharsets.UTF_8);
        String expected = HexFormat.of().withUpperCase().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(probe)));
        Path decoy = decoyRoot(tmp);
        ProcessBuilder builder = withPowerShellPart(script, marker, PROBE, arguments, tmp);
        ChildEnvironment.put(builder.environment(), "SystemRoot", decoy.toString());
        ChildEnvironment.put(builder.environment(), "windir", decoy.toString());
        ChildEnvironment.put(builder.environment(), "__APPDIR__", decoy.resolve("System32") + "\\");
        // the module path of a PowerShell 7 caller: its own module folder first, then the one the test had
        String inherited = builder.environment().entrySet().stream().filter(entry -> "PSModulePath".equalsIgnoreCase(entry.getKey()))
                .map(Map.Entry::getValue).findFirst().orElse("");
        ChildEnvironment.put(builder.environment(), "PSModulePath", modulesOfPowerShell7(tmp) + ";" + inherited);
        ChildEnvironment.put(builder.environment(), "PSM_PROBE", probe.toString());

        Result result = run(builder);

        String output = result.output().toLowerCase(Locale.ROOT);
        assertThat(output).as(script).contains(("pshome=" + system32().resolve("WindowsPowerShell\\v1.0")).toLowerCase(Locale.ROOT))
                .contains(("root=" + system32().getParent()).toLowerCase(Locale.ROOT))
                .doesNotContain(decoy.toString().toLowerCase(Locale.ROOT))
                .doesNotContain("not recognized");
        assertThat(result.output()).as(script).contains("HASH=" + expected).doesNotContain("Get-FileHash");
        assertThat(result.exit()).as(result.output()).isEqualTo(exit);
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({ "deploy/install-hook.cmd, #__VERIDGER_HOOK_PS__, 7, ''",
            "deploy/install.cmd, #__VERIDGER_INSTALL_PS__, 1, jars winsw.exe driver.jar org.postgresql.Driver owner app jdbc:x",
            "deploy/veridger-updater.cmd, #__VERIDGER_UPDATER_PS__, 7, ''" })
    @DisplayName("SYF-05 the folder each Windows script writes its PowerShell part into has an access list of its own: no inherited entry, and full control only for SYSTEM and its owner (Administrators when elevated, else the user); no other account, such as Users or Authenticated Users, may write into it")
    void thePowerShellPartRunsFromAFolderOnlyItsOwnerCanChange(String script, String marker, int exit, String arguments,
            @TempDir Path tmp) throws Exception {
        requireWindows();
        Result result = run(withPowerShellPart(script, marker, FOLDER_PROBE, arguments, tmp));

        List<String> lines = result.output().lines().map(String::strip).toList();
        assertThat(lines).as(result.output()).contains("PROTECTED=True");
        String owner = lines.stream().filter(line -> line.startsWith("OWNER=")).map(line -> line.substring("OWNER=".length()))
                .findFirst().orElseThrow();
        List<String> rules = lines.stream().filter(line -> line.startsWith("RULE=")).toList();
        assertThat(rules).as(result.output()).isNotEmpty()
                .allMatch(rule -> rule.endsWith(" inherited=False Allow"))
                .allMatch(rule -> rule.startsWith("RULE=S-1-5-18 ") || rule.startsWith("RULE=" + owner + " "))
                .noneMatch(rule -> rule.startsWith("RULE=S-1-5-32-545 ") || rule.startsWith("RULE=S-1-5-11 "));
        assertThat(result.exit()).as(result.output()).isEqualTo(exit);
    }

    @Test
    @DisplayName("SYF-02 the schtasks of install-hook.cmd, run as the script runs it, is the schtasks.exe of the system folder even when SystemRoot names a folder of the caller and a variable of a test and the PATH name a schtasks of the caller")
    void theSchtasksOfTheHookInstallerIsTheOneOfTheSystem(@TempDir Path tmp) throws Exception {
        requireWindows();
        Path decoy = decoyRoot(tmp);
        Path decoyLog = tmp.resolve("decoy.log");
        Path decoyCmd = Files.writeString(Files.createDirectories(tmp.resolve("decoy-path")).resolve("schtasks.cmd"),
                "@echo DECOY %*>> \"" + decoyLog + "\"\r\n@exit /b 0\r\n", StandardCharsets.US_ASCII);
        String script = Repository.read("deploy/install-hook.cmd");
        Matcher block = Pattern.compile("(?ms)^ {2}\\$schtasksExe = .*?(?=^ {2}function Register-HookAutostart)").matcher(script);
        assertThat(block.find()).isTrue();
        String probe = "$env:SystemRoot = '" + decoy + "'\n$env:VERIDGER_TEST_SCHTASKS = '" + decoyCmd + "'\n"
                + "$env:Path = '" + decoyCmd.getParent() + ";' + $env:Path\n" + block.group()
                + "\nWrite-Output ('EXE=' + $schtasksExe)\n$res = Invoke-Schtasks @('/?')\nWrite-Output ('EXIT=' + $res.ExitCode)\n"
                + "Write-Output $res.Text\n";
        ProcessBuilder builder = new ProcessBuilder(system32().resolve("WindowsPowerShell\\v1.0\\powershell.exe").toString(),
                "-NoProfile", "-NonInteractive", "-EncodedCommand",
                Base64.getEncoder().encodeToString(probe.getBytes(StandardCharsets.UTF_16LE)));
        ChildEnvironment.remove(builder.environment(), "PSModulePath");

        Result result = run(builder);

        assertThat(result.output().toLowerCase(Locale.ROOT)).contains(("exe=" + system32().resolve("schtasks.exe")).toLowerCase(Locale.ROOT));
        assertThat(result.exit()).as(result.output()).isZero();
        assertThat(result.output()).contains("EXIT=0").contains("SCHTASKS");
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
