// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.io.Serial;
import java.net.ConnectException;
import java.net.HttpRetryException;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import lombok.RequiredArgsConstructor;

/**
 * Talks to a running resident program over the loopback: one HTTP POST, {@code /call} with the request body of {@link Wire},
 * {@code /command} with a {@link CommandRequest}, or {@code /stop}; and the requests of the agents to {@link #MCP_PATH}. The address is always {@code 127.0.0.1} and the request never goes through a proxy. The secret of the address
 * file is the password of HTTP Basic authentication, sent with the first request (there is no challenge round); the program
 * compares it in constant time. {@code HttpURLConnection} is the JDK client that costs the least to load: the other one,
 * {@code java.net.http.HttpClient}, builds an SSL context when it is created.
 *
 * <p>There is no retry here. A connection that cannot be made, or an answer 401, means the call was not taken
 * ({@link ResidentUnreachableException}); the caller finds the program anew and asks once more.
 */
@RequiredArgsConstructor
public final class ResidentClient {

    /** The loopback, the one place that a request goes to; the port of the address follows. */
    private static final String LOOPBACK = "http://127.0.0.1:";
    /** Where the program takes the MCP messages of the agents. */
    public static final String MCP_PATH = "/mcp";
    /** The header that names an MCP session. */
    static final String MCP_SESSION = "Mcp-Session-Id";
    private static final String MCP_VERSION = "MCP-Protocol-Version";
    private static final String USER = "hook";
    private static final int CONNECT_TIMEOUT_MILLIS = 2_000;
    private static final int UNAUTHORIZED = 401;
    private static final int NOT_FOUND = 404;
    /** The read timeout of the JDK that never ends a read. */
    private static final int NO_TIMEOUT = 0;
    private static final int OK = 200;

    private final Wire wire;
    /**
     * How long a call waits for its answer, at most; a host call cuts it to what is left of its budget, so that the client can
     * say what failed before the host ends it without a word
     */
    private final int readTimeoutMillis;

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
        return post(address, "/command", body, CONNECT_TIMEOUT_MILLIS, NO_TIMEOUT, (answer, _) -> {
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
        HttpURLConnection connection = connection(address, MCP_PATH, CONNECT_TIMEOUT_MILLIS,
                "DELETE".equals(method) ? readTimeoutMillis : NO_TIMEOUT);
        try {
            connection.setRequestMethod(method);
            connection.setRequestProperty("Accept", "application/json, text/event-stream");
            if (session.id() != null) {
                connection.setRequestProperty(MCP_SESSION, session.id());
            }
            if (session.protocol() != null) {
                connection.setRequestProperty(MCP_VERSION, session.protocol());
            }
            if (message.length > 0) {
                connection.setRequestProperty("Content-Type", "application/json");
                send(connection, message);
            }
            McpAnswer answer = new McpAnswer(connection);
            if (answer.status() == UNAUTHORIZED) {
                answer.close();
                throw new ResidentUnreachableException("the resident hook program at the address does not know this client");
            }
            return answer;
        } catch (ConnectException | HttpRetryException unreachable) {
            throw new ResidentUnreachableException("the resident hook program cannot be reached", unreachable);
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
     * One request. The timeouts are what is left of the budget, at most their own bounds: the read timeout is set before the
     * connection is made (the JDK client applies it to the socket then), and a connection over the loopback is made, or
     * refused, at once. The read timeout bounds each read; the program writes its answer in one piece.
     */
    private <T> T post(ResidentAddress address, String path, byte[] body, Deadline budget, ResponseReader<T> reader)
            throws ResidentException {
        long left = budget.remainingMillis(readTimeoutMillis);
        if (left <= 0) {
            throw new ResidentException("the hook call ran out of its time before the resident hook program was asked");
        }
        return post(address, path, body, (int) Math.min(CONNECT_TIMEOUT_MILLIS, left), (int) left, reader);
    }

    private static <T> T post(ResidentAddress address, String path, byte[] body, int connectTimeoutMillis, int readTimeoutMillis,
            ResponseReader<T> reader) throws ResidentException {
        HttpURLConnection connection = null;
        try {
            connection = connection(address, path, connectTimeoutMillis, readTimeoutMillis);
            connection.setRequestMethod("POST");
            connection.setRequestProperty("Content-Type", "application/octet-stream");
            send(connection, body);
            int status = connection.getResponseCode();
            if (status == UNAUTHORIZED) {
                throw new ResidentUnreachableException("the resident hook program at the address does not know this client");
            }
            if (status == NOT_FOUND) {
                throw new TakesNoCommandsException();
            }
            if (status != OK) {
                throw new ResidentException("the resident hook program answered with the status " + status);
            }
            try (InputStream in = connection.getInputStream()) {
                return reader.read(in, connection.getContentLengthLong());
            }
        } catch (ConnectException | HttpRetryException unreachable) {
            // a refused connection, or the 401 of the streaming mode: the call was not taken
            throw new ResidentUnreachableException("the resident hook program cannot be reached", unreachable);
        } catch (SocketTimeoutException slow) {
            throw new ResidentException("the resident hook program did not answer in time", slow);
        } catch (IOException failure) {
            throw new ResidentException("the call to the resident hook program failed: " + failure.getClass().getSimpleName(),
                    failure);
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    /** A connection that is not made yet, with the secret of the address. */
    private static HttpURLConnection connection(ResidentAddress address, String path, int connectTimeoutMillis, int readTimeoutMillis)
            throws IOException {
        HttpURLConnection connection = (HttpURLConnection) URI.create(LOOPBACK + address.port() + path).toURL()
                .openConnection(Proxy.NO_PROXY);
        connection.setConnectTimeout(connectTimeoutMillis);
        connection.setReadTimeout(readTimeoutMillis);
        connection.setUseCaches(false);
        connection.setInstanceFollowRedirects(false);
        connection.setRequestProperty("Authorization", "Basic " + Base64.getEncoder()
                .encodeToString((USER + ":" + address.secret()).getBytes(StandardCharsets.UTF_8)));
        return connection;
    }

    /** Sends the body in one piece. With its length fixed, the JDK never sends a request a second time by itself. */
    private static void send(HttpURLConnection connection, byte[] body) throws IOException {
        connection.setDoOutput(true);
        connection.setFixedLengthStreamingMode(body.length);
        try (OutputStream out = connection.getOutputStream()) {
            out.write(body);
        }
    }
}
