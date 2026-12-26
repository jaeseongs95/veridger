// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident.mcp;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.veridger.hookclient.HookAnswer;
import org.veridger.hookclient.HookCall;
import org.veridger.hookclient.WebAddress;

/**
 * The word {@code connect <server-url>} with the token of the server on the standard input: it saves the connection of this PC. The
 * light client then prints the command that the agents run.
 */
@Component
@RequiredArgsConstructor
public final class ConnectCommand {

    private static final int EXIT_FAILED = 2;
    private static final String SERVER_INVALID = "the server must be its MCP address, for example https://ledger.example.com/mcp: "
            + "https (http only for a server on this PC), without a user name, a query or a fragment";
    private static final String TOKEN_INVALID = "the token of the server must come on the standard input, as one word";

    private final ServerConnections connections;

    /** Whether the call has the form of this command. */
    public static boolean isMeantBy(HookCall call) {
        return call.arguments().size() == 2 && HookCall.CONNECT.equals(call.arguments().getFirst());
    }

    /** Runs the command ({@link #isMeantBy}): exit 0 without a word, or exit 2 with the reason on the standard error. */
    public HookAnswer run(HookCall call) {
        Optional<URI> server = server(call.arguments().getLast());
        if (server.isEmpty()) {
            return failed(SERVER_INVALID);
        }
        String token = new String(call.stdin(), StandardCharsets.UTF_8).strip();
        if (!fitsInAHeader(token)) {
            return failed(TOKEN_INVALID);
        }
        try {
            connections.connect(server.orElseThrow(), token);
            return new HookAnswer(0, new byte[0], new byte[0]);
        } catch (IOException notSaved) {
            return failed("the connection cannot be saved (" + notSaved.getClass().getSimpleName() + "); nothing was changed");
        }
    }

    private static Optional<URI> server(String word) {
        try {
            URI server = new URI(word);
            boolean allowed = WebAddress.isAllowed(server) && server.getUserInfo() == null && server.getRawQuery() == null
                    && server.getRawFragment() == null;
            return allowed ? Optional.of(server) : Optional.empty();
        } catch (URISyntaxException noAddress) {
            return Optional.empty();
        }
    }

    /** Visible ASCII characters only, and at least one. */
    private static boolean fitsInAHeader(String token) {
        return !token.isEmpty() && token.chars().allMatch(c -> c > ' ' && c <= '~');
    }

    private static HookAnswer failed(String reason) {
        return new HookAnswer(EXIT_FAILED, new byte[0], ("ledger: " + reason + "\n").getBytes(StandardCharsets.UTF_8));
    }
}
