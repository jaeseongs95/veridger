// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/**
 * The MCP server that an agent of this PC starts, {@code java -jar ledger-client-hook.jar mcp}: it speaks with the agent over the
 * standard streams, one JSON message on a line, and hands each message to the resident program and each answer back as it is.
 *
 * <p>An agent cannot tell who answers at a port of this PC, and the port of a program that has ended is free for every account. This
 * process can: it sends to the process that the address file of the account names, if that one still runs ({@link ResidentFinder}). So
 * the agent needs no port and no secret in its settings.
 *
 * <p>What an agent does itself when it reaches a server by HTTP is done here: the session of the server goes with every message, a
 * session that the server does not know any more is begun again, and the messages of the server that answer nothing are listened to.
 */
@RequiredArgsConstructor
final class AgentPipe {

    private static final String POST = "POST";
    private static final String INITIALIZE = "\"initialize\"";
    private static final String INITIALIZED = "\"notifications/initialized\"";
    private static final byte[] INITIALIZED_MESSAGE =
            ("{\"jsonrpc\":\"2.0\",\"method\":" + INITIALIZED + "}").getBytes(StandardCharsets.UTF_8);
    private static final int OK = 200;
    private static final int LAST_SUCCESS = 299;
    private static final int UNKNOWN_SESSION = 404;
    private static final int FIRST_SERVER_ERROR = 500;
    /** The code of the errors of an implementation in JSON-RPC 2.0. */
    private static final int SERVER_ERROR = -32000;
    /** How long the calls that still run get when the agent has left. */
    private static final long LEAVE_SECONDS = 5;
    /** The pause before the next stream: a server that is not there is not asked all the time. */
    private static final long LISTEN_AGAIN_SECONDS = 30;

    /** The session with the server, from the first answer of the server on. */
    private record Session(@Nullable String id, @Nullable String protocol) {
    }

    private final SharedResident resident;
    private final PrintStream out;
    private final PrintStream err;
    private final ExecutorService calls = Executors.newCachedThreadPool(Thread.ofPlatform().daemon().factory());

    /** What the agent has begun its session with, to begin it again. */
    private volatile byte[] beginning = new byte[0];
    private volatile Session session = new Session(null, null);

    /** Carries the messages until the agent closes the input, and answers the exit code of the process. */
    int run(InputStream in) throws IOException {
        InputStream messages = new BufferedInputStream(in);
        for (byte[] line = nextLine(messages); line != null; line = nextLine(messages)) {
            Message message = new Message(line);
            if (INITIALIZE.equals(message.method())) {
                // the messages after it need the session that its answer gives
                carry(message);
            } else if (INITIALIZED.equals(message.method())) {
                // the server has to know it before the next message, which the agent sends at once
                carry(message);
                startListening();
            } else if (line.length > 0) {
                calls.execute(() -> carry(message));
            }
        }
        leave();
        return 0;
    }

    /** One line without its end, or null at the end of the input. What exceeds the limit is cut, and the message is then refused. */
    private static byte @Nullable [] nextLine(InputStream in) throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        int next = in.read();
        if (next < 0) {
            return null;
        }
        while (next >= 0 && next != '\n') {
            if (next != '\r' && line.size() <= Wire.MAX_REQUEST_BYTES) {
                line.write(next);
            }
            next = in.read();
        }
        return line.toByteArray();
    }

    /** A message of the agent: a request if it has a method and an id. */
    private record Message(byte[] bytes, @Nullable String method, @Nullable String id) {

        Message(byte[] bytes) {
            this(bytes, new String(bytes, StandardCharsets.UTF_8));
        }

        private Message(byte[] bytes, String text) {
            this(bytes, JsonMember.of(text, "method"), JsonMember.of(text, "id"));
        }

        boolean isRequest() {
            return method != null && id != null;
        }
    }

    // ---- a message of the agent ----

    private void carry(Message message) {
        String failure;
        try {
            failure = message.bytes().length > Wire.MAX_REQUEST_BYTES ? error("The message is larger than the program takes.")
                    : answered(message);
        } catch (ResidentException notCarried) {
            failure = error("RESIDENT_PROGRAM_UNAVAILABLE: The call was not answered by the resident program of this PC: "
                    + notCarried.getMessage() + ". Send the same call again with the same operationKey: a write that was done already "
                    + "is not done twice.");
        } catch (IOException brokenOff) {
            failure = error("SERVER_ANSWER_LOST: The call was sent to the Veridger server, but no answer came back. Send the same call "
                    + "again with the same operationKey: a write that was done already is not done twice.");
        }
        if (failure != null && message.isRequest()) {
            print("{\"jsonrpc\":\"2.0\",\"id\":" + message.id() + ",\"error\":" + failure + "}");
        }
    }

    /** Prints what answers the message, and gives the error to answer with if nothing did. */
    private @Nullable String answered(Message message) throws ResidentException, IOException {
        boolean begins = INITIALIZE.equals(message.method());
        if (begins) {
            beginning = message.bytes();
            session = new Session(null, null);
        }
        Session used = session;
        try (McpAnswer first = resident.send(post(used, message.bytes()))) {
            if (first.status() != UNKNOWN_SESSION || used.id() == null) {
                return handedOn(message, begins, first);
            }
        }
        try (McpAnswer second = resident.send(post(renewed(used), message.bytes()))) {
            return handedOn(message, false, second);
        }
    }

    private @Nullable String handedOn(Message message, boolean begins, McpAnswer answer) throws IOException {
        if (answer.status() < OK || answer.status() > LAST_SUCCESS) {
            String refusal = answer.next();
            String reason = refusal == null ? null : JsonMember.of(refusal, "error");
            return reason != null ? reason : error("The Veridger server answered with the status " + answer.status() + ".");
        }
        boolean answered = false;
        for (String line = answer.next(); line != null; line = answer.next()) {
            boolean isTheAnswer = Objects.equals(message.id(), JsonMember.of(line, "id")) && JsonMember.of(line, "method") == null;
            if (begins && isTheAnswer) {
                // before the agent sees the answer and sends the next message
                session = begun(answer, line);
            }
            answered |= isTheAnswer;
            print(line);
        }
        if (message.isRequest() && !answered) {
            throw new IOException("the answer has no result");
        }
        return null;
    }

    // ---- the session with the server ----

    private McpRequest post(Session with, byte[] message) {
        return new McpRequest(POST, with.id(), with.protocol(), message);
    }

    private static Session begun(McpAnswer answer, String line) {
        String result = JsonMember.of(line, "result");
        String protocol = result == null ? null : JsonMember.of(result, "protocolVersion");
        return new Session(answer.session(), protocol == null ? null : protocol.replace("\"", ""));
    }

    /** A new session in the place of one that the server does not know any more; the agent notices nothing of it. */
    private synchronized Session renewed(Session unknown) throws ResidentException, IOException {
        if (!Objects.equals(session, unknown)) {
            // another message has begun it already
            return session;
        }
        Session begun;
        try (McpAnswer answer = resident.send(post(new Session(null, null), beginning))) {
            String line = answer.next();
            if (answer.status() != OK || line == null || JsonMember.of(line, "result") == null) {
                throw new IOException("the server has begun no session");
            }
            begun = begun(answer, line);
        }
        resident.send(post(begun, INITIALIZED_MESSAGE)).close();
        session = begun;
        startListening();
        return begun;
    }

    /** Prints the messages that the server sends of its own accord, as long as the session is the same. */
    private void listen() {
        Session own = session;
        try {
            while (Objects.equals(own, session) && mayListenAgain(own)) {
                TimeUnit.SECONDS.sleep(LISTEN_AGAIN_SECONDS);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    /** Listens until the stream ends, and says whether the server can have another one for this session. */
    private boolean mayListenAgain(Session own) {
        try {
            Optional<McpAnswer> stream = resident.sendIfRunning(new McpRequest("GET", own.id(), own.protocol(), new byte[0]));
            if (stream.isEmpty()) {
                return true;
            }
            try (McpAnswer messages = stream.orElseThrow()) {
                if (messages.status() == OK) {
                    for (String line = messages.next(); line != null; line = messages.next()) {
                        print(line);
                    }
                }
                // a status of the 400s: the server has no such stream, or does not know the session any more
                return messages.status() == OK || messages.status() >= FIRST_SERVER_ERROR;
            }
        } catch (ResidentException | IOException ended) {
            // the program or the server has gone and can come back; the next call of the agent says what is wrong
            return true;
        }
    }

    private void startListening() {
        Thread.ofPlatform().daemon().name("messages-of-the-server").start(this::listen);
    }

    /** The agent has closed the input: the calls that still run get a short time, and the server may forget the session. */
    private void leave() {
        calls.shutdown();
        try {
            if (!calls.awaitTermination(LEAVE_SECONDS, TimeUnit.SECONDS)) {
                err.println("ledger: the agent has left before its last call was answered");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        Session last = session;
        try {
            if (last.id() != null) {
                resident.sendIfRunning(new McpRequest("DELETE", last.id(), last.protocol(), new byte[0])).ifPresent(McpAnswer::close);
            }
        } catch (ResidentException | IOException failure) {
            err.println("ledger: the session was not ended at the server: " + failure.getMessage());
        }
    }

    // ---- the output ----

    private static String error(String message) {
        return "{\"code\":" + SERVER_ERROR + ",\"message\":\"" + message.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace('\r', ' ').replace('\n', ' ').replace('\t', ' ') + "\"}";
    }

    /** One message on one line; the threads of two calls never mix theirs. */
    private void print(String line) {
        byte[] bytes = (line + "\n").getBytes(StandardCharsets.UTF_8);
        synchronized (out) {
            out.write(bytes, 0, bytes.length);
            out.flush();
        }
    }
}
