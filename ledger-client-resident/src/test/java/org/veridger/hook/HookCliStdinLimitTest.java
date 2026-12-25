// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Arrays;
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
    @DisplayName("in-memory stdin: a call of exactly the cap is answered, one byte more is exit 2 with nothing on stdout")
    void byteArrayStdinAnswersACallAtTheCapAndRefusesOneOverIt() {
        ClaudeHost claude = new ClaudeHost();
        byte[] event = claude.event("Bash", Json.of("{}"));
        HookCli cli = new HookCli(HookContext.bean(JsonCodec.class), HookContext.bean(LedgerHook.class),
                HookContext.bean(HostKeyStore.class), event.length);
        String[] arguments = {claude.client().argument()};

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int exit = cli.run(arguments, event, out, err);
        assertThat(exit).as("exit code of a call of exactly the cap").isZero();
        assertThat(new Run(exit, out.toByteArray(), err.toByteArray()).document()).isEqualTo(claude.untouched());

        ByteArrayOutputStream refused = new ByteArrayOutputStream();
        // the byte more is a space, so the call itself stays valid JSON: only its length is refused
        byte[] over = Arrays.copyOf(event, event.length + 1);
        over[event.length] = ' ';
        assertThat(cli.run(arguments, over, refused, new ByteArrayOutputStream())).as("exit code of one byte more").isEqualTo(2);
        assertThat(refused.size()).isZero();
    }
}
