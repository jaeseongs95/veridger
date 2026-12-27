// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.install;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.win32.StdCallLibrary;
import java.time.Duration;
import java.util.Optional;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;

/**
 * Waits for a process that the test did not start itself until it holds no file any more. On Windows a process has its exit code
 * before its files are closed, and {@link ProcessHandle#onExit()} waits for the code alone; the process object is signaled only
 * after its handles are closed. Where there is no kernel32, a file that a process still holds can be deleted all the same.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class ProcessEnds {

    private static final int SYNCHRONIZE = 0x0010_0000;
    private static final int WAIT_OBJECT_0 = 0;
    private static final Duration LIMIT = Duration.ofSeconds(60);
    private static final Optional<Kernel32> KERNEL = kernel();

    static void await(ProcessHandle process) {
        KERNEL.ifPresent(kernel -> awaitSignal(kernel, process.pid()));
        process.onExit().join();
    }

    private static void awaitSignal(Kernel32 kernel, long pid) {
        Pointer handle = kernel.OpenProcess(SYNCHRONIZE, false, Math.toIntExact(pid));
        // no handle: the process object is gone, and with it everything that the process held
        if (handle != null) {
            try {
                assertThat(kernel.WaitForSingleObject(handle, Math.toIntExact(LIMIT.toMillis())))
                        .as("the end of process %s", pid).isEqualTo(WAIT_OBJECT_0);
            } finally {
                kernel.CloseHandle(handle);
            }
        }
    }

    private static Optional<Kernel32> kernel() {
        try {
            return Optional.of(Native.load("kernel32", Kernel32.class));
        } catch (UnsatisfiedLinkError noWindows) {
            return Optional.empty();
        }
    }

    /** The kernel32 functions that the wait needs. */
    interface Kernel32 extends StdCallLibrary {

        @Nullable Pointer OpenProcess(int desiredAccess, boolean inheritHandle, int processId);

        int WaitForSingleObject(Pointer handle, int milliseconds);

        boolean CloseHandle(Pointer handle);
    }
}
