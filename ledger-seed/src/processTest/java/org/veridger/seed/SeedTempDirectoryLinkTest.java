// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.seed;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.testing.DirectoryLinks;

/**
 * SET-101: links and junctions around the temporary folder of the packaged bundle. A link is made with the file API, or, on a Windows
 * host whose account may not make a symbolic link, as a junction by {@code cmd.exe}: a process, so this is a process test.
 */
class SeedTempDirectoryLinkTest {

    @TempDir
    Path directory;

    @Test
    @DisplayName("SET-101 removing a tree removes a link inside it without following it: the folder the link points to keeps its files")
    void removingATreeDoesNotFollowALink() throws IOException {
        Path target = Files.createDirectories(directory.resolve("target"));
        Path kept = Files.writeString(target.resolve("keep.txt"), "keep", StandardCharsets.UTF_8);
        Path tree = Files.createDirectories(directory.resolve("tree"));
        DirectoryLinks.createDirectoryLink(tree.resolve("link"), target);

        SeedBundle.removeTree(tree);

        assertThat(tree).doesNotExist();
        assertThat(kept).hasContent("keep");
    }

    @Test
    @DisplayName("SET-101 a parent that is a link or a junction, or that lies below one, is refused: the folder is made only where "
            + "every folder of the path is a plain folder")
    void aParentThroughALinkIsRefused() throws IOException {
        Path real = Files.createDirectories(directory.resolve("real"));
        Files.createDirectories(real.resolve("child"));
        Path link = directory.resolve("linked");
        DirectoryLinks.createDirectoryLink(link, real);
        try {
            assertThatThrownBy(() -> SeedBundle.TempDirectory.create(link).close()).isInstanceOf(IOException.class)
                    .hasMessageContaining("symbolic link, junction, or non-directory");
            assertThatThrownBy(() -> SeedBundle.TempDirectory.create(link.resolve("child")).close()).isInstanceOf(IOException.class)
                    .hasMessageContaining("symbolic link, junction, or non-directory");
            try (var made = Files.list(real.resolve("child"))) {
                assertThat(made).isEmpty();
            }
        } finally {
            Files.deleteIfExists(link);
        }
    }
}
