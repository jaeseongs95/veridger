// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.testing.ChildEnvironment;
import org.veridger.testing.HostShells;

/**
 * The child process helper of the Windows scripts (Invoke-ChildProcess, the same block in every script: WindowsChildBlock),
 * run by Windows PowerShell: what it gives the child, what it returns, and that it ends a child at its time limit.
 */
class DeployChildProcessTest {

    private static final String SCRIPT = "deploy/veridger-updater.cmd";

    @Test
    @DisplayName("Invoke-ChildProcess gives the child the stdin file byte for byte (under a UTF-8 console input encoding too), writes its output, returns its exit code, and ends a child that outlives its time")
    void theHelperRunsWaitsAndEnds(@TempDir Path tmp) throws Exception {
        Assumptions.assumeTrue(HostShells.hasCmdAndPowerShell(), "needs Windows PowerShell and cmd.exe");
        Path cmd = HostShells.findCmdExe().orElseThrow();
        byte[] input = "line one\r\nzweite Zeile \u00fc\n".getBytes(StandardCharsets.UTF_8);
        Path stdin = Files.write(tmp.resolve("in.txt"), input);
        String harness = "$ErrorActionPreference = 'Stop'\r\n" + WindowsChildBlock.of(SCRIPT).replace("\n", "\r\n") + "\r\n"
                + """
                        $cmd = $args[0]; $dir = $args[1]
                        $ps = Join-Path ([Environment]::SystemDirectory) 'WindowsPowerShell\\v1.0\\powershell.exe'
                        function Copy-Input($name) {
                          $copyPath = Join-Path $dir $name
                          $code = "`$i = [Console]::OpenStandardInput(); `$f = [IO.File]::Create('$copyPath'); `$i.CopyTo(`$f); `$f.Close(); [Console]::Out.Write('out-line'); [Console]::Error.Write('err-line'); exit 7"
                          $encoded = [Convert]::ToBase64String([Text.Encoding]::Unicode.GetBytes($code))
                          return Invoke-ChildProcess $ps ('-NoProfile -NonInteractive -EncodedCommand ' + $encoded) (Join-Path $dir 'in.txt') (Join-Path $dir 'o.txt') (Join-Path $dir 'e.txt') 60
                        }
                        Write-Output ('EXIT=' + (Copy-Input 'copy.txt'))
                        # code page 65001: the console input encoding has a byte order mark, which must not reach the child
                        [Console]::InputEncoding = [System.Text.Encoding]::UTF8
                        Write-Output ('UTF8INPUT=' + [Console]::InputEncoding.GetPreamble().Length)
                        Write-Output ('EXIT65001=' + (Copy-Input 'copy65001.txt'))
                        Write-Output ('INPUTAFTER=' + [Console]::InputEncoding.GetPreamble().Length)
                        $started = [DateTime]::UtcNow
                        try {
                          $null = Invoke-ChildProcess $cmd '/d /c "ping -n 30 127.0.0.1 >nul"' $null (Join-Path $dir 'o2.txt') (Join-Path $dir 'e2.txt') 2
                          Write-Output 'TIMEOUT=none'
                        } catch {
                          Write-Output ('TIMEOUT=' + $_.Exception.Message)
                        }
                        Write-Output ('ELAPSED=' + [int]([DateTime]::UtcNow - $started).TotalSeconds)
                        """.replace("\n", "\r\n");
        Path script = Files.writeString(tmp.resolve("harness.ps1"), harness, StandardCharsets.UTF_8);

        List<String> output = powershell(script, cmd.toString(), tmp.toString());

        assertThat(output).contains("EXIT=7", "UTF8INPUT=3", "EXIT65001=7", "INPUTAFTER=3");
        assertThat(Files.readAllBytes(tmp.resolve("copy.txt"))).as("the child read the stdin file as it is").isEqualTo(input);
        assertThat(Files.readAllBytes(tmp.resolve("copy65001.txt"))).as("no byte order mark of the console input encoding").isEqualTo(input);
        assertThat(Files.readString(tmp.resolve("o.txt"), StandardCharsets.UTF_8)).contains("out-line");
        assertThat(Files.readString(tmp.resolve("e.txt"), StandardCharsets.UTF_8)).contains("err-line");
        assertThat(output).anySatisfy(line -> assertThat(line).startsWith("TIMEOUT=").contains("did not finish within 2 seconds"));
        int elapsed = output.stream().filter(l -> l.startsWith("ELAPSED=")).map(l -> Integer.parseInt(l.substring(8))).findFirst()
                .orElseThrow();
        assertThat(elapsed).as("the child was ended at its limit, not after its 30 seconds").isLessThan(20);
    }

    private static List<String> powershell(Path script, String... arguments) throws IOException, InterruptedException {
        List<String> command = new java.util.ArrayList<>(List.of("powershell.exe", "-NoProfile", "-ExecutionPolicy", "Bypass", "-File",
                script.toString()));
        command.addAll(List.of(arguments));
        ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true);
        ChildEnvironment.remove(builder.environment(), "PSModulePath");
        Process process = builder.start();
        List<String> output;
        try (BufferedReader processReader = process.inputReader(StandardCharsets.UTF_8)) {
            output = processReader.lines().toList();
        }
        assertThat(process.waitFor(120, TimeUnit.SECONDS)).as(String.join("\n", output)).isTrue();
        assertThat(process.exitValue()).as(String.join("\n", output)).isZero();
        return output;
    }
}
