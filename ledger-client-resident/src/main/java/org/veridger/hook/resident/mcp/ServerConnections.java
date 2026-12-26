// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident.mcp;

import java.io.IOException;
import java.net.BindException;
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
 * {@code connect}. There is a connection only while this program has its port. Without one there is nothing to do for the agents; the
 * hook calls never wait for it or fail with it.
 */
@Component
@Slf4j
@RequiredArgsConstructor
public final class ServerConnections {

    private static final String CUT_OFF = "the agents of this PC cannot reach the server through this program until connect is run again";

    private final AgentPort agentPort;
    private @Nullable ConnectionFile file;
    private volatile @Nullable StateFolder folder;
    private AgentPort.@Nullable Opened opened;
    private volatile @Nullable ServerConnection current;

    /**
     * Takes up the saved connection of the state folder, if there is one. What fails here is in the log, and the program goes on.
     *
     * @return false if there was a connection and the agents cannot use it: they are cut off until {@code connect} is run again
     */
    public synchronized boolean open(StateFolder state, OwnerOnlyFiles files) {
        ConnectionFile saved = new ConnectionFile(StateFile.of(state.connectionFile()), files);
        file = saved;
        folder = state;
        try {
            ServerConnection found = saved.read().orElse(null);
            if (found != null) {
                opened = agentPort.open(found.port());
                current = found;
            }
            return true;
        } catch (BindException taken) {
            LOG.warn("{}: {}. Another program can have the port and the secret that the agents sent there, so the saved connection "
                    + "is removed", CUT_OFF, taken.getMessage());
            forget(saved);
        } catch (IOException failure) {
            LOG.warn("{}: {}", CUT_OFF, failure.getMessage());
        }
        return false;
    }

    /** No later start takes the secret of this connection again. */
    private static void forget(ConnectionFile saved) {
        try {
            saved.remove();
        } catch (IOException failure) {
            LOG.warn("the saved connection cannot be removed", failure);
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

    /** The connection whose port is open, or empty if this PC has none. */
    Optional<ServerConnection> current() {
        return Optional.ofNullable(current);
    }

    /** The token of the connection when it is one with exactly this MCP address. */
    public Optional<String> tokenOf(URI server) {
        return current().filter(connection -> Objects.equals(connection.server(), server)).map(ServerConnection::token);
    }

    /**
     * Connects this PC with the server from now on and after every start. The secret of the agents is a new one, so that nobody who has
     * learned the one of before can use it any more; the port stays unless another one is asked for.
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
        ServerConnection next = new ServerConnection(server, token, ResidentAddress.newSecret(), port);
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
