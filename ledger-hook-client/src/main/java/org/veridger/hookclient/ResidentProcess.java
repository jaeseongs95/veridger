// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Instant;

/**
 * Whether the process that an address file names is still the process that wrote it. A pid alone is not enough: the number is
 * reused after a process ends, so the address file also holds the start time of the process, and a process that has that pid
 * and another start time is a stranger. Both come from {@link ProcessHandle}, which every supported platform answers. On
 * Linux, {@link ProcessHandle#isAlive()} still returns true for a terminated zombie ({@code Z}) or dead ({@code X}) process
 * when PID 1 does not reap orphans, so the kernel process status table under {@code /proc} is checked when present.
 */
public final class ResidentProcess implements ResidentLauncher.ProcessControl {

    private static final Path PROC_ROOT = Path.of("/proc");

    /** The start time of this process in epoch milliseconds, 0 where the platform does not tell it. */
    public long startOfCurrent() {
        return startOf(ProcessHandle.current());
    }

    /** Whether the process of this address is alive and is the one that started at the time the address names. */
    @Override
    public boolean isLive(ResidentAddress address) {
        return ProcessHandle.of(address.pid()).map(handle -> sameProcess(handle, address.processStart())).orElse(false);
    }

    /** Ends the process of this address if it is live (it is the program that was started, see {@link #isLive}). */
    @Override
    public void destroy(ResidentAddress address) {
        ProcessHandle.of(address.pid()).filter(handle -> sameProcess(handle, address.processStart()))
                .ifPresent(ProcessHandle::destroyForcibly);
    }

    /**
     * Whether the process of this address, seen ended, has let go of all it held, waiting up to {@code waitMillis} for it. On
     * Windows a process holds its files a moment after its exit code is set, so the copy of the jar of an old program cannot be
     * removed until then ({@link ResidentLauncher#processReleased}); elsewhere a file that is open can be removed, and nothing
     * is waited for.
     */
    @Override
    public boolean released(ResidentAddress address, long waitMillis) {
        return ResidentLauncher.processReleased(address.pid(), waitMillis);
    }

    private static boolean sameProcess(ProcessHandle handle, long processStart) {
        if (!handle.isAlive() || isZombieOrDead(PROC_ROOT, handle.pid())) {
            return false;
        }
        // where the platform does not tell the start time, the pid is all there is to compare
        return processStart <= 0 || handle.info().startInstant().map(started -> started.toEpochMilli() == processStart)
                .orElse(true);
    }

    /**
     * Whether the process status table under {@code procRoot} shows {@code pid} as ended: a missing entry is an ended process,
     * an entry that cannot be read is not, and without a Linux procfs ({@code self/stat} present) nothing is known, so the
     * process is not treated as ended. Uses ISO-8859-1 so arbitrary non-ASCII bytes in the command name never fail decoding.
     */
    static boolean isZombieOrDead(Path procRoot, long pid) {
        if (pid <= 0 || !isProcFs(procRoot)) {
            return false;
        }
        Path stat = procRoot.resolve(Long.toString(pid)).resolve("stat");
        try {
            return isZombieOrDeadStat(Files.readString(stat, StandardCharsets.ISO_8859_1));
        } catch (NoSuchFileException vanished) {
            return true;
        } catch (IOException unreadable) {
            return false;
        }
    }

    private static boolean isProcFs(Path procRoot) {
        return Files.isRegularFile(procRoot.resolve("self").resolve("stat"));
    }

    /**
     * Parses a process {@code stat} line and returns true when the process state is zombie ({@code Z}) or dead
     * ({@code X}/{@code x}). Locates the last {@code ')'} so command names containing spaces or parentheses are parsed safely.
     */
    static boolean isZombieOrDeadStat(String statContent) {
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

    private static long startOf(ProcessHandle handle) {
        return handle.info().startInstant().map(Instant::toEpochMilli).orElse(0L);
    }
}
