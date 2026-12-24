// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.attestation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** CMP-03: the release version of the product, the client version of the host attestation. */
@VeridgerKind("UNIT")
class ProductVersionTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1735")
    @Test
    @DisplayName("CMP-03 the version of the build is read once from the resource the build writes, and it is the version of the project")
    void currentIsTheBuildVersion() {
        String built = System.getProperty("ledger.test.project-version");

        assertThat(built).as("the build passes its version to the test").isNotBlank();
        assertThat(ProductVersion.current().text()).isEqualTo(built);
        ProductVersion first = ProductVersion.current();
        assertThat(ProductVersion.current()).as("read once and kept").isSameAs(first);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1731")
    @ParameterizedTest
    @ValueSource(strings = {"0.0.0", "15.0.0", "15.2.13", "999999999.999999999.999999999"})
    @DisplayName("CMP-03 a canonical MAJOR.MINOR.PATCH is read and written back unchanged")
    void canonicalVersionsRoundTrip(String text) {
        ProductVersion version = ProductVersion.parse(text).orElseThrow();

        assertThat(version.text()).isEqualTo(text);
        assertThat(version).hasToString(text);
        assertThat(ProductVersion.isVersion(text)).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1734")
    @ParameterizedTest
    @ValueSource(strings = {"", "15", "15.0", "15.0.0.0", "v15.0.0", "15.0.0-rc.1", "15.0.0+build", "015.0.0", "15.00.0", "15.0.00",
            " 15.0.0", "15.0.0 ", "-1.0.0", "1a.0.0", "1000000000.0.0", "15.0.0\n", "１５.0.0", "15..0"})
    @DisplayName("CMP-03 any other text is no version: a missing or extra part, a prefix or suffix, a leading zero, white space, a "
            + "sign, a letter, a part of ten digits, a digit that is not ASCII")
    void otherTextsAreNoVersion(String text) {
        assertThat(ProductVersion.parse(text)).isEmpty();
        assertThat(ProductVersion.isVersion(text)).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1730")
    @Test
    @DisplayName("CMP-03 null and a text longer than any version are no version; a negative part cannot be made")
    void nullLongAndNegative() {
        assertThat(ProductVersion.parse(null)).isEmpty();
        assertThat(ProductVersion.isVersion(null)).isFalse();
        assertThat(ProductVersion.parse("1.1." + "1".repeat(40))).isEmpty();
        assertThatThrownBy(() -> new ProductVersion(-1, 0, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ProductVersion(0, -1, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ProductVersion(0, 0, -1)).isInstanceOf(IllegalArgumentException.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1736")
    @Test
    @DisplayName("CMP-03 two versions work together exactly when their major versions are equal, whatever the minor and patch")
    void compatibilityIsTheMajorVersion() {
        ProductVersion server = new ProductVersion(15, 2, 3);

        assertThat(server.compatibleWith(new ProductVersion(15, 0, 0))).isTrue();
        assertThat(server.compatibleWith(new ProductVersion(15, 9, 17))).isTrue();
        assertThat(server.compatibleWith(server)).isTrue();
        assertThat(server.compatibleWith(new ProductVersion(14, 2, 3))).isFalse();
        assertThat(server.compatibleWith(new ProductVersion(16, 2, 3))).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1737")
    @Test
    @DisplayName("CMP-03 a build that wrote no version resource, no version or another text stops at once; an unreadable resource is "
            + "an I/O failure")
    void brokenResourceStops() throws IOException {
        assertThat(ProductVersion.read(resource("version=16.1.2\n"))).isEqualTo(new ProductVersion(16, 1, 2));
        assertThatThrownBy(() -> ProductVersion.read(resource("other=1\n"))).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> ProductVersion.read(resource("version=15.0\n"))).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("15.0");
        try (InputStream unreadable = new InputStream() {
            @Override
            public int read() throws IOException {
                throw new IOException("unreadable");
            }
        }) {
            assertThatThrownBy(() -> ProductVersion.read(unreadable)).isInstanceOf(UncheckedIOException.class);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6795")
    @ParameterizedTest
    @NullSource
    @DisplayName("CMP-03 a build that wrote no version resource at all (null) stops at once")
    void missingResourceStops(InputStream none) {
        assertThatThrownBy(() -> ProductVersion.read(none)).isInstanceOf(IllegalStateException.class);
    }

    private static InputStream resource(String text) {
        return new ByteArrayInputStream(text.getBytes(StandardCharsets.ISO_8859_1));
    }
}
