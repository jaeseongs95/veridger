// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.testing.HostShells;
import org.veridger.testing.ShellBatch;

/**
 * The batch of Windows PowerShell that the tests of the Windows scripts share: many scripts run in one {@code powershell.exe},
 * and what one script changes does not reach the next. The batch runs as the extension of the class, as in the tests that use it.
 */
class ShellBatchTest {

    @TempDir
    static Path tmp;

    @RegisterExtension
    static final ShellBatch BATCH = ShellBatch.powerShell();

    @BeforeAll
    static void requireWindows() {
        Assumptions.assumeTrue(HostShells.hasCmdAndPowerShell(), "needs Windows PowerShell");
    }

    private static Path script(String name, String text) throws Exception {
        return Files.writeString(tmp.resolve(name), "\uFEFF" + text.replace("\n", "\r\n"), StandardCharsets.UTF_8);
    }

    @Test
    @DisplayName("SHB-01 the scripts of a batch run in one Windows PowerShell and each gives its exit code and its output")
    void manyScriptsRunInOneProcess() throws Exception {
        Path pid = script("pid.ps1", "Write-Output $PID\nexit 0\n");
        Path codes = script("codes.ps1", "Write-Output ('first ' + $args[0])\nWrite-Output 'second'\nexit [int]$args[1]\n");

        String first = BATCH.run(pid).output();
        assertThat(BATCH.run(codes, "a", "3")).isEqualTo(new ShellBatch.Result(3, "first a\nsecond"));
        assertThat(BATCH.run(codes, "b", "0").codeAndOutput()).isEqualTo("0 first b\nsecond");
        assertThat(BATCH.run(pid).output()).as("the same process").isEqualTo(first).isNotEqualTo(String.valueOf(ProcessHandle.current().pid()));
    }

    @Test
    @DisplayName("SHB-02 the arguments reach the script as they are: spaces, quotes, a single quote, Korean text and an empty one")
    void argumentsArePassedAsTheyAre() throws Exception {
        Path echo = script("echo.ps1", "foreach ($a in $args) { Write-Output ('[' + $a + ']') }\nWrite-Output ('count=' + $args.Count)\nexit 0\n");

        assertThat(BATCH.run(echo, "a b", "say \"hi\"", "it's", "한글 경로", "").output())
                .isEqualTo("[a b]\n[say \"hi\"]\n[it's]\n[한글 경로]\n[]\ncount=5");
        assertThat(BATCH.run(echo).output()).as("no argument").isEqualTo("count=0");
    }

    @Test
    @DisplayName("SHB-03 a variable given to one script, one the script sets, one it changes and one of the session it removes are as before for the next script")
    void theEnvironmentOfAScriptStaysWithIt() throws Exception {
        Path change = script("change.ps1", """
                Write-Output ('given=' + $env:SHB_GIVEN)
                $env:SHB_SET = 'x'
                Remove-Item env:TEMP
                $env:SystemRoot = 'C:\\nowhere'
                exit 0
                """);
        Path read = script("read.ps1", """
                Write-Output ('given=' + $env:SHB_GIVEN + ' set=' + $env:SHB_SET + ' temp=' + $env:TEMP + ' root=' + $env:SystemRoot)
                exit 0
                """);

        assertThat(BATCH.run(change, Map.of("SHB_GIVEN", "g"), List.of()).output()).isEqualTo("given=g");
        assertThat(BATCH.run(read).output())
                .isEqualTo("given= set= temp=" + System.getenv("TEMP") + " root=" + System.getenv("SystemRoot"));
    }

    @Test
    @DisplayName("SHB-04 a variable can be removed for one script, and each script starts in the folder of its call whatever the one before did")
    void removedVariablesAndTheLocation() throws Exception {
        Path where = script("where.ps1", """
                Write-Output ((Get-Location).Path + '|' + [Environment]::CurrentDirectory + '|' + $env:TEMP)
                Set-Location $env:SystemRoot
                [Environment]::CurrentDirectory = $env:SystemRoot
                exit 0
                """);
        Path folder = Files.createDirectories(tmp.resolve("run here"));
        Map<String, String> noTemp = new HashMap<>();
        noTemp.put("TEMP", null);

        assertThat(BATCH.run(where, noTemp, List.of(), folder, ShellBatch.DEFAULT_TIMEOUT).output())
                .isEqualTo(folder + "|" + folder + "|");
        // the script before moved to the folder of Windows; the next one starts in the folder of its own call, with TEMP back
        Path other = Files.createDirectories(tmp.resolve("other"));
        assertThat(BATCH.run(where, Map.of(), List.of(), other, ShellBatch.DEFAULT_TIMEOUT).output())
                .isEqualTo(other + "|" + other + "|" + System.getenv("TEMP"));
    }

    @Test
    @DisplayName("SHB-05 an error that the script does not catch ends it with code 1 and its message, after what it wrote")
    void anUncaughtErrorIsCodeOne() throws Exception {
        Path fail = script("fail.ps1", "Write-Output 'before'\nthrow 'the script failed'\n");
        Path silent = script("silent.ps1", "Write-Output 'no exit'\n");

        ShellBatch.Result result = BATCH.run(fail);
        assertThat(result.exitCode()).isEqualTo(1);
        assertThat(result.output()).startsWith("before\n").contains("the script failed");
        assertThat(BATCH.run(silent)).as("no exit and no error").isEqualTo(new ShellBatch.Result(0, "no exit"));
    }

    @Test
    @DisplayName("SHB-06 a script that runs past its time limit fails the call, and the next call runs in a new Windows PowerShell")
    void aScriptPastItsTimeLimitEndsTheSession() throws Exception {
        Path pid = script("pid2.ps1", "Write-Output $PID\nexit 0\n");
        Path hang = script("hang.ps1", "Write-Output 'waiting'\nStart-Sleep -Seconds 60\nexit 0\n");
        String before = BATCH.run(pid).output();

        assertThatThrownBy(() -> BATCH.run(hang, Map.of(), List.of(), tmp, Duration.ofSeconds(2)))
                .isInstanceOf(AssertionError.class).hasMessageContaining("did not end within PT2S");
        // the old session was killed; its end is awaited, as the kill does not wait
        assertThat(ProcessHandle.of(Long.parseLong(before)).map(old -> old.onExit().join().isAlive()).orElse(false))
                .as("the old session is ended").isFalse();
        String after = BATCH.run(pid).output();
        assertThat(after).isNotEqualTo(before);
    }
}
