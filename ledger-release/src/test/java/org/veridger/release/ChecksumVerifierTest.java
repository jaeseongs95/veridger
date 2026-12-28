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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.FieldSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.testing.DirectoryLinks;

@VeridgerKind("UNIT")
class ChecksumVerifierTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6920")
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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6921")
    @ParameterizedTest
    @ValueSource(strings = { "\n", "\r\n" })
    @DisplayName("Reads every line of the shared list that the installers read too, with both line ends")
    void acceptsTheSharedLines(String lineEnd) {
        String entry = "a".repeat(64) + "  ledger-cli.jar" + lineEnd;
        assertThat(new ChecksumVerifier().parseManifest(entry + String.join(lineEnd, ReleaseOptionVectors.VALID_SUMS_LINES)))
                .containsOnlyKeys("ledger-cli.jar", "other.jar", "starred.jar", "tabs.jar", ".con", "a..b", "console.jar",
                        "com10.jar");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6922")
    @ParameterizedTest
    @FieldSource("org.veridger.release.ReleaseOptionVectors#INVALID_SUMS_LINES")
    @DisplayName("Refuses every line of the shared list that the installers refuse too")
    void refusesTheSharedLines(String line) {
        String manifest = "a".repeat(64) + "  ledger-cli.jar\n" + line + "\n";
        assertThatThrownBy(() -> new ChecksumVerifier().parseManifest(manifest)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("in SHA256SUMS manifest");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7100")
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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8090")
    @ParameterizedTest
    @ValueSource(strings = { "\r", "\u000B", "\f", "\u0085", "\u2028", "\u2029" })
    @DisplayName("A character that only some readers take for the end of a line ends none for any reader of the manifest: a comment that "
            + "holds one is refused, so no entry hides in it, and the first two lines are not ended by one")
    void anotherEndOfLineIsNone(String notALineEnd) {
        ChecksumVerifier verifier = new ChecksumVerifier();
        String entry = "a".repeat(64) + "  ledger-cli.jar";

        assertThatThrownBy(() -> verifier.parseManifest("# comment" + notALineEnd + entry + "\n"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("malformed line");
        assertThatThrownBy(() -> verifier.verifyManifestRelease("# veridger-release v4.4.0" + notALineEnd + entry + "\n", "v4.4.0"))
                .isInstanceOf(IOException.class).hasMessageContaining("does not name release");
        assertThatThrownBy(() -> verifier.requiredSchema("# veridger-release v4.4.0" + notALineEnd
                + "# veridger-required-schema V58\n" + entry + "\n"))
                .isInstanceOf(IOException.class).hasMessageContaining("schema version");
        assertThatThrownBy(() -> verifier.requiredSchema("# veridger-release v4.4.0\n# veridger-required-schema V58" + notALineEnd
                + entry + "\n"))
                .isInstanceOf(IOException.class).hasMessageContaining("schema version");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7101")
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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7103")
    @ParameterizedTest
    @ValueSource(strings = { "ledger-cli.jar", "*ledger-cli.jar", "Ledger-CLI.jar" })
    @DisplayName("Refuses a manifest that names one file twice, with the same digest or with another one")
    void refusesDuplicateEntries(String again) {
        for (String digest : List.of("a".repeat(64), "b".repeat(64))) {
            String manifest = "a".repeat(64) + "  ledger-cli.jar\n" + digest + "  " + again + "\n";
            assertThatThrownBy(() -> new ChecksumVerifier().parseManifest(manifest))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageStartingWith("duplicate entry in SHA256SUMS manifest: ");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7104")
    @Test
    @DisplayName("Does not compute a digest of a link or of a file that is reached through one")
    void refusesLinks(@TempDir Path dir) throws IOException {
        Path folder = Files.createDirectory(dir.resolve("folder"));
        Path link = dir.resolve("artifact.jar");
        DirectoryLinks.createDirectoryLink(link, folder);
        assertThatThrownBy(() -> new ChecksumVerifier().sha256(link)).isInstanceOf(IOException.class)
                .hasMessageContaining("symbolic link or reparse point");
        Files.writeString(folder.resolve("inner.jar"), "content");
        assertThatThrownBy(() -> new ChecksumVerifier().sha256(link.resolve("inner.jar"))).isInstanceOf(IOException.class)
                .hasMessageContaining("symbolic link or reparse point");
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8407")
    @DisplayName("the root of a file system is no file to check: its digest is refused as a file that cannot be read")
    void theRootIsNoFile(@TempDir Path dir) {
        Path root = dir.toAbsolutePath().getRoot();

        assertThatThrownBy(() -> new ChecksumVerifier().sha256(root)).isInstanceOf(IOException.class).hasMessageContaining("not a regular file");
        assertThatThrownBy(() -> new ChecksumVerifier().verify(root, "0".repeat(64))).isInstanceOf(IOException.class);
    }
}
