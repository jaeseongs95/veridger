// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.testing.files.InMemoryFileSystem;

/** The failures of the directory stream boundary, with a stream that fails where a test asks for it, so on every host. */
class SecureDirectoryStreamPinnedDirectoryTest {

    /** The stream of paths as a type of its own, which a proxy can implement. */
    private interface PathStream extends SecureDirectoryStream<Path> {
    }

    /** A stream of the folder with the attributes {@code folder}, in which only the temporary file of a write is there. */
    private static final class FailingStream {

        private final BasicFileAttributes folder;
        private final BasicFileAttributes file;
        private final List<String> calls = new ArrayList<>();
        private Throwable openFailure = new IOException("simulated WRITE failure");
        private boolean closeFails;

        FailingStream(BasicFileAttributes folder, BasicFileAttributes file) {
            this.folder = folder;
            this.file = file;
        }

        SecureDirectoryStream<Path> stream() {
            return (PathStream) Proxy.newProxyInstance(FailingStream.class.getClassLoader(),
                    new Class<?>[] {PathStream.class}, (_, method, args) -> {
                        String called = method.getName();
                        calls.add(called);
                        if ("getFileAttributeView".equals(called)) {
                            return args.length == 1 ? new View(folder)
                                    : new View(args[0].toString().startsWith(".pinned-") ? file : null);
                        } else if ("newByteChannel".equals(called)) {
                            throw openFailure;
                        } else if ("deleteFile".equals(called)) {
                            throw new IOException("simulated DELETE failure");
                        } else if ("close".equals(called) && closeFails) {
                            throw new IOException("simulated CLOSE failure");
                        } else if ("close".equals(called)) {
                            return null;
                        }
                        throw new UnsupportedOperationException(called);
                    });
        }
    }

    /** The view of one entry; no attributes when the entry is not there. */
    private record View(@Nullable BasicFileAttributes attributes) implements BasicFileAttributeView {

        @Override
        public String name() {
            return "basic";
        }

        @Override
        public BasicFileAttributes readAttributes() throws IOException {
            if (attributes == null) {
                throw new NoSuchFileException("child");
            }
            return attributes;
        }

        @Override
        public void setTimes(@Nullable FileTime modified, @Nullable FileTime accessed, @Nullable FileTime created) {
            throw new UnsupportedOperationException("setTimes");
        }
    }

    private static BasicFileAttributes attributes(Path path) throws IOException {
        return Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
    }

    private static InMemoryFileSystem folderAndFile() {
        InMemoryFileSystem files = new InMemoryFileSystem(InMemoryFileSystem.POSIX);
        files.add(files.path("/"), true);
        files.add(files.path("/pinned"), true).fileKey = "pinned";
        files.add(files.path("/file"), false);
        return files;
    }

    @Test
    @DisplayName("a write that stops with an Error or an I/O failure is told as it is, and the failure to delete the temporary file is "
            + "kept as suppressed")
    void aFailureToCleanUpIsKept() throws IOException {
        try (InMemoryFileSystem files = folderAndFile()) {
            Path folder = files.path("/pinned");
            FailingStream failing = new FailingStream(attributes(folder), attributes(files.path("/file")));
            try (PinnedDirectory pinned = SecureDirectoryStreamPinnedDirectory.create(folder, attributes(folder), failing.stream())) {
                for (Throwable stopped : new Throwable[] {new IOException("disk full"), new LinkageError("broken")}) {
                    failing.openFailure = stopped;
                    assertThatThrownBy(() -> pinned.writeAtomic("target.txt", new byte[] {1})).isSameAs(stopped)
                            .satisfies(failure -> assertThat(failure.getSuppressed()).extracting(Throwable::getMessage)
                                    .containsExactly("simulated DELETE failure"));
                }
            }
            assertThat(failing.calls).filteredOn("close"::equals).hasSize(1);
        }
    }

    @Test
    @DisplayName("a stream that is not the expected folder is closed, and the refusal keeps the failure to close it as suppressed")
    void aRefusedStreamIsClosed() throws IOException {
        try (InMemoryFileSystem files = folderAndFile()) {
            Path folder = files.path("/pinned");
            FailingStream failing = new FailingStream(attributes(files.path("/file")), attributes(files.path("/file")));
            failing.closeFails = true;
            assertThatThrownBy(() -> {
                try (PinnedDirectory opened = SecureDirectoryStreamPinnedDirectory.create(folder, attributes(folder), failing.stream())) {
                    throw new AssertionError("expected open to fail for " + opened.path());
                }
            }).isInstanceOf(FileSystemException.class).hasMessageContaining("not a directory")
                    .satisfies(failure -> assertThat(failure.getSuppressed()).extracting(Throwable::getMessage)
                            .containsExactly("simulated CLOSE failure"));
        }
    }
}
