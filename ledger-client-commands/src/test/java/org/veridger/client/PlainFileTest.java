// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.testing.DirectoryLinks;

@VeridgerKind("UNIT")
class PlainFileTest {

    @TempDir
    Path tmp;

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7162")
    @Test
    @DisplayName("the file that was looked at is opened and gives its bytes")
    void opensTheFileThatWasLookedAt() throws IOException {
        Path file = Files.write(tmp.resolve("a.bin"), new byte[] {1, 2, 3});

        try (FileChannel channel = PlainFile.inspect(file).open(file)) {
            ByteBuffer read = ByteBuffer.allocate(8);
            assertThat(channel.read(read)).isEqualTo(3);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7163")
    @Test
    @DisplayName("another file of the same size that took the place of the one that was looked at is refused")
    void refusesAFileSwappedInBetween() throws IOException {
        Path file = Files.write(tmp.resolve("a.bin"), new byte[] {1, 2, 3});
        PlainFile seen = PlainFile.inspect(file);
        Path other = Files.write(tmp.resolve("b.bin"), new byte[] {4, 5, 6});
        Files.setLastModifiedTime(other, FileTime.from(Instant.parse("2020-01-01T00:00:00Z")));
        Files.move(other, file, StandardCopyOption.REPLACE_EXISTING);

        assertThatThrownBy(() -> openAndClose(seen, file)).isInstanceOf(FileSystemException.class)
                .hasMessageContaining("changed since it was checked");
        // the refused channel is closed: Windows would not delete a file that is still open
        Files.delete(file);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7164")
    @Test
    @DisplayName("another file with the size and all the times of the one that was looked at is refused")
    void refusesAFileWithTheSameSizeAndTimes() throws IOException {
        Path file = Files.write(tmp.resolve("a.bin"), new byte[] {1, 2, 3});
        FileTime time = FileTime.from(Instant.parse("2020-01-01T00:00:00Z"));
        Files.getFileAttributeView(file, BasicFileAttributeView.class).setTimes(time, time, time);
        PlainFile seen = PlainFile.inspect(file);
        Path other = Files.write(tmp.resolve("b.bin"), new byte[] {4, 5, 6});
        Files.move(file, tmp.resolve("away.bin"));
        Files.move(other, file);
        Files.getFileAttributeView(file, BasicFileAttributeView.class).setTimes(time, time, time);

        // Linux keeps the time of creation itself; there it differs as well
        assertThat(PlainFile.inspect(file)).usingRecursiveComparison().ignoringFields("fileKey", "createdAt").isEqualTo(seen);
        assertThatThrownBy(() -> openAndClose(seen, file)).isInstanceOf(FileSystemException.class)
                .hasMessageContaining("changed since it was checked");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7165")
    @Test
    @DisplayName("a folder above the file that became a link is refused, though the file behind it is the same one")
    void refusesAnAncestorThatBecameALink() throws IOException {
        Path folder = Files.createDirectory(tmp.resolve("folder"));
        Path file = Files.write(folder.resolve("a.bin"), new byte[] {1});
        PlainFile seen = PlainFile.inspect(file);
        Path moved = Files.move(folder, tmp.resolve("moved"));
        DirectoryLinks.createDirectoryLink(folder, moved);

        assertThatThrownBy(() -> openAndClose(seen, file)).isInstanceOf(IOException.class);
        assertThatThrownBy(() -> PlainFile.inspect(file)).isInstanceOf(IOException.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEW-d13-1")
    @Test
    @DisplayName("the channel is closed when an Error stops the check of the opened file")
    void closesTheChannelAfterAnError() throws IOException {
        Path file = Files.write(tmp.resolve("a.bin"), new byte[] {1});
        AssertionError stopped = new AssertionError("stopped");

        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ)) {
            assertThatThrownBy(() -> PlainFile.checked(channel, _ -> {
                throw stopped;
            })).isSameAs(stopped);
            assertThat(channel.isOpen()).isFalse();
        }
    }

    private static void openAndClose(PlainFile seen, Path file) throws IOException {
        seen.open(file).close();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7166")
    @Test
    @DisplayName("a folder and a link are no plain file")
    void refusesFoldersAndLinks() throws IOException {
        Path folder = Files.createDirectory(tmp.resolve("folder"));
        Path link = tmp.resolve("link");
        DirectoryLinks.createDirectoryLink(link, folder);

        assertThatThrownBy(() -> PlainFile.inspect(folder)).isInstanceOf(FileSystemException.class)
                .hasMessageContaining("not a regular file");
        assertThatThrownBy(() -> PlainFile.inspect(link)).isInstanceOf(IOException.class);
    }
}
