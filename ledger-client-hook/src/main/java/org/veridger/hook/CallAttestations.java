// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.veridger.attestation.ArgumentsDigest;
import org.veridger.attestation.AttestationClaims;
import org.veridger.attestation.AttestationException;
import org.veridger.attestation.AttestationToken;
import org.veridger.hook.keys.HostKey;
import org.veridger.hook.keys.HostKeyException;
import org.veridger.hook.keys.HostKeyStore;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The attestation of the calls that this program carries out itself. The hook has signed such a call like every other
 * ({@link LedgerHook}); here the signature is checked as the server checks it, with the same codes, and the calls to the server that
 * follow are signed for the same session with the same key. So the server sees who asks and decides what they may do.
 */
@Component
@Slf4j
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public final class CallAttestations {

    private static final String RESERVED_KEY = Intake.RESERVED_KEY;
    /** The time that the server gives a signature unless its owner has set another ({@code ledger.attestation.window}). */
    private static final Duration WINDOW = Duration.ofMinutes(5);

    private final JsonCodec codec;
    private final Clock clock;
    private final HostKeyStore keys;

    /** The session that has made a call, and what signs for it. */
    @RequiredArgsConstructor(access = AccessLevel.PRIVATE)
    public final class Session {

        private final String author;
        private final HostKey key;

        /** The arguments with the attestation of this session, for a tool whose claim names no operation key. */
        public ObjectNode signed(WriteTool tool, ObjectNode arguments) {
            ObjectNode signed = arguments.deepCopy();
            signed.put(RESERVED_KEY, key.sign(author, tool.canonicalName(), "", digest(arguments),
                    clock.instant().getEpochSecond()).text());
            return signed;
        }
    }

    /**
     * The session that a key of this PC has signed exactly this call for.
     *
     * @throws CallRefusedException if there is none, with the code that the server has for the reason
     */
    public Session verified(WriteTool tool, JsonNode arguments) {
        if (!(arguments instanceof ObjectNode sent) || sent.path(RESERVED_KEY).asString("").isBlank()) {
            throw new CallRefusedException("HOST_ATTESTATION_REQUIRED", "The client hook of this PC has not signed the call. Install the "
                    + "client hook of this version for this agent again (install-hook) and start a new session.");
        }
        AttestationToken token = parsed(sent.path(RESERVED_KEY).asString());
        AttestationClaims claims = token.claims();
        HostKey key = signer(token);
        requireThisCall(claims, tool, sent);
        if (Math.abs(clock.instant().getEpochSecond() - claims.issuedAt()) > WINDOW.toSeconds()) {
            throw new CallRefusedException("ATTESTATION_TIME_WINDOW", "The call was signed more than " + WINDOW.toSeconds()
                    + " seconds ago. Make the call again.");
        }
        return new Session(claims.author(), key);
    }

    private static AttestationToken parsed(String presented) {
        try {
            return AttestationToken.parse(presented);
        } catch (AttestationException malformed) {
            throw new CallRefusedException("ATTESTATION_MALFORMED", "The host attestation is not a valid signed attestation.",
                    malformed);
        }
    }

    private HostKey signer(AttestationToken token) {
        try {
            HostKey key = keys.find(token.claims().keyId()).orElseThrow(CallAttestations::notSignedHere);
            token.verify(key.publicKey());
            return key;
        } catch (AttestationException | HostKeyException notProven) {
            LOG.debug("the signature of a call cannot be checked or does not match", notProven);
            throw notSignedHere();
        }
    }

    private static CallRefusedException notSignedHere() {
        return new CallRefusedException("ATTESTATION_SIGNATURE_INVALID", "The host attestation is not signed with a key of this PC.");
    }

    private void requireThisCall(AttestationClaims claims, WriteTool tool, ObjectNode sent) {
        ObjectNode arguments = sent.deepCopy();
        arguments.remove(RESERVED_KEY);
        claims.firstMismatch(tool.canonicalName(), null, digest(arguments)).ifPresent(field -> {
            throw new CallRefusedException("ATTESTATION_BINDING_MISMATCH",
                    "The host attestation was signed for another " + field.token() + " than the one of this call.");
        });
    }

    private String digest(ObjectNode arguments) {
        try {
            return ArgumentsDigest.of((Map<?, ?>) codec.plain(arguments));
        } catch (IllegalArgumentException | JacksonException notSignable) {
            throw new CallRefusedException("ATTESTATION_BINDING_MISMATCH", "The arguments of the call cannot be signed.", notSignable);
        }
    }
}
