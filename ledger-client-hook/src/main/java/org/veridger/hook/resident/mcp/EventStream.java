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
 */
final class EventStream {

    private static final String DATA = "data:";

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
            String text = in.readAllAsString();
            return text.isEmpty() ? null : new Event(List.of(), text, false);
        }
        List<String> fields = new ArrayList<>();
        List<String> data = new ArrayList<>();
        for (String line = in.readLine(); line != null; line = in.readLine()) {
            if (line.isEmpty()) {
                return new Event(List.copyOf(fields), String.join("\n", data), true);
            }
            if (line.startsWith(DATA)) {
                data.add(line.substring(DATA.length()).stripLeading());
            } else {
                fields.add(line);
            }
        }
        return null;
    }
}
