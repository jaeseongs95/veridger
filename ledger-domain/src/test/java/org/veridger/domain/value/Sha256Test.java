// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** HLP-001: the SHA-256 digest value. */
@VeridgerKind("UNIT")
class Sha256Test {

    @DisplayName("HLP-001: sha256 has fixed vectors and is the attestation helper")
    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2227")
    void hlp001_sha256HasFixedVectorsAndIsTheAttestationHelper() {
        assertThat(Sha256.ofText("abc").hex()).isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
        assertThat(Sha256.ofBytes(new byte[0]).hex())
                .isEqualTo("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855");
        byte[] bytes = {0, 1, 2, (byte) 0xff};
        assertThat(Sha256.ofBytes(bytes).hex()).isEqualTo(org.veridger.attestation.Sha256Hex.of(bytes));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8072")
    @Test
    @DisplayName("the digest of a stream is that of all its bytes, whatever its length")
    void aStreamHasTheDigestOfItsBytes() throws IOException {
        for (int length : new int[] {0, 1, 8192, 20_000}) {
            byte[] bytes = "0123456789".repeat(length / 10 + 1).substring(0, length).getBytes(StandardCharsets.UTF_8);
            assertThat(Sha256.ofStream(new ByteArrayInputStream(bytes))).as("%d bytes", length).isEqualTo(Sha256.ofBytes(bytes));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7821")
    @Test
    @DisplayName("half of a surrogate pair that stands alone has a digest of its own: it is neither the other halves nor the characters that replace it")
    void loneSurrogatesHaveTheirOwnDigests() {
        List<String> texts = List.of("a\uD800", "a\uD801", "a\uDC00", "a?", "a\uFFFD", "a\uD800\uDC00", "a\uDC00\uD800");
        assertThat(texts.stream().map(Sha256::ofText).distinct()).hasSameSizeAs(texts);
        assertThat(Sha256.ofText("가\uD83D\uDE00")).as("a text with a form in UTF-8 keeps the digest of that form")
                .isEqualTo(Sha256.ofBytes("가\uD83D\uDE00".getBytes(StandardCharsets.UTF_8)));
    }
}
