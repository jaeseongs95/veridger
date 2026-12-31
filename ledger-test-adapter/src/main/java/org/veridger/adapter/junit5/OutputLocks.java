// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;

/**
 * The outputs that a run holds from before it clears them until after it has written them, so that no other run clears or
 * replaces them meanwhile. Each output has a lock file beside it, which is never removed: removing it would let two runs lock
 * two files of one name. The system releases the lock of a process that ends, so a lock file that is left does no harm.
 *
 * <p>An output whose lock file cannot be made or locked at all, such as on a file system without locks, is used without one:
 * that says nothing of another run.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class OutputLocks implements AutoCloseable {

    private static final System.Logger LOG = System.getLogger(OutputLocks.class.getName());

    private static final String ENDING = ".lock";

    /**
     * The lock files that this JVM holds. No second channel is opened on one of them, for on some systems closing any channel
     * of a file releases the locks that the process holds on it. Guarded by itself.
     */
    private static final Map<Path, OutputLocks> HELD = new HashMap<>();

    private final List<Path> files = new ArrayList<>();
    private final List<FileChannel> channels = new ArrayList<>();

    /**
     * Holds the outputs at {@code rawPaths}; a null or blank one is none, and a path that is given twice is held once.
     *
     * @throws IOException when another run holds one of them; then none is held
     */
    static OutputLocks hold(@Nullable String... rawPaths) throws IOException {
        OutputLocks locks = new OutputLocks();
        synchronized (HELD) {
            for (String rawPath : rawPaths) {
                if (rawPath != null && !rawPath.isBlank() && !locks.add(rawPath)) {
                    locks.close();
                    throw new IOException("another run is writing the output " + rawPath
                            + "; give each run that runs at the same time output paths of its own");
                }
            }
        }
        return locks;
    }

    /** Takes the lock of one output; false when another run has it. */
    private boolean add(String rawPath) {
        FileChannel channel = null;
        try {
            Path file = SafeFileWriter.besideOutput(rawPath, ENDING);
            OutputLocks holder = holderOf(file);
            if (holder != null) {
                return holder == this;
            }
            channel = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
            if (channel.tryLock() == null) {
                channel.close();
                return false;
            }
            channels.add(channel);
            files.add(file);
            HELD.put(file, this);
            return true;
        } catch (OverlappingFileLockException otherInThisJvm) {
            closeQuietly(channel);
            return false;
        } catch (IOException unlockable) {
            closeQuietly(channel);
            LOG.log(System.Logger.Level.WARNING, "the output " + rawPath + " cannot be kept from other runs: "
                    + unlockable.getMessage());
            return true;
        }
    }

    /** Who holds the lock file in this JVM, also under another spelling of its name; null when nobody does. */
    private static @Nullable OutputLocks holderOf(Path file) throws IOException {
        for (Map.Entry<Path, OutputLocks> held : HELD.entrySet()) {
            try {
                if (Files.isSameFile(held.getKey(), file)) {
                    return held.getValue();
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
