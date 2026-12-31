// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.archchecks;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** Scripts of the workflows, run in the shell of this host with values that no server knows. */
@VeridgerKind("UNIT")
class WorkflowScriptsTest {

    @TempDir
    private Path work;

    private WorkflowScript.Ran run(String script, Map<String, String> environment) throws IOException, InterruptedException {
        return WorkflowScript.run(work, script, environment);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8716")
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    @DisplayName("the runner is told to hide the host of any server whose address the script gets through the environment")
    void theHostOfAnotherServerIsHidden() throws IOException, InterruptedException {
        WorkflowScript.Ran ran = run("hide-address.sh", Map.of("HIDE_ADDRESS", " https://ledger.example.test/ "));

        assertThat(ran.exit()).as("%s", ran.output()).isZero();
        assertThat(ran.output()).startsWith("::add-mask::ledger.example.test").allMatch(line -> line.startsWith("::add-mask::"));
        assertThat(run("hide-address.sh", Map.of("HIDE_ADDRESS", ""))).isEqualTo(new WorkflowScript.Ran(0, List.of()));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWSE02")
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    @DisplayName("the WinSW that an earlier run left is taken without a download when the installer lists its digest, and a list without digests stops the script")
    void aKeptWinSwIsTakenByItsDigest() throws IOException, InterruptedException {
        Files.writeString(work.resolve("winsw.exe"), "abc");
        // the SHA-256 of the three bytes "abc"
        Files.writeString(work.resolve("install.cmd"), "for %%H in (00 ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad) "
                + "do if /i \"%VI_ACTUAL%\"==\"%%H\" exit /b 0\r\n");

        WorkflowScript.Ran taken = WorkflowScript.run(work, "fetch-winsw.sh", Map.of(), "winsw.exe", "install.cmd");

        assertThat(taken.exit()).as("%s", taken.output()).isZero();
        assertThat(taken.output()).singleElement().asString().startsWith("WinSW 2.12.0 with the SHA-256 ba7816bf");

        Files.writeString(work.resolve("install.cmd"), "rem no digest\r\n");
        WorkflowScript.Ran refused = WorkflowScript.run(work, "fetch-winsw.sh", Map.of(), "winsw.exe", "install.cmd");
        assertThat(refused.exit()).isEqualTo(1);
        assertThat(refused.output()).containsExactly("::error::install.cmd lists no digest of WinSW.");
    }
}
