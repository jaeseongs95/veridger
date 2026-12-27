// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.files.OwnedPath;
import org.veridger.files.PinnedDirectory;

/**
 * A small text file of the state folder that the resident program replaces while others may read it: the address file
 * ({@link AddressFile}) and the saved connection to the server ({@link StateFolder#connectionFile}).
 *
 * <p>Writing is atomic: the content goes to a file of its own in the same folder (created owner-only, before any byte of a
 * secret is written) and is moved over the file in one step, so a reader sees the old file or the new one and never half of a
 * file. A file that Windows refuses to open for a moment, while a new file is moved over it, is read again after a short wait.
 */
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public final class StateFile {

    /** The first wait of the replacement, in milliseconds; every further wait is twice the one before. */
    private static final long MOVE_FIRST_WAIT_MILLIS = 5;
    /** The longest single wait: a reader that is slow to let go is polled about five times a second, not less often. */
    private static final long MOVE_LONGEST_WAIT_MILLIS = 200;
    /**
     * How long a replacement waits in all for the readers of the old file to let go. Windows refuses to replace a file that
     * another handle holds open ({@link AccessDeniedException}), and the clients that poll the file hold it for a read that is
     * short, but a busy or slow machine (a virus scan, a loaded CI runner) can stretch that to a few hundred milliseconds. The
     * limit is far above that and far below the time that matters. A hook is allowed 10 seconds by its host, and the client
     * gives up waiting for the program to start after {@link HookClient#START_DEADLINE_MILLIS} (8 s). The program writes its
     * address at the end of its own start. 2 seconds are a quarter of that wait, so a refusal that really lasts (a file that
     * is held, or a folder that is not ours) still becomes an error well before the host kills the call.
     */
    static final long MOVE_WAIT_LIMIT_MILLIS = 2_000;

    private final Path file;
    private final long moveWaitLimitMillis;
    private final Move move;
    /** The pause between the tries of a replacement or of a read. */
    private final Ticker ticker;
    /** What reads the text of the file; a seam for the tests of the read of a file that is being replaced. */
    private final Load load;

    /** The file at this path, with the waits of the product. */
    public static StateFile of(Path file) {
        return new StateFile(file, MOVE_WAIT_LIMIT_MILLIS, StateFile::replace, Ticker.SYSTEM, new FileText());
    }

    /** The one step that puts the new file over the old one; a seam for the tests of the wait. */
    @FunctionalInterface
    interface Move {
        void replace(Path temporary, Path target) throws IOException;
    }

    static void replace(Path temporary, Path target) throws IOException {
        Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    /** Reads the whole text of a file; a seam for the tests of the read of a file that is being replaced. */
    @FunctionalInterface
    interface Load {
        String text(Path file) throws IOException;
    }

    /**
     * The text of the file as UTF-8, once the file is found to be the account's own ({@link OwnedPath}). (A class of its own, not a
     * method reference: no bootstrap in the cold path of a call.)
     */
    static final class FileText implements Load {
        @Override
        public String text(Path file) throws IOException {
            OwnedPath.require(file);
            return Files.readString(file, StandardCharsets.UTF_8);
        }
    }

    /**
     * The text of the file, or {@code null} if there is no file or its bytes are no text. Windows refuses to open the file
     * ({@link AccessDeniedException}) for the moment in which a new file is moved over it; the read is then tried again, with the
     * waits of a replacement, for at most the wait limit of a replacement. A refusal that lasts longer is the failure of the read,
     * and so is a file that belongs to another account or that another account can change.
     */
    public @Nullable String read() throws IOException {
        long waited = 0;
        long wait = MOVE_FIRST_WAIT_MILLIS;
        while (true) {
            try {
                return load.text(file);
            } catch (NoSuchFileException | CharacterCodingException unusable) {
                return null;
            } catch (AccessDeniedException transientBusy) {
                long pause = Math.min(wait, moveWaitLimitMillis - waited);
                if (pause <= 0) {
                    throw transientBusy;
                }
                pauseBeforeRetry(pause, transientBusy);
                waited += pause;
                wait = Math.min(wait * 2, MOVE_LONGEST_WAIT_MILLIS);
            }
        }
    }

    /** Writes the text, replacing the file that was there; the new file is made with the protection of {@code files}. */
    public void write(String text, OwnerOnlyFiles files) throws IOException {
        // by the real path of the folder, so that a link put in its way meanwhile is not followed when the file is deleted
        Path temporary = PinnedDirectory.real(file).resolveSibling(file.getFileName() + ".tmp-" + ProcessHandle.current().pid() + "-"
                + System.nanoTime());
        files.writeNew(temporary, text.getBytes(StandardCharsets.UTF_8));
        try {
            moveAtomic(temporary, file);
        } catch (IOException failure) {
            try {
                PinnedDirectory.discard(temporary);
            } catch (IOException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    /** Removes the file whatever it holds. */
    public void remove() throws IOException {
        Files.deleteIfExists(file);
    }

    private void moveAtomic(Path temporary, Path target) throws IOException {
        long waited = 0;
        long wait = MOVE_FIRST_WAIT_MILLIS;
        while (true) {
            try {
                move.replace(temporary, target);
                return;
            } catch (AccessDeniedException transientBusy) {
                long pause = Math.min(wait, moveWaitLimitMillis - waited);
                if (pause <= 0 || !Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
                    throw transientBusy;
                }
                pauseBeforeRetry(pause, transientBusy);
                waited += pause;
                wait = Math.min(wait * 2, MOVE_LONGEST_WAIT_MILLIS);
            }
        }
    }

    private void pauseBeforeRetry(long millis, AccessDeniedException cause) throws IOException {
        try {
            ticker.sleep(millis);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            cause.addSuppressed(interrupted);
            throw cause;
        }
    }
}
