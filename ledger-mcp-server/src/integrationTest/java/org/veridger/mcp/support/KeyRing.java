// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.support;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.veridger.application.admin.HostKeyService;
import org.veridger.attestation.ArgumentsDigest;
import org.veridger.attestation.AttestationClaims;
import org.veridger.attestation.AttestationToken;
import org.veridger.attestation.PublicKeys;
import org.veridger.testing.TestOwners;

/**
 * The host key pair of the test PC of one server and the signing with it: what the client hook of that PC does, and what
 * the owner does when it registers the public key the hook printed. A bean of the test context, so every server under test
 * has its own host. Every author of the tests is a session of this host, as on a real PC.
 */
public final class KeyRing {

    private static final String ATTESTATION = "_hostAttestation";

    private final KeyPair host = newPair();
    private final HostKeyService owner;
    private final Clock clock;
    private volatile boolean enrolled;

    public KeyRing(HostKeyService owner, Clock clock) {
        this.owner = owner;
        this.clock = clock;
    }

    /** A fresh key pair that belongs to nobody. */
    public static KeyPair newPair() {
        try {
            return KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("This JDK has no Ed25519 key pair generator", failure);
        }
    }

    /** The key pair of the test host. */
    public KeyPair host() {
        return host;
    }

    /** The public key of the test host in the form the owner registers. */
    public String publicKey() {
        return PublicKeys.encode(host.getPublic());
    }

    /** The fingerprint of the public key of the test host: the key id of its tokens. */
    public String keyId() {
        return PublicKeys.fingerprint(host.getPublic());
    }

    /** Registers the key of the test host as the owner does (once per server). */
    public void enroll() {
        if (!enrolled) {
            synchronized (this) {
                if (!enrolled) {
                    owner.register(new HostKeyService.RegisterCommand("test-" + keyId().substring(0, 12), publicKey(), null),
                            TestOwners.OWNER);
                    enrolled = true;
                }
            }
        }
    }

    /**
     * The attestation for the call, signed now with the key of the test host, for the digest of the arguments of the call
     * (what the hook signs: {@link ArgumentsDigest#of}, the {@code operationKey} in the arguments as the caller sent it).
     * {@code operationKey} is the key of the claim: the one of the call, or empty for whoami and the attachment tools.
     */
    public String token(String author, String tool, String operationKey, String argumentsDigest) {
        return token(host, keyId(), author, tool, operationKey, argumentsDigest, clock.instant());
    }

    /** The attestation for {@code author} naming {@code keyId}, signed with any key pair at the given time. */
    public static String token(KeyPair signer, String keyId, String author, String tool, String operationKey,
            String argumentsDigest, Instant issuedAt) {
        return AttestationToken.sign(new AttestationClaims(author, tool, operationKey, argumentsDigest,
                issuedAt.getEpochSecond(), keyId), signer.getPrivate()).text();
    }

    public Clock clock() {
        return clock;
    }

    /**
     * The call as a hook of {@code signer} would send it: {@code plain} carries the author as its {@code _hostAttestation},
     * and the token that replaces it is signed for {@code tool}, {@code operationKey} and the digest of the arguments.
     */
    public static Args signed(Args plain, KeyPair signer, String keyId, String tool, String operationKey,
            Instant issuedAt) {
        Map<String, @Nullable Object> call = new LinkedHashMap<>(plain.values());
        String author = Objects.requireNonNull((String) call.get(ATTESTATION));
        call.put(ATTESTATION, token(signer, keyId, author, tool, operationKey, ArgumentsDigest.of(call), issuedAt));
        return new Args(call);
    }
}
