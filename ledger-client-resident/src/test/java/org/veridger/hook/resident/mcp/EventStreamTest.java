// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** The events of an answer of the server, and the most that one of them may hold. */
@VeridgerKind("UNIT")
class EventStreamTest {

    private static final MediaType EVENTS = MediaType.TEXT_EVENT_STREAM;

    private static List<EventStream.Event> all(MediaType type, InputStream body) throws IOException {
        EventStream stream = new EventStream(type, body);
        List<EventStream.Event> out = new ArrayList<>();
        for (EventStream.Event event = stream.next(); event != null; event = stream.next()) {
            out.add(event);
        }
        return out;
    }

    private static InputStream text(String text) {
        return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
    }

    /** A body of {@code size} bytes of one letter, made as it is read, so the test holds no copy of it. */
    private static InputStream letters(long size) {
        return new InputStream() {
            private long left = size;

            @Override
            public int read() {
                return left-- > 0 ? 'a' : -1;
            }
        };
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8392")
    @Test
    @DisplayName("events end at a blank line after a line feed, a carriage return or both, their data lines are joined, and what "
            + "comes after the last blank line is no event; an answer that is no stream is one event")
    void eventsAreReadLineByLine() throws IOException {
        assertThat(all(EVENTS, text("id: 1\r\ndata: {\"a\":\r\ndata: 1}\r\n\r\n: alive\r\rdata: tail")))
                .extracting(EventStream.Event::fields, EventStream.Event::data)
                .containsExactly(tuple(List.of("id: 1"), "{\"a\":\n1}"),
                        tuple(List.of(), ""));
        assertThat(all(MediaType.APPLICATION_JSON, text("{\"id\":3}"))).singleElement()
                .satisfies(event -> assertThat(event.data()).isEqualTo("{\"id\":3}"));
        assertThat(all(MediaType.APPLICATION_JSON, text(""))).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8393")
    @Test
    @DisplayName("an event, a single line of one, or an answer that is no stream larger than the limit ends the answer with an "
            + "error instead of filling the memory of the resident program; one of the limit is read whole")
    void anEventLargerThanTheLimitIsRefused() throws IOException {
        long over = EventStream.MAX_EVENT_BYTES + 1L;
        assertThatThrownBy(() -> all(MediaType.APPLICATION_JSON, letters(over))).isInstanceOf(IOException.class)
                .hasMessageContaining(String.valueOf(EventStream.MAX_EVENT_BYTES));
        assertThatThrownBy(() -> all(EVENTS, new SequenceInputStream(text("data: "), letters(over))))
                .isInstanceOf(IOException.class);
        // many lines that are each small but together too large
        try (InputStream lines = new InputStream() {
            private long left = over + 4096;
            private int column;

            @Override
            public int read() {
                if (left-- <= 0) {
                    return -1;
                }
                return ++column % 1024 == 0 ? '\n' : 'b';
            }
        }) {
            assertThatThrownBy(() -> all(EVENTS, lines)).isInstanceOf(IOException.class);
        }

        assertThat(all(MediaType.APPLICATION_JSON, letters(EventStream.MAX_EVENT_BYTES))).singleElement()
                .satisfies(event -> assertThat(event.data()).hasSize(EventStream.MAX_EVENT_BYTES));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8440")
    @Test
    @DisplayName("comment lines of an event are counted and only the last is kept: 16 MiB of them give an event without "
            + "fields and data, and one line more ends the answer with an error")
    void commentLinesAreCountedAndNotKept() throws IOException {
        String comments = ":\n".repeat(EventStream.MAX_EVENT_BYTES / 2);

        assertThat(all(EVENTS, text(comments + "\ndata: 1\n\n")))
                .extracting(EventStream.Event::fields, EventStream.Event::data)
                .containsExactly(tuple(List.of(), ""), tuple(List.of(), "1"));
        assertThatThrownBy(() -> all(EVENTS, text(comments + ":\n\n"))).isInstanceOf(IOException.class)
                .hasMessageContaining(String.valueOf(EventStream.MAX_EVENT_BYTES));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8441")
    @Test
    @DisplayName("the limit counts the bytes that are read, not the characters: text of three bytes a character is read "
            + "whole at the limit and refused with one byte more, in a stream and in an answer that is no stream")
    void theLimitCountsBytes() throws IOException {
        // "data:" and the line feed take 6 bytes of the event
        int room = EventStream.MAX_EVENT_BYTES - 6;
        String fits = "한".repeat(room / 3) + "a".repeat(room % 3);

        assertThat(all(EVENTS, text("data:" + fits + "\n\n"))).singleElement()
                .satisfies(event -> assertThat(event.data()).isEqualTo(fits));
        assertThatThrownBy(() -> all(EVENTS, text("data:" + fits + "a\n\n"))).isInstanceOf(IOException.class);
        String body = "한".repeat(EventStream.MAX_EVENT_BYTES / 3) + "a".repeat(EventStream.MAX_EVENT_BYTES % 3);
        assertThat(all(MediaType.APPLICATION_JSON, text(body))).singleElement()
                .satisfies(event -> assertThat(event.data()).isEqualTo(body));
        assertThatThrownBy(() -> all(MediaType.APPLICATION_JSON, text(body + "a"))).isInstanceOf(IOException.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8442")
    @Test
    @DisplayName("the limit is of one event and not of the stream: events that together exceed it are all read, each with "
            + "its own fields and data")
    void theLimitIsOfOneEvent() throws IOException {
        String data = "a".repeat(EventStream.MAX_EVENT_BYTES / 4);
        StringBuilder stream = new StringBuilder();
        for (int no = 1; no <= 5; no++) {
            stream.append("event: message\r\nid: ").append(no).append("\r\ndata: ").append(data).append("\r\n\r\n");
        }

        assertThat(all(EVENTS, text(stream.toString()))).hasSize(5).last().satisfies(event -> {
            assertThat(event.fields()).containsExactly("event: message", "id: 5");
            assertThat(event.data()).isEqualTo(data);
        });
    }
}
