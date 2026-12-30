// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.testing.ChildEnvironment;
import org.veridger.testing.ChildJvm;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.testing.ChildProcesses;

/** What the resident program inherits from the environment of the process that starts it. */
@VeridgerKind("CLI")
class ResidentEnvironmentTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1638")
    @Test
    @DisplayName("the resident program outlives the command that starts it, so it inherits the environment of the command without the tokens that the command takes from it: the CI token, the OIDC token and the token of the server")
    void theTokensOfAPipelineStayWithTheCommand(@TempDir Path dir) throws Exception {
        StubJar.create(dir, EnvironmentStub.class);
        ProcessBuilder command = ChildJvm.of(dir, Starter.class, List.of(), dir.toString());
        ChildEnvironment.put(command.environment(), "VERIDGER_CI_TOKEN", "ci-token-of-the-test");
        ChildEnvironment.put(command.environment(), "VERIDGER_OIDC_TOKEN", "oidc-token-of-the-test");
        ChildEnvironment.put(command.environment(), "LEDGER_MCP_TOKEN", "mcp-token-of-the-test");
        ChildEnvironment.put(command.environment(), "VERIDGER_OTHER", "no-token");

        try (ChildProcesses children = new ChildProcesses()) {
            Process process = children.start(
                    command.redirectErrorStream(true).redirectOutput(dir.resolve("starter.log").toFile()));

            assertThat(process.waitFor(120, TimeUnit.SECONDS)).as("the starter ends").isTrue();
        }
        assertThat(dir.resolve("environment")).content().contains("VERIDGER_OTHER=no-token").doesNotContain("token-of-the-test");
    }

    /** The process of the command: it starts the program, which ends before it is ready. */
    public static final class Starter {

        static void main(String[] args) throws IOException {
            Path dir = Path.of(args[0]);
            try {
                ClientSetup.in(dir, dir.resolve("ledger-hook-client.jar")).launcher()
                        .ensureRunning(HookClient.START_COMMAND_DEADLINE_MILLIS);
            } catch (ResidentException ended) {
                Files.writeString(dir.resolve("ended"), String.valueOf(ended.getMessage()));
            }
        }
    }

    /** A resident program that records its environment and ends at once. */
    public static final class EnvironmentStub {

        static void main(String[] args) throws IOException {
            Files.writeString(Path.of(args[1]).resolve("../../../../environment"), System.getenv().toString());
        }
    }
}
