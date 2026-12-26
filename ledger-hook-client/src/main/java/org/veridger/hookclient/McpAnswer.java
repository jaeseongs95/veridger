// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import org.jspecify.annotations.Nullable;

/**
 * An answer at the MCP address of the resident program, whose head is here and whose messages come one by one: the answer has one
 * message, or is a stream of events, each with a message. Closing it leaves a stream that has not ended.
 */
final class McpAnswer implements AutoCloseable {

    private static final int FIRST_ERROR = 400;
    private static final String DATA = "data:";

    private final HttpURLConnection connection;
    private final int status;
    private final @Nullable BufferedReader body;
    private final boolean events;

    McpAnswer(HttpURLConnection connection) throws IOException {
        this.connection = connection;
        status = connection.getResponseCode();
        InputStream bytes = status < FIRST_ERROR ? connection.getInputStream() : connection.getErrorStream();
        body = bytes == null ? null : new BufferedReader(new InputStreamReader(bytes, StandardCharsets.UTF_8));
        String type = connection.getContentType();
        events = type != null && type.toLowerCase(Locale.ROOT).startsWith("text/event-stream");
    }

    int status() {
        return status;
    }

    /** The MCP session that the server has given with this answer, or null. */
    @Nullable String session() {
        return connection.getHeaderField(ResidentClient.MCP_SESSION);
    }

    /** The next message on one line, or null at the end; a line end in a JSON text stands between two of its words only. */
    @Nullable String next() throws IOException {
        if (body == null) {
            return null;
        }
        if (!events) {
            String message = body.readAllAsString().replace('\r', ' ').replace('\n', ' ').strip();
            return message.isEmpty() ? null : message;
        }
        StringBuilder data = new StringBuilder();
        for (String line = body.readLine(); line != null; line = body.readLine()) {
            if (line.startsWith(DATA)) {
                data.append(line, DATA.length(), line.length()).append(' ');
            } else if (line.isEmpty() && !data.toString().isBlank()) {
                return data.toString().strip();
            }
        }
        return null;
    }

    @Override
    public void close() {
        connection.disconnect();
    }
}
