// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.testing.DirectoryLinks;

/**
 * Verifies {@link PinnedDirectory} refuses real host directory links (symbolic links where permitted, otherwise NTFS
 * directory junctions) without following or deleting the link or its target.
 */
class PinnedDirectoryLinkTest {

    @Test
    @DisplayName("open rejects a directory link and a directory beneath an ancestor link")
    void openRejectsLinksAndAncestorLinks(@TempDir Path temp) throws IOException {
        Path target = Files.createDirectory(temp.resolve("real-root"));
        Path nested = Files.createDirectory(target.resolve("nested"));
        Path link = temp.resolve("linked-root");
        DirectoryLinks.createDirectoryLink(link, target);

        assertThatThrownBy(() -> {
            try (PinnedDirectory opened = PinnedDirectory.open(link)) {
                throw new AssertionError("expected open to fail for " + opened.path());
            }
        }).isInstanceOf(FileSystemException.class);
        assertThatThrownBy(() -> {
            try (PinnedDirectory opened = PinnedDirectory.open(link.resolve("nested"))) {
                throw new AssertionError("expected open to fail for " + opened.path());
            }
        }).isInstanceOf(FileSystemException.class);
        assertThat(Files.isDirectory(nested)).isTrue();
    }

    @Test
    @DisplayName("every child operation refuses a child directory link and leaves the target untouched")
    void childOperationsRefuseDirectoryLinks(@TempDir Path temp) throws IOException {
        Path outside = Files.createDirectory(temp.resolve("outside"));
        Path sentinel = Files.writeString(outside.resolve("secret.txt"), "keep");
        Path root = Files.createDirectory(temp.resolve("pinned"));
        Path childLink = root.resolve("escape");
        DirectoryLinks.createDirectoryLink(childLink, outside);

        try (PinnedDirectory pinned = PinnedDirectory.open(root)) {
            pinned.writeAtomic("plain.txt", "data".getBytes(StandardCharsets.UTF_8));

            assertThat(pinned.isDirectory("escape")).isFalse();
            assertThat(pinned.isRegularFile("escape")).isFalse();
            assertThat(pinned.listNames()).containsExactly("escape", "plain.txt");

            assertThatThrownBy(() -> pinned.openDirectory("escape")).isInstanceOf(FileSystemException.class);
            assertThatThrownBy(() -> pinned.readAllBytes("escape", 1024)).isInstanceOf(FileSystemException.class);
            assertThatThrownBy(() -> pinned.writeAtomic("escape", new byte[] {1}))
                    .isInstanceOf(FileSystemException.class);
            assertThatThrownBy(() -> pinned.moveWithin("escape", "moved.txt"))
                    .isInstanceOf(FileSystemException.class);
            assertThatThrownBy(() -> pinned.moveWithin("plain.txt", "escape"))
                    .isInstanceOf(FileSystemException.class);
            assertThatThrownBy(() -> pinned.deleteIfExists("escape")).isInstanceOf(FileSystemException.class);

            assertThat(Files.readString(sentinel, StandardCharsets.UTF_8)).isEqualTo("keep");
            assertThat(Files.exists(childLink)).isTrue();
            assertThat(pinned.readAllBytes("plain.txt", 16)).isEqualTo("data".getBytes(StandardCharsets.UTF_8));
        }
    }
}
