// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.archchecks;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.testing.ChildEnvironment;
import org.veridger.testing.ChildProcesses;

/** The script that names the milestone of the ledger for a run of the checks, run in a small repository of its own. */
@VeridgerKind("UNIT")
class LedgerMilestoneScriptTest {

    @TempDir
    private Path work;

    @BeforeEach
    void aVersionWithItsTagAndALaterCommit() throws IOException, InterruptedException {
        Files.writeString(work.resolve("gradle.properties"), "version=1.2.3\r\n");
        git("init", "--quiet");
        git("commit", "--quiet", "--allow-empty", "-m", "release");
        git("tag", "v1.2.3");
    }

    private void git(String... arguments) throws IOException, InterruptedException {
        List<String> command = new ArrayList<>(List.of("git", "-c", "user.name=test", "-c", "user.email=test@example.test"));
        command.addAll(List.of(arguments));
        try (ChildProcesses children = new ChildProcesses()) {
            ProcessBuilder builder = new ProcessBuilder(command).directory(work.toFile()).redirectErrorStream(true);
            // only the configuration above: signing, hooks or a template of this machine or its user would change the repository
            ChildEnvironment.putAll(builder.environment(), Map.of("GIT_CONFIG_GLOBAL", "/dev/null", "GIT_CONFIG_NOSYSTEM", "1"));
            Process process = children.start(builder);
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertThat(process.waitFor()).as(output).isZero();
        }
    }

    private WorkflowScript.Ran name(String variable) throws IOException, InterruptedException {
        return WorkflowScript.run(work, "ledger-milestone.sh",
                Map.of("MILESTONE_OVERRIDE", variable, "GITHUB_OUTPUT", "output", "GITHUB_STEP_SUMMARY", "summary.md"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8778")
    @Test
    @DisplayName("the version of a tag on another commit is released, whether it comes from gradle.properties or from the variable: the run stops and asks for the variable")
    void aReleasedMilestoneIsRefused() throws IOException, InterruptedException {
        git("commit", "--quiet", "--allow-empty", "-m", "later work");
        for (String variable : List.of("", "1.2.3")) {
            WorkflowScript.Ran ran = name(variable);

            assertThat(ran.exit()).as("%s", ran.output()).isEqualTo(1);
            assertThat(ran.output()).singleElement().asString().startsWith("::error::")
                    .contains("1.2.3", "VERIDGER_MILESTONE");
        }
        assertThat(work.resolve("output")).doesNotExist();
        assertThat(work.resolve("summary.md")).content().contains("released already");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8779")
    @Test
    @DisplayName("the milestone is the variable, else the version, also on the commit of its own tag, and the summary of the run names it and where it comes from")
    void theMilestoneIsNamed() throws IOException, InterruptedException {
        assertThat(name("").exit()).isZero();
        git("commit", "--quiet", "--allow-empty", "-m", "later work");
        assertThat(name("1.3.0").exit()).isZero();

        assertThat(Files.readAllLines(work.resolve("output"))).containsExactly("name=1.2.3", "name=1.3.0");
        assertThat(Files.readAllLines(work.resolve("summary.md"))).satisfiesExactly(
                first -> assertThat(first).contains("milestone 1.2.3", "gradle.properties"),
                second -> assertThat(second).contains("milestone 1.3.0", "VERIDGER_MILESTONE"));
    }
}
