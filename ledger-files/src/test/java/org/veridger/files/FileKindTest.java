// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.testing.files.FaultFileSystem;
import org.veridger.testing.files.FaultFileSystem.Operation;
import org.veridger.testing.files.InMemoryFileSystem;

/** ARC-033: the attribute views of a file system decide its kind, per file system, per volume and per path. */
@VeridgerKind("UNIT")
class FileKindTest {

    private static Path existing(InMemoryFileSystem files, String name) {
        Path path = files.path(name);
        files.add(path, true);
        return path;
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2352")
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
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2351")
    @DisplayName("the kind of a path of the host is the kind of its volume, and a path that does not exist yet takes the kind of its "
            + "nearest existing folder")
    void theKindOfAPathOfTheHost(@TempDir Path temp) throws IOException {
        FileKind volume = FileKind.of(Files.getFileStore(temp));

        assertThat(FileKind.of(temp)).isEqualTo(volume);
        assertThat(FileKind.of(temp.resolve("nested").resolve("missing.txt"))).isEqualTo(volume);
        assertThat(FileKind.hasDosView(temp.resolve("nested"))).isEqualTo(Files.getFileStore(temp).supportsFileAttributeView("dos"));
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2286")
    @DisplayName("a volume with fewer views than its file system (a FAT32 stick on Windows) is judged by the volume: no protection is "
            + "chosen and no private folder is made on it")
    void aVolumeOverridesItsFileSystem() throws IOException {
        InMemoryFileSystem files = new InMemoryFileSystem(InMemoryFileSystem.ACL).withStoreViews(Set.of("basic", "dos"));
        Path target = existing(files, "/fat32").resolve("secrets");

        assertThat(files.supportedFileAttributeViews()).contains("acl");
        assertThat(FileKind.of(target)).isEqualTo(FileKind.OTHER);
        assertThat(FileKind.hasDosView(target)).isTrue();
        assertThat(FileProtection.select(target, ignored -> new FileProtection.Acl(FilesFixtures.OWNER))).isEmpty();
        assertThat(FileModes.creation(target, FileModes.PRIVATE)).isEmpty();
        assertThatThrownBy(() -> PrivateFolder.ensure(target, ignored -> List.of()))
                .isInstanceOf(IOException.class).hasMessageContaining("neither POSIX permissions nor ACLs");
        assertThat(files.node(target)).isNull();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7196")
    @Test
    @DisplayName("a store that cannot be read, or a path of which no part exists, is an error: the kind and the DOS view are never "
            + "taken from the file system as a whole, whatever views it has")
    void aVolumeThatCannotBeKnownIsAnError() {
        try (InMemoryFileSystem unreadableFs = new InMemoryFileSystem(InMemoryFileSystem.POSIX)
                .withStoreViews(Set.of("acl")).withUnreadableStore();
                InMemoryFileSystem missingFs = new InMemoryFileSystem(InMemoryFileSystem.ACL)
                        .withStoreViews(Set.of("basic")).withRelativePathsAsTheyAre()) {
            Path unreadable = existing(unreadableFs, "/var/data");
            // a path without a root of which no part exists: there is no folder whose volume could be asked
            Path missing = missingFs.path("ghost/file");

            for (Path path : List.of(unreadable, missing)) {
                assertThatThrownBy(() -> FileKind.of(path)).as("%s", path).isInstanceOf(IOException.class);
                assertThatThrownBy(() -> FileKind.hasDosView(path)).as("%s", path).isInstanceOf(IOException.class);
                assertThatThrownBy(() -> FileProtection.select(path, ignored -> new FileProtection.Acl(FilesFixtures.OWNER)))
                        .as("%s", path).isInstanceOf(IOException.class);
                assertThatThrownBy(() -> FileModes.creation(path, FileModes.PRIVATE)).as("%s", path).isInstanceOf(IOException.class);
            }
            assertThatThrownBy(() -> FileKind.of(missing)).isInstanceOf(NoSuchFileException.class)
                    .hasMessageContaining("no part of the path exists");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5918")
    @Test
    @DisplayName("the DOS view of an existing path is the one of its volume, not of its file system, either way round")
    void theDosViewOfAVolume() throws IOException {
        InMemoryFileSystem noDosVolume = new InMemoryFileSystem(InMemoryFileSystem.ACL).withStoreViews(Set.of("basic", "acl"));
        InMemoryFileSystem dosVolume = new InMemoryFileSystem(Set.of("basic", "posix")).withStoreViews(Set.of("basic", "dos"));

        assertThat(FileKind.hasDosView(existing(noDosVolume, "/v"))).isFalse();
        assertThat(FileKind.hasDosView(existing(dosVolume, "/v"))).isTrue();
        assertThat(FileKind.hasDosView(existing(dosVolume, "/v").resolve("not-yet"))).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7197")
    @Test
    @DisplayName("a part of the path that cannot be read is an error, not a missing part: the volume of a folder above it is never "
            + "taken in its place")
    void aPartThatCannotBeReadIsAnError(@TempDir Path temp) throws IOException {
        Path real = Files.createDirectory(temp.resolve("closed"));
        FaultFileSystem files = new FaultFileSystem(FileSystems.getDefault()).failing(Operation.READ_ATTRIBUTES, real::equals);
        Path closed = files.wrap(real);

        for (Path path : List.of(closed, closed.resolve("missing.txt"))) {
            assertThatThrownBy(() -> FileKind.of(path)).as("%s", path).isInstanceOf(IOException.class)
                    .isNotInstanceOf(NoSuchFileException.class).hasMessageContaining("simulated");
            assertThatThrownBy(() -> FileKind.hasDosView(path)).as("%s", path).isInstanceOf(IOException.class)
                    .hasMessageContaining("simulated");
        }
        assertThat(FileKind.of(files.wrap(temp))).as("a readable part is still known").isEqualTo(FileKind.of(temp));
    }
}
