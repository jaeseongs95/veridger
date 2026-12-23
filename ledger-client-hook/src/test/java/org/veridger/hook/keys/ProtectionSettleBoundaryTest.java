// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.keys;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.files.FileProtection;
import org.veridger.hook.keys.HostKeyException.Reason;

/** Boundary tests for {@link Protection#settle(Path)} exposure refusal. */
@VeridgerKind("UNIT")
class ProtectionSettleBoundaryTest {

    @TempDir
    Path tempDir;

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1952")
    @Test
    @DisplayName("Protection.settle throws HostKeyException(TOO_OPEN) when delegate reports remaining exposure")
    void settleRefusesRemainingExposure() throws IOException {
        FileProtection.Posix delegate = mock(FileProtection.Posix.class);
        Path keyFile = tempDir.resolve("key.pem");
        when(delegate.settle(keyFile, true))
                .thenReturn(Optional.of(new FileProtection.Exposure.PosixMode("rw-r--r--")));

        Protection protection = new Protection(delegate);
        assertThatThrownBy(() -> protection.settle(keyFile))
                .isInstanceOf(HostKeyException.class)
                .satisfies(ex -> assertThat(((HostKeyException) ex).reason()).isEqualTo(Reason.TOO_OPEN));
    }
}
