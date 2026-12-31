// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.security;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.web.access.AccessDeniedHandlerImpl;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.csrf.MissingCsrfTokenException;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** The refusals of the MCP chain that the access-denied handler answers ({@link McpAccessDeniedHandler}). */
@VeridgerKind("UNIT")
class McpAccessDeniedHandlerTest {

    private final List<AuthenticationException> challenged = new ArrayList<>();
    private final McpAccessDeniedHandler handler = new McpAccessDeniedHandler(
            (_, response, failure) -> {
                challenged.add(failure);
                response.setStatus(401);
            }, new AccessDeniedHandlerImpl());

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    private int answer(HttpServletRequest request, @Nullable Authentication auth, AccessDeniedException denied)
            throws Exception {
        challenged.clear();
        SecurityContextHolder.clearContext();
        if (auth != null) {
            SecurityContextHolder.getContext().setAuthentication(auth);
        }
        MockHttpServletResponse response = new MockHttpServletResponse();
        handler.handle(request, response, denied);
        return response.getStatus();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6754")
    @Test
    @DisplayName("RES-08: a CSRF refusal of a caller who is not signed in and sends no cookie is the bearer challenge (nobody, anonymous, not authenticated, an empty cookie list); a cookie, an authenticated caller or another refusal is 403")
    void csrfRefusalsOfClientsWithoutCookiesAreTheBearerChallenge() throws Exception {
        MissingCsrfTokenException csrf = new MissingCsrfTokenException(null);
        MockHttpServletRequest plain = new MockHttpServletRequest("POST", "/mcp");
        HttpServletRequest emptyCookies = new HttpServletRequestWrapper(new MockHttpServletRequest("POST", "/mcp")) {
            @Override
            public Cookie[] getCookies() {
                return new Cookie[0];
            }
        };
        MockHttpServletRequest withCookie = new MockHttpServletRequest("POST", "/mcp");
        withCookie.setCookies(new Cookie("JSESSIONID", "0123456789ABCDEF"));
        Authentication anonymous = new AnonymousAuthenticationToken("key", "anonymousUser",
                AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS"));
        Authentication notAuthenticated = UsernamePasswordAuthenticationToken.unauthenticated("agent", "secret");
        Authentication agent = UsernamePasswordAuthenticationToken.authenticated("agent", null,
                AuthorityUtils.createAuthorityList("ROLE_AGENT"));

        assertThat(answer(plain, null, csrf)).as("nobody signed in").isEqualTo(401);
        assertThat(challenged).singleElement().satisfies(failure -> {
            assertThat(failure).hasMessage("Bearer token required");
            assertThat(failure.getCause()).isSameAs(csrf);
        });
        assertThat(answer(plain, anonymous, csrf)).as("anonymous").isEqualTo(401);
        assertThat(answer(plain, notAuthenticated, csrf)).as("not authenticated").isEqualTo(401);
        assertThat(answer(emptyCookies, null, csrf)).as("an empty cookie list").isEqualTo(401);

        assertThat(answer(withCookie, null, csrf)).as("a cookie").isEqualTo(403);
        assertThat(challenged).isEmpty();
        assertThat(answer(plain, agent, csrf)).as("an authenticated caller").isEqualTo(403);
        assertThat(challenged).isEmpty();
        assertThat(answer(plain, null, new AccessDeniedException("denied"))).as("another refusal").isEqualTo(403);
        assertThat(challenged).isEmpty();
    }
}
