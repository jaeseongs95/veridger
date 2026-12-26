// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident.mcp;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Puts the tools for the files of this PC ({@link FileTools}) at the end of the tools of the server. The list can come in pages: the
 * last one, which names no next page, gets them. Everything else of the answer stays what it is.
 */
@Component
@Slf4j
@RequiredArgsConstructor
class FileToolList {

    private static final String DEFINITIONS = "file-tools.json";

    private final JsonMapper mapper;

    /** Whether this message of an agent asks for the tools. */
    static boolean asked(JsonNode message) {
        return Objects.equals("tools/list", message.path("method").asString(""));
    }

    /** Copies the answer to such a message. */
    void copy(@Nullable MediaType type, InputStream in, OutputStream out) throws IOException {
        EventStream events = new EventStream(type, in);
        for (EventStream.Event event = events.next(); event != null; event = events.next()) {
            out.write(event.withData(withFileTools(event.data())).bytes());
            out.flush();
        }
    }

    private String withFileTools(String data) {
        if (data.isEmpty()) {
            return data;
        }
        try {
            JsonNode message = mapper.readTree(data);
            JsonNode result = message.path("result");
            if (!(result.path("tools") instanceof ArrayNode tools) || result.hasNonNull("nextCursor")) {
                return data;
            }
            String marker = marker(tools);
            for (JsonNode tool : definitions()) {
                tools.add(((ObjectNode) tool).put("description", marker + tool.path("description").asString()));
            }
            return mapper.writeValueAsString(message);
        } catch (JacksonException noMessage) {
            LOG.debug("the list of the tools is no message", noMessage);
            return data;
        }
    }

    /**
     * What the server puts in front of the descriptions of its tools, {@code [Veridger <version>] }: it tells the agents that a
     * description with another marker is out of date.
     */
    private static String marker(ArrayNode tools) {
        String description = tools.path(0).path("description").asString("");
        int end = description.indexOf("] ");
        return description.startsWith("[") && end > 0 ? description.substring(0, end + 2) : "";
    }

    private JsonNode definitions() {
        try (InputStream file = Objects.requireNonNull(FileToolList.class.getResourceAsStream(DEFINITIONS), DEFINITIONS)) {
            return mapper.readTree(file);
        } catch (IOException unreadable) {
            throw new UncheckedIOException(unreadable);
        }
    }
}
