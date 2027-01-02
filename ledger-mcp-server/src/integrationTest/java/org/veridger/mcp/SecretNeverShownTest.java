// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.util.ArrayList;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Isolated;
import org.springframework.boot.logging.LogLevel;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.McpTestSettings;
import org.veridger.mcp.support.RawHttp;
import org.veridger.mcp.support.RawHttp.Header;
import org.veridger.mcp.support.RawHttp.Reply;

/**
 * SEC-008: the secret of the server, the bearer token, is in no response (the health endpoint, the Actuator paths, the
 * refusals, a request that is not a JSON-RPC message, a route that fails), no response header, no log line of a server that
 * logs its security and its own code at DEBUG, and no thread dump. {@code TransportTest} (MCC-018) holds that the Actuator
 * endpoints that show settings are not there.
 */
@VeridgerKind("INT")
@McpServerTest
@ExtendWith(OutputCaptureExtension.class)
@Isolated("captures the output of the JVM")
@RequiredArgsConstructor
class SecretNeverShownTest {

    private static final String SECRET = McpTestSettings.TOKEN;
    private static final Header BEARER = Header.bearer(SECRET);
    /** What logs at DEBUG meanwhile, so that the lines that could show the secret are there to look at. */
    private static final List<String> LOGGED = List.of("org.springframework.security", "org.veridger.mcp");

    private final LoggingSystem logging;

    private static void requireNoSecret(String what, Reply reply) {
        assertThat(reply.body()).as("body of %s", what).doesNotContain(SECRET);
        assertThat(reply.headers().map().toString()).as("headers of %s", what).doesNotContain(SECRET);
    }

    private static String threadDump() {
        StringBuilder dump = new StringBuilder();
        for (ThreadInfo thread : ManagementFactory.getThreadMXBean().dumpAllThreads(true, true)) {
            dump.append(thread);
        }
        return dump.toString();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0659")
    @Test
    @DisplayName("SEC-008: the secret appears in no response body or header (health, Actuator paths, refusals, a bad frame, a failing route), in no log line and in no thread dump of the running server")
    void sec008_theSecretIsNeverShown(RawHttp http, CapturedOutput output) {
        LOGGED.forEach(logger -> logging.setLogLevel(logger, LogLevel.DEBUG));
        try {
            showNothing(http, output);
        } finally {
            LOGGED.forEach(logger -> logging.setLogLevel(logger, null));
        }
    }

    private static void showNothing(RawHttp http, CapturedOutput output) {
        List<String> seen = new ArrayList<>();
        for (String path : List.of("/healthz", "/actuator", "/actuator/env", "/env", "/configprops", "/threaddump",
                "/heapdump", "/mappings", "/no/such/path")) {
            Reply anonymous = http.get(path);
            Reply authorised = http.get(path, BEARER);
            requireNoSecret(path + " without a bearer", anonymous);
            requireNoSecret(path + " with the bearer", authorised);
            seen.add(path + " " + anonymous.status() + "/" + authorised.status());
        }
        requireNoSecret("the failing route", http.get("/probe/boom", BEARER));
        requireNoSecret("a wrong bearer", http.get("/mcp", Header.bearer(SECRET + "x")));
        requireNoSecret("a bearer that differs", http.get("/mcp", Header.bearer(SECRET.substring(1))));
        requireNoSecret("no bearer", http.get("/mcp"));
        requireNoSecret("a body that is not JSON-RPC", http.postText("/mcp", "this is not json", BEARER));
        requireNoSecret("a body that is not JSON-RPC, with a wrong bearer",
                http.postText("/mcp", "{\"jsonrpc\":\"2.0\"}", Header.bearer(SECRET + "y")));
        String session = http.openSession(BEARER);
        try {
            requireNoSecret("an unknown tool", http.callTool(session, "no_such_tool", java.util.Map.of(), BEARER));
            requireNoSecret("the list of tools", http.listTools(session, BEARER));
        } finally {
            http.delete("/mcp", BEARER, Header.session(session));
        }

        assertThat(seen).as("every path was asked").hasSize(9);
        assertThat(output.getAll()).as("the log of the server").contains("DEBUG").doesNotContain(SECRET)
                .doesNotContain(SECRET.substring(1)).doesNotContain(SECRET.substring(0, SECRET.length() - 1));
        assertThat(threadDump()).as("a thread dump of the running server").doesNotContain(SECRET);
    }
}
