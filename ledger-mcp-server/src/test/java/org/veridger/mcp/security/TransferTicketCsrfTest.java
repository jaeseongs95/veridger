// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Objects;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.web.csrf.CsrfFilter;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.CsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfTokenRequestHandler;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * the CSRF protection of {@code POST /attachments/upload-chunk} stays on, and its token is the signed upload ticket. Run
 * with the filter of Spring Security itself, so what the chain does is what is tested: a request that carries a valid ticket
 * passes, any other one is answered with 403 by the filter, before the body is read.
 */
@VeridgerKind("UNIT")
class TransferTicketCsrfTest {

    private static final String HEADER = "X-Veridger-Upload";
    private static final String UPLOAD_PATH = "/attachments/upload-chunk";
    private static final Set<String> VALID = Set.of("ticket-1", "ticket-2");

    private final CsrfTokenRepository repository = TransferTicketCsrf.repository(HEADER, VALID::contains);
    private final CsrfTokenRequestHandler handler = TransferTicketCsrf.handler();

    private static MockHttpServletRequest request(String method, String... ticketHeaders) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, UPLOAD_PATH);
        for (String value : ticketHeaders) {
            request.addHeader(HEADER, value);
        }
        return request;
    }

    /** The result of the Spring Security CSRF filter configured as the chain configures it: the status, and whether the chain went on. */
    private record Outcome(int status, boolean passed) {
    }

    private Outcome run(MockHttpServletRequest request) throws Exception {
        CsrfFilter filter = new CsrfFilter(repository);
        filter.setRequestHandler(handler);
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(request, response, chain);
        return new Outcome(response.getStatus(), chain.getRequest() != null);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6763")
    @Test
    @DisplayName("the filter lets a POST with a valid ticket pass, and answers a POST with no ticket, an invalid one, or two headers with 403 without passing it on")
    void onlyAValidTicketPasses() throws Exception {
        assertThat(run(request("POST", "ticket-1"))).isEqualTo(new Outcome(200, true));
        assertThat(run(request("POST", "ticket-2"))).isEqualTo(new Outcome(200, true));

        assertThat(run(request("POST"))).as("no ticket").isEqualTo(new Outcome(403, false));
        assertThat(run(request("POST", "forged"))).as("an invalid ticket").isEqualTo(new Outcome(403, false));
        assertThat(run(request("POST", "ticket-1", "ticket-2"))).as("two ticket headers").isEqualTo(new Outcome(403, false));
        assertThat(run(request("POST", "ticket-1", "forged"))).as("a valid and an invalid header").isEqualTo(new Outcome(403, false));
        assertThat(run(request("POST", ""))).as("an empty ticket").isEqualTo(new Outcome(403, false));
        assertThat(run(request("PUT"))).as("another unsafe method with no ticket").isEqualTo(new Outcome(403, false));
        assertThat(run(request("DELETE", "forged"))).as("another unsafe method, forged").isEqualTo(new Outcome(403, false));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6764")
    @Test
    @DisplayName("the token of the request is read from the ticket header only, never from the _csrf parameter, so a body is not parsed to find it")
    void theParameterIsNotATokenAndIsNotRead() throws Exception {
        MockHttpServletRequest parameterOnly = request("POST");
        parameterOnly.setParameter("_csrf", "ticket-1");
        assertThat(run(parameterOnly)).as("a valid ticket in the parameter, none in the header").isEqualTo(new Outcome(403, false));

        MockHttpServletRequest both = request("POST", "forged");
        both.setParameter("_csrf", "ticket-1");
        assertThat(run(both)).as("a valid ticket in the parameter, a forged one in the header").isEqualTo(new Outcome(403, false));

        MockHttpServletRequest counting = new MockHttpServletRequest("POST", UPLOAD_PATH) {
            @Override
            public String getParameter(String name) {
                throw new AssertionError("the parameter " + name + " must not be read: the body would be parsed");
            }
        };
        counting.addHeader(HEADER, "ticket-1");
        assertThat(run(counting)).isEqualTo(new Outcome(200, true));
        assertThat(handler.resolveCsrfTokenValue(request("POST", "ticket-1"),
                Objects.requireNonNull(repository.loadToken(request("POST", "ticket-1")))))
                .isEqualTo("ticket-1");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6765")
    @Test
    @DisplayName("a request that Spring Security treats as safe (GET, HEAD, OPTIONS, TRACE) needs no ticket from the CSRF filter")
    void safeMethodsAreNotChecked() throws Exception {
        for (String method : new String[] {"GET", "HEAD", "OPTIONS", "TRACE"}) {
            assertThat(run(request(method))).as(method).isEqualTo(new Outcome(200, true));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6766")
    @Test
    @DisplayName("the repository holds nothing: the expected token is the valid ticket of the request, nothing is saved, and a token that is made for a request without a ticket is random and never equal")
    void theRepositoryIsStateless() {
        CsrfToken loaded = Objects.requireNonNull(repository.loadToken(request("POST", "ticket-1")));
        assertThat(loaded.getToken()).isEqualTo("ticket-1");
        assertThat(loaded.getHeaderName()).isEqualTo(HEADER);
        assertThat(loaded.getParameterName()).isEqualTo("_csrf");
        assertThat(repository.loadToken(request("POST"))).isNull();
        assertThat(repository.loadToken(request("POST", "forged"))).isNull();
        assertThat(repository.loadToken(request("POST", "ticket-1", "ticket-2"))).isNull();

        MockHttpServletResponse response = new MockHttpServletResponse();
        repository.saveToken(loaded, request("POST", "ticket-1"), response);
        assertThat(response.getHeaderNames()).isEmpty();
        assertThat(response.getCookies()).isEmpty();

        CsrfToken first = repository.generateToken(request("POST"));
        CsrfToken second = repository.generateToken(request("POST"));
        assertThat(first.getToken()).isNotEqualTo(second.getToken()).isNotIn(VALID);
        assertThat(first.getHeaderName()).isEqualTo(HEADER);
    }
}
