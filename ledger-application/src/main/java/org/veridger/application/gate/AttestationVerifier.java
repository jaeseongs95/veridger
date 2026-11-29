// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.gate;

import org.veridger.domain.error.TrustException;
import org.veridger.domain.value.AuthorId;

/**
 * Turns what a caller presented as {@code _hostAttestation} into the author it proves, or refuses it. The token is signed
 * by the host key of the client PC, which the owner registered on this server; the author is the session that the host
 * names, and its grants decide what it may do.
 */
public interface AttestationVerifier extends McpCallerResolver {

    /**
     * Checks the signed {@code _hostAttestation} token: its form, the host key that signed it, the binding to this call
     * and the time window (see {@link SignedAttestationVerifier}). A missing or blank value throws
     * {@code HOST_ATTESTATION_REQUIRED}; a bare {@code <vendor>:<session-id>} throws {@code ATTESTATION_UNSIGNED}; a
     * token with a malformed author returns {@link Proof.MalformedAuthor} (answered as data by {@code ledger_whoami} and
     * refused as {@code AUTHOR_ID_FORMAT} on writes).
     *
     * @param presented    the raw value of {@code _hostAttestation}; {@code null} or blank is {@code HOST_ATTESTATION_REQUIRED}
     * @param call         current tool call metadata
     * @param operationKey operation key of the call, or empty when none applies
     * @throws TrustException when {@code presented} is missing, unsigned, malformed or not proven
     */
    @Override
    Proof prove(String presented, ToolCall call, String operationKey);

    /** As {@link #prove}, with a malformed author refused as AUTHOR_ID_FORMAT: the author the attestation names. */
    @Override
    default AuthorId verify(String presented, ToolCall call, String operationKey) {
        return prove(presented, call, operationKey).requireAuthor();
    }

    /** As {@link #verify}, for a call that writes, inside the transaction of the write. */
    @Override
    AuthorId verifyForWrite(String presented, ToolCall call, String operationKey);
}
