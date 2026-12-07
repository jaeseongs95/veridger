// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.apptest;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Map;
import org.veridger.attestation.ArgumentsDigest;
import org.veridger.attestation.AttestationClaims;
import org.veridger.attestation.AttestationToken;
import org.veridger.attestation.PublicKeys;

/**
 * The Ed25519 host key pair of the test PC of one Spring context, made when the context is made, and the signing of
 * attestations with it. It plays the hook of that PC: the one place of the service tests where a signature is made.
 * Every session of the service tests is "a session of this host", as on a real PC: the same key signs for every author.
 *
 * <p>The service tests call the services directly, without the tool binding that computes the digest of the raw
 * arguments of a call, so a call of a service test carries {@link #DIRECT_DIGEST} (the digest of an empty arguments
 * object) unless a test binds another one: the tests of the arguments binding sign and bind digests of their own.
 */
public final class TestKeyRing {

    /** The arguments digest of a service test that does not care about it: the digest of {@code {}}. */
    public static final String DIRECT_DIGEST = ArgumentsDigest.of(Map.of());

    private final KeyPair host = newPair();

    /** A fresh key pair that belongs to nobody (for a signature that the server must refuse). */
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

    /** The text of an attestation signed with the key of the test host, for {@link #DIRECT_DIGEST}. */
    public String token(String author, String tool, String operationKey, Instant issuedAt) {
        return token(author, tool, operationKey, DIRECT_DIGEST, issuedAt);
    }

    /** The text of an attestation signed with the key of the test host for these arguments. */
    public String token(String author, String tool, String operationKey, String argumentsDigest, Instant issuedAt) {
        return token(host, keyId(), author, tool, operationKey, argumentsDigest, issuedAt);
    }

    /** The text of an attestation signed with the key of the test host by a hook of {@code clientVersion}. */
    public String tokenOfVersion(String clientVersion, String author, String tool, String operationKey, Instant issuedAt) {
        return AttestationToken.sign(new AttestationClaims(author, tool, operationKey, DIRECT_DIGEST, issuedAt.getEpochSecond(),
                keyId(), clientVersion), host.getPrivate()).text();
    }

    /** The text of an attestation naming {@code keyId}, signed with any key pair, for {@link #DIRECT_DIGEST}. */
    public static String token(KeyPair signer, String keyId, String author, String tool, String operationKey,
            Instant issuedAt) {
        return token(signer, keyId, author, tool, operationKey, DIRECT_DIGEST, issuedAt);
    }

    /** The text of an attestation naming {@code keyId}, signed with any key pair, for these arguments. */
    public static String token(KeyPair signer, String keyId, String author, String tool, String operationKey,
            String argumentsDigest, Instant issuedAt) {
        return AttestationToken.sign(new AttestationClaims(author, tool, operationKey, argumentsDigest,
                issuedAt.getEpochSecond(), keyId), signer.getPrivate()).text();
    }
}
