// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident.mcp;

import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.net.URI;
import java.util.Optional;
import java.util.Properties;
import org.veridger.hookclient.OwnerOnlyFiles;
import org.veridger.hookclient.StateFile;

/**
 * The saved connection to the server ({@code connection} in the state folder): owner-only, since it holds the token of the server.
 * This file is the only source of the connection. A host starts the hook in the folder of a project, which can set the environment of
 * the program, so nothing of the environment may name the server that gets the token.
 *
 * @param file  the file
 * @param files the protection that a new file is made with
 */
record ConnectionFile(StateFile file, OwnerOnlyFiles files) {

    private static final String SERVER = "server";
    private static final String TOKEN = "token";
    private static final String AGENT_SECRET = "agentSecret";
    private static final String PORT = "port";

    /**
     * The saved connection, or empty if there is no file.
     *
     * @throws IOException if the file cannot be read or is not what {@link #write} makes
     */
    Optional<ServerConnection> read() throws IOException {
        String text = file.read();
        if (text == null) {
            return Optional.empty();
        }
        try {
            Properties saved = new Properties();
            saved.load(new StringReader(text));
            return Optional.of(new ServerConnection(URI.create(value(saved, SERVER)), value(saved, TOKEN),
                    value(saved, AGENT_SECRET), Integer.parseInt(value(saved, PORT))));
        } catch (IllegalArgumentException malformed) {
            // without the cause: its message can quote the text of the file
            throw new IOException("the file is damaged");
        }
    }

    private static String value(Properties saved, String name) {
        String value = saved.getProperty(name);
        if (value == null) {
            throw new IllegalArgumentException(name);
        }
        return value;
    }

    /** Saves the connection in the place of the one before. */
    void write(ServerConnection connection) throws IOException {
        Properties saved = new Properties();
        saved.setProperty(SERVER, connection.server().toString());
        saved.setProperty(TOKEN, connection.token());
        saved.setProperty(AGENT_SECRET, connection.agentSecret());
        saved.setProperty(PORT, Integer.toString(connection.port()));
        StringWriter text = new StringWriter();
        saved.store(text, null);
        file.write(text.toString(), files);
    }

    /** Removes the saved connection. */
    void remove() throws IOException {
        file.remove();
    }
}
