// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.testing.DirectoryLinks;

@VeridgerKind("UNIT")
class FolderRemovalTest {

    @TempDir
    Path folder;

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8093")
    @Test
    @DisplayName("a folder is removed with everything in it; a link in it, or in its place, is removed itself and what it leads to stays")
    void aLinkIsRemovedAndNotFollowed() throws Exception {
        Path outside = Files.createDirectory(folder.resolve("outside"));
        Path kept = Files.writeString(outside.resolve("kept"), "kept");
        Path removed = Files.createDirectory(folder.resolve("removed"));
        Files.writeString(Files.createDirectory(removed.resolve("inner")).resolve("file"), "file");
        DirectoryLinks.createDirectoryLink(removed.resolve("link"), outside);
        Path link = folder.resolve("link");
        DirectoryLinks.createDirectoryLink(link, outside);

        FolderRemoval.remove(removed);
        FolderRemoval.remove(link);
        FolderRemoval.remove(folder.resolve("absent"));

        assertThat(folder).isDirectoryNotContaining(path -> path.equals(removed) || path.equals(link));
        assertThat(kept).hasContent("kept");
    }
}
