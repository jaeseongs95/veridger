// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident.mcp;

import java.io.IOException;
import java.net.URI;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.hookclient.OwnerOnlyFiles;
import org.veridger.hookclient.ResidentAddress;
import org.veridger.hookclient.StateFile;
import org.veridger.hookclient.StateFolder;

/**
 * The one connection to a server that this program has: the saved one from the start, a new one from the moment of
 * {@code connect}. Without one there is no port for the agents and nothing to do; the hook calls never wait for it or fail with it.
 */
@Component
@Slf4j
@RequiredArgsConstructor
public final class ServerConnections {

    private final AgentPort agentPort;
    private @Nullable ConnectionFile file;
    private volatile @Nullable StateFolder folder;
    private AgentPort.@Nullable Opened opened;
    private volatile @Nullable ServerConnection current;

    /** Takes up the saved connection of the state folder, if there is one. What fails here is in the log, and the program goes on. */
    public synchronized void open(StateFolder state, OwnerOnlyFiles files) {
        ConnectionFile saved = new ConnectionFile(new StateFile(state.connectionFile()), files);
        file = saved;
        folder = state;
        try {
            ServerConnection found = saved.read().orElse(null);
            if (found != null) {
                current = found;
                opened = agentPort.open(found.port());
            }
        } catch (IOException failure) {
            LOG.warn("the agents of this PC cannot reach the server through this program until connect is run again: {}",
                    failure.getMessage());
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
     * Connects this PC with the server from now on and after every start. The secret of the agents stays the one they have in their
     * settings, and so does the port unless another one is asked for.
     *
     * @throws java.net.BindException if the port cannot be opened; then nothing has changed
     * @throws IOException            if the connection cannot be saved; then nothing has changed
     */
    synchronized ServerConnection connect(URI server, String token, OptionalInt wantedPort) throws IOException {
        ConnectionFile target = file;
        if (target == null) {
            throw new IllegalStateException("the program has no state folder yet");
        }
        ServerConnection before = current;
        int port = wantedPort.orElse(before == null ? AgentPort.DEFAULT_PORT : before.port());
        ServerConnection next = new ServerConnection(server, token,
                before == null ? ResidentAddress.newSecret() : before.agentSecret(), port);
        AgentPort.Opened old = opened;
        AgentPort.Opened now = old != null && old.port() == port ? old : agentPort.open(port);
        try {
            target.write(next);
        } catch (IOException notSaved) {
            if (now != old) {
                now.close();
            }
            throw notSaved;
        }
        current = next;
        opened = now;
        if (old != null && now != old) {
            old.close();
        }
        return next;
    }
}
