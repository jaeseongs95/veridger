// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;

/** ARC-033: the kind of a file system is decided by its attribute views, per file system, per volume and per path. */
class FileKindTest {

    private static Path existing(InMemoryFileSystem files, String name) {
        Path path = files.path(name);
        files.add(path, true);
        return path;
    }

    @Test
    @DisplayName("a file system is POSIX when it has the posix view (also with acl), else ACL when it has acl, else other")
    void theKindOfAFileSystem() {
        assertThat(FileKind.of(new FileSystemWithViews(FilesFixtures.HOST, FileSystemWithViews.LINUX))).isEqualTo(FileKind.POSIX);
        assertThat(FileKind.of(new FileSystemWithViews(FilesFixtures.HOST, Set.of("posix", "acl")))).isEqualTo(FileKind.POSIX);
        assertThat(FileKind.of(new FileSystemWithViews(FilesFixtures.HOST, FileSystemWithViews.WINDOWS))).isEqualTo(FileKind.ACL);
        assertThat(FileKind.of(new FileSystemWithViews(FilesFixtures.HOST, Set.of("basic", "dos")))).isEqualTo(FileKind.OTHER);
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.files.FileKindTest.ofFileStoreSelectsVolumeCapability()")
    @DisplayName("a volume is POSIX when its store supports posix (also with acl), else ACL when it supports acl, else other")
    void theKindOfAVolume() throws IOException {
        record Volume(Set<String> views, FileKind kind) {
        }
        for (Volume volume : List.of(new Volume(Set.of("posix", "acl"), FileKind.POSIX), new Volume(Set.of("posix"), FileKind.POSIX),
                new Volume(Set.of("acl"), FileKind.ACL), new Volume(Set.of("basic", "dos"), FileKind.OTHER))) {
            InMemoryFileSystem files = new InMemoryFileSystem(InMemoryFileSystem.ACL).withStoreViews(volume.views());

            assertThat(FileKind.of(Files.getFileStore(existing(files, "/v")))).as("%s", volume.views()).isEqualTo(volume.kind());
        }
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.files.FileKindTest.ofPathProbesExistingAndFuturePaths(Path)")
    @DisplayName("the kind of a path of the host is the kind of its volume, and a path that does not exist yet takes the kind of its "
            + "nearest existing folder")
    void theKindOfAPathOfTheHost(@TempDir Path temp) throws IOException {
        FileKind volume = FileKind.of(Files.getFileStore(temp));

        assertThat(FileKind.of(temp)).isEqualTo(volume);
        assertThat(FileKind.of(temp.resolve("nested").resolve("missing.txt"))).isEqualTo(volume);
        assertThat(FileKind.hasDosView(temp.resolve("nested"))).isEqualTo(Files.getFileStore(temp).supportsFileAttributeView("dos"));
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.files.FileKindVolumeTest.perVolumeFileStoreOverridesProviderViews()")
    @DisplayName("a volume with fewer views than its file system (a FAT32 stick on Windows) is judged by the volume: no protection is "
            + "chosen and no private folder is made on it")
    void aVolumeOverridesItsFileSystem() throws IOException {
        InMemoryFileSystem files = new InMemoryFileSystem(InMemoryFileSystem.ACL).withStoreViews(Set.of("basic", "dos"));
        Path target = existing(files, "/fat32").resolve("secrets");

        assertThat(FileKind.of(files)).isEqualTo(FileKind.ACL);
        assertThat(FileKind.of(target)).isEqualTo(FileKind.OTHER);
        assertThat(FileKind.hasDosView(target)).isTrue();
        assertThat(FileProtection.select(target, ignored -> new FileProtection.Acl(FilesFixtures.OWNER))).isEmpty();
        assertThat(FileModes.creation(target, FileModes.PRIVATE)).isEmpty();
        assertThatThrownBy(() -> PrivateFolder.ensure(target, ignored -> List.of()))
                .isInstanceOf(IOException.class).hasMessageContaining("neither POSIX permissions nor ACLs");
        assertThat(files.node(target)).isNull();
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.files.FilesGuardsAndKindBoundaryTest.fileKindFallsBackOnStoreIoExceptionAndMissingAllAncestors()")
    @DisplayName("when the store of a path cannot be read, or no folder above it exists, the kind and the DOS view are the file system's")
    void theFileSystemDecidesWhenTheVolumeCannotTell() {
        InMemoryFileSystem unreadable = new InMemoryFileSystem(InMemoryFileSystem.POSIX).withStoreViews(Set.of("acl"))
                .withUnreadableStore();
        Path existing = existing(unreadable, "/var/data");
        InMemoryFileSystem empty = new InMemoryFileSystem(InMemoryFileSystem.ACL).withStoreViews(Set.of("basic"));
        Path missing = empty.path("/ghost/file");
        InMemoryFileSystem withoutDos = new InMemoryFileSystem(Set.of("basic", "acl")).withStoreViews(Set.of("dos"));

        assertThat(FileKind.of(existing)).isEqualTo(FileKind.POSIX);
        assertThat(FileKind.hasDosView(existing)).isTrue();
        assertThat(FileKind.of(missing)).isEqualTo(FileKind.ACL);
        assertThat(FileKind.hasDosView(missing)).isTrue();
        assertThat(FileKind.hasDosView(withoutDos.path("/ghost"))).isFalse();
        assertThat(FileKind.hasDosView(existing(new InMemoryFileSystem(Set.of("basic", "acl")).withStoreViews(Set.of("dos"))
                .withUnreadableStore(), "/x"))).isFalse();
    }

    @Test
    @DisplayName("the DOS view of an existing path is the one of its volume, not of its file system, either way round")
    void theDosViewOfAVolume() {
        InMemoryFileSystem noDosVolume = new InMemoryFileSystem(InMemoryFileSystem.ACL).withStoreViews(Set.of("basic", "acl"));
        InMemoryFileSystem dosVolume = new InMemoryFileSystem(Set.of("basic", "posix")).withStoreViews(Set.of("basic", "dos"));
        InMemoryFileSystem unreadableWithDos = new InMemoryFileSystem(InMemoryFileSystem.ACL).withUnreadableStore();

        assertThat(FileKind.hasDosView(existing(noDosVolume, "/v"))).isFalse();
        assertThat(FileKind.hasDosView(existing(dosVolume, "/v"))).isTrue();
        assertThat(FileKind.hasDosView(existing(dosVolume, "/v").resolve("not-yet"))).isTrue();
        assertThat(FileKind.hasDosView(existing(unreadableWithDos, "/v"))).isTrue();
        assertThat(FileKind.hasDosView(noDosVolume)).isTrue();
        assertThat(FileKind.hasDosView(dosVolume)).isFalse();
    }
}
