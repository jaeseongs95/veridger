// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.hook.HookBeans;
import org.veridger.hookclient.HookAnswer;
import org.veridger.hookclient.HookCall;
import org.veridger.hookclient.Wire;

/** {@link CallController} admits a call by the memory it declares. */
@VeridgerKind("INT")
class CallControllerTest {

    private static final long MIB = 1024L * 1024L;

    private final Wire wire = new Wire();
    private final CallMemory memory = new CallMemory(4 * MIB);
    private final CallController controller = new CallController(new HookService(HookBeans.cli()), memory, wire,
            Duration.ofMillis(200));

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9801")
    @Test
    @DisplayName("a call whose share is not free within the wait is answered as busy (exit 2, a message) without its body being read, and is answered when the share is free")
    void aCallBeyondTheBudgetIsAnsweredAsBusy() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/call");
        request.setContent(wire.encode(new HookCall(List.of(), new byte[0])));

        assertThat(memory.enter(memory.total(), Duration.ZERO)).isTrue();
        HookAnswer busy = answer(request);
        assertThat(busy.exit()).isEqualTo(2);
        assertThat(busy.stderr()).asString(StandardCharsets.UTF_8).contains("busy with other large calls");
        assertThat(request.getInputStream().available()).as("the body is not read").isPositive();

        memory.leave(memory.total());
        assertThat(answer(request).stderr()).asString(StandardCharsets.UTF_8).contains("usage:");
        assertThat(memory.enter(memory.total(), Duration.ZERO)).as("the answered call gave its share back").isTrue();
    }

    private HookAnswer answer(MockHttpServletRequest request) throws IOException {
        byte[] body = controller.call(request).getBody();
        assertThat(body).isNotNull();
        return wire.decodeAnswer(new ByteArrayInputStream(body), body.length);
    }
}
