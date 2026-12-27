// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;
import java.util.function.Function;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.ProbeController;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** ADM-001, ADM-002, ADM-036: the security headers on every class of response, and what a server error shows. */
@VeridgerKind("INT")
@AdminTest
@RequiredArgsConstructor
class SecurityHeadersTest {

    /** The security headers of every response; the policy allows no inline script, no inline style and no eval. */
    static final Map<String, String> SECURITY_HEADERS = Map.of(
            "Content-Security-Policy", "default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' data:; "
                    + "font-src 'self'; connect-src 'self'; frame-ancestors 'none'; form-action 'self'; base-uri 'none'; "
                    + "object-src 'none'",
            "X-Frame-Options", "DENY",
            "X-Content-Type-Options", "nosniff",
            "Referrer-Policy", "no-referrer");

    /** One class of response: how to ask for it. */
    private record Response(String name, Function<Browser, MockHttpServletRequestBuilder> ask,
            boolean signedIn) {

        @Override
        public String toString() {
            return name;
        }
    }

    static Stream<Response> classes() {
        return Stream.of(
                new Response("page", b -> b.get("/login"), false),
                new Response("static asset", b -> b.get("/css/base.css"), false),
                new Response("health", b -> b.get("/healthz").accept(MediaType.APPLICATION_JSON), false),
                new Response("redirect", b -> b.get("/"), false),
                new Response("401", b -> b.get("/api/session").accept(MediaType.APPLICATION_JSON), false),
                new Response("404", b -> b.get("/no-such-page").accept(MediaType.APPLICATION_JSON), true),
                new Response("5xx", b -> b.get("/probe/fail").accept(MediaType.APPLICATION_JSON), true));
    }

    private final MockMvc mvc;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7875")
    @ParameterizedTest
    @MethodSource("classes")
    @DisplayName("ADM-002: CSP and the security headers are on every class of response; no inline script or style")
    void adm002_everyClassOfResponseCarriesTheHeaders(Response response) throws Exception {
        Browser browser = response.signedIn() ? Browser.signedIn(mvc) : new Browser(mvc);

        MvcResult result = browser.perform(response.ask().apply(browser)).andReturn();

        SECURITY_HEADERS.forEach((name, value) ->
                assertThat(result.getResponse().getHeader(name)).as(name).isEqualTo(value));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7876")
    @Test
    @DisplayName("ADM-001: /healthz is public, 200, and carries the headers; no other actuator endpoint is exposed")
    void adm001_health() throws Exception {
        Browser browser = new Browser(mvc);

        browser.perform(browser.get("/healthz").accept(MediaType.APPLICATION_JSON)).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("UP"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                        .string("X-Frame-Options", "DENY"));
        browser.perform(browser.get("/env").accept(MediaType.APPLICATION_JSON)).andExpect(status().isUnauthorized());
        Browser owner = Browser.signedIn(mvc);
        owner.perform(owner.get("/env").accept(MediaType.APPLICATION_JSON)).andExpect(status().isNotFound());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7877")
    @Test
    @DisplayName("ADM-036: a server error is a problem detail with code and trace id, without the text of the failure")
    void adm036_serverErrorShowsNoInternalDetail() throws Exception {
        Browser owner = Browser.signedIn(mvc);

        String body = owner.perform(owner.get("/probe/fail").accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isInternalServerError()).andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
                .andExpect(jsonPath("$.traceId").isNotEmpty())
                .andReturn().getResponse().getContentAsString();
        assertThat(body).doesNotContain(ProbeController.INTERNAL_DETAIL).doesNotContain("Exception")
                .doesNotContain("at org.");

        owner.perform(owner.get("/probe/fail").accept(MediaType.TEXT_HTML)).andExpect(status().isInternalServerError())
                .andExpect(content().string(containsString("INTERNAL_ERROR")))
                // by this mark the script of the console tells the error page from a form that is shown again
                .andExpect(content().string(containsString("data-error-page")))
                .andExpect(content().string(org.hamcrest.Matchers.not(containsString(ProbeController.INTERNAL_DETAIL))));
    }
}
