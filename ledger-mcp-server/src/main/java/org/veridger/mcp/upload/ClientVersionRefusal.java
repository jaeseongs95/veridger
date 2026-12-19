// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.upload;

import java.io.Serial;

/**
 * A request of a client of another major version than the server ({@link TransferClientVersion}). It carries the version of
 * the client as the client named it (or what stands in for it) and the major version of the server, which the answer names
 * so that the client can tell its user which release to install; no other detail of the server goes out.
 */
public final class ClientVersionRefusal extends RuntimeException {

    @Serial
    private static final long serialVersionUID = 1L;

    private final String clientVersion;
    private final int serverMajor;

    public ClientVersionRefusal(String clientVersion, int serverMajor) {
        super("client " + clientVersion + " is not of the major version " + serverMajor + " of the server", null, false, false);
        this.clientVersion = clientVersion;
        this.serverMajor = serverMajor;
    }

    public String clientVersion() {
        return clientVersion;
    }

    public int serverMajor() {
        return serverMajor;
    }
}
