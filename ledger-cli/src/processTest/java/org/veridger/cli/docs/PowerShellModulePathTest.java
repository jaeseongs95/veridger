// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.veridger.testing.ChildEnvironment;
import org.veridger.testing.HostShells;
import org.veridger.testing.InstallerSandbox;

/**
 * PSM-01: the Windows scripts of {@code deploy/} start Windows PowerShell 5.1 from cmd.exe, and a caller that is PowerShell 7
 * hands down a module path of its own, in which 5.1 cannot load its built-in modules (so {@code Get-FileHash} is missing). The
 * scripts start 5.1 without the module path of the caller. The test runs each script with its batch part as it is and a
 * PowerShell part of the test (it hashes a file with {@code Get-FileHash}), with a module path whose first folder has a module
 * {@code Microsoft.PowerShell.Utility} that only PowerShell 7 can load, as the module folder of PowerShell 7 has.
 */
class PowerShellModulePathTest {

    private static final String PROBE = """
            $h = (Get-FileHash -LiteralPath $env:PSM_PROBE -Algorithm SHA256).Hash\r
            Write-Output ('HASH=' + $h)\r
            exit 7\r
            """;

    private static void requireWindows(Path tmp) {
        Assumptions.assumeTrue(HostShells.hasCmdAndPowerShell(), "needs Windows cmd.exe and PowerShell");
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

    @ParameterizedTest(name = "{0}")
    @CsvSource({ "deploy/install-hook.cmd, #__VERIDGER_HOOK_PS__, 7, ''",
            "deploy/install.cmd, #__VERIDGER_INSTALL_PS__, 1, jars winsw.exe driver.jar org.postgresql.Driver owner app jdbc:x",
            "deploy/veridger-updater.cmd, #__VERIDGER_UPDATER_PS__, 7, ''" })
    @DisplayName("PSM-01 each Windows script started with the module path of PowerShell 7 runs Get-FileHash in its Windows PowerShell")
    void theWindowsPowerShellOfAScriptLoadsItsOwnModules(String script, String marker, int exit, String arguments,
            @TempDir Path tmp) throws Exception {
        requireWindows(tmp);
        InstallerSandbox sandbox = InstallerSandbox.in(tmp.resolve("sandbox"));
        // the hook installer of a run is the copy of the sandbox (its schtasks is the one of the test)
        String text = Repository.read(script.endsWith("install-hook.cmd") ? sandbox.hookInstaller(Repository.resolve(script))
                : Repository.resolve(script));
        int at = text.indexOf("\r\n" + marker + "\r\n");
        assertThat(at).as(script).isPositive();
        Path copy = Files.writeString(tmp.resolve(Path.of(script).getFileName()),
                text.substring(0, at) + "\r\n" + marker + "\r\n" + PROBE, StandardCharsets.UTF_8);
        Path probe = Files.writeString(tmp.resolve("probe.txt"), "the file of the probe\n", StandardCharsets.UTF_8);
        String expected = HexFormat.of().withUpperCase().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(probe)));

        List<String> command = new java.util.ArrayList<>(List.of("cmd.exe", "/d", "/c", copy.toString()));
        if (!arguments.isEmpty()) {
            command.addAll(List.of(arguments.split(" ")));
        }
        ProcessBuilder builder = new ProcessBuilder(command).directory(tmp.toFile()).redirectErrorStream(true);
        String inherited = builder.environment().entrySet().stream().filter(entry -> "PSModulePath".equalsIgnoreCase(entry.getKey()))
                .map(java.util.Map.Entry::getValue).findFirst().orElse("");
        ChildEnvironment.put(builder.environment(), "PSModulePath", modulesOfPowerShell7(tmp) + ";" + inherited);
        ChildEnvironment.put(builder.environment(), "PSM_PROBE", probe.toString());
        sandbox.apply(builder);

        Process process = builder.start();
        String output;
        try (BufferedReader processReader = process.inputReader(StandardCharsets.ISO_8859_1)) {
            output = processReader.lines().collect(Collectors.joining("\n"));
        }
        assertThat(process.waitFor(120, TimeUnit.SECONDS)).as(output).isTrue();

        assertThat(output).as(script).contains("HASH=" + expected).doesNotContain("Get-FileHash");
        assertThat(process.exitValue()).as(output).isEqualTo(exit);
        assertThat(output.toLowerCase(Locale.ROOT)).doesNotContain("not recognized");
    }
}
