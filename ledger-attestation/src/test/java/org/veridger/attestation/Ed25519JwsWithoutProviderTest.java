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
import org.junit.jupiter.api.parallel.Isolated;
import org.veridger.adapter.junit5.VeridgerCase;

/**
 * OCV-21: the JWS code on a Java runtime without an Ed25519 provider. The providers are taken out of the provider list of the test JVM
 * and put back in their places, so no other test of the JVM runs meanwhile (@Isolated).
 */
@Isolated("takes the Ed25519 providers out of the security provider list of the JVM")
class Ed25519JwsWithoutProviderTest {

    private static final byte[] HEADER = "{\"alg\":\"EdDSA\"}".getBytes(StandardCharsets.UTF_8);
    private static final byte[] PAYLOAD = "{}".getBytes(StandardCharsets.UTF_8);

    @Test
    @VeridgerCase(testRef = "org.veridger.attestation.Ed25519JwsProviderTest.withoutAProviderEveryOperationSaysWhatIsMissing()")
    @DisplayName("OCV-21 without an Ed25519 provider, making a key pair, decoding a private key, signing and verifying each fail with "
            + "IllegalStateException naming what the runtime lacks; with the provider back the same calls work")
    void withoutAProviderEveryOperationSaysWhatIsMissing() {
        KeyPair pair = Ed25519Jws.generateKeyPair();
        String encoded = Ed25519Jws.encodePrivateKey(pair.getPrivate());
        String token = Ed25519Jws.sign(HEADER, PAYLOAD, pair.getPrivate());
        Provider[] before = Security.getProviders();
        Provider[] ed25519 = Security.getProviders("Signature.Ed25519");
        assertThat(ed25519).as("this JVM has a provider of Ed25519").isNotEmpty();
        try {
            Arrays.stream(ed25519).forEach(provider -> Security.removeProvider(provider.getName()));
            assertThat(Security.getProviders("KeyPairGenerator.Ed25519")).isNull();

            assertThatThrownBy(Ed25519Jws::generateKeyPair).isInstanceOf(IllegalStateException.class)
                    .hasMessage("This JDK has no Ed25519 key pair generator");
            assertThatThrownBy(() -> Ed25519Jws.decodePrivateKey(encoded)).isInstanceOf(IllegalStateException.class)
                    .hasMessage("This JDK has no Ed25519 key factory");
            assertThatThrownBy(() -> Ed25519Jws.sign(HEADER, PAYLOAD, pair.getPrivate())).isInstanceOf(IllegalStateException.class)
                    .hasMessage("This JDK has no Ed25519 signature");
            assertThatThrownBy(() -> Ed25519Jws.verify(token, header -> pair.getPublic())).isInstanceOf(IllegalStateException.class)
                    .hasMessage("This JDK has no Ed25519 signature");
        } finally {
            for (Provider provider : ed25519) {
                Security.insertProviderAt(provider, Arrays.asList(before).indexOf(provider) + 1);
            }
        }

        assertThat(Security.getProviders()).containsExactly(before);
        assertThat(Ed25519Jws.decodePrivateKey(encoded)).isEqualTo(pair.getPrivate());
        assertThat(Ed25519Jws.verify(token, header -> pair.getPublic()).payloadBytes()).isEqualTo(PAYLOAD);
    }
}
