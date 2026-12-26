// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.client.RestClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.hook.resident.CallMemory;
import org.veridger.hookclient.ResidentClient;
import tools.jackson.databind.json.JsonMapper;

/** {@link McpAddress} admits a request with a body by the memory that it needs, as the address of the hook calls does. */
@VeridgerKind("UNIT")
class McpAddressBusyTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7938")
    @Test
    @DisplayName("a request whose share of the memory is not free gets 503, without its body being read")
    void aRequestBeyondTheBudgetIsRefused() throws Exception {
        CallMemory taken = mock(CallMemory.class);
        when(taken.enter(anyInt())).thenReturn(false);
        JsonMapper mapper = JsonMapper.builder().build();
        StaticListableBeanFactory none = new StaticListableBeanFactory();
        McpAddress address = new McpAddress(new ServerConnections(),
                new ServerCalls(none.getBeanProvider(RestClient.class), mapper), new McpFailures(mapper),
                new FileToolList(mapper), none.getBeanProvider(FileTools.class), mapper, taken);
        MockHttpServletRequest request = new MockHttpServletRequest("POST", ResidentClient.MCP_PATH);
        request.setContent(new byte[] {1});
        MockHttpServletResponse response = new MockHttpServletResponse();

        address.handleRequest(request, response);

        assertThat(response.getStatus()).isEqualTo(503);
        assertThat(request.getInputStream().available()).as("the body is not read").isPositive();
    }
}
