// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** Another program at the port of a resident program that has ended. */
@VeridgerKind("CLI")
class AgentPipeStrangerTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1661")
    @Test
    @DisplayName("a program that has taken the port of a resident program that ended gets neither a message of the agent nor a secret; when no resident program can be started, the call of the agent is answered with that")
    void aStrangerAtThePortGetsNothing(@TempDir Path dir) throws Exception {
        ClientSetup setup = ClientSetup.in(dir, ClientSetup.placeholderJars(dir));
        AtomicInteger asked = new AtomicInteger();
        HttpServer stranger = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        stranger.createContext("/", exchange -> {
            try (exchange) {
                asked.incrementAndGet();
                exchange.sendResponseHeaders(200, -1);
            }
        });
        stranger.start();
        try {
            // the file of a program that did not end in good order: its process is gone, and the pid is the one of another process
            ResidentAddress own = setup.ownAddress(stranger.getAddress().getPort());
            setup.publish(new ResidentAddress(own.port(), own.pid(), own.processStart() - 60_000, own.build(), own.secret()));
            ByteArrayOutputStream out = new ByteArrayOutputStream();

            int exit = new AgentPipe(SharedResident.of(setup.environment()), new PrintStream(out, true, StandardCharsets.UTF_8), System.err)
                    .run(new ByteArrayInputStream("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\"}\n"
                            .getBytes(StandardCharsets.UTF_8)));

            assertThat(exit).isZero();
            assertThat(asked).as("the requests at the port").hasValue(0);
            assertThat(out.toString(StandardCharsets.UTF_8)).startsWith("{\"jsonrpc\":\"2.0\",\"id\":1,\"error\":")
                    .contains("RESIDENT_PROGRAM_UNAVAILABLE").doesNotContain(own.secret());
        } finally {
            stranger.stop(0);
        }
    }
}
