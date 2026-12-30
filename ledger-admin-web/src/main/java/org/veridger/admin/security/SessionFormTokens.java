// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpMethod;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.CsrfTokenRepository;
import org.springframework.security.web.csrf.HttpSessionCsrfTokenRepository;

/**
 * The CSRF tokens of the admin web, kept in the HTTP session as Spring Security keeps them by default, with one difference: a
 * new session is made to keep a token only for a page the browser is shown, so that a form on it can be sent back (a
 * {@code GET} answered without an error, such as the sign-in page). A request that is refused makes no session for its token:
 * a form sent without a session (its token cannot match a token of a session that does not exist, and it is refused as
 * before) and a page of an error. With a session, every token is kept, changed and removed as by default.
 */
@RequiredArgsConstructor
final class SessionFormTokens implements CsrfTokenRepository {

    private final HttpSessionCsrfTokenRepository sessions;

    @Override
    public CsrfToken generateToken(HttpServletRequest request) {
        return sessions.generateToken(request);
    }

    @Override
    public void saveToken(@Nullable CsrfToken token, HttpServletRequest request, HttpServletResponse response) {
        if (token == null || request.getSession(false) != null || shownPage(request, response)) {
            sessions.saveToken(token, request, response);
        }
    }

    @Override
    public @Nullable CsrfToken loadToken(HttpServletRequest request) {
        return sessions.loadToken(request);
    }

    private static boolean shownPage(HttpServletRequest request, HttpServletResponse response) {
        return HttpMethod.GET.matches(request.getMethod()) && response.getStatus() < 400;
    }
}
