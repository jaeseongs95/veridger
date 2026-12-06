// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.attestation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.Provider;
import java.security.Security;
import java.util.Arrays;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * OCV-21: the JWS code on a Java runtime without an Ed25519 provider. The provider is taken out of the provider list of
 * this test JVM for the calls under test only and put back in its place in {@code finally}; the test classes of this
 * module run one after the other in a JVM.
 */
class Ed25519JwsProviderTest {

    private static final byte[] HEADER = "{\"alg\":\"EdDSA\"}".getBytes(StandardCharsets.UTF_8);
    private static final byte[] PAYLOAD = "{}".getBytes(StandardCharsets.UTF_8);

    @FunctionalInterface
    private interface Body {
        void run();
    }

    /** Runs the body with every provider of Ed25519 out of the provider list, then puts them back where they were. */
    private static void withoutEd25519(Body body) {
        Provider[] before = Security.getProviders();
        Provider[] ed25519 = Security.getProviders("Signature.Ed25519");
        assertThat(ed25519).as("this JVM has a provider of Ed25519").isNotEmpty();
        try {
            for (Provider provider : ed25519) {
                Security.removeProvider(provider.getName());
            }
            assertThat(Security.getProviders("KeyPairGenerator.Ed25519")).isNull();
            body.run();
        } finally {
            for (Provider provider : ed25519) {
                Security.insertProviderAt(provider, Arrays.asList(before).indexOf(provider) + 1);
            }
        }
        assertThat(Security.getProviders()).containsExactly(before);
    }

    @Test
    @DisplayName("OCV-21: without an Ed25519 provider, making a key pair, decoding a private key, signing and verifying each fail with IllegalStateException naming what the runtime lacks; with the provider back the same calls work")
    void withoutAProviderEveryOperationSaysWhatIsMissing() {
        KeyPair pair = Ed25519Jws.generateKeyPair();
        String encoded = Ed25519Jws.encodePrivateKey(pair.getPrivate());
        String token = Ed25519Jws.sign(HEADER, PAYLOAD, pair.getPrivate());

        withoutEd25519(() -> {
            assertThatThrownBy(Ed25519Jws::generateKeyPair).isInstanceOf(IllegalStateException.class)
                    .hasMessage("This JDK has no Ed25519 key pair generator");
            assertThatThrownBy(() -> Ed25519Jws.decodePrivateKey(encoded)).isInstanceOf(IllegalStateException.class)
                    .hasMessage("This JDK has no Ed25519 key factory");
            assertThatThrownBy(() -> Ed25519Jws.sign(HEADER, PAYLOAD, pair.getPrivate()))
                    .isInstanceOf(IllegalStateException.class).hasMessage("This JDK has no Ed25519 signature");
            assertThatThrownBy(() -> Ed25519Jws.verify(token, header -> pair.getPublic()))
                    .isInstanceOf(IllegalStateException.class).hasMessage("This JDK has no Ed25519 signature");
        });

        assertThat(Ed25519Jws.decodePrivateKey(encoded)).isEqualTo(pair.getPrivate());
        assertThat(Ed25519Jws.verify(token, header -> pair.getPublic()).payloadBytes()).isEqualTo(PAYLOAD);
        assertThat(Ed25519Jws.generateKeyPair().getPublic().getAlgorithm()).isIn("Ed25519", "EdDSA");
    }
}
