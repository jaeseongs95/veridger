// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.release;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ChecksumVerifierTest {

    @Test
    @DisplayName("Parses valid SHA256SUMS manifests, skips comments and blank lines, and rejects malformed lines")
    void parsesValidAndRejectsMalformedManifests() {
        ChecksumVerifier verifier = new ChecksumVerifier();
        String emptyDigest = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";
        String sampleDigest = "a".repeat(64);
        String manifest = "# veridger-release v4.3.1\n\n   \n"
                + emptyDigest.toUpperCase(Locale.ROOT) + " *empty.jar\n"
                + sampleDigest + "  ledger-cli.jar\n";

        Map<String, String> parsed = verifier.parseManifest(manifest);
        assertThat(parsed)
                .containsEntry("empty.jar", emptyDigest)
                .containsEntry("ledger-cli.jar", sampleDigest);

        for (String bad : List.of(
                "not-a-valid-sha256-line",
                "a".repeat(63) + "  short.jar",
                "a".repeat(64) + "  ../escape.jar")) {
            assertThatThrownBy(() -> verifier.parseManifest(bad))
                    .as(bad)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("malformed line");
        }
    }

    @Test
    @DisplayName("Reads the required schema version from the second line and rejects any other form")
    void readsRequiredSchemaLine() throws IOException {
        ChecksumVerifier verifier = new ChecksumVerifier();

        assertThat(verifier.requiredSchema("# veridger-release v4.4.0\n# veridger-required-schema V58\n")).isEqualTo(58);
        assertThat(verifier.requiredSchema("# veridger-release v4.4.0\r\n# veridger-required-schema V999999999\r\n"))
                .isEqualTo(999_999_999);

        for (String manifest : List.of(
                "# veridger-release v4.4.0\n",
                "# veridger-release v4.4.0",
                "# veridger-release v4.4.0\n# veridger-required-schema 58\n",
                "# veridger-release v4.4.0\n# veridger-required-schema V0\n",
                "# veridger-release v4.4.0\n# veridger-required-schema V058\n",
                "# veridger-release v4.4.0\n# veridger-required-schema V1234567890\n",
                "# veridger-release v4.4.0\n# veridger-required-schema V58 \n",
                "# veridger-release v4.4.0\n#veridger-required-schema V58\n")) {
            assertThatThrownBy(() -> verifier.requiredSchema(manifest))
                    .as(manifest)
                    .isInstanceOf(IOException.class)
                    .hasMessageContaining("schema version");
        }
    }

    @Test
    @DisplayName("Computes SHA-256 and distinguishes mismatch from malformed digest or missing file")
    void verifiesFileDigests(@TempDir Path dir) throws IOException {
        ChecksumVerifier verifier = new ChecksumVerifier();

        Path emptyFile = dir.resolve("empty.jar");
        Files.write(emptyFile, new byte[0]);
        assertThat(verifier.sha256(emptyFile))
                .isEqualTo("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855");

        Path dataFile = dir.resolve("sample.jar");
        Files.writeString(dataFile, "veridger-artifact", StandardCharsets.UTF_8);
        String expected = verifier.sha256(dataFile);
        assertThat(verifier.verify(dataFile, expected.toUpperCase(Locale.ROOT))).isEqualTo(expected);

        assertThatThrownBy(() -> verifier.verify(dataFile, null))
                .isInstanceOf(IOException.class)
                .isNotInstanceOf(ChecksumMismatchException.class)
                .hasMessageContaining("missing or malformed");
        assertThatThrownBy(() -> verifier.verify(dataFile, "deadbeef"))
                .isInstanceOf(IOException.class)
                .isNotInstanceOf(ChecksumMismatchException.class);
        assertThatThrownBy(() -> verifier.verify(dataFile, "0".repeat(63) + "g"))
                .isInstanceOf(IOException.class)
                .isNotInstanceOf(ChecksumMismatchException.class);
        assertThatThrownBy(() -> verifier.verify(dataFile, "0".repeat(64)))
                .isInstanceOf(ChecksumMismatchException.class)
                .hasMessageContaining("mismatch");
        assertThatThrownBy(() -> verifier.verify(dir.resolve("missing.jar"), expected))
                .isInstanceOf(IOException.class)
                .isNotInstanceOf(ChecksumMismatchException.class);
        assertThatThrownBy(() -> verifier.verifyManifestSignature(new byte[] { 1 }, new byte[0]))
                .isInstanceOf(IOException.class);
    }
}
