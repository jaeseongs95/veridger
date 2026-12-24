// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.hook.keys.HostKeyStore;

/** SEC-SYS-09: HookCli enforces a bounded stdin cap and exits with code 2 instead of exhausting heap. */
@VeridgerKind("UNIT")
class HookCliStdinLimitTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6449")
    @Test
    @DisplayName("SEC-SYS-09: oversized stdin fails closed with exit code 2 before invoking LedgerHook")
    void oversizedStdinFailsClosedWithExit2() {
        HookCli cli = new HookCli(HookContext.bean(JsonCodec.class), HookContext.bean(LedgerHook.class),
                HookContext.bean(HostKeyStore.class), 64);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();

        int exit = cli.run(new String[] {"codex"}, new ByteArrayInputStream(new byte[65]), out, err);

        assertThat(exit).isEqualTo(2);
        assertThat(out.size()).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6798")
    @Test
    @DisplayName("in-memory stdin enforces the same cap and answers valid input without re-reading through a stream")
    void byteArrayStdinEnforcesCapAndHandlesValidInput() {
        HookCli cli = new HookCli(HookContext.bean(JsonCodec.class), HookContext.bean(LedgerHook.class),
                HookContext.bean(HostKeyStore.class), 64);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();

        int overExit = cli.run(new String[] {"codex"}, new byte[65], out, err);
        int blankExit = cli.run(new String[] {"codex"}, new byte[64], out, err);

        assertThat(overExit).isEqualTo(2);
        assertThat(blankExit).isZero();
        assertThat(out.toString(java.nio.charset.StandardCharsets.UTF_8)).contains("{");
    }
}
