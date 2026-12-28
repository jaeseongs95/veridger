// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8370")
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
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8371")
    @DisplayName("a process whose object is gone holds nothing and is not waited for")
    void goneProcessIsReleased() {
        FakeKernel32 kernel = new FakeKernel32(null);

        assertThat(WindowsProcessExit.signaled(kernel, 7, Duration.ofSeconds(3))).isTrue();

        assertThat(kernel.waits).isEmpty();
        assertThat(kernel.closed).isEmpty();
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8389")
    @DisplayName("a handle that does not close is a failure, not a released process")
    void aHandleThatDoesNotCloseIsAFailure() {
        FakeKernel32 kernel = new FakeKernel32(HANDLE);
        kernel.closes = false;

        assertThatThrownBy(() -> WindowsProcessExit.signaled(kernel, 7, Duration.ofSeconds(3)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("CloseHandle failed with error ");
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8390")
    @DisplayName("a wait that fails stays the failure when the handle does not close either")
    void aFailedWaitIsNotReplacedByAFailedClose() {
        FakeKernel32 kernel = new FakeKernel32(HANDLE);
        kernel.closes = false;
        kernel.waitFailure = new IllegalStateException("the wait failed");

        assertThatThrownBy(() -> WindowsProcessExit.signaled(kernel, 7, Duration.ofSeconds(3)))
                .isSameAs(kernel.waitFailure)
                .satisfies(failure -> assertThat(failure.getSuppressed()).singleElement()
                        .satisfies(close -> assertThat(close).hasMessageContaining("CloseHandle failed with error ")));
    }

    private static final class FakeKernel32 implements WindowsProcessExit.Kernel32 {

        private final @Nullable Pointer handle;
        private final List<Integer> waits = new ArrayList<>();
        private final List<Pointer> closed = new ArrayList<>();
        private int waitResult;
        private boolean closes = true;
        private @Nullable RuntimeException waitFailure;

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
            if (waitFailure != null) {
                throw waitFailure;
            }
            return waitResult;
        }

        @Override
        public boolean CloseHandle(Pointer hObject) {
            closed.add(hObject);
            return closes;
        }
    }
}
