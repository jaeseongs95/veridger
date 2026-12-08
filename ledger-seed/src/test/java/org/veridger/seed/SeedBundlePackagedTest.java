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
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.files.FileKind;
import org.veridger.files.FileProtection;
import org.veridger.files.ProcessAccount;

/**
 * Tests {@link SeedBundle#packaged(ClassLoader)}, {@link SeedBundle#ofFile(Path)}, {@link SeedBundle#installDefault(String)},
 * and {@link SeedBuilder#main(String[])} across valid and failure paths.
 */
class SeedBundlePackagedTest {

    private static final String CATEGORIES_TEXT = "code\tname_ko\tname_en\tdescription_ko\tdescription_en\n"
            + "ARC\t아키텍처\tArchitecture\t구조 결함\tStructural defect\n"
            + "SEC\t보안\tSecurity\t보안 결함\tSecurity defect\n";

    private static final String DEFAULTS_TEXT = """
            instance-name=veridger
            mcp-port=8765
            admin-port=8865
            """;

    @Test
    @DisplayName("SET-101 packaged(ClassLoader) extracts bundle into private temp dir, reads codes/defaults/digest, and cleans up")
    void packagedLoadsFromClassLoaderAndHandlesMissingDefault(@TempDir Path dir) throws Exception {
        Path sources = dir.resolve("sources");
        Path out = dir.resolve("out");
        Files.createDirectories(sources);
        Files.writeString(sources.resolve(SeedSources.CATEGORIES), CATEGORIES_TEXT, StandardCharsets.UTF_8);
        Files.writeString(sources.resolve(SeedSources.DEFAULTS_FILE), DEFAULTS_TEXT, StandardCharsets.UTF_8);

        SeedBuilder.main(new String[] { sources.toString(), out.toString() });
        Path built = out.resolve(SeedBundle.RESOURCE);
        assertThat(built).isRegularFile();

        try (URLClassLoader loader = new URLClassLoader(new URL[] { out.toUri().toURL() }, null)) {
            SeedBundle bundle = SeedBundle.packaged(loader);
            assertThat(bundle.codes()).hasSize(2);
            assertThat(bundle.codes().getFirst().code()).isEqualTo("ARC");
            assertThat(bundle.codes().get(1).sortOrder()).isEqualTo(20);
            assertThat(bundle.installDefault("instance-name")).isEqualTo("veridger");
            assertThat(bundle.installDefault("mcp-port")).isEqualTo("8765");
            assertThat(bundle.installDefaults()).containsEntry("admin-port", "8865");
            assertThat(bundle.digest()).hasSize(64).isEqualTo(SeedDigest.of(bundle.codes()));
            assertThatThrownBy(() -> bundle.installDefault("no-such-default"))
                    .isInstanceOf(SeedUnavailableException.class)
                    .hasMessageContaining("no-such-default");
        }
    }

    @Test
    @DisplayName("SET-102 missing packaged resource, unreadable bundle file, and invalid SeedBuilder CLI arguments fail cleanly")
    void failurePathsThrowClearExceptions(@TempDir Path dir) {
        SeedBundle missingPackaged = SeedBundle.packaged();
        assertThatThrownBy(missingPackaged::codes)
                .isInstanceOf(SeedUnavailableException.class)
                .hasMessageContaining(SeedBundle.RESOURCE);

        SeedBundle missingFile = SeedBundle.ofFile(dir.resolve("absent.mv.db"));
        assertThatThrownBy(missingFile::codes)
                .isInstanceOf(SeedUnavailableException.class);

        assertThatThrownBy(() -> SeedBuilder.main(new String[] { "only-one-arg" }))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("usage");

        Path sources = dir.resolve("src-bad");
        assertThatThrownBy(() -> SeedBuilder.build(sources, dir.resolve("out-bad")))
                .isInstanceOf(SeedUnavailableException.class);
    }

    @Test
    @DisplayName("SeedBuilder rejects an output directory containing a semicolon before invoking H2")
    void seedBuilderRejectsSemicolonOutputPath(@TempDir Path dir) throws IOException {
        Path sources = Files.createDirectories(dir.resolve("sources"));
        Files.writeString(sources.resolve(SeedSources.CATEGORIES), CATEGORIES_TEXT, StandardCharsets.UTF_8);
        Files.writeString(sources.resolve(SeedSources.DEFAULTS_FILE), DEFAULTS_TEXT, StandardCharsets.UTF_8);

        Path poisoned = dir.resolve("dir;NONEXISTENT_H2_OPT=1");
        assertThatThrownBy(() -> SeedBuilder.build(sources, poisoned))
                .isInstanceOf(SeedUnavailableException.class)
                .hasMessageContaining(";")
                .hasMessageNotContaining("Unsupported connection setting");
        assertThat(poisoned.resolve(SeedBundle.RESOURCE)).doesNotExist();
    }

    @Test
    @DisplayName("TempDirectory applies owner-only protection, cleans nested trees, and rejects unsafe or linked parents")
    void tempDirectoryAppliesOwnerProtectionAndRejectsUnsafeParents(@TempDir Path dir) throws Exception {
        Path validParent = Files.createDirectories(dir.resolve("valid-parent"));
        Path createdPath;
        try (SeedBundle.TempDirectory temp = SeedBundle.TempDirectory.create(validParent)) {
            createdPath = temp.path();
            assertThat(createdPath).isDirectory();
            FileProtection protection = FileProtection.select(
                    createdPath.getFileSystem(),
                    fs -> new FileProtection.Acl(ProcessAccount.principal(fs)))
                    .orElseThrow();
            assertThat(protection.openExposure(createdPath)).isEmpty();

            Path nested = Files.createDirectories(createdPath.resolve("nested/deeper"));
            Files.writeString(nested.resolve("artifact.txt"), "data", StandardCharsets.UTF_8);
        }
        assertThat(createdPath).doesNotExist();

        Path semicolonParent = Files.createDirectories(dir.resolve("bad;parent"));
        assertThatThrownBy(() -> SeedBundle.TempDirectory.create(semicolonParent))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("unsafe");

        Path regularFile = Files.writeString(dir.resolve("not-a-dir.txt"), "x", StandardCharsets.UTF_8);
        assertThatThrownBy(() -> SeedBundle.TempDirectory.create(regularFile))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("non-directory");

        assertThatThrownBy(() -> SeedBundle.TempDirectory.create(null))
                .isInstanceOf(IOException.class);
        assertThatThrownBy(() -> SeedBundle.TempDirectory.create(Path.of("\\\\example\\share\\tmp")))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("unsafe");
        assertThatThrownBy(() -> SeedBundle.parseTempParent(null))
                .isInstanceOf(IOException.class);
        assertThatThrownBy(() -> SeedBundle.parseTempParent("   "))
                .isInstanceOf(IOException.class);
        assertThatThrownBy(() -> SeedBundle.parseTempParent("\\\\example\\share\\tmp"))
                .isInstanceOf(IOException.class);
        assertThatThrownBy(() -> SeedBundle.parseTempParent("dir;opt"))
                .isInstanceOf(IOException.class);
        assertThat(SeedBundle.parseTempParent(validParent.toString())).isEqualTo(validParent);

        // Verify removeTree handles absent paths and never follows a link/junction into its target
        SeedBundle.removeTree(dir.resolve("does-not-exist"));
        Path targetKeep = Files.createDirectories(dir.resolve("keep-target"));
        Path keepFile = Files.writeString(targetKeep.resolve("keep.txt"), "keep", StandardCharsets.UTF_8);
        Path treeRoot = Files.createDirectories(dir.resolve("tree-with-link"));
        Path nestedLink = treeRoot.resolve("nested-link");
        createLinkOrJunction(nestedLink, targetKeep);
        SeedBundle.removeTree(treeRoot);
        assertThat(treeRoot).doesNotExist();
        assertThat(keepFile).isRegularFile();

        // Verify post-creation verification failure cleans up the directory and attaches cleanup errors as suppressed
        FileProtection protection = FileProtection.select(
                validParent.getFileSystem(),
                fs -> new FileProtection.Acl(ProcessAccount.principal(fs)))
                .orElseThrow();
        AtomicReference<Path> failedDir = new AtomicReference<>();
        assertThatThrownBy(() -> SeedBundle.TempDirectory.createProtected(validParent, protection,
                created -> {
                    failedDir.set(created);
                    throw new IOException("simulated exposure");
                }, SeedBundle::removeTree))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("simulated exposure");
        assertThat(failedDir.get()).doesNotExist();

        IOException verifyErr = new IOException("verify failed");
        IOException cleanupErr = new IOException("cleanup failed");
        AtomicReference<Path> leakedDir = new AtomicReference<>();
        try {
            assertThatThrownBy(() -> SeedBundle.TempDirectory.createProtected(validParent, protection,
                    created -> {
                        leakedDir.set(created);
                        throw verifyErr;
                    }, ignored -> {
                        throw cleanupErr;
                    }))
                    .isSameAs(verifyErr)
                    .satisfies(ex -> assertThat(ex.getSuppressed()).containsExactly(cleanupErr));
        } finally {
            if (leakedDir.get() != null) {
                SeedBundle.removeTree(leakedDir.get());
            }
        }

        // Verify symlink or NTFS junction ancestor is rejected without silent skip
        Path realTarget = Files.createDirectories(dir.resolve("real-target"));
        Path linkParent = dir.resolve("linked-parent");
        createLinkOrJunction(linkParent, realTarget);
        try {
            assertThatThrownBy(() -> SeedBundle.TempDirectory.create(linkParent))
                    .isInstanceOf(IOException.class)
                    .hasMessageContaining("symbolic link, junction, or non-directory");
            Path childUnderLink = Files.createDirectories(realTarget.resolve("child"));
            assertThat(childUnderLink).isDirectory();
            assertThatThrownBy(() -> SeedBundle.TempDirectory.create(linkParent.resolve("child")))
                    .isInstanceOf(IOException.class)
                    .hasMessageContaining("symbolic link, junction, or non-directory");
        } finally {
            Files.deleteIfExists(linkParent);
        }
    }

    @Test
    @DisplayName("Cleanup IOException on packaged read failure is attached as suppressed without masking original SeedUnavailableException")
    void cleanupFailurePreservesPrimarySeedUnavailableException(@TempDir Path dir) throws Exception {
        Path tempDir = Files.createDirectories(dir.resolve("temp-fail"));
        IOException cleanupError = new IOException("simulated cleanup failure");
        ClassLoader corruptLoader = new ClassLoader(null) {
            @Override
            public InputStream getResourceAsStream(String name) {
                if (SeedBundle.RESOURCE.equals(name)) {
                    return new ByteArrayInputStream("not-a-valid-h2-file".getBytes(StandardCharsets.UTF_8));
                }
                return null;
            }
        };

        SeedBundle failingBundle = SeedBundle.packaged(corruptLoader,
                () -> new SeedBundle.TempDirectory(tempDir, ignored -> {
                    throw cleanupError;
                }));

        assertThatThrownBy(failingBundle::codes)
                .isInstanceOfSatisfying(SeedUnavailableException.class, failure -> {
                    assertThat(failure.getMessage()).contains("cannot be read");
                    assertThat(failure.getSuppressed()).containsExactly(cleanupError);
                });

        // When read succeeds but cleanup fails, the cleanup IOException is reported cleanly
        Path sources = Files.createDirectories(dir.resolve("sources-ok"));
        Path out = Files.createDirectories(dir.resolve("out-ok"));
        Files.writeString(sources.resolve(SeedSources.CATEGORIES), CATEGORIES_TEXT, StandardCharsets.UTF_8);
        Files.writeString(sources.resolve(SeedSources.DEFAULTS_FILE), DEFAULTS_TEXT, StandardCharsets.UTF_8);
        SeedBuilder.build(sources, out);

        Path tempOk = Files.createDirectories(dir.resolve("temp-ok"));
        try (URLClassLoader goodLoader = new URLClassLoader(new URL[] { out.toUri().toURL() }, null)) {
            SeedBundle cleanupFails = SeedBundle.packaged(goodLoader,
                    () -> new SeedBundle.TempDirectory(tempOk, ignored -> {
                        throw cleanupError;
                    }));
            assertThatThrownBy(cleanupFails::codes)
                    .isInstanceOf(SeedUnavailableException.class)
                    .hasCause(cleanupError);
        }
    }

    private static void createLinkOrJunction(Path link, Path target) throws IOException, InterruptedException {
        try {
            Files.createSymbolicLink(link, target);
            return;
        } catch (IOException | UnsupportedOperationException denied) {
            if (FileKind.of(link.getFileSystem()) != FileKind.ACL) {
                throw denied;
            }
        }
        Process process = new ProcessBuilder("cmd.exe", "/c", "mklink", "/J", link.toString(), target.toString())
                .redirectErrorStream(true)
                .start();
        int exit = process.waitFor();
        assertThat(exit).as("mklink /J must succeed on ACL file system").isZero();
    }
}
