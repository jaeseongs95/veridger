// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.UUID;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.CsrfTokenRepository;
import org.springframework.security.web.csrf.DefaultCsrfToken;
import org.springframework.stereotype.Component;

/**
 * The CSRF token repository of a stateless chain: it keeps no token, so each request meets a new random one, and it makes
 * no HTTP session and sets no cookie. The default repository of Spring Security keeps its token in the HTTP session and
 * makes one for the first request that the CSRF filter checks; a chain that keeps no session must not let it.
 */
@Component
@NullMarked
public final class NoStoredCsrfTokens implements CsrfTokenRepository {

    private static final String HEADER_NAME = "X-CSRF-TOKEN";
    private static final String PARAMETER_NAME = "_csrf";

    @Override
    public CsrfToken generateToken(HttpServletRequest request) {
        return new DefaultCsrfToken(HEADER_NAME, PARAMETER_NAME, UUID.randomUUID().toString());
    }

    @Override
    public void saveToken(@Nullable CsrfToken token, HttpServletRequest request, HttpServletResponse response) {
        // stateless: nothing is kept between requests, and no session or cookie is made
    }

    @Override
    public @Nullable CsrfToken loadToken(HttpServletRequest request) {
        return null;
    }
}
