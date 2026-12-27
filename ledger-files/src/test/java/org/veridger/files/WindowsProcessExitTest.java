// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.jna.Pointer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** The wait for the object of a Windows process, on a kernel of the test. */
@VeridgerKind("UNIT")
class WindowsProcessExitTest {

    private static final Pointer HANDLE = Pointer.createConstant(42);
    private static final int WAIT_TIMEOUT = 0x00000102;

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEW-c2-1")
    @DisplayName("a process that has its exit code is released only when its object is signaled within the time, and the handle "
            + "of the wait is closed")
    void releasedOnlyOnceSignaled() {
        FakeKernel32 kernel = new FakeKernel32(HANDLE);
        kernel.waitResult = WAIT_TIMEOUT;

        assertThat(WindowsProcessExit.signaled(kernel, 7, Duration.ofSeconds(-1))).isFalse();
        kernel.waitResult = 0;
        assertThat(WindowsProcessExit.signaled(kernel, 7, Duration.ofSeconds(3))).isTrue();

        assertThat(kernel.waits).containsExactly(0, 3000);
        assertThat(kernel.closed).containsExactly(HANDLE, HANDLE);
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEW-c2-2")
    @DisplayName("a process whose object is gone holds nothing and is not waited for")
    void goneProcessIsReleased() {
        FakeKernel32 kernel = new FakeKernel32(null);

        assertThat(WindowsProcessExit.signaled(kernel, 7, Duration.ofSeconds(3))).isTrue();

        assertThat(kernel.waits).isEmpty();
        assertThat(kernel.closed).isEmpty();
    }

    private static final class FakeKernel32 implements WindowsProcessExit.Kernel32 {

        private final @Nullable Pointer handle;
        private final List<Integer> waits = new ArrayList<>();
        private final List<Pointer> closed = new ArrayList<>();
        private int waitResult;

        private FakeKernel32(@Nullable Pointer handle) {
            this.handle = handle;
        }

        @Override
        public @Nullable Pointer OpenProcess(int dwDesiredAccess, boolean bInheritHandle, int dwProcessId) {
            assertThat(dwDesiredAccess).as("SYNCHRONIZE alone").isEqualTo(0x00100000);
            assertThat(bInheritHandle).isFalse();
            assertThat(dwProcessId).isEqualTo(7);
            return handle;
        }

        @Override
        public int WaitForSingleObject(Pointer hHandle, int dwMilliseconds) {
            waits.add(dwMilliseconds);
            return waitResult;
        }

        @Override
        public boolean CloseHandle(Pointer hObject) {
            closed.add(hObject);
            return true;
        }
    }
}
