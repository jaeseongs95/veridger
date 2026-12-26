// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Comparator;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import lombok.AccessLevel;
import lombok.Getter;
import org.jspecify.annotations.Nullable;
import org.veridger.testing.Waits;

/**
 * The files of one test: a temporary root with an empty {@code work} folder (stdin, stdout and working directories of a
 * process test) and the path of the {@code keys} folder, which is NOT created: the hook creates it with its first key. The
 * {@code home} folder is the home folder of the processes the test starts ({@code -Duser.home}): the resident program, its state
 * folder and its program copy live there. Nothing of the real home folder is involved; {@link #close()} ends every resident
 * program of the test and then deletes the whole root, so a test never leaves a process or a file behind.
 */
public final class TestWorkspace implements AutoCloseable {

    private static final Duration DELETE_SETTLES = Duration.ofSeconds(30);

    @Getter(AccessLevel.PACKAGE)
    private final Path root;

    public TestWorkspace() {
        try {
            root = Files.createTempDirectory("ledger-hook-test");
            Files.createDirectory(root.resolve("work"));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public Path work() {
        return root.resolve("work");
    }

    /** The key folder (LEDGER_HOOK_KEY_DIR of a process test); absent until the first key is created. */
    Path keys() {
        return root.resolve("keys");
    }

    /** The home folder of the processes of the test (it is not created until a resident program makes its state folder). */
    public Path home() {
        return root.resolve("home");
    }

    @Override
    public void close() throws IOException {
        Residents.stopAll(home());
        try (Stream<Path> files = Files.walk(root)) {
            for (Path file : (Iterable<Path>) files.sorted(Comparator.reverseOrder())::iterator) {
                deleteSettlingTransientLock(file);
            }
        }
    }

    /**
     * Deletes {@code file}, retrying while an ended resident's jar or directory still carries a sharing lock of the kernel or of
     * a scanner after {@link Residents#stopAll} confirmed the process ended (a busy machine holds one for seconds). A resident that
     * leaked and still runs holds its jar for good and fails here.
     */
    private static void deleteSettlingTransientLock(Path file) throws IOException {
        AtomicReference<@Nullable FileSystemException> lastRefusal = new AtomicReference<>();
        boolean deleted;
        try {
            deleted = Waits.until(DELETE_SETTLES, () -> {
                try {
                    Files.deleteIfExists(file);
                    return true;
                } catch (FileSystemException locked) {
                    lastRefusal.set(locked);
                    return false;
                }
            });
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw refusal(lastRefusal);
        }
        if (!deleted) {
            throw refusal(lastRefusal);
        }
    }

    /** Why the last deletion was refused. A wait that ends unsuccessfully has a refusal, since the wait tries before it sleeps. */
    private static FileSystemException refusal(AtomicReference<@Nullable FileSystemException> lastRefusal) {
        return Objects.requireNonNull(lastRefusal.get(), "Waits.until tries the condition before it sleeps");
    }
}
