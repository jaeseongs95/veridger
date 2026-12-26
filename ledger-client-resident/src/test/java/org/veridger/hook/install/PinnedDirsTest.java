// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.install;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.files.PinnedDirectory;

/** The replacement of a file in a pinned folder by a copy that is not held in memory. */
@VeridgerKind("UNIT")
class PinnedDirsTest {

    private static final String NAME = "some.jar";
    private static final int LIMIT = 1024 * 1024;

    @TempDir
    Path temp;

    private Path source;
    private Path dest;

    @BeforeEach
    void makeFolders() throws IOException {
        source = Files.createDirectory(temp.resolve("source"));
        dest = Files.createDirectory(temp.resolve("dest"));
        Files.writeString(dest.resolve(NAME), "old");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6959")
    @Test
    @DisplayName("the copy replaces the file of that name, is equal to a source as large as the limit, and leaves nothing else")
    void replacesTheFile() throws IOException {
        byte[] content = new byte[LIMIT];
        for (int i = 0; i < content.length; i++) {
            content[i] = (byte) (i * 31 + i / 256);
        }
        Files.write(source.resolve(NAME), content);

        try (PinnedDirectory from = PinnedDirectory.open(source); PinnedDirectory to = PinnedDirectory.open(dest)) {
            PinnedDirs.copyFile(from, to, NAME, LIMIT);
            assertThat(to.listNames()).containsExactly(NAME);
        }

        assertThat(dest.resolve(NAME)).hasBinaryContent(content);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6960")
    @Test
    @DisplayName("a file that is missing or over the limit is refused and the file in the folder stays")
    void refusedSourceChangesNothing() throws IOException {
        try (PinnedDirectory from = PinnedDirectory.open(source); PinnedDirectory to = PinnedDirectory.open(dest)) {
            assertThatThrownBy(() -> PinnedDirs.copyFile(from, to, NAME, LIMIT)).isInstanceOf(NoSuchFileException.class);
            Files.write(source.resolve(NAME), new byte[LIMIT + 1]);
            assertThatThrownBy(() -> PinnedDirs.copyFile(from, to, NAME, LIMIT)).isInstanceOf(FileSystemException.class)
                    .hasMessageContaining("larger than");
            assertThat(to.listNames()).containsExactly(NAME);
        }

        assertThat(dest.resolve(NAME)).hasContent("old");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6961")
    @Test
    @DisplayName("a folder in place of the file is refused and stays, and no part of the copy is left")
    void refusesAFolderInPlaceOfTheFile() throws IOException {
        Files.writeString(source.resolve(NAME), "new");
        Files.delete(dest.resolve(NAME));
        Files.createDirectory(dest.resolve(NAME));
        try (PinnedDirectory from = PinnedDirectory.open(source); PinnedDirectory to = PinnedDirectory.open(dest)) {
            assertThatThrownBy(() -> PinnedDirs.copyFile(from, to, NAME, LIMIT)).isInstanceOf(FileSystemException.class);
            assertThat(to.listNames()).containsExactly(NAME);
        }

        assertThat(dest.resolve(NAME)).isEmptyDirectory();
    }
}
