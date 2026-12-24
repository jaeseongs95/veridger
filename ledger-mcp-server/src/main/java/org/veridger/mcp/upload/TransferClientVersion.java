// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.upload;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.veridger.attestation.AttestationToken;
import org.veridger.attestation.ProductVersion;
import org.jspecify.annotations.Nullable;

/**
 * The file transfers serve a client of the major version of the server only (docs/compatibility.md): {@code ledger-cli} names
 * its version in {@link TransferHeaders#CLIENT_VERSION}. A request without the header comes from a client before the first
 * release that sends it ({@link AttestationToken#BEFORE_VERSIONED}), which is of another major version too. The check runs in
 * the controller, after the signed ticket was proven by the security chain, so a caller without a ticket learns nothing about
 * the version of the server; and before the transfer changes or reads anything.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class TransferClientVersion {

    /** What a refusal names as the version of a client that sent a header that is no version. */
    static final String NOT_A_VERSION = "-";

    /**
     * Passes a client of the major version of this server, whatever its minor and patch versions.
     *
     * @param header the value of {@link TransferHeaders#CLIENT_VERSION}, or {@code null} when the request has none
     * @throws ClientVersionRefusal for any other client
     */
    public static void require(@Nullable String header) {
        require(header, ProductVersion.current());
    }

    static void require(@Nullable String header, ProductVersion server) {
        if (header == null) {
            throw new ClientVersionRefusal(AttestationToken.BEFORE_VERSIONED, server.major());
        }
        ProductVersion client = ProductVersion.parse(header)
                .orElseThrow(() -> new ClientVersionRefusal(NOT_A_VERSION, server.major()));
        if (!client.compatibleWith(server)) {
            throw new ClientVersionRefusal(client.text(), server.major());
        }
    }
}
