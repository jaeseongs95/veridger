// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.seed;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.files.FileProtection;
import org.veridger.files.ProcessAccount;

/**
 * SET-101: the temporary folder the packaged bundle is copied to (H2 opens a file, not an entry of a jar). It is private to the account
 * of the process, made only under a plain local folder, and removed with all it holds. The checks on links and junctions start a
 * process on a host without the right to make a symbolic link, so they are in {@code SeedTempDirectoryLinkTest} of processTest.
 */
class SeedTempDirectoryTest {

    @TempDir
    Path directory;

    private static FileProtection protectionOf(Path path) throws IOException {
        return FileProtection.select(path.getFileSystem(), fileSystem -> new FileProtection.Acl(ProcessAccount.principal(fileSystem)))
                .orElseThrow();
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.seed.SeedBundlePackagedTest.tempDirectoryAppliesOwnerProtectionAndRejectsUnsafeParents(Path)")
    @DisplayName("SET-101 the temporary folder is private to the account of the process and is removed with the folders and files "
            + "it holds")
    void theFolderIsPrivateAndRemovedWithItsContent() throws IOException {
        Path parent = Files.createDirectories(directory.resolve("parent"));
        Path made;
        try (SeedBundle.TempDirectory temporary = SeedBundle.TempDirectory.create(parent)) {
            made = temporary.path();
            assertThat(made).isDirectory().hasParent(parent.toRealPath());
            assertThat(protectionOf(made).openExposure(made)).isEmpty();
            Files.writeString(Files.createDirectories(made.resolve("nested/deeper")).resolve("artifact.txt"), "data",
                    StandardCharsets.UTF_8);
        }

        assertThat(made).doesNotExist();
    }

    @Test
    @DisplayName("SET-101 a parent with a semicolon, a file as parent, no parent and a parent on another machine are refused; the "
            + "configured parent text is refused the same way when it is blank or unsafe")
    void unsafeParentsAreRefused() throws IOException {
        Path semicolon = Files.createDirectories(directory.resolve("bad;parent"));
        Path file = Files.writeString(directory.resolve("not-a-folder.txt"), "x", StandardCharsets.UTF_8);
        Path good = Files.createDirectories(directory.resolve("good"));

        assertThatThrownBy(() -> SeedBundle.TempDirectory.create(semicolon)).isInstanceOf(IOException.class).hasMessageContaining("unsafe");
        assertThatThrownBy(() -> SeedBundle.TempDirectory.create(file)).isInstanceOf(IOException.class)
                .hasMessageContaining("non-directory");
        assertThatThrownBy(() -> SeedBundle.TempDirectory.create(null)).isInstanceOf(IOException.class);
        assertThatThrownBy(() -> SeedBundle.TempDirectory.create(Path.of("\\\\example\\share\\tmp"))).isInstanceOf(IOException.class)
                .hasMessageContaining("unsafe");
        for (String configured : new String[] {null, "", "   ", "\\\\example\\share\\tmp", "dir;opt", "dir\u0001x"}) {
            assertThatThrownBy(() -> SeedBundle.parseTempParent(configured)).as("%s", configured).isInstanceOf(IOException.class);
        }
        assertThat(SeedBundle.parseTempParent(good.toString())).isEqualTo(good);
    }

    @Test
    @DisplayName("SET-101 a folder that fails the check after it is made is removed again, and a failed removal is attached to the "
            + "failure of the check, not put in its place")
    void aFolderThatFailsTheCheckIsRemoved() throws IOException {
        Path parent = Files.createDirectories(directory.resolve("parent")).toRealPath();
        FileProtection protection = protectionOf(parent);
        AtomicReference<Path> made = new AtomicReference<>();

        assertThatThrownBy(() -> SeedBundle.TempDirectory.createProtected(parent, protection, created -> {
            made.set(created);
            throw new IOException("simulated exposure");
        }, SeedBundle::removeTree)).isInstanceOf(IOException.class).hasMessage("simulated exposure");
        assertThat(made.get()).isNotNull().doesNotExist();

        IOException check = new IOException("check failed");
        IOException removal = new IOException("removal failed");
        AtomicReference<Path> kept = new AtomicReference<>();
        try {
            assertThatThrownBy(() -> SeedBundle.TempDirectory.createProtected(parent, protection, created -> {
                kept.set(created);
                throw check;
            }, ignored -> {
                throw removal;
            })).isSameAs(check).satisfies(failure -> assertThat(failure.getSuppressed()).containsExactly(removal));
        } finally {
            SeedBundle.removeTree(kept.get());
        }
    }

    @Test
    @DisplayName("SET-101 removing a tree that is not there does nothing")
    void removingAnAbsentTreeDoesNothing() throws IOException {
        Path absent = directory.resolve("does-not-exist");

        SeedBundle.removeTree(absent);

        assertThat(absent).doesNotExist();
        assertThat(directory).isDirectory();
    }
}
