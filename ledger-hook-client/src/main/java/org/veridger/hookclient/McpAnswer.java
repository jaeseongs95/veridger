// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import org.jspecify.annotations.Nullable;

/**
 * An answer at the MCP address of the resident program, whose head is here and whose messages come one by one: the answer has one
 * message, or is a stream of events, each with a message. It owns the connection that it is read from: closing it ends the connection,
 * also under a read of another thread, and leaves a stream that has not ended.
 */
final class McpAnswer implements AutoCloseable {

    private static final String DATA = "data:";

    private final ResidentConnection connection;
    private final InputStream body;
    private final boolean events;
    /** Whether the line before ended with a carriage return: a line feed after it belongs to the same end. */
    private boolean afterReturn;

    McpAnswer(ResidentConnection connection) throws IOException {
        this.connection = connection;
        body = new BufferedInputStream(connection.body());
        String type = connection.header("Content-Type");
        events = type != null && type.toLowerCase(Locale.ROOT).startsWith("text/event-stream");
    }

    int status() {
        return connection.status();
    }

    /** The MCP session that the server has given with this answer, or null. */
    @Nullable String session() {
        return connection.header(ResidentClient.MCP_SESSION);
    }

    /**
     * The next message on one line, or null at the end; a line end in a JSON text stands between two of its words only.
     *
     * @throws Wire.LimitExceededException when the message is larger than an answer to a hook call may be
     */
    @Nullable String next() throws IOException {
        if (!events) {
            byte[] bytes = body.readNBytes(Wire.MAX_ANSWER_STREAM_BYTES + 1);
            requireWithinTheLimit(bytes.length);
            String message = new String(bytes, StandardCharsets.UTF_8).replace('\r', ' ').replace('\n', ' ').strip();
            return message.isEmpty() ? null : message;
        }
        StringBuilder data = new StringBuilder();
        for (String line = line(data.length()); line != null; line = line(data.length())) {
            if (line.startsWith(DATA)) {
                data.append(line, DATA.length(), line.length()).append(' ');
            } else if (line.isEmpty()) {
                String message = data.toString().strip();
                if (!message.isEmpty()) {
                    return message;
                }
                data.setLength(0);
            }
        }
        return null;
    }

    /** The next line of the stream without its end, or null at the end; {@code taken}: what the event has already. */
    private @Nullable String line(int taken) throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        int next = body.read();
        if (afterReturn && next == '\n') {
            next = body.read();
        }
        if (next < 0) {
            return null;
        }
        while (next >= 0 && next != '\n' && next != '\r') {
            line.write(next);
            requireWithinTheLimit((long) taken + line.size());
            next = body.read();
        }
        afterReturn = next == '\r';
        return line.toString(StandardCharsets.UTF_8);
    }

    private static void requireWithinTheLimit(long bytes) throws Wire.LimitExceededException {
        if (bytes > Wire.MAX_ANSWER_STREAM_BYTES) {
            throw new Wire.LimitExceededException("a message of the answer", bytes, Wire.MAX_ANSWER_STREAM_BYTES);
        }
    }

    @Override
    public void close() throws IOException {
        connection.close();
    }
}
