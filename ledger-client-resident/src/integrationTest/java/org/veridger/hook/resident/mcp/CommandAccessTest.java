// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Base64;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.hook.HookBeans;

/** Who may have the resident program run a command. */
@VeridgerKind("INT")
@ResourceLock(HookBeans.LOGGING_OF_THE_JVM)
class CommandAccessTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10186")
    @Test
    @DisplayName("the address of the commands and the one that a browser comes back to refuse a request without the secret of the program (401), with the secret of the agents (401) and, also with the right secret, one that a page has sent (403); with the secret alone the request is read (400 for one that is no command)")
    void onlyTheOwnerOfTheSecretRunsACommand(@TempDir Path home) throws Exception {
        try (FakeServer server = new FakeServer(); RunningProgram program = RunningProgram.start(RunningProgram.state(home));
                HttpClient http = HttpClient.newHttpClient()) {
            String agents = program.connect(server.address("/mcp"), "the-token-of-the-server").secret();
            String owner = basic(program.address().secret());
            HttpRequest.Builder command = HttpRequest.newBuilder(at(program, "/command")).POST(HttpRequest.BodyPublishers.ofByteArray(
                    new byte[] {1, 2, 3}));

            assertThat(statusOf(http, command)).isEqualTo(401);
            assertThat(statusOf(http, command.copy().header("Authorization", basic(agents)))).isEqualTo(401);
            assertThat(statusOf(http, command.copy().header("Authorization", "Bearer " + agents))).isEqualTo(401);
            assertThat(statusOf(http, command.copy().header("Authorization", owner).header("Origin", "https://page.example"))).isEqualTo(403);
            assertThat(statusOf(http, command.copy().header("Authorization", owner))).isEqualTo(400);
            assertThat(statusOf(http, HttpRequest.newBuilder(at(program, "/oauth/callback?code=c&state=s")))).as("no sign-in waits")
                    .isEqualTo(401);
        }
    }

    private static URI at(RunningProgram program, String path) {
        return URI.create("http://127.0.0.1:" + program.address().port() + path);
    }

    private static String basic(String secret) {
        return "Basic " + Base64.getEncoder().encodeToString(("hook:" + secret).getBytes(StandardCharsets.UTF_8));
    }

    private static int statusOf(HttpClient http, HttpRequest.Builder request) throws Exception {
        return http.send(request.timeout(RunningProgram.HANGS).build(), HttpResponse.BodyHandlers.discarding()).statusCode();
    }
}
