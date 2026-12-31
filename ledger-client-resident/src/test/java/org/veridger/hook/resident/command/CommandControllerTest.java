// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident.command;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.hookclient.CallMemory;
import org.veridger.hookclient.Wire;

/** {@link CommandController} admits a command by the memory that it declares, as the address of the hook calls does. */
@VeridgerKind("UNIT")
class CommandControllerTest {

    private static final long MIB = 1024L * 1024L;

    private final CallMemory memory = CallMemory.ofHeap(4 * MIB, Duration.ZERO);
    /** Open until the test ends: the controller asks it for the commands when a request comes. */
    private final AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
    private final CommandController controller = controller();

    /** The controller as a container assembles it: there are no commands, so it has none. */
    private CommandController controller() {
        context.registerBean(CallMemory.class, () -> memory);
        context.registerBean(CommandController.class);
        context.refresh();
        return context.getBean(CommandController.class);
    }

    @AfterEach
    void closeTheContext() {
        context.close();
    }

    /** A request that declares this length and has three bytes that are no command. */
    private static MockHttpServletRequest request(int declared) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/command") {
            @Override
            public long getContentLengthLong() {
                return declared;
            }
        };
        request.setContent(new byte[] {1, 2, 3});
        return request;
    }

    private int statusOf(MockHttpServletRequest request) throws IOException {
        MockHttpServletResponse response = new MockHttpServletResponse();
        controller.run(request, response);
        return response.getStatus();
    }

    private void assertNotRead(MockHttpServletRequest request) throws IOException {
        assertThat(request.getInputStream().available()).as("the body is not read").isEqualTo(3);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8061")
    @Test
    @DisplayName("a command without a declared length gets 411 and one beyond the limit of the hook calls 413, without its body being read")
    void aCommandDeclaresALengthWithinTheLimit() throws Exception {
        MockHttpServletRequest chunked = request(-1);
        MockHttpServletRequest tooLarge = request(Wire.MAX_REQUEST_BYTES + 1);

        assertThat(statusOf(chunked)).isEqualTo(411);
        assertThat(statusOf(tooLarge)).isEqualTo(413);
        assertNotRead(chunked);
        assertNotRead(tooLarge);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8062")
    @Test
    @DisplayName("a command whose share of the memory is not free gets 503 without its body being read; one that is refused after that gives its share back")
    void aCommandTakesItsShareOfTheMemory() throws Exception {
        MockHttpServletRequest request = request(3);
        assertThat(memory.enter(memory.total())).isTrue();
        assertThat(statusOf(request)).isEqualTo(503);
        assertNotRead(request);
        memory.leave(memory.total());

        assertThat(statusOf(request)).as("three bytes are no command").isEqualTo(400);
        assertThat(memory.enter(memory.total())).as("the share was given back").isTrue();
    }
}
