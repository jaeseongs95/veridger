// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.seed;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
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

/**
 * SET-005, SET-101 and SET-102: the bundle that {@link SeedBuilder} writes from the text sources and {@link SeedBundle} reads, from a
 * file and from the class path. Both sides are the classes the build and the program use; the H2 file lives in a temporary folder of
 * the test.
 */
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
    private static final SeedCode ARC = new SeedCode("ISSUE_CATEGORY", "ARC", "아키텍처", "Architecture", "구조 결함",
            "Structural defect", 10, "ACTIVE");
    private static final SeedCode SEC = new SeedCode("ISSUE_CATEGORY", "SEC", "보안", "Security", "보안 결함", "Security defect", 20,
            "ACTIVE");

    @TempDir
    Path directory;

    private Path sources(String categories, String defaults) throws IOException {
        Path sources = Files.createDirectories(directory.resolve("sources"));
        Files.writeString(sources.resolve(SeedSources.CATEGORIES), categories, StandardCharsets.UTF_8);
        Files.writeString(sources.resolve(SeedSources.DEFAULTS_FILE), defaults, StandardCharsets.UTF_8);
        return sources;
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.seed.SeedBuilderTest.buildAndReadBack()")
    @DisplayName("SET-005 the bundle that is built reads back as the sources say: the codes in their sort order, the defaults, the "
            + "digest of the codes; a default that is not there is refused by name")
    void theBuiltBundleReadsBackAsTheSourcesSay() throws IOException {
        Path output = directory.resolve("out");

        Path file = SeedBuilder.build(sources(CATEGORIES, DEFAULTS), output);
        SeedBundle bundle = SeedBundle.ofFile(file);

        assertThat(file).isEqualTo(output.resolve(SeedBundle.RESOURCE)).isRegularFile();
        assertThat(bundle.codes()).containsExactly(ARC, SEC);
        assertThat(bundle.installDefaults()).isEqualTo(Map.of("instance-name", "veridger", "mcp-port", "8765", "admin-port", "8865"));
        assertThat(bundle.installDefault("mcp-port")).isEqualTo("8765");
        assertThat(bundle.digest()).isEqualTo(SeedDigest.of(bundle.codes()));
        assertThatThrownBy(() -> bundle.installDefault("no-such-default")).isInstanceOf(SeedUnavailableException.class)
                .hasMessageContaining("no-such-default");
    }

    @Test
    @DisplayName("SET-005 a bundle is read once, on the first question, and then answers from memory")
    void theBundleIsReadOnce() throws IOException {
        Path file = SeedBuilder.build(sources(CATEGORIES, DEFAULTS), directory.resolve("out"));
        SeedBundle bundle = SeedBundle.ofFile(file);
        assertThat(bundle.codes()).hasSize(2);

        Files.delete(file);

        assertThat(bundle.codes()).containsExactly(ARC, SEC);
        assertThat(bundle.installDefault("instance-name")).isEqualTo("veridger");
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.seed.SeedBuilderTest.rebuildReplaces()")
    @DisplayName("SET-005 a second build replaces the bundle instead of extending it")
    void aSecondBuildReplacesTheBundle() throws IOException {
        Path sources = sources(CATEGORIES, DEFAULTS);
        Path output = directory.resolve("out");
        SeedBuilder.build(sources, output);
        Files.writeString(sources.resolve(SeedSources.CATEGORIES), "code\tname_ko\tname_en\tdescription_ko\tdescription_en\n"
                + "SEC\t보안\tSecurity\t보안 결함\tSecurity defect\n", StandardCharsets.UTF_8);

        SeedBuilder.build(sources, output);

        assertThat(SeedBundle.ofFile(output.resolve(SeedBundle.RESOURCE)).codes())
                .containsExactly(new SeedCode("ISSUE_CATEGORY", "SEC", "보안", "Security", "보안 결함", "Security defect", 10, "ACTIVE"));
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.seed.SeedBuilderTest.badCategoryFile(String, String, String)")
    @DisplayName("SET-005 a bad category file stops the build with the file and the line, and the bundle of an earlier build stays "
            + "as it was")
    void aBadCategoryFileWritesNoBundle() throws IOException {
        Path sources = sources(CATEGORIES, DEFAULTS);
        Path output = directory.resolve("out");
        Path earlier = SeedBuilder.build(sources, output);
        byte[] before = Files.readAllBytes(earlier);
        Files.writeString(sources.resolve(SeedSources.CATEGORIES), CATEGORIES + "ARC\t다시\tAgain\t둘째\tSecond\n", StandardCharsets.UTF_8);

        assertThatThrownBy(() -> SeedBuilder.build(sources, output)).isInstanceOf(SeedUnavailableException.class)
                .hasMessageContaining(SeedSources.CATEGORIES + ":4").hasMessageContaining("twice");
        assertThat(earlier).hasBinaryContent(before);
        assertThat(directory.resolve("fresh")).doesNotExist();
        assertThatThrownBy(() -> SeedBuilder.build(sources, directory.resolve("fresh"))).isInstanceOf(SeedUnavailableException.class);
        assertThat(directory.resolve("fresh")).doesNotExist();
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.seed.SeedBuilderTest.badDefaultsFile(String, String, String)")
    @DisplayName("SET-005 a bad defaults file stops the build with the file and the line, and no bundle is written")
    void aBadDefaultsFileWritesNoBundle() throws IOException {
        Path sources = sources(CATEGORIES, "instance-name=demo\ninstance name=other\n");
        Path output = directory.resolve("out");

        assertThatThrownBy(() -> SeedBuilder.build(sources, output)).isInstanceOf(SeedUnavailableException.class)
                .hasMessageContaining(SeedSources.DEFAULTS_FILE + ":2").hasMessageContaining("name must be");
        assertThat(output).doesNotExist();
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.seed.SeedBuilderTest.missingFiles()")
    @DisplayName("SET-005 a missing source file, and a bundle file that is missing, stop with a message that names the file")
    void missingFilesAreNamed() throws IOException {
        Path sources = sources(CATEGORIES, DEFAULTS);
        Files.delete(sources.resolve(SeedSources.DEFAULTS_FILE));
        Path absentBundle = directory.resolve("none").resolve(SeedBundle.RESOURCE);

        assertThatThrownBy(() -> SeedBuilder.build(sources, directory.resolve("out"))).isInstanceOf(SeedUnavailableException.class)
                .hasMessageContaining(SeedSources.DEFAULTS_FILE);
        assertThatThrownBy(() -> SeedBundle.ofFile(absentBundle).codes()).isInstanceOf(SeedUnavailableException.class)
                .hasMessageContaining(absentBundle.toString());
        assertThat(absentBundle).doesNotExist();
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.seed.SeedBundlePackagedTest.packagedLoadsFromClassLoaderAndHandlesMissingDefault(Path)")
    @DisplayName("SET-101 the packaged bundle is read from the class path through a private temporary folder that is removed again")
    void thePackagedBundleIsReadFromTheClassPath() throws IOException {
        Path output = directory.resolve("out");
        SeedBuilder.main(new String[] {sources(CATEGORIES, DEFAULTS).toString(), output.toString()});
        Path temporary = Files.createDirectories(directory.resolve("temporary"));

        try (URLClassLoader loader = new URLClassLoader(new URL[] {output.toUri().toURL()}, null)) {
            SeedBundle bundle = SeedBundle.packaged(loader, () -> SeedBundle.TempDirectory.create(temporary));

            assertThat(bundle.codes()).containsExactly(ARC, SEC);
            assertThat(bundle.installDefault("admin-port")).isEqualTo("8865");
            assertThat(bundle.digest()).isEqualTo(SeedDigest.of(bundle.codes()));
            // the program's way: the temporary folder under java.io.tmpdir
            assertThat(SeedBundle.packaged(loader).codes()).containsExactly(ARC, SEC);
        }
        try (var left = Files.list(temporary)) {
            assertThat(left).isEmpty();
        }
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.seed.SeedBundlePackagedTest.failurePathsThrowClearExceptions(Path)")
    @DisplayName("SET-102 a bundle that is not on the class path, a bundle file that is not there, a missing source folder and a "
            + "wrong number of program arguments fail with a message that says so")
    void failuresSayWhatIsMissing() {
        assertThatThrownBy(SeedBundle.packaged()::codes).isInstanceOf(SeedUnavailableException.class)
                .hasMessageContaining(SeedBundle.RESOURCE).hasMessageContaining("class path");
        assertThatThrownBy(SeedBundle.ofFile(directory.resolve("absent.mv.db"))::codes).isInstanceOf(SeedUnavailableException.class)
                .hasMessageContaining("absent.mv.db");
        assertThatThrownBy(() -> SeedBuilder.build(directory.resolve("no-sources"), directory.resolve("out")))
                .isInstanceOf(SeedUnavailableException.class).hasMessageContaining("no-sources");
        assertThatThrownBy(() -> SeedBuilder.main(new String[] {"only-one"})).isInstanceOf(IllegalArgumentException.class)
                .hasMessageStartingWith("usage: SeedBuilder");
        assertThatThrownBy(() -> SeedBuilder.main(new String[] {"a", "b", "c"})).isInstanceOf(IllegalArgumentException.class)
                .hasMessageStartingWith("usage: SeedBuilder");
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.seed.SeedBundlePackagedTest.seedBuilderRejectsSemicolonOutputPath(Path)")
    @DisplayName("SET-005 an output folder whose path holds a semicolon (the option separator of an H2 URL) is refused before H2 sees it")
    void anOutputPathWithASemicolonIsRefused() throws IOException {
        Path sources = sources(CATEGORIES, DEFAULTS);
        Path output = directory.resolve("out;NONEXISTENT_H2_OPT=1");

        assertThatThrownBy(() -> SeedBuilder.build(sources, output)).isInstanceOf(SeedUnavailableException.class)
                .hasMessageContaining(";").hasMessageNotContaining("Unsupported connection setting");
        assertThat(output.resolve(SeedBundle.RESOURCE)).doesNotExist();
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.seed.SeedBundlePackagedTest.cleanupFailurePreservesPrimarySeedUnavailableException(Path)")
    @DisplayName("SET-101 when the temporary folder cannot be removed, a read that failed keeps its own error with the removal "
            + "attached, and a read that worked fails with the removal as the cause")
    void aFailedRemovalOfTheTemporaryFolderIsReported() throws IOException {
        IOException removal = new IOException("simulated removal failure");
        Path broken = Files.createDirectories(directory.resolve("broken"));
        ClassLoader damaged = new ClassLoader(null) {
            @Override
            public InputStream getResourceAsStream(String name) {
                return SeedBundle.RESOURCE.equals(name) ? new ByteArrayInputStream("not an H2 file".getBytes(StandardCharsets.UTF_8))
                        : null;
            }
        };

        assertThatThrownBy(SeedBundle.packaged(damaged, () -> new SeedBundle.TempDirectory(broken, ignored -> {
            throw removal;
        }))::codes).isInstanceOfSatisfying(SeedUnavailableException.class, failure -> {
            assertThat(failure).hasMessageContaining("cannot be read");
            assertThat(failure.getSuppressed()).containsExactly(removal);
        });

        Path output = directory.resolve("out");
        SeedBuilder.build(sources(CATEGORIES, DEFAULTS), output);
        Path working = Files.createDirectories(directory.resolve("working"));
        try (URLClassLoader loader = new URLClassLoader(new URL[] {output.toUri().toURL()}, null)) {
            assertThatThrownBy(SeedBundle.packaged(loader, () -> new SeedBundle.TempDirectory(working, ignored -> {
                throw removal;
            }))::codes).isInstanceOf(SeedUnavailableException.class).hasCause(removal);
        }
    }
}
