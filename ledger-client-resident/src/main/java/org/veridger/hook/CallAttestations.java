// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import java.time.Clock;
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
 *
 * <p>How old a signature may be is a setting of the server ({@code ledger.attestation.window}), so it is not decided here: the calls
 * that follow are as old as the signature of the hook was when its call came, and the server takes or refuses them for it. The time that
 * the work itself takes, such as the transfer of a large file, does not count.
 */
@Component
@Slf4j
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public final class CallAttestations {

    private static final String RESERVED_KEY = Intake.RESERVED_KEY;

    private final JsonCodec codec;
    private final Clock clock;
    private final HostKeyStore keys;

    /** The session that has made a call, and what signs for it. */
    @RequiredArgsConstructor(access = AccessLevel.PRIVATE)
    public final class Session {

        private final String author;
        private final HostKey key;
        /** How old the signature of the call was when the call came, in seconds. */
        private final long age;

        /** The arguments with the attestation of this session, for a tool whose claim names no operation key. */
        public ObjectNode signed(WriteTool tool, ObjectNode arguments) {
            ObjectNode signed = arguments.deepCopy();
            signed.put(RESERVED_KEY, key.sign(author, tool.canonicalName(), "", digest(arguments),
                    clock.instant().getEpochSecond() - age).text());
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
                    + "client hook of this version for this agent again (install-hook) and start a new session.", null);
        }
        AttestationToken token = parsed(sent.path(RESERVED_KEY).asString());
        AttestationClaims claims = token.claims();
        HostKey key = signer(token);
        requireThisCall(claims, tool, sent);
        return new Session(claims.author(), key, clock.instant().getEpochSecond() - claims.issuedAt());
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
        return new CallRefusedException("ATTESTATION_SIGNATURE_INVALID", "The host attestation is not signed with a key of this PC.", null);
    }

    private void requireThisCall(AttestationClaims claims, WriteTool tool, ObjectNode sent) {
        ObjectNode arguments = sent.deepCopy();
        arguments.remove(RESERVED_KEY);
        claims.firstMismatch(tool.canonicalName(), null, digest(arguments)).ifPresent(field -> {
            throw new CallRefusedException("ATTESTATION_BINDING_MISMATCH",
                    "The host attestation was signed for another " + field.token() + " than the one of this call.", null);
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
