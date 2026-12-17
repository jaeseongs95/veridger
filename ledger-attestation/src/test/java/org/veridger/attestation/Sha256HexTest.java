// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.attestation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;

/** ATT-052, ATT-053: the one SHA-256 hex helper of the product, and that the digest and the fingerprint use it. */
class Sha256HexTest {

    @Test
    @VeridgerCase(testRef = "org.veridger.attestation.ClaimsAndDigestTest.sha256Hex()")
    @DisplayName("ATT-052 the one SHA-256 hex: known vectors in 64 lower-case characters, and the arguments digest and the key "
            + "fingerprint are it")
    void knownVectorsAndItsUsers() {
        // FIPS 180-4 example: SHA-256("abc"), and the SHA-256 of nothing
        assertThat(Sha256Hex.of("abc".getBytes(StandardCharsets.US_ASCII)))
                .isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
        assertThat(Sha256Hex.of(new byte[0])).isEqualTo("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855");
        assertThat(ArgumentsDigest.of(Map.of())).isEqualTo(Sha256Hex.of("{}".getBytes(StandardCharsets.UTF_8)));
        assertThat(PublicKeys.fingerprint(AttestationFixtures.SIGNER.getPublic()))
                .isEqualTo(Sha256Hex.of(AttestationFixtures.SIGNER.getPublic().getEncoded()));
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.attestation.ClaimsAndDigestTest.sha256Stream()")
    @DisplayName("ATT-053 the streamed SHA-256 takes slices and nothing, matches the digest of the whole bytes, and a failure of the "
            + "writer reaches the caller unchanged")
    void theStreamedDigest() {
        byte[] full = "veridger-streaming-digest-check".getBytes(StandardCharsets.UTF_8);
        IllegalStateException failure = new IllegalStateException("boom");

        assertThat(Sha256Hex.stream(sink -> {
            sink.update(full, 0, 8);
            sink.update(full, 8, full.length - 8);
        })).isEqualTo(Sha256Hex.of(full));
        assertThat(Sha256Hex.stream(sink -> {
        })).isEqualTo(Sha256Hex.of(new byte[0]));
        assertThatThrownBy(() -> Sha256Hex.stream(sink -> {
            throw failure;
        })).isSameAs(failure);
    }
}
