// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** A call is a value: two calls are equal when their words and every byte of their input are. */
@VeridgerKind("UNIT")
class HookCallTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2399")
    @Test
    @DisplayName("HEI-08 two calls with the same words and the same input bytes are equal and have one hash code; another word, other bytes, another type or null are not equal; the text names the words and the bytes")
    void aCallIsAValue() {
        HookCall call = new HookCall(List.of("codex"), new byte[] {'{', '}'});
        HookCall same = new HookCall(List.of("codex"), new byte[] {'{', '}'});

        assertThat(List.of(call, same)).as("the call itself and one with the same content")
                .allSatisfy(equal -> assertThat(call).isEqualTo(equal).hasSameHashCodeAs(equal));
        assertThat(call).isNotEqualTo(new HookCall(List.of("claude"), new byte[] {'{', '}'}))
                .isNotEqualTo(new HookCall(List.of("codex"), new byte[] {'{'}))
                .isNotEqualTo(null);
        Object anotherType = "codex";
        assertThat(call).as("a value of another type").isNotEqualTo(anotherType);
        assertThat(call).hasToString("HookCall[arguments=[codex], stdin=[123, 125]]");
    }
}
