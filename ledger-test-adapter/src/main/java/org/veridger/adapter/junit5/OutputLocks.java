// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;

/**
 * The outputs that a run holds from before it clears them until after it has written them, so that no other run clears or
 * replaces them meanwhile. Each output has a lock file beside it, which is never removed: removing it would let two runs lock
 * two files of one name. The system releases the lock of a process that ends, so a lock file that is left does no harm.
 *
 * <p>An output whose lock file cannot be made or opened is refused: whether another run has it cannot be told then. Only on a
 * file system that cannot lock a file at all is the output used without a lock: that says nothing of another run.
 *
 * <p>An output whose path is refused for its text alone ({@link SafeFileWriter.UnusablePathException}) takes no lock either:
 * no run writes or clears anything through it, and the write of it fails with the reason.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class OutputLocks implements AutoCloseable {

    private static final System.Logger LOG = System.getLogger(OutputLocks.class.getName());

    private static final String ENDING = ".lock";

    /**
     * The lock files that this JVM holds. No second channel is opened on one of them, for on some systems closing any channel
     * of a file releases the locks that the process holds on it. Guarded by itself.
     */
    private static final Set<Path> HELD = new HashSet<>();

    private final List<Path> files = new ArrayList<>();
    private final List<FileChannel> channels = new ArrayList<>();

    /**
     * Holds the outputs at {@code rawPaths}; a null or blank one is none, and a path that is given twice is held once.
     *
     * @throws IOException when another run holds one of them, or the lock file of one cannot be made or opened; then none is
     *         held
     */
    static OutputLocks hold(@Nullable String... rawPaths) throws IOException {
        OutputLocks locks = new OutputLocks();
        synchronized (HELD) {
            boolean all = false;
            try {
                for (String rawPath : rawPaths) {
                    if (rawPath != null && !rawPath.isBlank() && !locks.add(rawPath)) {
                        throw new IOException("another run is writing the output " + rawPath
                                + "; give each run that runs at the same time output paths of its own");
                    }
                }
                all = true;
            } finally {
                if (!all) {
                    locks.close();
                }
            }
        }
        return locks;
    }

    /** Takes the lock of one output; false when another run has it. */
    private boolean add(String rawPath) throws IOException {
        Path file;
        FileChannel channel;
        try {
            file = SafeFileWriter.besideOutput(rawPath, ENDING);
            Path held = heldAs(file);
            if (held != null) {
                return files.contains(held);
            }
            channel = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
        } catch (SafeFileWriter.UnusablePathException unusable) {
            LOG.log(System.Logger.Level.DEBUG, "nothing to keep from other runs at " + rawPath + ": " + unusable.getMessage());
            return true;
        } catch (IOException refused) {
            String reason = refused instanceof AccessDeniedException denied
                    ? "access is denied to " + denied.getFile() : refused.getMessage();
            throw new IOException("the output " + rawPath + " cannot be kept from other runs: " + reason
                    + "; give it a path in a folder that the run can write, where " + rawPath + ENDING
                    + " is a file that the run can write or does not exist", refused);
        }
        FileLock lock;
        try {
            lock = channel.tryLock();
        } catch (OverlappingFileLockException otherInThisJvm) {
            closeQuietly(channel);
            return false;
        } catch (IOException noLocks) {
            closeQuietly(channel);
            LOG.log(System.Logger.Level.WARNING, "the output " + rawPath + " cannot be kept from other runs: "
                    + noLocks.getMessage());
            return true;
        }
        if (lock == null) {
            closeQuietly(channel);
            return false;
        }
        channels.add(channel);
        files.add(file);
        HELD.add(file);
        return true;
    }

    /** The name under which this JVM holds the lock file, which may be spelled otherwise; null when it does not hold it. */
    private static @Nullable Path heldAs(Path file) throws IOException {
        for (Path held : HELD) {
            try {
                if (Files.isSameFile(held, file)) {
                    return held;
                }
            } catch (NoSuchFileException absent) {
                LOG.log(System.Logger.Level.DEBUG, "not one file, for one of the two is not there: " + absent.getFile());
            }
        }
        return null;
    }

    private static void closeQuietly(@Nullable FileChannel channel) {
        if (channel == null) {
            return;
        }
        try {
            channel.close();
        } catch (IOException unclosed) {
            LOG.log(System.Logger.Level.WARNING, "failed to close a lock file: " + unclosed.getMessage());
        }
    }

    @Override
    public void close() {
        synchronized (HELD) {
            files.forEach(HELD::remove);
            channels.forEach(OutputLocks::closeQuietly);
            files.clear();
            channels.clear();
        }
    }
}
