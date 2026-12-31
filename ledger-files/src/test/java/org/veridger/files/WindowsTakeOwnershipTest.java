// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

@VeridgerKind("UNIT")
class WindowsTakeOwnershipTest {

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWY03")
    @DisplayName("the change runs with a privilege that the process has, and does not run with one that it does not have")
    void runsOnlyWithAPrivilegeOfTheProcess() throws IOException {
        Assumptions.assumeTrue(FilesFixtures.hostKind() == FileKind.ACL, "privileges exist on Windows only");
        AtomicInteger runs = new AtomicInteger();

        // every account of Windows has this one; only the operating system itself has the other
        boolean held = WindowsTakeOwnership.with("SeShutdownPrivilege", runs::incrementAndGet);
        boolean missing = WindowsTakeOwnership.with("SeCreateTokenPrivilege", runs::incrementAndGet);

        assertThat(held).isTrue();
        assertThat(missing).isFalse();
        assertThat(runs).hasValue(1);
    }
}
