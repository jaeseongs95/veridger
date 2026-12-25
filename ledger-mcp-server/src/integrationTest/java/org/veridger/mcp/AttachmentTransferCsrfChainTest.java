// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.mcp.support.McpServerTest;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.csrf.CsrfFilter;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * the chain of the two transfer paths of the running server keeps Spring Security's CSRF filter for the upload path
 * (it is not told to ignore the path): a POST with no ticket is stopped by that filter itself, before the authorization of
 * the chain and before the body is read.
 */
@VeridgerKind("INT")
@McpServerTest
class AttachmentTransferCsrfChainTest {

    private static final String UPLOAD_PATH = "/attachments/upload-chunk";

    private final SecurityFilterChain chain;

    AttachmentTransferCsrfChainTest(@Qualifier("attachmentTransferSecurity") SecurityFilterChain chain) {
        this.chain = chain;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9513")
    @Test
    @DisplayName("the transfer chain has the CSRF filter, and the filter itself answers a POST to the upload path with no ticket, a forged ticket or the ticket only in the _csrf parameter with 403, and lets a GET on it pass")
    void theCsrfFilterGuardsTheUploadPath() throws Exception {
        CsrfFilter csrf = chain.getFilters().stream().filter(CsrfFilter.class::isInstance).map(CsrfFilter.class::cast)
                .findFirst().orElseThrow(() -> new AssertionError("the transfer chain has no CSRF filter"));

        MockHttpServletRequest noTicket = new MockHttpServletRequest("POST", UPLOAD_PATH);
        MockHttpServletRequest forged = new MockHttpServletRequest("POST", UPLOAD_PATH);
        forged.addHeader("X-Veridger-Upload", "forged");
        MockHttpServletRequest parameterOnly = new MockHttpServletRequest("POST", UPLOAD_PATH);
        parameterOnly.setParameter("_csrf", "forged");
        for (MockHttpServletRequest request : new MockHttpServletRequest[] {noTicket, forged, parameterOnly}) {
            assertThat(chain.matches(request)).isTrue();
            MockHttpServletResponse response = new MockHttpServletResponse();
            MockFilterChain next = new MockFilterChain();
            csrf.doFilter(request, response, next);
            assertThat(response.getStatus()).isEqualTo(403);
            assertThat(next.getRequest()).as("the request was not passed on").isNull();
        }

        MockHttpServletRequest read = new MockHttpServletRequest("GET", UPLOAD_PATH);
        MockFilterChain next = new MockFilterChain();
        csrf.doFilter(read, new MockHttpServletResponse(), next);
        assertThat(next.getRequest()).as("a GET is not subject to the CSRF check").isNotNull();
    }
}
