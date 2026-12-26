// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident.mcp;

import java.io.IOException;
import java.net.URI;
import java.util.Objects;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.hookclient.OwnerOnlyFiles;
import org.veridger.hookclient.StateFile;
import org.veridger.hookclient.StateFolder;

/**
 * The one connection to a server that this program has: the saved one from the start, a new one from the moment of
 * {@code connect}. Without one there is nothing to do for the agents; the hook calls never wait for it or fail with it.
 */
@Component
@Slf4j
public final class ServerConnections {

    private @Nullable ConnectionFile file;
    private volatile @Nullable StateFolder folder;
    private volatile @Nullable ServerConnection current;

    /**
     * Takes up the saved connection of the state folder, if there is one. What fails here is in the log, and the program goes on.
     *
     * @return false if there was a connection and it cannot be used: the agents are cut off until {@code connect} is run again
     */
    public synchronized boolean open(StateFolder state, OwnerOnlyFiles files) {
        ConnectionFile saved = new ConnectionFile(StateFile.of(state.connectionFile()), files);
        file = saved;
        folder = state;
        try {
            current = saved.read().orElse(null);
            return true;
        } catch (IOException failure) {
            LOG.warn("the agents of this PC cannot reach the server through this program until connect is run again: {}",
                    failure.getMessage());
            return false;
        }
    }

    /** The state folder of the program, which holds the saved connection. */
    StateFolder folder() {
        StateFolder known = folder;
        if (known == null) {
            throw new IllegalStateException("the program has no state folder yet");
        }
        return known;
    }

    /** The connection, or empty if this PC has none. */
    Optional<ServerConnection> current() {
        return Optional.ofNullable(current);
    }

    /** The token of the connection when it is one with exactly this MCP address. */
    public Optional<String> tokenOf(URI server) {
        return current().filter(connection -> Objects.equals(connection.server(), server)).map(ServerConnection::token);
    }

    /**
     * Connects this PC with the server from now on and after every start.
     *
     * @throws IOException if the connection cannot be saved; then nothing has changed
     */
    synchronized void connect(URI server, String token) throws IOException {
        ConnectionFile target = file;
        if (target == null) {
            throw new IllegalStateException("the program has no state folder yet");
        }
        ServerConnection next = new ServerConnection(server, token);
        target.write(next);
        current = next;
    }
}
