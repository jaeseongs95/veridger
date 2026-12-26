// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Optional;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;

/**
 * Shared procfs reader: the account of a process, and its {@code stat} for detecting terminated zombie ({@code Z}) or dead
 * ({@code X}/{@code x}) processes on hosts where {@link ProcessHandle#isAlive()} still reports true for an unreaped child. Uses
 * capability probing (presence of {@code self/stat} under the procfs root) and decodes with {@link StandardCharsets#ISO_8859_1} so
 * arbitrary non-ASCII bytes in the command name never fail decoding.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class ProcStat {

    private static final Path PROC_ROOT = Path.of("/proc");

    /**
     * Checks whether the host procfs reports {@code pid} as zombie or dead; treats a missing entry as dead when
     * {@code missingMeansDead} is true. Returns false when no procfs is mounted or the entry cannot be read.
     */
    public static boolean isZombieOrDead(long pid, boolean missingMeansDead) {
        return isZombieOrDead(PROC_ROOT, pid, missingMeansDead);
    }

    /**
     * Checks whether {@code procRoot} reports {@code pid} as zombie or dead, treating a vanished {@code stat} file as dead
     * when {@code missingMeansDead} is true. A root that is not absolute is no procfs: where the file system has drives,
     * {@code /proc} is a folder of the current one and says nothing about processes.
     */
    public static boolean isZombieOrDead(Path procRoot, long pid, boolean missingMeansDead) {
        if (pid <= 0 || !procRoot.isAbsolute() || !Files.isRegularFile(procRoot.resolve("self").resolve("stat"))) {
            return false;
        }
        try {
            return isZombieOrDeadStat(Files.readString(procRoot.resolve(Long.toString(pid)).resolve("stat"),
                    StandardCharsets.ISO_8859_1));
        } catch (NoSuchFileException vanished) {
            return missingMeansDead;
        } catch (IOException unreadable) {
            return false;
        }
    }

    /** The owner of the entry of {@code pid}, which is the account of the process; empty when no procfs is mounted or it has none. */
    static Optional<String> ownerOf(long pid) {
        // where the file system has drives, /proc is a folder of the current one and says nothing about processes
        if (!PROC_ROOT.isAbsolute()) {
            return Optional.empty();
        }
        try {
            return Optional.of(Files.getOwner(PROC_ROOT.resolve(Long.toString(pid)), LinkOption.NOFOLLOW_LINKS).getName());
        } catch (IOException untold) {
            return Optional.empty();
        }
    }

    /**
     * Parses a procfs {@code stat} line and returns true when the single-character process state after the last {@code ')'}
     * is zombie ({@code Z}) or dead ({@code X}/{@code x}). Locating the last {@code ')'} handles command names containing
     * spaces or nested parentheses safely.
     */
    public static boolean isZombieOrDeadStat(@Nullable String statContent) {
        if (statContent == null) {
            return false;
        }
        int close = statContent.lastIndexOf(')');
        if (close < 0) {
            return false;
        }
        for (int i = close + 1; i < statContent.length(); i++) {
            char c = statContent.charAt(i);
            if (!Character.isWhitespace(c)) {
                return c == 'Z' || c == 'X' || c == 'x';
            }
        }
        return false;
    }
}
