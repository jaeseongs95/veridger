// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident.mcp;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.springframework.http.MediaType;

/**
 * The messages in an answer of an MCP server, which has one of two forms: a stream of events, or one JSON text, which is read here as
 * one event with nothing but its data. What a server sends after the last blank line of a stream is no event.
 *
 * <p>One event, and the body of an answer that is no stream, holds at most {@link #MAX_EVENT_BYTES} bytes as read from the
 * server.
 * The resident program serves every agent of the computer and ends when its memory runs out, so an answer that is larger ends the
 * answer with an error instead, and the agent that asked gets that error. Of the lines of an event only its data, its
 * {@code event}, {@code id} and {@code retry} lines and its last comment are kept: the other comments and lines are counted and
 * thrown away as they are read.
 * The largest answers of the server, a page of a file and a list of records, stay far below the limit.
 */
final class EventStream {

    private static final String DATA = "data";

    /** The fields besides the data that mean something in a stream of events; of each the last line counts. */
    private static final List<String> KEPT = List.of("event", "id", "retry");

    /** The most bytes of one event, its lines and their ends together, without the blank line that ends it. */
    static final int MAX_EVENT_BYTES = 16 * 1024 * 1024;

    private final InputStream in;
    private final boolean events;
    /** The bytes of the current event that have been read. */
    private int size;
    /** Whether the last line ended with a carriage return: a line feed that follows it belongs to that end. */
    private boolean afterReturn;

    EventStream(@Nullable MediaType type, InputStream body) {
        in = new BufferedInputStream(body);
        events = MediaType.TEXT_EVENT_STREAM.isCompatibleWith(type);
    }

    /**
     * One event.
     *
     * @param comment its last comment line, which a server sends to keep the stream alive, or null
     * @param fields its {@code event}, {@code id} and {@code retry} lines
     * @param data   its data, empty if it has none
     * @param framed whether it came in a stream of events
     */
    record Event(@Nullable String comment, List<String> fields, String data, boolean framed) {

        Event withData(String other) {
            return new Event(comment, fields, other, framed);
        }

        /** The event as it is sent. */
        byte[] bytes() {
            String text = framed
                    ? Stream.of(Stream.ofNullable(comment), fields.stream(), data.lines().map(line -> DATA + ": " + line))
                            .flatMap(lines -> lines).map(line -> line + "\n").collect(Collectors.joining()) + "\n"
                    : data;
            return text.getBytes(StandardCharsets.UTF_8);
        }
    }

    /** The next event, or null at the end. */
    @Nullable Event next() throws IOException {
        if (!events) {
            byte[] body = in.readNBytes(MAX_EVENT_BYTES + 1);
            requireWithin(body.length);
            return body.length == 0 ? null : new Event(null, List.of(), new String(body, StandardCharsets.UTF_8), false);
        }
        Map<String, String> fields = new LinkedHashMap<>();
        StringBuilder data = new StringBuilder();
        boolean hasData = false;
        String comment = null;
        size = 0;
        for (Line line = line(); line != null; line = line()) {
            String text = line.text();
            if (text == null) {
                return new Event(comment, List.copyOf(fields.values()), data.toString(), true);
            }
            if (text.startsWith(":")) {
                comment = text;
                continue;
            }
            int colon = text.indexOf(':');
            String name = colon < 0 ? text : text.substring(0, colon);
            if (DATA.equals(name)) {
                if (hasData) {
                    data.append('\n');
                }
                hasData = true;
                data.append(colon < 0 ? "" : text.substring(colon + 1).stripLeading());
            } else if (KEPT.contains(name)) {
                fields.put(name, text);
            }
        }
        return null;
    }

    /** One line of a stream: its text, or null for an empty line. */
    private record Line(@Nullable String text) {
    }

    /**
     * The next line of a stream without its end (a line feed, a carriage return, or both), or null at the end. The line feed
     * after a
     * carriage return is skipped when it is read, so that an event is given out without waiting for the byte after its blank
     * line.
     */
    private @Nullable Line line() throws IOException {
        int c = in.read();
        if (afterReturn && c == '\n') {
            if (size > 0) {
                count();
            }
            c = in.read();
        }
        afterReturn = false;
        if (c < 0) {
            return null;
        }
        if (c == '\n' || c == '\r') {
            afterReturn = c == '\r';
            return new Line(null);
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        while (c >= 0 && c != '\n' && c != '\r') {
            count();
            bytes.write(c);
            c = in.read();
        }
        if (c >= 0) {
            count();
            afterReturn = c == '\r';
        }
        return new Line(bytes.toString(StandardCharsets.UTF_8));
    }

    private void count() throws IOException {
        requireWithin(++size);
    }

    private static void requireWithin(int bytes) throws IOException {
        if (bytes > MAX_EVENT_BYTES) {
            throw new IOException("an event of the answer of the server holds more than " + MAX_EVENT_BYTES + " bytes");
        }
    }
}
