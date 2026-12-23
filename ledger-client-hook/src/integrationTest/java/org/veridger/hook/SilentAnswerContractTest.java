// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.hookclient.HookCall;

/**
 * The light client answers a call itself only where the answer of the hook is known: silence. The words of the hosts that it
 * knows are the words of {@link Client}, and for every call that it answers alone the hook itself answers with exit 0 and not
 * one byte on stdout or stderr.
 */
@VeridgerKind("INT")
@ExtendWith(HookExtension.class)
class SilentAnswerContractTest {

    /** Blank inputs and inputs next to them: other white space, a byte order mark, a zero byte, JSON. */
    private static final List<byte[]> INPUTS = List.of(new byte[0], bytes(" "), bytes("\t"), bytes("\r\n"),
            bytes(" \t\r\n \n"), new byte[] {'\f'}, new byte[] {0x0B}, new byte[] {0}, new byte[] {(byte) 0xC2, (byte) 0xA0},
            new byte[] {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF}, bytes(" \n\u3000"), bytes("{}"), bytes(" x"));

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9429")
    @Test
    @DisplayName("HEI-07 the host words of the light client are the client words of the hook, and every call that the light client answers with silence by itself (each host, blank inputs and their neighbours) is answered by the hook with exit 0 and not one byte on stdout or stderr")
    void theLightClientAnswersAloneOnlyWhatTheHookAnswersWithSilence(HookFixture fixture) {
        assertThat(HookCall.HOST_WORDS).containsExactlyElementsOf(Arrays.stream(Client.values()).map(Client::argument).toList());
        List<String> silent = new ArrayList<>();
        for (Client client : Client.values()) {
            for (byte[] input : INPUTS) {
                if (new HookCall(List.of(client.argument()), input).answeredBySilence()) {
                    Run run = fixture.run(new String[] {client.argument()}, input);
                    String what = client.argument() + " " + Arrays.toString(input);
                    assertThat(run.exit()).as(what).isZero();
                    assertThat(run.stdout()).as(what + " stdout").isEmpty();
                    assertThat(run.stderr()).as(what + " stderr").isEmpty();
                    silent.add(what);
                }
            }
        }
        assertThat(silent).as("the blank inputs of each host are answered alone").hasSize(5 * Client.values().length);
    }
}
