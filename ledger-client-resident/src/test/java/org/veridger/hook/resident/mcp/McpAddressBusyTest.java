// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import java.io.IOException;
import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.hookclient.CallMemory;
import org.veridger.hookclient.ResidentClient;
import org.veridger.hookclient.Wire;

/** {@link McpAddress} admits a request with a body by the memory that it needs, as the address of the hook calls does. */
@VeridgerKind("UNIT")
class McpAddressBusyTest {

    private static final long MIB = 1024L * 1024L;

    private final CallMemory memory = CallMemory.ofHeap(4 * MIB, Duration.ZERO);
    /** The address as a container assembles it: there is no REST client and no file tool, so it has none. */
    private final AnnotationConfigApplicationContext context = context();
    private final McpAddress address = context.getBean(McpAddress.class);

    @Configuration(proxyBeanMethods = false)
    @ImportAutoConfiguration(JacksonAutoConfiguration.class)
    @Import({ McpAddress.class, ServerConnections.class, ServerCalls.class, McpFailures.class, FileToolList.class })
    static class Address {
    }

    private AnnotationConfigApplicationContext context() {
        AnnotationConfigApplicationContext made = new AnnotationConfigApplicationContext();
        made.registerBean(CallMemory.class, () -> memory);
        made.register(Address.class);
        made.refresh();
        return made;
    }

    @AfterEach
    void closeTheContext() {
        context.close();
    }

    private static MockHttpServletRequest request() {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", ResidentClient.MCP_PATH);
        request.setContent(new byte[] {1});
        return request;
    }

    private int statusOf(HttpServletRequest request) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        address.handleRequest(request, response);
        return response.getStatus();
    }

    private void assertNothingIsHeld(String after) {
        assertThat(memory.enter(memory.total())).as("the whole memory is free after %s", after).isTrue();
        memory.leave(memory.total());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7938")
    @Test
    @DisplayName("a request whose share of the memory is not free gets 503, without its body being read, and is taken when the share is free; one without a body needs none")
    void aRequestBeyondTheBudgetIsRefused() throws Exception {
        assertThat(memory.enter(memory.total())).isTrue();
        MockHttpServletRequest request = request();

        assertThat(statusOf(request)).isEqualTo(503);
        assertThat(request.getInputStream().available()).as("the body is not read").isPositive();
        assertThat(statusOf(new MockHttpServletRequest("GET", ResidentClient.MCP_PATH))).as("a stream of events").isNotEqualTo(503);

        memory.leave(memory.total());
        assertThat(statusOf(request)).isNotEqualTo(503);
        assertNothingIsHeld("the answered request");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8063")
    @Test
    @DisplayName("a request that is refused for its size or for the missing length, and one whose body breaks off, leave the whole memory free")
    void aFailedRequestGivesItsShareBack() throws Exception {
        assertThat(statusOf(new HttpServletRequestWrapper(request()) {
            @Override
            public long getContentLengthLong() {
                return Wire.MAX_REQUEST_BYTES + 1L;
            }
        })).isEqualTo(413);
        assertNothingIsHeld("a request that is too large");

        MockHttpServletRequest chunked = new MockHttpServletRequest("POST", ResidentClient.MCP_PATH);
        chunked.addHeader("Transfer-Encoding", "chunked");
        assertThat(statusOf(chunked)).isEqualTo(411);
        assertNothingIsHeld("a request without a length");

        IOException brokenOff = new IOException("the agent has gone");
        assertThatThrownBy(() -> statusOf(new HttpServletRequestWrapper(request()) {
            @Override
            public ServletInputStream getInputStream() throws IOException {
                throw brokenOff;
            }
        })).isSameAs(brokenOff);
        assertNothingIsHeld("a body that broke off");
    }
}
