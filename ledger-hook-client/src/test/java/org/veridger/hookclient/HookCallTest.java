// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** A call is a value: two calls are equal when their words and every byte of their input are. */
class HookCallTest {

    @Test
    @DisplayName("HEI-08 two calls with the same words and the same input bytes are equal and have one hash code; another word, other bytes, another type or null are not equal; the text names the words and the bytes")
    void aCallIsAValue() {
        HookCall call = new HookCall(List.of("codex"), new byte[] {'{', '}'});
        HookCall same = new HookCall(List.of("codex"), new byte[] {'{', '}'});

        HookCall alias = call;
        assertThat(call.equals(alias)).as("the call itself").isTrue();
        assertThat(call).isEqualTo(same).hasSameHashCodeAs(same);
        assertThat(call).isNotEqualTo(new HookCall(List.of("claude"), new byte[] {'{', '}'}))
                .isNotEqualTo(new HookCall(List.of("codex"), new byte[] {'{'}))
                .isNotEqualTo(null);
        Object anotherType = "codex";
        assertThat(call.equals(anotherType)).as("a value of another type").isFalse();
        assertThat(call).hasToString("HookCall[arguments=[codex], stdin=[123, 125]]");
    }
}
