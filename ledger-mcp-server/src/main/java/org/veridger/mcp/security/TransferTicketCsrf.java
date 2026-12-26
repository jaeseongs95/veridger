// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.function.Predicate;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.CsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.security.web.csrf.CsrfTokenRequestHandler;
import org.springframework.security.web.csrf.DefaultCsrfToken;

/**
 * The CSRF protection of the upload path {@code POST /attachments/upload-chunk}: the CSRF token is the signed upload ticket.
 *
 * <p>Spring Security's CSRF filter stays on for the chain, with its default rule (every method except GET, HEAD, TRACE and
 * OPTIONS). Its token is not kept in a session or a cookie, as the chain is stateless and has no credential that a browser
 * attaches by itself. The token that the filter expects is the value of the {@code X-Veridger-Upload} header, and only if
 * that value is a valid ticket (signed, not expired, issued for an upload): a request without a valid ticket meets a random
 * token that nothing can send, and the filter answers it with 403 before any other part of the request is read. The token that
 * the request sends is read from the same header only, never from the {@code _csrf} parameter, because reading a parameter of
 * a multipart request parses the body, which the ticket check exists to precede. A cross-origin page cannot add the header to
 * a request (a custom header makes it subject to a CORS preflight), so a forged request carries no token.
 */
@NullMarked
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class TransferTicketCsrf {

    private static final String PARAMETER_NAME = "_csrf";

    /** The repository that holds no token: the expected token is the valid ticket of the request, if there is one. */
    static CsrfTokenRepository repository(String header, Predicate<String> valid) {
        return new TicketRepository(header, valid);
    }

    /** The handler that reads the token of the request from the ticket header only: it never parses the body. */
    static CsrfTokenRequestHandler handler() {
        return new HeaderOnlyHandler();
    }

    private record TicketRepository(String header, Predicate<String> valid) implements CsrfTokenRepository {

        @Override
        public CsrfToken generateToken(HttpServletRequest request) {
            return new DefaultCsrfToken(header, PARAMETER_NAME, UUID.randomUUID().toString());
        }

        @Override
        public void saveToken(@Nullable CsrfToken token, HttpServletRequest request, HttpServletResponse response) {
            // stateless: the ticket is the token and the client keeps it
        }

        @Override
        public @Nullable CsrfToken loadToken(HttpServletRequest request) {
            List<String> values = Collections.list(request.getHeaders(header));
            if (values.size() == 1 && valid.test(values.getFirst())) {
                return new DefaultCsrfToken(header, PARAMETER_NAME, values.getFirst());
            }
            return null;
        }
    }

    private static final class HeaderOnlyHandler extends CsrfTokenRequestAttributeHandler {

        @Override
        public @Nullable String resolveCsrfTokenValue(HttpServletRequest request, CsrfToken csrfToken) {
            return request.getHeader(csrfToken.getHeaderName());
        }
    }
}
