// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.attestation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The release version of the product and the client version of the host attestation (CMP-01..CMP-03). */
class ProductVersionTest {

    private static final String DIGEST = "44136fa355b3678a1146ad16f7e8649e94fb4fc21fe77e8310c060f61caaff8a";
    private static final String KEY_ID = "0123456789abcdef".repeat(4);

    @Test
    @DisplayName("CMP-03 the version of the build is read from the resource the build writes, and it is the version of the project")
    void currentIsTheBuildVersion() {
        String built = System.getProperty("ledger.test.project-version");
        assertThat(built).as("the build passes its version to the test").isNotBlank();
        assertThat(ProductVersion.current().text()).isEqualTo(built);
        assertThat(ProductVersion.current()).isSameAs(ProductVersion.current());
    }

    @ParameterizedTest
    @ValueSource(strings = {"0.0.0", "15.0.0", "15.2.13", "999999999.999999999.999999999"})
    @DisplayName("CMP-03 a canonical MAJOR.MINOR.PATCH is read and written back unchanged")
    void canonicalVersionsRoundTrip(String text) {
        ProductVersion version = ProductVersion.parse(text).orElseThrow();
        assertThat(version.text()).isEqualTo(text);
        assertThat(version).hasToString(text);
        assertThat(ProductVersion.isVersion(text)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "15", "15.0", "15.0.0.0", "v15.0.0", "15.0.0-rc.1", "15.0.0+build", "015.0.0", "15.00.0",
            " 15.0.0", "15.0.0 ", "-1.0.0", "1a.0.0", "1000000000.0.0", "15.0.0\n", "１５.0.0"})
    @DisplayName("CMP-03 any other text is no version")
    void otherTextsAreNoVersion(String text) {
        assertThat(ProductVersion.parse(text)).isEmpty();
        assertThat(ProductVersion.isVersion(text)).isFalse();
    }

    @Test
    @DisplayName("CMP-03 null and a text longer than any version are no version; a negative part cannot be made")
    void nullLongAndNegative() {
        assertThat(ProductVersion.parse(null)).isEmpty();
        assertThat(ProductVersion.parse("1.1." + "1".repeat(40))).isEmpty();
        assertThatThrownBy(() -> new ProductVersion(-1, 0, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ProductVersion(0, -1, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ProductVersion(0, 0, -1)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("CMP-03 two versions work together exactly when their major versions are equal, whatever the minor and patch")
    void compatibilityIsTheMajorVersion() {
        ProductVersion server = new ProductVersion(15, 2, 3);
        assertThat(server.compatibleWith(new ProductVersion(15, 0, 0))).isTrue();
        assertThat(server.compatibleWith(new ProductVersion(15, 9, 17))).isTrue();
        assertThat(server.compatibleWith(server)).isTrue();
        assertThat(server.compatibleWith(new ProductVersion(14, 2, 2))).isFalse();
        assertThat(server.compatibleWith(new ProductVersion(16, 0, 0))).isFalse();
    }

    @Test
    @DisplayName("CMP-03 a build that wrote no version resource, no version or another text stops at once")
    void brokenResourceStops() {
        assertThatThrownBy(() -> ProductVersion.read(null)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> ProductVersion.read(resource("other=1\n"))).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> ProductVersion.read(resource("version=15.0\n"))).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("15.0");
        assertThat(ProductVersion.read(resource("version=16.1.2\n"))).isEqualTo(new ProductVersion(16, 1, 2));
        InputStream unreadable = new InputStream() {
            @Override
            public int read() throws IOException {
                throw new IOException("unreadable");
            }
        };
        assertThatThrownBy(() -> ProductVersion.read(unreadable)).isInstanceOf(UncheckedIOException.class);
    }

    @Test
    @DisplayName("CMP-01 claims whose client version is no MAJOR.MINOR.PATCH cannot be made; the short form takes the version of the build")
    void claimsCarryAVersion() {
        for (String bad : List.of("", "15.0", "v15.0.0", "15.0.0-rc.1")) {
            assertThatThrownBy(() -> new AttestationClaims("a", "b", "c", DIGEST, 1, KEY_ID, bad))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> new AttestationClaims("a", "b", "c", DIGEST, 1, KEY_ID, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(new AttestationClaims("a", "b", "c", DIGEST, 1, KEY_ID).clientVersion())
                .isEqualTo(ProductVersion.current().text());
    }

    @Test
    @DisplayName("CMP-02 a token of a format before this one names a client older than 15.0.0, a later format the version in its second part; this format, other texts and a later format without a version name none")
    void otherGenerationClient() throws NoSuchAlgorithmException {
        String current = AttestationToken.sign(new AttestationClaims("claude:s1", "ledger_save", "r1", DIGEST, 1, KEY_ID),
                KeyPairGenerator.getInstance("Ed25519").generateKeyPair().getPrivate()).text();
        String rest = current.substring(current.indexOf('.', "ala5.".length()) + 1);
        assertThat(AttestationToken.BEFORE_VERSIONED).isEqualTo("<15.0.0");
        assertThat(AttestationToken.otherGenerationClient("ala4." + rest)).contains("<15.0.0");
        assertThat(AttestationToken.otherGenerationClient("ala3.a.b.c")).contains("<15.0.0");
        assertThat(AttestationToken.otherGenerationClient("ala0")).contains("<15.0.0");
        assertThat(AttestationToken.otherGenerationClient(current)).isEmpty();
        assertThat(AttestationToken.otherGenerationClient("ala6." + encode("16.0.0") + "." + rest)).contains("16.0.0");
        assertThat(AttestationToken.otherGenerationClient("ala17." + encode("19.4.1"))).contains("19.4.1");
        assertThat(AttestationToken.otherGenerationClient("ala6." + encode("sixteen") + "." + rest)).isEmpty();
        assertThat(AttestationToken.otherGenerationClient("ala6.%%." + rest)).isEmpty();
        assertThat(AttestationToken.otherGenerationClient("ala6.wyg." + rest)).as("not UTF-8").isEmpty();
        assertThat(AttestationToken.otherGenerationClient("ala6")).isEmpty();
        for (String other : List.of("pgla1.x.y", "ALA4.x", "ala04.x", "ala-1.x", "alax.y", "claude:s.1", "", "ala" + "9".repeat(10))) {
            assertThat(AttestationToken.otherGenerationClient(other)).as(other).isEmpty();
        }
        assertThat(AttestationToken.otherGenerationClient(null)).isEmpty();
        assertThat(AttestationToken.otherGenerationClient("ala4." + "x".repeat(AttestationToken.MAX_LENGTH))).isEmpty();
    }

    private static String encode(String value) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    private static InputStream resource(String text) {
        return new ByteArrayInputStream(text.getBytes(StandardCharsets.ISO_8859_1));
    }
}
