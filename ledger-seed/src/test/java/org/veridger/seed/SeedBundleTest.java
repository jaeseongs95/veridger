// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.seed;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.CodeState;

/**
 * SET-005, SET-101 and SET-102: the seed that {@link SeedBundle} reads from its two text files, from a folder and from the class
 * path, checked by {@link SeedSources}. The class path of a read is a class loader of the test over a temporary folder, with no
 * parent, so it holds the two files and nothing else.
 */
@VeridgerKind("UNIT")
class SeedBundleTest {

    private static final String CATEGORIES = """
            code\tname_ko\tname_en\tdescription_ko\tdescription_en
            ARC\t아키텍처\tArchitecture\t구조 결함\tStructural defect
            SEC\t보안\tSecurity\t보안 결함\tSecurity defect
            """;
    private static final String DEFAULTS = """
            # the defaults of a new installation
            instance-name=veridger
            mcp-port=8765
            admin-port=8865
            """;
    private static final SeedCode ARC = new SeedCode(CodeGroup.ISSUE_CATEGORY, "ARC", "아키텍처", "Architecture", "구조 결함",
            "Structural defect", 10, CodeState.ACTIVE);
    private static final SeedCode SEC = new SeedCode(CodeGroup.ISSUE_CATEGORY, "SEC", "보안", "Security", "보안 결함",
            "Security defect", 20, CodeState.ACTIVE);

    @TempDir
    Path directory;

    private Path sources(String defaults) throws IOException {
        return sources(directory.resolve("sources"), defaults);
    }

    private static Path sources(Path folder, String defaults) throws IOException {
        Files.createDirectories(folder);
        Files.writeString(folder.resolve(SeedSources.CATEGORIES), CATEGORIES, StandardCharsets.UTF_8);
        Files.writeString(folder.resolve(SeedSources.DEFAULTS_FILE), defaults, StandardCharsets.UTF_8);
        return folder;
    }

    /** A class path root that holds the two files below {@link SeedBundle#RESOURCE_DIRECTORY}. */
    private Path classPathRoot() throws IOException {
        Path root = directory.resolve("classes");
        sources(root.resolve(SeedBundle.RESOURCE_DIRECTORY), DEFAULTS);
        return root;
    }

    private static URLClassLoader isolated(Path root) throws IOException {
        return new URLClassLoader(new URL[] {root.toUri().toURL()}, null);
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2658")
    @DisplayName("SET-005 the seed reads as its files say: the codes in their sort order, the defaults, the digest of the codes; a "
            + "default that is not there is refused by name")
    void theSeedReadsAsItsFilesSay() throws IOException {
        SeedBundle bundle = SeedBundle.ofDirectory(sources(DEFAULTS));

        assertThat(bundle.codes()).containsExactly(ARC, SEC);
        assertThat(bundle.installDefaults()).isEqualTo(Map.of("instance-name", "veridger", "mcp-port", "8765", "admin-port", "8865"));
        assertThat(bundle.installDefault("mcp-port")).isEqualTo("8765");
        assertThat(bundle.digest()).isEqualTo(SeedDigest.of(bundle.codes()));
        assertThatThrownBy(() -> bundle.installDefault("no-such-default")).isInstanceOf(SeedUnavailableException.class)
                .hasMessageContaining("no-such-default");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7136")
    @Test
    @DisplayName("SET-005 the defaults are given in the order of their names, as the H2 file gave them, and cannot be changed")
    void theDefaultsAreInTheOrderOfTheirNames() throws IOException {
        Map<String, String> defaults = SeedBundle.ofDirectory(sources(DEFAULTS)).installDefaults();

        assertThat(defaults).containsExactly(Map.entry("admin-port", "8865"), Map.entry("instance-name", "veridger"),
                Map.entry("mcp-port", "8765"));
        assertThatThrownBy(() -> defaults.put("other", "1")).isInstanceOf(UnsupportedOperationException.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7137")
    @Test
    @DisplayName("SET-005 the seed is read once, on the first question, and then answers from memory")
    void theSeedIsReadOnce() throws IOException {
        Path sources = sources(DEFAULTS);
        SeedBundle bundle = SeedBundle.ofDirectory(sources);
        assertThat(bundle.codes()).hasSize(2);

        Files.delete(sources.resolve(SeedSources.CATEGORIES));
        Files.delete(sources.resolve(SeedSources.DEFAULTS_FILE));

        assertThat(bundle.codes()).containsExactly(ARC, SEC);
        assertThat(bundle.installDefault("instance-name")).isEqualTo("veridger");
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2659")
    @DisplayName("SET-005 a bad category file is refused with the file and the line, on the first question")
    void aBadCategoryFileIsRefused() throws IOException {
        Path sources = sources(DEFAULTS);
        Files.writeString(sources.resolve(SeedSources.CATEGORIES), CATEGORIES + "ARC\t다시\tAgain\t둘째\tSecond\n", StandardCharsets.UTF_8);
        SeedBundle bundle = SeedBundle.ofDirectory(sources);

        assertThatThrownBy(bundle::codes).isInstanceOf(SeedUnavailableException.class)
                .hasMessageStartingWith(SeedSources.CATEGORIES + ":4: ").hasMessageContaining("twice");
        assertThatThrownBy(bundle::installDefaults).isInstanceOf(SeedUnavailableException.class)
                .hasMessageStartingWith(SeedSources.CATEGORIES + ":4: ").hasMessageContaining("twice");
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2657")
    @DisplayName("SET-005 a bad defaults file is refused with the file and the line, and no code is given either")
    void aBadDefaultsFileIsRefused() throws IOException {
        SeedBundle bundle = SeedBundle.ofDirectory(sources("instance-name=demo\ninstance name=other\n"));

        assertThatThrownBy(bundle::installDefaults).isInstanceOf(SeedUnavailableException.class)
                .hasMessageStartingWith(SeedSources.DEFAULTS_FILE + ":2: ").hasMessageContaining("name must be");
        assertThatThrownBy(bundle::codes).isInstanceOf(SeedUnavailableException.class)
                .hasMessageStartingWith(SeedSources.DEFAULTS_FILE + ":2: ").hasMessageContaining("name must be");
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2654")
    @DisplayName("SET-005 a missing file and a missing folder stop with a message that names the file")
    void missingFilesAreNamed() throws IOException {
        Path sources = sources(DEFAULTS);
        Files.delete(sources.resolve(SeedSources.DEFAULTS_FILE));
        Path absent = directory.resolve("no-sources");

        assertThatThrownBy(SeedBundle.ofDirectory(sources)::codes).isInstanceOf(SeedUnavailableException.class)
                .hasMessageContaining(SeedSources.DEFAULTS_FILE).hasMessageContaining(sources.toString());
        assertThatThrownBy(SeedBundle.ofDirectory(absent)::codes).isInstanceOf(SeedUnavailableException.class)
                .hasMessageContaining(SeedSources.CATEGORIES).hasMessageContaining("no-sources");
        assertThat(absent).doesNotExist();
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2670")
    @DisplayName("SET-101 the packaged seed is read from the resources of the class path, with nothing else on it: no database "
            + "driver and no temporary file")
    void thePackagedSeedIsReadFromTheClassPath() throws IOException {
        try (URLClassLoader loader = isolated(classPathRoot())) {
            SeedBundle bundle = SeedBundle.packaged(loader);

            assertThat(bundle.codes()).containsExactly(ARC, SEC);
            assertThat(bundle.installDefault("admin-port")).isEqualTo("8865");
            assertThat(bundle.digest()).isEqualTo(SeedDigest.of(bundle.codes()));
        }
        assertThatThrownBy(() -> Class.forName("org.h2.Driver")).as("no H2 on the class path of the seed")
                .isInstanceOf(ClassNotFoundException.class);
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2669")
    @DisplayName("SET-102 a seed that is not on the class path, one file of it that is missing and a resource that is not UTF-8 "
            + "text fail with a message that names the resource")
    void failuresSayWhatIsMissing() throws IOException {
        Path empty = Files.createDirectories(directory.resolve("empty"));
        try (URLClassLoader loader = isolated(empty)) {
            assertThatThrownBy(SeedBundle.packaged(loader)::codes).isInstanceOf(SeedUnavailableException.class)
                    .hasMessageContaining(SeedBundle.RESOURCE_DIRECTORY + SeedSources.CATEGORIES).hasMessageContaining("class path");
        }
        Path root = classPathRoot();
        Files.delete(root.resolve(SeedBundle.RESOURCE_DIRECTORY).resolve(SeedSources.DEFAULTS_FILE));
        try (URLClassLoader loader = isolated(root)) {
            assertThatThrownBy(SeedBundle.packaged(loader)::installDefaults).isInstanceOf(SeedUnavailableException.class)
                    .hasMessageContaining(SeedBundle.RESOURCE_DIRECTORY + SeedSources.DEFAULTS_FILE);
        }
        Files.write(root.resolve(SeedBundle.RESOURCE_DIRECTORY).resolve(SeedSources.DEFAULTS_FILE),
                new byte[] {(byte) 0xFF, (byte) 0xFE, (byte) 0xFD});
        try (URLClassLoader loader = isolated(root)) {
            assertThatThrownBy(SeedBundle.packaged(loader)::installDefaults).isInstanceOf(SeedUnavailableException.class)
                    .hasMessageContaining(SeedSources.DEFAULTS_FILE).hasMessageContaining("UTF-8");
        }
    }
}
