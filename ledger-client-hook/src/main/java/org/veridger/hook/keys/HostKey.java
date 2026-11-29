// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.keys;

import java.security.PrivateKey;
import java.security.PublicKey;
import org.veridger.attestation.AttestationClaims;
import org.veridger.attestation.AttestationToken;
import org.veridger.attestation.PublicKeys;

/**
 * The key pair of this PC account for one MCP server. The private key stays inside: it can sign an attestation and nothing
 * else (no getter, and {@link #toString()} names only the server), so it cannot reach a log, a message or an output by
 * accident. The key stands for the host: every session that the hook of this account serves is signed with it, and the
 * server tells the sessions apart by the author in the claims.
 */
public final class HostKey {

    private final String server;
    private final PrivateKey privateKey;
    private final PublicKey publicKey;

    HostKey(String server, PrivateKey privateKey, PublicKey publicKey) {
        this.server = server;
        this.privateKey = privateKey;
        this.publicKey = publicKey;
    }

    /** The MCP server (as the host names it) the key is for. */
    public String server() {
        return server;
    }

    public PublicKey publicKey() {
        return publicKey;
    }

    /** The fingerprint of the public key: the {@code keyId} of the tokens this key signs. */
    public String keyId() {
        return PublicKeys.fingerprint(publicKey);
    }

    /** Public key text and fingerprint for the owner. */
    public KeyInfo info() {
        return new KeyInfo(server, PublicKeys.encode(publicKey), keyId());
    }

    /**
     * Signs an attestation of this host for the session {@code author} with the private key; the claims name this key by its
     * fingerprint.
     */
    public AttestationToken sign(String author, String tool, String operationKey, String argumentsDigest, long issuedAt) {
        return AttestationToken.sign(
                new AttestationClaims(author, tool, operationKey, argumentsDigest, issuedAt, keyId()), privateKey);
    }

    @Override
    public String toString() {
        return "HostKey[server=" + server + "]";
    }
}
