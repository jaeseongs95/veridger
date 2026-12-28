// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.win32.StdCallLibrary;
import java.time.Duration;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;

/**
 * Waits until the object of a Windows process is signaled, which happens only after all its handles are closed. Reached only by
 * {@link ProcessRelease}. A host that has no {@code kernel32} to link has nothing to wait for: it lets a file be deleted that a
 * process still holds.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class WindowsProcessExit {

    private static final int SYNCHRONIZE = 0x00100000;
    private static final int WAIT_OBJECT_0 = 0x00000000;

    /** Whether the process {@code pid}, which has its exit code, is signaled within {@code timeout}. */
    static boolean signaled(long pid, Duration timeout) {
        Kernel32 kernel = Functions.KERNEL32;
        return kernel == null || signaled(kernel, pid, timeout);
    }

    /** Package-private seam allowing deterministic unit tests with a fake {@link Kernel32} implementation. */
    static boolean signaled(Kernel32 kernel, long pid, Duration timeout) {
        Pointer process = kernel.OpenProcess(SYNCHRONIZE, false, (int) pid);
        // no handle: the object of the process is gone, and with it everything that the process held
        if (process == null) {
            return true;
        }
        try (Handle handle = new Handle(kernel, process)) {
            // a negative number would be read as a wait without end
            int millis = Math.clamp(timeout.toMillis(), 0, Integer.MAX_VALUE);
            return kernel.WaitForSingleObject(handle.pointer(), millis) == WAIT_OBJECT_0;
        }
    }

    /**
     * A handle that was opened here. One that does not close is a defect of this class, which would keep it for good; a failure of
     * the wait stays the one that is thrown, with the failure to close suppressed in it.
     */
    private record Handle(Kernel32 kernel, Pointer pointer) implements AutoCloseable {

        @Override
        public void close() {
            if (!kernel.CloseHandle(pointer)) {
                throw new IllegalStateException("CloseHandle failed with error " + Native.getLastError());
            }
        }
    }

    @NoArgsConstructor(access = AccessLevel.PRIVATE)
    private static final class Functions {

        static final @Nullable Kernel32 KERNEL32 = link();

        private static @Nullable Kernel32 link() {
            try {
                return Native.load("kernel32", Kernel32.class);
            } catch (UnsatisfiedLinkError unavailable) {
                return null;
            }
        }
    }

    /** JNA {@code kernel32} mapping using the Win32 {@code __stdcall} calling convention. */
    interface Kernel32 extends StdCallLibrary {

        @Nullable Pointer OpenProcess(int dwDesiredAccess, boolean bInheritHandle, int dwProcessId);

        int WaitForSingleObject(Pointer hHandle, int dwMilliseconds);

        boolean CloseHandle(Pointer hObject);
    }
}
