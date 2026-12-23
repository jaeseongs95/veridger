// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Objects;

/**
 * {@link AutoCloseable} guard for a temporary file created during an atomic write or external command step: deletes the
 * file on close unless {@link #moved()} was called. Used with {@code try-with-resources} so any cleanup
 * {@link IOException} is attached to a primary failure as a suppressed exception instead of overwriting it.
 */
public final class TemporaryFile implements AutoCloseable {

    @FunctionalInterface
    interface Deleter {
        void deleteIfExists(Path path) throws IOException;
    }

    private final Path path;
    private final Deleter deleter;
    private boolean moved;

    public TemporaryFile(Path path) {
        this(path, Files::deleteIfExists);
    }

    TemporaryFile(Path path, Deleter deleter) {
        this.path = Objects.requireNonNull(path, "path");
        this.deleter = Objects.requireNonNull(deleter, "deleter");
    }

    public Path path() {
        return path;
    }

    /**
     * Writes all of {@code bytes} into the temporary file (which must exist; a link in its place is not followed) and forces
     * them to the storage device, so that a following atomic move publishes complete contents.
     */
    public void writeDurably(byte[] bytes) throws IOException {
        try (FileChannel channel = FileChannel.open(path, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
            ByteBuffer buffer = ByteBuffer.wrap(bytes);
            long unwritten = buffer.remaining();
            while (unwritten > 0) {
                unwritten -= channel.write(buffer);
            }
            channel.force(true);
        }
    }

    public void moved() {
        moved = true;
    }

    @Override
    public void close() throws IOException {
        if (!moved) {
            deleter.deleteIfExists(path);
        }
    }
}
