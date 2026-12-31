// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.io.Serial;
import java.net.ConnectException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import lombok.RequiredArgsConstructor;

/**
 * Talks to a running resident program over the loopback: one HTTP POST, {@code /call} with the request body of {@link Wire},
 * {@code /command} with a {@link CommandRequest}, or {@code /stop}; and the requests of the agents to {@link #MCP_PATH}. The secret of
 * the address file is the password of HTTP Basic authentication, sent with the first request (there is no challenge round); the
 * program compares it in constant time.
 *
 * <p>The port of a program that has ended is free for every account of the PC, so the connection is made first and the program looked
 * for again ({@link Listener}) before a byte goes over it. The program names its port in the address file only while it listens there:
 * if it is still there after the connection was made, the connection was made to it, and it stays with it whoever has the port later.
 *
 * <p>The body of a command is sent only once the program has said that it takes it ({@code Expect: 100-continue}). A release before
 * 18.1.0 has no path for commands: it answers that and closes, and with a body unread it would reset the connection, so the answer
 * that tells that the command was not taken would be lost.
 *
 * <p>There is no retry here. A connection that cannot be made or is not one to the program, or an answer 401, means the call was not
 * taken ({@link ResidentUnreachableException}); the caller finds the program anew and asks once more.
 */
@RequiredArgsConstructor
public final class ResidentClient {

    /** Tells whether the program of an address still listens there. */
    @FunctionalInterface
    public interface Listener {

        /** Whether this address is the one that the program publishes now, and its process lives. */
        boolean isAt(ResidentAddress address) throws IOException;
    }

    /** Where the program takes the MCP messages of the agents. */
    public static final String MCP_PATH = "/mcp";
    /** The header that names an MCP session. */
    static final String MCP_SESSION = "Mcp-Session-Id";
    private static final String MCP_VERSION = "MCP-Protocol-Version";
    private static final String AUTHORIZATION = "Authorization";
    private static final String CONTENT_TYPE = "Content-Type";
    private static final String OCTETS = "application/octet-stream";
    private static final String POST = "POST";
    private static final String USER = "hook";
    private static final int CONNECT_TIMEOUT_MILLIS = 2_000;
    private static final int UNAUTHORIZED = 401;
    private static final int NOT_FOUND = 404;
    private static final int BUSY = 503;
    /** The read timeout of a socket that never ends a read. */
    private static final int NO_TIMEOUT = 0;
    private static final int OK = 200;

    private final Wire wire;
    /**
     * How long a call waits for its answer, at most; a host call cuts it to what is left of its budget, so that the client can
     * say what failed before the host ends it without a word
     */
    private final int readTimeoutMillis;
    private final Listener listener;

    /** The answer of the program to this call. */
    public HookAnswer call(ResidentAddress address, HookCall call) throws ResidentException {
        return call(address, call, Deadline.none());
    }

    /** The answer of the program to this call; the waits for the connection and the answer end with the budget given. */
    HookAnswer call(ResidentAddress address, HookCall call, Deadline budget) throws ResidentException {
        byte[] body;
        try {
            body = wire.encode(call);
        } catch (IOException tooLarge) {
            throw new ResidentException("the call cannot be encoded", tooLarge);
        }
        return post(address, "/call", body, budget, this::answerOf);
    }

    /**
     * The answer in the body of a response: a declared length beyond the limit is refused before the body is read, and the body
     * is decoded as it arrives, each output checked against its own limit, so nothing is cut short and nothing is held twice.
     */
    private HookAnswer answerOf(InputStream body, long declaredLength) throws IOException, ResidentException {
        try {
            return wire.decodeAnswer(body, declaredLength);
        } catch (Wire.LimitExceededException tooLarge) {
            throw new ResidentException("the resident hook program sent an answer larger than the client accepts: "
                    + tooLarge.getMessage(), tooLarge);
        } catch (SocketException | SocketTimeoutException transport) {
            throw transport;
        } catch (IOException malformed) {
            throw new ResidentException("the resident hook program sent an answer that is not understood", malformed);
        }
    }

    /** The program takes no commands: it is of a release before 18.1.0. */
    static final class TakesNoCommandsException extends ResidentException {

        @Serial
        private static final long serialVersionUID = 1L;

        TakesNoCommandsException() {
            super("the resident hook program takes no commands");
        }
    }

    /**
     * Has the program run a command of {@code ledger-cli} and prints what the command says as it says it. A command takes the time
     * that it takes: no wait for its next line ends.
     *
     * @return the exit code of the command
     */
    int command(ResidentAddress address, CommandRequest request, PrintStream out, PrintStream err) throws ResidentException {
        byte[] body;
        try {
            body = request.encode();
        } catch (IOException impossible) {
            throw new ResidentException("the command cannot be encoded", impossible);
        }
        Map<String, String> headers = headers(address);
        headers.put(ResidentConnection.EXPECT, ResidentConnection.CONTINUE_FIRST);
        return post(address, "/command", headers, body, CONNECT_TIMEOUT_MILLIS, NO_TIMEOUT, (answer, _) -> {
            try {
                return CommandAnswer.print(answer, out, err);
            } catch (IOException cut) {
                throw new ResidentException("the resident hook program ended the connection before the command ended, so how "
                        + "the command ended is not known", cut);
            }
        });
    }

    /**
     * The answer to a request of an agent, as soon as its head is here; the caller closes it. A call and a stream take the time that
     * they take, so no wait for them ends; only the end of a session is not waited for so long.
     *
     * @param method  the method of HTTP: POST sends a message, GET listens to the messages of the server, DELETE ends the session
     * @param message the message, empty for a request that has none
     * @throws ResidentUnreachableException if the program has not taken the request
     * @throws IOException                  if the connection broke off after that
     */
    McpAnswer mcp(ResidentAddress address, String method, McpSession session, byte[] message)
            throws ResidentException, IOException {
        ResidentConnection connection;
        try {
            connection = connected(address, CONNECT_TIMEOUT_MILLIS, "DELETE".equals(method) ? readTimeoutMillis : NO_TIMEOUT);
        } catch (IOException notAsked) {
            throw new ResidentUnreachableException("the resident hook program cannot be reached", notAsked);
        }
        try {
            Map<String, String> headers = new LinkedHashMap<>();
            headers.put(AUTHORIZATION, authorization(address));
            headers.put("Accept", "application/json, text/event-stream");
            if (session.id() != null) {
                headers.put(MCP_SESSION, session.id());
            }
            if (session.protocol() != null) {
                headers.put(MCP_VERSION, session.protocol());
            }
            if (message.length > 0) {
                headers.put(CONTENT_TYPE, "application/json");
            }
            connection.send(method, MCP_PATH, headers, message);
            if (connection.status() == UNAUTHORIZED) {
                throw unknownClient();
            }
            return new McpAnswer(connection);
        } catch (ResidentException | IOException | RuntimeException failure) {
            OwnerOnlyFiles.closeQuietly(connection, failure);
            throw failure;
        }
    }

    /** Asks the program to end; it answers before it ends. */
    public void stop(ResidentAddress address) throws ResidentException {
        stop(address, Deadline.none());
    }

    /** {@link #stop(ResidentAddress)} within a budget. */
    void stop(ResidentAddress address, Deadline budget) throws ResidentException {
        // the status 200 is the whole answer to a stop: the program sends no content with it
        post(address, "/stop", new byte[0], budget, (_, _) -> Boolean.TRUE);
    }

    /**
     * What a request makes of the body of the response of the program once its status is 200, with the length its sender
     * declared ({@code -1} when none). It sees the bytes only, never the connection: the socket stays with this class.
     */
    @FunctionalInterface
    private interface ResponseReader<T> {
        T read(InputStream body, long declaredLength) throws IOException, ResidentException;
    }

    /**
     * One request. The timeouts are what is left of the budget, at most their own bounds; a connection over the loopback is made, or
     * refused, at once. The read timeout bounds each read; the program writes its answer in one piece.
     */
    private <T> T post(ResidentAddress address, String path, byte[] body, Deadline budget, ResponseReader<T> reader)
            throws ResidentException {
        long left = budget.remainingMillis(readTimeoutMillis);
        if (left <= 0) {
            throw new ResidentException("the hook call ran out of its time before the resident hook program was asked");
        }
        return post(address, path, headers(address), body, (int) Math.min(CONNECT_TIMEOUT_MILLIS, left), (int) left, reader);
    }

    private <T> T post(ResidentAddress address, String path, Map<String, String> headers, byte[] body, int connectTimeoutMillis,
            int answerTimeoutMillis, ResponseReader<T> reader) throws ResidentException {
        try (ResidentConnection connection = connected(address, connectTimeoutMillis, answerTimeoutMillis)) {
            connection.send(POST, path, headers, body);
            int status = connection.status();
            if (status == UNAUTHORIZED) {
                throw unknownClient();
            }
            if (status == NOT_FOUND) {
                throw new TakesNoCommandsException();
            }
            if (status == BUSY) {
                throw new ResidentException("the resident hook program is busy with other large calls; try again");
            }
            if (status != OK) {
                throw new ResidentException("the resident hook program answered with the status " + status);
            }
            return reader.read(connection.body(), connection.declaredLength());
        } catch (ConnectException unreachable) {
            // a refused connection: the call was not taken
            throw new ResidentUnreachableException("the resident hook program cannot be reached", unreachable);
        } catch (SocketTimeoutException slow) {
            throw new ResidentException("the resident hook program did not answer in time", slow);
        } catch (IOException failure) {
            throw new ResidentException("the call to the resident hook program failed: " + failure.getClass().getSimpleName(),
                    failure);
        }
    }

    /** The headers of a call or a command. */
    private static Map<String, String> headers(ResidentAddress address) {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put(AUTHORIZATION, authorization(address));
        headers.put(CONTENT_TYPE, OCTETS);
        return headers;
    }

    /** A connection to the program of this address, on which nothing has been sent; one to anybody else is ended. */
    private ResidentConnection connected(ResidentAddress address, int connectTimeoutMillis, int answerTimeoutMillis)
            throws IOException, ResidentUnreachableException {
        ResidentConnection connection = ResidentConnection.to(address.port(), connectTimeoutMillis, answerTimeoutMillis);
        try {
            if (!listener.isAt(address)) {
                throw new ResidentUnreachableException("the resident hook program has left its address");
            }
            return connection;
        } catch (ResidentUnreachableException | IOException | RuntimeException failure) {
            OwnerOnlyFiles.closeQuietly(connection, failure);
            throw failure;
        }
    }

    private static ResidentUnreachableException unknownClient() {
        return new ResidentUnreachableException("the resident hook program at the address does not know this client");
    }

    private static String authorization(ResidentAddress address) {
        return "Basic " + Base64.getEncoder().encodeToString((USER + ":" + address.secret()).getBytes(StandardCharsets.UTF_8));
    }
}
