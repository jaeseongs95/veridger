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
import java.util.Base64;
import java.util.Optional;

/**
 * The address file of the state folder ({@link StateFolder#addressFile}): the resident program writes it when it is ready to
 * answer and removes it when it ends; the light client reads it for every call. Five lines, {@code name=value}. A file that is
 * missing, cut or not in this form is no address at all: the reader treats it as a stale file and never fails on it. A file that
 * Windows refuses to open for a moment, while the resident program moves a new file over it, is read again after a short wait.
 *
 * <p>The write is atomic: the content goes to a file of its own in the same folder (created owner-only, before any byte of the
 * secret is written) and is moved over the address file in one step, so a reader sees the old file or the new one and never half
 * of a file.
 */
public final class AddressFile {

    private static final String PORT = "port";
    private static final String PID = "pid";
    private static final String PROCESS_START = "processStart";
    private static final String BUILD = "build";
    private static final String SECRET = "secret";
    private static final int SECRET_BYTES = 32;
    /** The first wait of the replacement, in milliseconds; every further wait is twice the one before. */
    private static final long MOVE_FIRST_WAIT_MILLIS = 5;
    /** The longest single wait: a reader that is slow to let go is polled about five times a second, not less often. */
    private static final long MOVE_LONGEST_WAIT_MILLIS = 200;
    /**
     * How long a replacement waits in all for the readers of the old file to let go. Windows refuses to replace a file that
     * another handle holds open ({@link AccessDeniedException}), and the clients that poll the file hold it for a read that is
     * short, but a busy or slow machine (a virus scan, a loaded CI runner) can stretch that to a few hundred milliseconds. The
     * limit is far above that and far below the time that matters: a hook is allowed 10 seconds by its host, the client gives
     * up waiting for the program to start after {@link HookClient#START_DEADLINE_MILLIS} (8 s), and the program writes its
     * address at the end of its own start. 2 seconds are a quarter of that wait, so a refusal that really lasts (a file that
     * is held, or a folder that is not ours) still becomes an error well before the host kills the call.
     */
    static final long MOVE_WAIT_LIMIT_MILLIS = 2_000;

    private final Path file;
    private final long moveWaitLimitMillis;
    private final Move move;
    private final Ticker ticker;
    private final Load load;

    public AddressFile(Path file) {
        this(file, MOVE_WAIT_LIMIT_MILLIS, AddressFile::replace);
    }

    AddressFile(Path file, long moveWaitLimitMillis, Move move) {
        this(file, moveWaitLimitMillis, move, Ticker.SYSTEM);
    }

    /** @param ticker the pause between the tries of a replacement or of a read */
    AddressFile(Path file, long moveWaitLimitMillis, Move move, Ticker ticker) {
        this(file, moveWaitLimitMillis, move, ticker, new FileText());
    }

    /** @param load what reads the text of the file; a seam for the tests of the read of a file that is being replaced */
    AddressFile(Path file, long moveWaitLimitMillis, Move move, Ticker ticker, Load load) {
        this.file = file;
        this.moveWaitLimitMillis = moveWaitLimitMillis;
        this.move = move;
        this.ticker = ticker;
        this.load = load;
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

    /** The text of the file as UTF-8 (a class of its own, not a method reference: no bootstrap in the cold path of a call). */
    private static final class FileText implements Load {
        @Override
        public String text(Path file) throws IOException {
            return Files.readString(file, StandardCharsets.UTF_8);
        }
    }

    /**
     * The address in the file, or empty if there is none or the file is not an address file. Windows refuses to open the file
     * ({@link AccessDeniedException}) for the moment in which the resident program moves a new file over it; the read is then
     * tried again, with the waits of a replacement, for at most the wait limit of a replacement. A refusal that lasts longer (a
     * file that is not ours) is the failure of the read.
     */
    public Optional<ResidentAddress> read() throws IOException {
        long waited = 0;
        long wait = MOVE_FIRST_WAIT_MILLIS;
        while (true) {
            try {
                return parse(load.text(file));
            } catch (NoSuchFileException | CharacterCodingException unusable) {
                // no file, or bytes that are no text: no address
                return Optional.empty();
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

    /** Writes the address, replacing the file that was there; the new file is made with the protection of {@code files}. */
    public void write(ResidentAddress address, OwnerOnlyFiles files) throws IOException {
        String text = PORT + "=" + address.port() + "\n" + PID + "=" + address.pid() + "\n" + PROCESS_START + "="
                + address.processStart() + "\n" + BUILD + "=" + address.build() + "\n" + SECRET + "=" + address.secret()
                + "\n";
        Path temporary = file.resolveSibling(file.getFileName() + ".tmp-" + ProcessHandle.current().pid() + "-"
                + System.nanoTime());
        files.writeNew(temporary, text.getBytes(StandardCharsets.UTF_8));
        try {
            moveAtomic(temporary, file);
        } catch (IOException failure) {
            Files.deleteIfExists(temporary);
            throw failure;
        }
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

    /** Removes the file if it still names this process (a newer resident program may have replaced it). */
    public void removeIfOwnedBy(long pid) throws IOException {
        boolean ours = read().map(address -> address.pid() == pid).orElse(false);
        if (ours) {
            Files.deleteIfExists(file);
        }
    }

    /** Removes the file whatever it holds. */
    public void remove() throws IOException {
        Files.deleteIfExists(file);
    }

    static Optional<ResidentAddress> parse(String text) {
        String port = null;
        String pid = null;
        String start = null;
        String build = null;
        String secret = null;
        // Scan lines without String.split so warm hook JVM invocations avoid regex Pattern class loading.
        int len = text.length();
        int lineStart = 0;
        while (lineStart <= len) {
            int nl = text.indexOf('\n', lineStart);
            int lineEnd = nl < 0 ? len : nl;
            int at = text.indexOf('=', lineStart);
            if (at >= lineStart && at < lineEnd) {
                String name = text.substring(lineStart, at);
                String value = text.substring(at + 1, lineEnd).strip();
                // a line of a later version that is not named here is ignored
                if (PORT.equals(name)) {
                    port = value;
                } else if (PID.equals(name)) {
                    pid = value;
                } else if (PROCESS_START.equals(name)) {
                    start = value;
                } else if (BUILD.equals(name)) {
                    build = value;
                } else if (SECRET.equals(name)) {
                    secret = value;
                }
            }
            if (nl < 0) {
                break;
            }
            lineStart = nl + 1;
        }
        try {
            if (port == null || pid == null || start == null || build == null || secret == null || build.isEmpty()) {
                return Optional.empty();
            }
            int portNumber = Integer.parseInt(port);
            if (portNumber < 1 || portNumber > 65535 || Base64.getUrlDecoder().decode(secret).length != SECRET_BYTES) {
                return Optional.empty();
            }
            return Optional.of(new ResidentAddress(portNumber, Long.parseLong(pid), Long.parseLong(start), build, secret));
        } catch (IllegalArgumentException malformed) {
            // a number or the secret that is not what the writer makes: a stale or foreign file
            return Optional.empty();
        }
    }
}
