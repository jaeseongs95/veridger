// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileAttribute;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Verifies volume-aware {@link FileKind#of(Path)} wiring across {@link FileModes}, {@link FileProtection}, and {@link PrivateTemp}. */
class FileKindVolumeTest {

    @TempDir
    Path temp;

    @Test
    @DisplayName("FileKind.of(Path), FileModes.creation(Path), FileProtection.select(Path), and PrivateTemp work on existing and nested paths")
    void volumeAwareFileKindAndCallers() throws IOException {
        Path nestedNotYetCreated = temp.resolve("a").resolve("b").resolve("leaf.txt");
        FileKind expected = FileKind.of(Files.getFileStore(temp));
        assertThat(FileKind.of(temp)).isEqualTo(expected);
        assertThat(FileKind.of(nestedNotYetCreated)).isEqualTo(expected);

        boolean expectedDos = Files.getFileStore(temp).supportsFileAttributeView("dos");
        assertThat(FileKind.hasDosView(temp)).isEqualTo(expectedDos);
        assertThat(FileKind.hasDosView(nestedNotYetCreated)).isEqualTo(expectedDos);

        FileAttribute<?>[] creationAttrs = FileModes.creation(nestedNotYetCreated, FileModes.PRIVATE);
        if (expected == FileKind.POSIX) {
            assertThat(creationAttrs).hasSize(1);
        } else {
            assertThat(creationAttrs).isEmpty();
        }

        Optional<FileProtection> selected = FileProtection.select(nestedNotYetCreated,
                fs -> new FileProtection.Acl(ProcessAccount.principal(fs)));
        if (expected == FileKind.OTHER) {
            assertThat(selected).isEmpty();
        } else {
            assertThat(selected).isPresent();
        }

        Path privateFile = PrivateTemp.file(temp, "vol-", ".tmp");
        try {
            assertThat(privateFile).exists();
            FileModes.makeReadOnly(privateFile);
            FileModes.makeWritable(privateFile);
        } finally {
            Files.deleteIfExists(privateFile);
        }

        Path privateDir = PrivateTemp.directory(temp, "voldir-");
        try {
            assertThat(privateDir).isDirectory();
        } finally {
            Files.deleteIfExists(privateDir);
        }
    }

    @Test
    @DisplayName("Per-volume FileStore overrides provider-wide views for PrivateFolder, FileProtection.select(Path), and FileModes")
    void perVolumeFileStoreOverridesProviderViews() throws IOException {
        // Host provider advertises ACL, but the specific volume only supports basic+dos (e.g., FAT32/exFAT)
        InMemoryFileSystem fs = new InMemoryFileSystem(InMemoryFileSystem.ACL)
                .withStoreViews(Set.of("basic", "dos"));
        Path volumeRoot = fs.path("/fat32");
        fs.add(volumeRoot, true);
        Path targetDir = fs.path("/fat32/secrets");

        assertThat(FileKind.of(fs)).isEqualTo(FileKind.ACL);
        assertThat(FileKind.of(targetDir)).isEqualTo(FileKind.OTHER);
        assertThat(FileKind.hasDosView(targetDir)).isTrue();
        assertThat(FileProtection.select(targetDir, ignored -> new FileProtection.Acl(new InMemoryFileSystem.Account("u"))))
                .isEmpty();
        assertThatThrownBy(() -> PrivateFolder.ensure(targetDir, ignored -> List.of()))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("neither POSIX permissions nor ACLs");
    }
}
