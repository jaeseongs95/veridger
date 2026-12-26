// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.attachment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystem;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.nio.file.spi.FileSystemProvider;
import java.util.Random;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.client.ClientErrorCode;
import org.veridger.commandline.UsageException;
import org.veridger.domain.rule.TransferLimits;
import org.veridger.domain.value.Sha256;

/** Boundary, multi-chunk, concurrent-modification, and unreadable-stream tests for {@link PreparedFile}. */
@VeridgerKind("UNIT")
class PreparedFileBoundaryTest {

    @TempDir
    Path tmp;

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6246")
    @Test
    @DisplayName("measures a multi-chunk file and falls back to application/octet-stream for unknown extensions")
    void measuresMultiChunkFileWithUnknownExtension() throws IOException {
        byte[] content = new byte[TransferLimits.CHUNK_BYTES + 17];
        new Random(19).nextBytes(content);
        Path file = Files.write(tmp.resolve("evidence.veridgerunknownext"), content);

        PreparedFile prepared = PreparedFile.of(file, null);

        assertThat(prepared.fileName()).isEqualTo("evidence.veridgerunknownext");
        assertThat(prepared.size()).isEqualTo(content.length);
        assertThat(prepared.sha256()).isEqualTo(Sha256.ofBytes(content).hex());
        assertThat(prepared.mediaType()).isEqualTo("application/octet-stream");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6247")
    @Test
    @DisplayName("falls back to path string when a regular file path has no file name component")
    void fallsBackToPathStringWhenFileNameIsNull() throws IOException {
        byte[] bytes = "abc".getBytes(StandardCharsets.UTF_8);
        BasicFileAttributes stable = regularAttributes(bytes.length, FileTime.fromMillis(1000L));
        Path file = mockedFile(stable, stable, bytes);
        when(file.getFileName()).thenReturn(null);

        PreparedFile prepared = PreparedFile.of(file, null);

        assertThat(prepared.fileName()).isEqualTo(file.toString());
        assertThat(prepared.size()).isEqualTo(bytes.length);
        assertThat(prepared.sha256()).isEqualTo(Sha256.ofBytes(bytes).hex());
        assertThat(prepared.mediaType()).isEqualTo("application/octet-stream");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6248")
    @Test
    @DisplayName("rejects a file whose input stream fails with IOException during measurement, keeping the failure as the cause")
    void rejectsUnreadableInputStreamDuringHashPass() throws IOException {
        FileSystemProvider provider = mock(FileSystemProvider.class);
        FileSystem fileSystem = mock(FileSystem.class);
        Path file = mock(Path.class);
        BasicFileAttributes attrs = regularAttributes(10L, FileTime.fromMillis(1000L));
        when(file.getFileSystem()).thenReturn(fileSystem);
        when(file.toAbsolutePath()).thenReturn(file);
        when(fileSystem.provider()).thenReturn(provider);
        when(provider.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS)).thenReturn(attrs);
        IOException readFailure = new IOException("read failure");
        when(provider.newFileChannel(any(), any())).thenThrow(readFailure);

        assertThatThrownBy(() -> PreparedFile.measure(file))
                .isInstanceOfSatisfying(UsageException.class, failure -> {
                    assertThat(failure.code()).isEqualTo(ClientErrorCode.ATTACHMENTS_FILE_INVALID);
                    assertThat(failure.arguments()).containsExactly(file.toString(), "IOException");
                    assertThat(failure.getCause()).isSameAs(readFailure);
                });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6249")
    @Test
    @DisplayName("rejects a file whose byte count, attribute size, or modification time changes while being read")
    void rejectsFileModifiedDuringRead() throws IOException {
        byte[] fiveBytes = "12345".getBytes(StandardCharsets.UTF_8);
        FileTime t1 = FileTime.fromMillis(1000L);
        FileTime t2 = FileTime.fromMillis(2000L);

        // the opened file does not have the size of the one that was looked at
        Path shortRead = mockedFile(regularAttributes(10L, t1), regularAttributes(10L, t1), fiveBytes);
        assertRefused(shortRead, "changed since it was checked");

        // after.size() differs from before.size() even though count == before.size()
        Path sizeGrew = mockedFile(regularAttributes(5L, t1), regularAttributes(8L, t1), fiveBytes);
        assertRefused(sizeGrew, "changed while being read");

        // after.lastModifiedTime() differs from before.lastModifiedTime()
        Path timestampChanged = mockedFile(regularAttributes(5L, t1), regularAttributes(5L, t2), fiveBytes);
        assertRefused(timestampChanged, "changed while being read");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7169")
    @Test
    @DisplayName("a file that takes the place of the measured one before it is opened is refused, though it has the same size")
    void rejectsFileSwappedBeforeTheOpen() throws IOException {
        byte[] bytes = "12345".getBytes(StandardCharsets.UTF_8);
        BasicFileAttributes first = regularAttributes(5L, FileTime.fromMillis(1000L));
        BasicFileAttributes other = regularAttributes(5L, FileTime.fromMillis(2000L));
        Path file = mockedFile(first, first, bytes);
        when(file.getFileSystem().provider().readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS))
                .thenReturn(first, other);

        assertRefused(file, "changed since it was checked");
    }

    private static void assertRefused(Path file, String reason) {
        assertThatThrownBy(() -> PreparedFile.measure(file))
                .isInstanceOfSatisfying(UsageException.class, failure -> {
                    assertThat(failure.code()).isEqualTo(ClientErrorCode.ATTACHMENTS_FILE_INVALID);
                    assertThat(failure.arguments()).containsExactly(file.toString(), reason);
                });
    }

    /** A file that reads as {@code before} until it is open and as {@code after} once it was read. */
    private Path mockedFile(BasicFileAttributes before, BasicFileAttributes after, byte[] content) throws IOException {
        Path real = Files.write(Files.createTempFile(tmp, "content", null), content);
        FileSystemProvider provider = mock(FileSystemProvider.class);
        FileSystem fileSystem = mock(FileSystem.class);
        Path file = mock(Path.class);
        when(file.getFileSystem()).thenReturn(fileSystem);
        // a path without a parent: the folders above it are none, so only the file itself is looked at
        when(file.toAbsolutePath()).thenReturn(file);
        when(fileSystem.provider()).thenReturn(provider);
        when(provider.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS)).thenReturn(before, before, after);
        when(provider.newFileChannel(any(), any())).thenAnswer(_ -> FileChannel.open(real));
        return file;
    }

    private static BasicFileAttributes regularAttributes(long size, FileTime modifiedTime) {
        BasicFileAttributes attributes = mock(BasicFileAttributes.class);
        when(attributes.isRegularFile()).thenReturn(true);
        // this file system tells its files apart itself, so the kernel is not asked about a path that is a mock
        when(attributes.fileKey()).thenReturn("the file");
        when(attributes.size()).thenReturn(size);
        when(attributes.lastModifiedTime()).thenReturn(modifiedTime);
        return attributes;
    }
}
