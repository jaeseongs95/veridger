// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.attestation;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;

/**
 * What the tests of this module share. The key pairs are made once per test JVM: a key pair never changes, so the test classes that
 * run at the same time may all use them.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class AttestationFixtures {

    /** The digest of the arguments object {@code {}}: the SHA-256 of its two characters. */
    static final String EMPTY_ARGUMENTS = "44136fa355b3678a1146ad16f7e8649e94fb4fc21fe77e8310c060f61caaff8a";
    /** A key id: any 64 lower-case hex characters are the fingerprint of some host key. */
    static final String KEY_ID = "0123456789abcdef".repeat(4);
    static final String OTHER_KEY_ID = "fedcba9876543210".repeat(4);

    static final KeyPair SIGNER = pair("Ed25519");
    static final KeyPair OTHER_SIGNER = pair("Ed25519");
    /** A key of another algorithm (an EC pair takes milliseconds to make, an RSA pair a good part of a second). */
    static final KeyPair FOREIGN = pair("EC");
    static final KeyPair X25519 = pair("X25519");
    static final KeyPair ED448 = pair("Ed448");

    static KeyPair pair(String algorithm) {
        try {
            return KeyPairGenerator.getInstance(algorithm).generateKeyPair();
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("this JDK cannot make a " + algorithm + " key pair", failure);
        }
    }

    /** Fails unless {@code action} throws an {@link AttestationException} with {@code reason}. */
    static void assertRefused(ThrowingCallable action, AttestationException.Reason reason) {
        assertThatThrownBy(action).isInstanceOfSatisfying(AttestationException.class,
                failure -> org.assertj.core.api.Assertions.assertThat(failure.reason()).isEqualTo(reason));
    }

    /** Unpadded base64url of the UTF-8 bytes, as a token part. */
    static String part(String value) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    /** The text of a token part. */
    static String text(String part) {
        return utf8(Base64.getUrlDecoder().decode(part));
    }

    static String utf8(byte[] bytes) {
        return StandardCharsets.UTF_8.decode(ByteBuffer.wrap(bytes)).toString();
    }
}
