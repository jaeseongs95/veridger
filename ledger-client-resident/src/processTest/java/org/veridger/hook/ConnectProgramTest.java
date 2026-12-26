// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** The word {@code connect} as the owner of the PC runs it, with the built jars. */
@VeridgerKind("CLI")
@ExtendWith(HookExtension.class)
class ConnectProgramTest {

    private static final String TOKEN = "the-token-of-the-server";

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1628")
    @Test
    @DisplayName("connect with the built jars prints the address and the header for the agents; the address answers, and does so again after the program was ended and started; neither the token nor the secret of the agents is in the log of the program, which names a server that is not there")
    void theAddressOfTheAgentsOutlivesTheProgram(HookJar jar) throws Exception {
        URI nobody = URI.create("http://127.0.0.1:" + freePort() + "/mcp");
        Run connected = jar.run((TOKEN + "\r\n").getBytes(StandardCharsets.UTF_8), "connect", nobody.toString(),
                "--port=" + freePort());
        assertThat(connected.err()).contains("new secret").doesNotContain(TOKEN);
        assertThat(connected.exit()).isZero();
        List<String> lines = connected.out().lines().toList();
        assertThat(lines).hasSize(2);
        URI address = URI.create(lines.getFirst().substring("url: ".length()));
        String authorization = lines.getLast().substring("header: Authorization: ".length());
        assertThat(connected.out()).doesNotContain(TOKEN);

        assertThat(answer(address, authorization)).contains("SERVER_UNREACHABLE");
        assertThat(jar.run(new byte[0], "stop").exit()).isZero();
        jar.prepareResident();
        assertThat(answer(address, authorization)).contains("SERVER_UNREACHABLE");

        String log = Files.readString(Residents.stateFolders(jar.home()).getFirst().resolve("resident.log"));
        assertThat(log).contains("no answer of the server").doesNotContain(TOKEN, authorization.substring("Bearer ".length()));
    }

    private static String answer(URI address, String authorization) throws Exception {
        try (HttpClient http = HttpClient.newHttpClient()) {
            return http.send(HttpRequest.newBuilder(address).timeout(Duration.ofSeconds(60)).header("Authorization", authorization)
                    .POST(BodyPublishers.ofString("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}")).build(),
                    BodyHandlers.ofString()).body();
        }
    }

    private static int freePort() throws Exception {
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return socket.getLocalPort();
        }
    }
}
