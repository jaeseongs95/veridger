// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident.mcp;

import java.io.IOException;
import java.net.BindException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.veridger.hookclient.HookAnswer;
import org.veridger.hookclient.HookCall;
import org.veridger.hookclient.WebAddress;

/**
 * {@code connect <server-url> [--port=<port>]}, with the token of the server on the standard input: saves the server that the agents of
 * this PC work with and answers with what belongs in the settings of an agent, the address and the header. The token of the server
 * is never part of an answer, and neither is a word that was refused: it can hold a password. Every run makes a new secret for the
 * agents, which the answer says on the standard error.
 */
@Component
@RequiredArgsConstructor
public final class ConnectCommand {

    private static final int HIGHEST_PORT = 65535;
    private static final int EXIT_FAILED = 2;
    private static final String SERVER_INVALID = "the server must be its MCP address, for example https://ledger.example.com/mcp: "
            + "https (http only for a server on this PC), without a user name, a query or a fragment";
    private static final String PORT_INVALID = "the port must be given as " + HookCall.PORT_OPTION + "<a number from 1 to "
            + HIGHEST_PORT + ">";
    private static final byte[] SECRET_IS_NEW = bytes("ledger: this header has a new secret, and the one of an earlier connect is no "
            + "longer taken: put the header into the settings of every agent that is connected through this program\n");
    private static final String TOKEN_INVALID = "the token of the server must come on the standard input, as one word";

    private final ServerConnections connections;

    /** Whether the call has the form of this command. */
    public static boolean isMeantBy(HookCall call) {
        int words = call.arguments().size();
        return (words == 2 || words == 3) && HookCall.CONNECT.equals(call.arguments().getFirst());
    }

    /** Runs the command ({@link #isMeantBy}): exit 0 with the two lines for the agents, or exit 2 with the reason on the standard error. */
    public HookAnswer run(HookCall call) {
        List<String> words = call.arguments();
        Optional<URI> server = server(words.get(1));
        if (server.isEmpty()) {
            return failed(SERVER_INVALID);
        }
        OptionalInt port = words.size() == 3 ? port(words.get(2)) : OptionalInt.empty();
        if (words.size() == 3 && port.isEmpty()) {
            return failed(PORT_INVALID);
        }
        String token = new String(call.stdin(), StandardCharsets.UTF_8).strip();
        if (!fitsInAHeader(token)) {
            return failed(TOKEN_INVALID);
        }
        try {
            ServerConnection connection = connections.connect(server.orElseThrow(), token, port);
            return new HookAnswer(0, bytes("url: " + connection.agentAddress() + "\nheader: Authorization: Bearer "
                    + connection.agentSecret() + "\n"), SECRET_IS_NEW);
        } catch (BindException taken) {
            return failed(taken.getMessage() + "; nothing was changed, name another port with " + HookCall.PORT_OPTION + "<port>");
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

    private static OptionalInt port(String word) {
        try {
            int port = word.startsWith(HookCall.PORT_OPTION) ? Integer.parseInt(word.substring(HookCall.PORT_OPTION.length())) : 0;
            return port >= 1 && port <= HIGHEST_PORT ? OptionalInt.of(port) : OptionalInt.empty();
        } catch (NumberFormatException noNumber) {
            return OptionalInt.empty();
        }
    }

    /** Visible ASCII characters only, and at least one. */
    private static boolean fitsInAHeader(String token) {
        return !token.isEmpty() && token.chars().allMatch(c -> c > ' ' && c <= '~');
    }

    private static HookAnswer failed(String reason) {
        return new HookAnswer(EXIT_FAILED, new byte[0], bytes("ledger: " + reason + "\n"));
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }
}
