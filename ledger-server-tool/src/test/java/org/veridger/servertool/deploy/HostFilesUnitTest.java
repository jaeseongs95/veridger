// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.UserPrincipalNotFoundException;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.commandline.FailureException;
import org.veridger.files.FileKind;
import org.veridger.servertool.ServerErrorCode;
import org.veridger.testing.files.InMemoryFileSystem;

/**
 * Unit tests for {@link HostFiles} covering view checks, missing-path save, product jar copying, and failure formatting.
 */
@VeridgerKind("UNIT")
class HostFilesUnitTest {

    @TempDir
    Path tempDir;

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6309")
    @Test
    @DisplayName("HFL-01 requireKind, save(missing), copyProduct, and failure formatting cover all host-file helper paths")
    void hostFilesHelpersAndFailureFormatting() throws IOException {
        HostFiles hostFiles = new HostFiles(new DeployFiles());

        // requireKind succeeds for the kind of the volume of the host and fails with HOST_UNSUPPORTED, naming the kind, for the other
        FileKind kind = FileKind.of(tempDir);
        hostFiles.requireKind(List.of(tempDir), kind);
        FileKind other = kind == FileKind.POSIX ? FileKind.ACL : FileKind.POSIX;
        assertThatThrownBy(() -> hostFiles.requireKind(List.of(tempDir), other))
                .isInstanceOfSatisfying(FailureException.class, e -> {
                    assertThat(e.code()).isEqualTo(ServerErrorCode.HOST_UNSUPPORTED);
                    assertThat(e.arguments()).containsExactly(other.name().toLowerCase(java.util.Locale.ROOT));
                });

        // every folder is judged by its own volume: one folder on a volume without POSIX permissions refuses the host, even when
        // the file system and the other folders have them
        try (InMemoryFileSystem files = new InMemoryFileSystem(InMemoryFileSystem.POSIX);
                InMemoryFileSystem stick = new InMemoryFileSystem(InMemoryFileSystem.POSIX).withStoreViews(InMemoryFileSystem.DOS_ONLY)) {
            Path posixFolder = files.path("/opt/veridger");
            files.add(posixFolder, true);
            Path stickFolder = stick.path("/mnt/stick");
            stick.add(stickFolder, true);
            hostFiles.requireKind(List.of(posixFolder, posixFolder.resolve("not-yet")), FileKind.POSIX);
            assertThatThrownBy(() -> hostFiles.requireKind(List.of(posixFolder, stickFolder), FileKind.POSIX))
                    .isInstanceOfSatisfying(FailureException.class, e -> assertThat(e.code()).isEqualTo(ServerErrorCode.HOST_UNSUPPORTED));
        }

        // save(missing) returns Optional.empty()
        assertThat(hostFiles.save(tempDir.resolve("does-not-exist"))).isEmpty();

        // copyProduct copies the product jars + driver jar; a release without the server tool leaves none of another release
        Path jars = Files.createDirectories(tempDir.resolve("jars"));
        Files.writeString(jars.resolve(DeployLayout.CLI_JAR), "cli");
        Files.writeString(jars.resolve(DeployLayout.MCP_JAR), "mcp");
        Files.writeString(jars.resolve(DeployLayout.ADMIN_JAR), "admin");
        Path driver = tempDir.resolve("postgresql-42.jar");
        Files.writeString(driver, "driver");
        Path lib = tempDir.resolve("out/lib");
        Path drivers = tempDir.resolve("out/drivers");
        hostFiles.copyProduct(jars, driver, lib, drivers);
        assertThat(Files.readString(lib.resolve(DeployLayout.CLI_JAR))).isEqualTo("cli");
        assertThat(Files.readString(lib.resolve(DeployLayout.MCP_JAR))).isEqualTo("mcp");
        assertThat(Files.readString(lib.resolve(DeployLayout.ADMIN_JAR))).isEqualTo("admin");
        assertThat(Files.readString(drivers.resolve("postgresql-42.jar"))).isEqualTo("driver");
        assertThat(DeployLayout.serverCommands(lib)).isEqualTo(lib.resolve(DeployLayout.CLI_JAR));
        Files.writeString(jars.resolve(DeployLayout.SERVER_TOOL_JAR), "server tool");
        hostFiles.copyProduct(jars, driver, lib, drivers);
        assertThat(DeployLayout.serverCommands(lib)).isEqualTo(lib.resolve(DeployLayout.SERVER_TOOL_JAR)).hasContent("server tool");
        Files.delete(jars.resolve(DeployLayout.SERVER_TOOL_JAR));
        hostFiles.copyProduct(jars, driver, lib, drivers);
        assertThat(lib.resolve(DeployLayout.SERVER_TOOL_JAR)).doesNotExist();

        // failure(IOException) formats every branch cleanly without leaking exception message text
        FailureException backupDiffers = HostFiles.failure(
                new DeployFiles.BackupDiffersException(Path.of("a.conf"), Path.of("a.conf.backup")));
        assertThat(backupDiffers.code()).isEqualTo(ServerErrorCode.HOST_FAILED);
        assertThat(backupDiffers.arguments()).containsExactly("a.conf and a.conf.backup", "BackupDiffersException");

        FailureException fsWithFile = HostFiles.failure(new FileSystemException("/etc/x", null, "secret detail"));
        assertThat(fsWithFile.arguments()).containsExactly("/etc/x", "FileSystemException");

        FailureException fsNoFile = HostFiles.failure(new FileSystemException(null, null, "secret detail"));
        assertThat(fsNoFile.arguments()).containsExactly("-", "FileSystemException");

        FailureException missingUser = HostFiles.failure(new UserPrincipalNotFoundException("veridger-svc"));
        assertThat(missingUser.arguments()).containsExactly("veridger-svc", "UserPrincipalNotFoundException");

        FailureException genericIo = HostFiles.failure(new IOException("internal path detail"));
        assertThat(genericIo.arguments()).containsExactly("-", "IOException");
    }
}
