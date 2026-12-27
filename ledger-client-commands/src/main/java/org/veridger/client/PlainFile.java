// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.FileSystemException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.files.PathGuards;
import org.veridger.files.PinnedDirectory;

/**
 * What tells one plain regular file from another one, and from a later state of itself: its key
 * ({@link PinnedDirectory#fileKey}), the times of its creation and last change, and its size. A file that is read more than once, or read after it was
 * checked, is opened through the first look at it ({@link #open}), so a file swapped in between never gives its bytes.
 */
public record PlainFile(@Nullable Object fileKey, FileTime createdAt, FileTime changedAt, long size) {

    /**
     * Looks at {@code file} without following a link: every folder above it must be a plain folder and the file itself a regular
     * file.
     */
    public static PlainFile inspect(Path file) throws IOException {
        PathGuards.requireNoLinkAncestors(file);
        BasicFileAttributes attributes = PathGuards.requireNotLink(file);
        if (!attributes.isRegularFile()) {
            throw new FileSystemException(file.toString(), null, "not a regular file");
        }
        return new PlainFile(PinnedDirectory.fileKey(file, attributes), attributes.creationTime(), attributes.lastModifiedTime(),
                attributes.size());
    }

    /**
     * Opens {@code file} for reading without following a link and looks at it again once it is open: a file, or a folder above it,
     * that is not the one of this look is refused.
     */
    public FileChannel open(Path file) throws IOException {
        return checked(FileChannel.open(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS), channel -> {
            if (!equals(inspect(file)) || channel.size() != size) {
                throw new FileSystemException(file.toString(), null, "changed since it was checked");
            }
        });
    }

    /** What an open channel has to pass before it is handed out. */
    @FunctionalInterface
    interface Check {

        void require(FileChannel channel) throws IOException;
    }

    /**
     * The channel once it passed {@code check}. It is closed when the check ends any other way, an {@link Error} included, and a
     * failure to close it is kept as a suppressed exception of what stopped the check.
     */
    static FileChannel checked(FileChannel channel, Check check) throws IOException {
        try (Pending opened = new Pending(channel)) {
            check.require(channel);
            return opened.pass();
        }
    }

    /** An open channel that is still being checked: closed unless it passed. */
    @RequiredArgsConstructor
    private static final class Pending implements AutoCloseable {

        private final FileChannel channel;
        private boolean passed;

        FileChannel pass() {
            passed = true;
            return channel;
        }

        @Override
        public void close() throws IOException {
            if (!passed) {
                channel.close();
            }
        }
    }
}
