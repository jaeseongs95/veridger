// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Set;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.attachment.PrivateFiles;
import org.veridger.application.support.ServiceAccounts;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.testing.files.FaultFileSystem;

/**
 * REM-010: {@code PrivateFiles.settle} (the settlement of a path the product has just created, before bytes are written) looks at
 * the protection the file system really gave the new path, and refuses what is still exposed with ARTIFACT_STORAGE_UNSAFE. The
 * file system is a POSIX one here (the folder of the test); a file system with ACLs only is settled by replacing the inherited
 * ACL, which is the case of {@code FileProtectionTest}.
 */
@VeridgerKind("UNIT")
class PrivateFilesSettleTest {

    private static final Set<PosixFilePermission> LOOSE = PosixFilePermissions.fromString("rw-rw-rw-");

    private static PrivateFiles creatingWithLooseFiles() {
        return new PrivateFiles(ServiceAccounts.DEFAULT) {
            @Override
            public FileAttribute<?>[] attributesFor(Path near, boolean directory) {
                if (directory) {
                    return super.attributesFor(near, true);
                }
                return new FileAttribute<?>[] {PosixFilePermissions.asFileAttribute(LOOSE)};
            }
        };
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1104")
    @Test
    @DisplayName("REM-010: a newly created file that the file system left exposed is refused with ARTIFACT_STORAGE_UNSAFE, one made private is accepted")
    void anExposedNewFileIsRefusedAndAPrivateOneIsAccepted(@TempDir Path temp) throws IOException {
        Assumptions.assumeTrue(temp.getFileSystem().supportedFileAttributeViews().contains("posix"),
                "POSIX file system test");
        Path probe = Files.createFile(temp.resolve("probe"), PosixFilePermissions.asFileAttribute(LOOSE));
        Assumptions.assumeTrue(Files.getPosixFilePermissions(probe).stream()
                .anyMatch(permission -> permission.name().startsWith("GROUP") || permission.name().startsWith("OTHERS")),
                "the umask of the process removes the group and other bits of a new file");

        Path exposed = temp.resolve("exposed.bin");
        assertThatThrownBy(() -> creatingWithLooseFiles().createFile(exposed)).isInstanceOfSatisfying(
                InfrastructureException.class, failure -> {
                    assertThat(failure.code()).isEqualTo(InfrastructureCode.ARTIFACT_STORAGE_UNSAFE);
                    assertThat(failure.args().getFirst()).contains("newly created path is exposed");
                });

        Path normal = temp.resolve("normal.bin");
        new PrivateFiles(ServiceAccounts.DEFAULT).createFile(normal);
        assertThat(Files.getPosixFilePermissions(normal)).isEqualTo(PosixFilePermissions.fromString("rw-------"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7099")
    @Test
    @DisplayName("a new file or folder that stays readable by another account is deleted again, so the next request cannot take it for "
            + "one that was there; a file that was there is opened as it is")
    void anExposedNewPathIsNotLeftBehind(@TempDir Path temp) throws IOException {
        Path file = temp.resolve("exposed.bin");
        Path folder = temp.resolve("exposed");
        FaultFileSystem exposing = new FaultFileSystem(FileSystems.getDefault())
                .exposed(path -> path.equals(file) || path.equals(folder));
        PrivateFiles files = new PrivateFiles(ServiceAccounts.DEFAULT);
        for (ThrowingCallable refused : new ThrowingCallable[] {() -> files.createFile(exposing.wrap(file)),
                () -> files.openReadWrite(exposing.wrap(file)).close(), () -> files.openReadWrite(exposing.wrap(file)).close(),
                () -> files.ensureDirectory(exposing.wrap(folder))}) {
            assertThatThrownBy(refused).isInstanceOfSatisfying(InfrastructureException.class, failure -> {
                assertThat(failure.code()).isEqualTo(InfrastructureCode.ARTIFACT_STORAGE_UNSAFE);
                assertThat(failure.args().getFirst()).contains("newly created path is exposed");
            });
            assertThat(file).doesNotExist();
            assertThat(folder).doesNotExist();
        }
        assertThat(exposing.fileChannels()).hasSize(3).noneMatch(FileChannel::isOpen);

        Files.writeString(file, "stored");
        try (FileChannel channel = files.openReadWrite(exposing.wrap(file))) {
            assertThat(channel.size()).isEqualTo(6);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1105")
    @Test
    @DisplayName("REM-010: the file that is opened to be written for the first time is settled as well: an exposed new one is refused and the channel is closed")
    void anExposedFileOpenedForTheFirstTimeIsRefused(@TempDir Path temp) throws IOException {
        Assumptions.assumeTrue(temp.getFileSystem().supportedFileAttributeViews().contains("posix"),
                "POSIX file system test");
        Path probe = Files.createFile(temp.resolve("probe"), PosixFilePermissions.asFileAttribute(LOOSE));
        Assumptions.assumeTrue(Files.getPosixFilePermissions(probe).stream()
                .anyMatch(permission -> permission.name().startsWith("GROUP") || permission.name().startsWith("OTHERS")),
                "the umask of the process removes the group and other bits of a new file");

        Path exposed = temp.resolve("opened.bin");
        assertThatThrownBy(() -> {
            try (var ignored = creatingWithLooseFiles().openReadWrite(exposed)) {
                assertThat(ignored.isOpen()).isTrue();
            }
        }).isInstanceOfSatisfying(
                InfrastructureException.class,
                failure -> assertThat(failure.code()).isEqualTo(InfrastructureCode.ARTIFACT_STORAGE_UNSAFE));

        Path normal = temp.resolve("opened-private.bin");
        try (var channel = new PrivateFiles(ServiceAccounts.DEFAULT).openReadWrite(normal)) {
            assertThat(channel.isOpen()).isTrue();
        }
        assertThat(Files.getPosixFilePermissions(normal)).isEqualTo(PosixFilePermissions.fromString("rw-------"));
    }
}
