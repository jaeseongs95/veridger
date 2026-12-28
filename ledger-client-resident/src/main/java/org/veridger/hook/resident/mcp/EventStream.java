// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident.mcp;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.springframework.http.MediaType;

/**
 * The messages in an answer of an MCP server, which has one of two forms: a stream of events, or one JSON text, which is read here as
 * one event with nothing but its data. What a server sends after the last blank line of a stream is no event.
 *
 * <p>One event, and the text of an answer that is no stream, holds at most {@link #MAX_EVENT_CHARS} characters. The resident program
 * serves every agent of the computer and ends when its memory runs out, so an answer that is larger ends the answer with an error
 * instead, and the agent that asked gets that error. The largest answers of the server, a page of a file and a list of records, stay
 * far below it.
 */
final class EventStream {

    private static final String DATA = "data:";

    /** The most characters of one event, its lines together. */
    static final int MAX_EVENT_CHARS = 16 * 1024 * 1024;

    private final BufferedReader in;
    private final boolean events;

    EventStream(@Nullable MediaType type, InputStream body) {
        in = new BufferedReader(new InputStreamReader(body, StandardCharsets.UTF_8));
        events = MediaType.TEXT_EVENT_STREAM.isCompatibleWith(type);
    }

    /**
     * One event.
     *
     * @param fields its lines without the data
     * @param data   its data, empty if it has none
     * @param framed whether it came in a stream of events
     */
    record Event(List<String> fields, String data, boolean framed) {

        Event withData(String other) {
            return new Event(fields, other, framed);
        }

        /** The event as it is sent. */
        byte[] bytes() {
            String text = framed ? Stream.concat(fields.stream(), data.lines().map(line -> DATA + " " + line))
                    .map(line -> line + "\n").collect(Collectors.joining()) + "\n" : data;
            return text.getBytes(StandardCharsets.UTF_8);
        }
    }

    /** The next event, or null at the end. */
    @Nullable Event next() throws IOException {
        if (!events) {
            String text = rest();
            return text.isEmpty() ? null : new Event(List.of(), text, false);
        }
        List<String> fields = new ArrayList<>();
        List<String> data = new ArrayList<>();
        int size = 0;
        for (String line = line(size); line != null; line = line(size)) {
            if (line.isEmpty()) {
                return new Event(List.copyOf(fields), String.join("\n", data), true);
            }
            size += line.length() + 1;
            if (line.startsWith(DATA)) {
                data.add(line.substring(DATA.length()).stripLeading());
            } else {
                fields.add(line);
            }
        }
        return null;
    }

    /** All that is left of an answer that is no stream. */
    private String rest() throws IOException {
        StringBuilder text = new StringBuilder();
        char[] buffer = new char[8192];
        for (int read = in.read(buffer); read >= 0; read = in.read(buffer)) {
            text.append(buffer, 0, read);
            requireWithin(text.length());
        }
        return text.toString();
    }

    /**
     * The next line of a stream without its end (a line feed, a carriage return, or both), or null at the end; {@code before}
     * characters of its event came before it.
     */
    private @Nullable String line(int before) throws IOException {
        StringBuilder line = new StringBuilder();
        for (int c = in.read(); c >= 0; c = in.read()) {
            if (c == '\n') {
                return line.toString();
            }
            if (c == '\r') {
                in.mark(1);
                if (in.read() != '\n') {
                    in.reset();
                }
                return line.toString();
            }
            line.append((char) c);
            requireWithin(before + line.length());
        }
        return line.isEmpty() ? null : line.toString();
    }

    private static void requireWithin(int chars) throws IOException {
        if (chars > MAX_EVENT_CHARS) {
            throw new IOException("an event of the answer of the server holds more than " + MAX_EVENT_CHARS + " characters");
        }
    }
}
