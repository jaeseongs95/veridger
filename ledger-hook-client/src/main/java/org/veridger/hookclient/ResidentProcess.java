// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import java.time.Instant;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.veridger.files.ProcStat;
import org.veridger.files.ProcessAccount;

/**
 * Whether the process that an address file names is still the process that wrote it. A pid alone is not enough: the number is
 * reused after a process ends, so the address file also holds the start time of the process, and a process that has that pid
 * and another start time is a stranger, and so is a process of another account ({@link ProcessAccount}). Windows does not tell the
 * account of a process that runs with the rights of an administrator to one that does not, although the account can be the same;
 * the start time, which only the account itself can have written into the address file, then speaks for the process. All of it
 * comes from {@link ProcessHandle}, which every supported platform answers. On
 * hosts with procfs, {@link ProcessHandle#isAlive()} can still return true for a terminated zombie ({@code Z}) or dead
 * ({@code X}) process when PID 1 does not reap orphans, so {@link ProcStat} is consulted when present.
 */
public final class ResidentProcess implements ResidentLauncher.ProcessControl {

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

    private static boolean sameProcess(ProcessHandle handle, long processStart) {
        if (!handle.isAlive() || ProcStat.isZombieOrDead(handle.pid(), true)) {
            return false;
        }
        return isWriter(ProcessAccount.nameOf(handle).orElse(null), startOf(handle), processStart);
    }

    /** The comparison apart from the process, for the facts of one that this account may not be able to look at. */
    static boolean isWriter(@Nullable String account, long started, long processStart) {
        if (account != null && !Objects.equals(account, ProcessAccount.name().orElse(null))) {
            return false;
        }
        // where the platform tells no start time, the program has written none: the pid and the account are all there is to compare
        return started == processStart && (started != 0 || account != null);
    }

    private static long startOf(ProcessHandle handle) {
        return handle.info().startInstant().map(Instant::toEpochMilli).orElse(0L);
    }
}
