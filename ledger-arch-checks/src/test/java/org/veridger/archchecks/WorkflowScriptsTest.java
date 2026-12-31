// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.archchecks;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.File;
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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8789")
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    @DisplayName("the WinSW that an earlier run left is taken without a download when the installer lists its digest, and a list without digests stops the script")
    void aKeptWinSwIsTakenByItsDigest() throws IOException, InterruptedException {
        Files.writeString(work.resolve("winsw.exe"), "abc");
        // the SHA-256 of the three bytes "abc"
        Files.writeString(work.resolve("install.cmd"), "for %%H in (00 ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad) "
                + "do if /i \"%VI_ACTUAL%\"==\"%%H\" exit /b 0\r\n");

        // a download would fail here: the file that is there is the one to take
        Path curl = Files.writeString(work.resolve("curl"), "#!/bin/sh\nexit 9\n");
        assertThat(curl.toFile().setExecutable(true) || Files.isExecutable(curl)).isTrue();
        Map<String, String> noNetwork = Map.of("PATH", work + File.pathSeparator + System.getenv("PATH"));
        // the whole path, as a workflow passes it: on Windows it holds backslashes
        String kept = work.resolve("winsw.exe").toString();

        WorkflowScript.Ran taken = WorkflowScript.run(work, "fetch-winsw.sh", noNetwork, kept, "install.cmd");

        assertThat(taken.exit()).as("%s", taken.output()).isZero();
        assertThat(taken.output()).singleElement().asString().startsWith("WinSW 2.12.0 with the SHA-256 ba7816bf");

        Files.writeString(work.resolve("install.cmd"), "rem no digest\r\n");
        WorkflowScript.Ran refused = WorkflowScript.run(work, "fetch-winsw.sh", noNetwork, kept, "install.cmd");
        assertThat(refused.exit()).isEqualTo(1);
        assertThat(refused.output()).containsExactly("::error::install.cmd lists no digest of WinSW.");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8796")
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    @DisplayName("publishing a package of the test SDK ends with a failure when npm or Gradle fails and for a registry or a kind that the script does not know")
    void aPackageThatIsNotUploadedIsNoSuccess() throws IOException, InterruptedException {
        // a copy of the script, which finds the wrapper of Gradle two folders above itself, beside stand-ins for both commands
        Path script = Files.createDirectories(work.resolve(".github/scripts")).resolve("publish-test-sdk.sh");
        Files.copy(BuildScriptRulesTest.repoRoot().resolve(".github/scripts/publish-test-sdk.sh"), script);
        for (String name : List.of("npm", "gradlew")) {
            Path command = Files.writeString(work.resolve(name), "#!/bin/sh\necho \"stand-in $(basename \"$0\")\"\nexit \"$STAND_IN_EXIT\"\n");
            assertThat(command.toFile().setExecutable(true) || Files.isExecutable(command)).isTrue();
        }

        for (Map.Entry<String, String> upload : Map.of("npm", "npm", "maven", "gradlew").entrySet()) {
            WorkflowScript.Ran failed = publish(script, "7", "github", upload.getKey());
            assertThat(failed.exit()).as("%s", failed.output()).isEqualTo(7);
            assertThat(failed.output()).containsExactly("stand-in " + upload.getValue());
            // the same call succeeds with a command that succeeds, so the failure above is the one of the command
            assertThat(publish(script, "0", "github", upload.getKey()).exit()).isZero();
        }
        assertThat(publish(script, "0", "elsewhere", "npm"))
                .isEqualTo(new WorkflowScript.Ran(1, List.of("no such registry: elsewhere")));
        assertThat(publish(script, "0", "github", "pypi"))
                .isEqualTo(new WorkflowScript.Ran(1, List.of("github has no registry for pypi")));
    }

    private WorkflowScript.Ran publish(Path script, String standInExit, String registry, String kind)
            throws IOException, InterruptedException {
        return WorkflowScript.run(work, script.toString(), Map.of("PATH", work + File.pathSeparator + System.getenv("PATH"),
                "STAND_IN_EXIT", standInExit, "GITHUB_TOKEN", "none", "GITHUB_ACTOR", "nobody", "GITHUB_REPOSITORY", "no/repository"),
                registry, kind, ".", "0.0.0");
    }
}
