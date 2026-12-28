// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/**
 * The MCP server that an agent of this PC starts, {@code java -jar ledger-client-hook.jar mcp}: it speaks with the agent over the
 * standard streams, one JSON message on a line, and hands each message to the resident program and each answer back as it is.
 *
 * <p>An agent cannot tell who answers at a port of this PC, and the port of a program that has ended is free for every account. This
 * process can: it sends to the process that the address file of the account names, if that one still runs, over a connection that was
 * made while it did ({@link ResidentClient}). So the agent needs no port and no secret in its settings.
 *
 * <p>What an agent does itself when it reaches a server by HTTP is done here: the session of the server goes with every message, a
 * session that the server does not know any more is begun again, and the messages of the server that answer nothing are listened to.
 *
 * <p>The messages on their way take their share of one budget of memory ({@link CallMemory}), so their number has a bound. While
 * the budget is taken no further message is read, and one that waits too long for its share is answered as busy: an answer of the
 * agent that a running call waits for can come after it. The threads that carry them have a bound of their own; a message beyond it
 * waits, with its share, for a thread.
 */
final class AgentPipe {

    private static final String POST = "POST";
    private static final String INITIALIZE = "\"initialize\"";
    private static final String INITIALIZED = "\"notifications/initialized\"";
    private static final byte[] INITIALIZED_MESSAGE =
            ("{\"jsonrpc\":\"2.0\",\"method\":" + INITIALIZED + "}").getBytes(StandardCharsets.UTF_8);
    private static final String NO_ID = "null";
    private static final int OK = 200;
    private static final int LAST_SUCCESS = 299;
    /** The exit code when the agent does not take the answers. */
    private static final int OUTPUT_FAILED = 2;
    private static final int UNKNOWN_SESSION = 404;
    private static final int FIRST_SERVER_ERROR = 500;
    /** The code of the errors of an implementation in JSON-RPC 2.0. */
    private static final int SERVER_ERROR = -32000;
    /** How long the calls that still run get when the agent has left. */
    private static final long LEAVE_SECONDS = 5;
    /** The pause before the next stream: a server that is not there is not asked all the time. */
    private static final long LISTEN_AGAIN_SECONDS = 30;
    /** How long a thread for the calls stays without one. */
    private static final long IDLE_THREAD_SECONDS = 60;

    private final SharedResident resident;
    private final PrintStream out;
    private final PrintStream err;
    private final CallMemory memory;
    /** Its queue needs no bound of its own: every message in it holds a share of the memory. */
    private final ThreadPoolExecutor calls;

    /** What the agent has begun its session with, to begin it again. */
    private volatile byte[] beginning = new byte[0];
    private volatile McpSession session = McpSession.NONE;
    private @Nullable Listener listener;
    private @Nullable Thread listening;
    private volatile boolean outputLost;

    /** A pipe that carries at most {@code callThreads} messages at once; the program has {@link Wire#REQUESTS_AT_ONCE}. */
    AgentPipe(SharedResident resident, PrintStream out, PrintStream err, CallMemory memory, int callThreads) {
        this.resident = resident;
        this.out = out;
        this.err = err;
        this.memory = memory;
        this.calls = new ThreadPoolExecutor(callThreads, callThreads, IDLE_THREAD_SECONDS, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(), Thread.ofPlatform().daemon().name("calls-to-the-server-", 1).factory());
        calls.allowCoreThreadTimeOut(true);
    }

    /**
     * Carries the messages until the agent closes the input, and answers the exit code of the process. An input that fails, or is
     * interrupted, is left as a closed one is: the stream of the server ends and so does the session.
     */
    int run(InputStream in) throws IOException {
        InputStream messages = new BufferedInputStream(in);
        try {
            for (byte[] line = nextLine(messages); line != null && !outputLost; line = nextLine(messages)) {
                if (line.length > 0) {
                    take(new Message(line));
                }
            }
        } finally {
            leave();
        }
        return outputLost ? OUTPUT_FAILED : 0;
    }

    private void take(Message message) {
        int share = memory.shareOf(message.bytes().length);
        if (!memory.enter(share)) {
            refuse(message, error("CLIENT_BUSY: The calls before this one take the memory of the program that hands them on, and this one "
                    + "was not sent. Send it again when one of them has been answered."));
            return;
        }
        if (INITIALIZE.equals(message.method())) {
            // the messages after it need the session that its answer gives
            carry(message, share);
        } else if (INITIALIZED.equals(message.method())) {
            // the server has to know it before the next message, which the agent sends at once
            carry(message, share);
            startListening();
        } else {
            carryBeside(message, share);
        }
    }

    /** Carries the message beside the others; when no thread can be started for it, the share of the message goes back. */
    private void carryBeside(Message message, int share) {
        boolean begun = false;
        try {
            calls.execute(() -> carry(message, share));
            begun = true;
        } finally {
            if (!begun) {
                memory.leave(share);
            }
        }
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
    @Getter
    private static final class Message {

        private final byte[] bytes;
        private final @Nullable String method;
        private final @Nullable String id;

        Message(byte[] bytes) {
            this.bytes = bytes;
            String text = new String(bytes, StandardCharsets.UTF_8);
            method = JsonMember.plain(JsonMember.of(text, "method"));
            String given = JsonMember.of(text, "id");
            // null is the id of an answer to nobody, not one that an answer could name
            id = NO_ID.equals(given) ? null : given;
        }

        boolean isRequest() {
            return method != null && id != null;
        }
    }

    // ---- a message of the agent ----

    private void carry(Message message, int share) {
        try {
            carry(message);
        } finally {
            memory.leave(share);
        }
    }

    private void carry(Message message) {
        String failure;
        try {
            failure = message.bytes().length > Wire.MAX_REQUEST_BYTES ? error("The message is larger than the program takes.")
                    : answered(message);
        } catch (ResidentException notCarried) {
            failure = error("RESIDENT_PROGRAM_UNAVAILABLE: The call was not answered by the resident program of this PC: "
                    + notCarried.getMessage() + ". Send the same call again with the same operationKey: a write that was done already "
                    + "is not done twice.");
        } catch (Wire.LimitExceededException tooLarge) {
            failure = error("SERVER_ANSWER_TOO_LARGE: The call was sent to the Veridger server, but its answer is larger than the agent can "
                    + "be given (" + tooLarge.getMessage() + "). Ask for less at once.");
        } catch (IOException brokenOff) {
            failure = error("SERVER_ANSWER_LOST: The call was sent to the Veridger server, but no answer came back. Send the same call "
                    + "again with the same operationKey: a write that was done already is not done twice.");
        }
        if (failure != null) {
            refuse(message, failure);
        }
    }

    /** Answers the message with this error, if it is one that is answered. */
    private void refuse(Message message, String failure) {
        if (message.isRequest()) {
            print("{\"jsonrpc\":\"2.0\",\"id\":" + message.id() + ",\"error\":" + failure + "}");
        }
    }

    /** Prints what answers the message, and gives the error to answer with if nothing did. */
    private @Nullable String answered(Message message) throws ResidentException, IOException {
        boolean begins = INITIALIZE.equals(message.method());
        if (begins) {
            stopListening();
            beginning = message.bytes();
            session = McpSession.NONE;
        }
        McpSession used = session;
        try (McpAnswer first = resident.send(POST, used, message.bytes())) {
            if (first.status() != UNKNOWN_SESSION || used.id() == null) {
                return handedOn(message, begins, first);
            }
        }
        try (McpAnswer second = resident.send(POST, renewed(used), message.bytes())) {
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
            boolean isTheAnswer = JsonMember.same(message.id(), JsonMember.of(line, "id")) && JsonMember.of(line, "method") == null;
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

    private static McpSession begun(McpAnswer answer, String line) {
        String result = JsonMember.of(line, "result");
        String protocol = result == null ? null : JsonMember.of(result, "protocolVersion");
        return new McpSession(answer.session(), protocol == null ? null : protocol.replace("\"", ""));
    }

    /** A new session in the place of one that the server does not know any more; the agent notices nothing of it. */
    private synchronized McpSession renewed(McpSession unknown) throws ResidentException, IOException {
        if (!Objects.equals(session, unknown)) {
            // another message has begun it already
            return session;
        }
        McpSession begun;
        try (McpAnswer answer = resident.send(POST, McpSession.NONE, beginning)) {
            String line = answer.next();
            if (answer.status() != OK || line == null || JsonMember.of(line, "result") == null) {
                throw new IOException("the server has begun no session");
            }
            begun = begun(answer, line);
        }
        resident.send(POST, begun, INITIALIZED_MESSAGE).close();
        session = begun;
        startListening();
        return begun;
    }

    /** Listens to the session of now, and to no other one any more. */
    private synchronized void startListening() {
        stopListening();
        Listener next = new Listener(session);
        listener = next;
        listening = Thread.ofPlatform().daemon().name("messages-of-the-server").start(next);
    }

    /** Ends the stream of the messages of the server and answers its thread, which ends soon. */
    private synchronized @Nullable Thread stopListening() {
        if (listener != null) {
            listener.stop();
            listener = null;
        }
        return listening;
    }

    /** Prints the messages that the server sends of its own accord in one session, until it is stopped. */
    @RequiredArgsConstructor
    private final class Listener implements Runnable {

        private final McpSession own;
        private final CountDownLatch stopped = new CountDownLatch(1);
        private @Nullable McpAnswer stream;

        @Override
        public void run() {
            try {
                boolean again = stopped.getCount() > 0 && mayListenAgain();
                while (again) {
                    // the pause between two streams
                    again = !stopped.await(LISTEN_AGAIN_SECONDS, TimeUnit.SECONDS) && mayListenAgain();
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }

        /** Listens until the stream ends, and says whether the server can have another one for this session. */
        private boolean mayListenAgain() {
            try {
                Optional<McpAnswer> answer = resident.sendIfRunning("GET", own);
                if (answer.isEmpty()) {
                    return true;
                }
                try (McpAnswer messages = answer.orElseThrow()) {
                    if (!hold(messages)) {
                        return false;
                    }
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

        /** Keeps the stream, for {@link #stop} to end it; false when that has been called already. */
        private synchronized boolean hold(McpAnswer messages) {
            stream = messages;
            return stopped.getCount() > 0;
        }

        /** Ends the stream, also while the thread waits for its next message, and the thread with it. */
        synchronized void stop() {
            stopped.countDown();
            if (stream != null) {
                try {
                    stream.close();
                } catch (IOException failure) {
                    err.println("ledger: the stream of the messages of the server could not be closed: " + failure.getMessage());
                }
            }
        }
    }

    /** The agent has closed the input: the calls that still run get a short time, and the server may forget the session. */
    private void leave() {
        calls.shutdown();
        try {
            if (!calls.awaitTermination(LEAVE_SECONDS, TimeUnit.SECONDS)) {
                err.println("ledger: the agent has left before its last call was answered");
                calls.shutdownNow();
            }
            // the last call can have begun a new session; a request to listen that is on its way must not reach the server after the end
            Thread last = stopListening();
            if (last != null) {
                last.join(Duration.ofSeconds(LEAVE_SECONDS));
            }
        } catch (InterruptedException interrupted) {
            calls.shutdownNow();
            // an interruption before the stream was stopped must not leave it listening after the end
            stopListening();
            Thread.currentThread().interrupt();
        }
        McpSession last = session;
        try {
            if (last.id() != null) {
                Optional<McpAnswer> ended = resident.sendIfRunning("DELETE", last);
                if (ended.isPresent()) {
                    ended.orElseThrow().close();
                }
            }
        } catch (ResidentException | IOException failure) {
            err.println("ledger: the session was not ended at the server: " + failure.getMessage());
        }
    }

    // ---- the output ----

    /** An error of JSON-RPC with this message, as a text of JSON: the signs that end it and the control characters are escaped. */
    static String error(String message) {
        StringBuilder text = new StringBuilder("{\"code\":").append(SERVER_ERROR).append(",\"message\":\"");
        for (int at = 0; at < message.length(); at++) {
            char next = message.charAt(at);
            if (next < ' ') {
                text.append(String.format("\\u%04x", (int) next));
            } else {
                if (next == '"' || next == '\\') {
                    text.append('\\');
                }
                text.append(next);
            }
        }
        return text.append("\"}").toString();
    }

    /** One message on one line; the threads of two calls never mix theirs. An agent that takes no answers any more is told of once. */
    private void print(String line) {
        byte[] bytes = (line + "\n").getBytes(StandardCharsets.UTF_8);
        synchronized (out) {
            out.write(bytes, 0, bytes.length);
            if (out.checkError() && !outputLost) {
                outputLost = true;
                err.println("ledger: the answers cannot be written to the standard output, so the agent does not get them");
            }
        }
    }
}
