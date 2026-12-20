// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.veridger.admin.app.AdminMode;
import org.veridger.admin.passkey.OwnerAccounts;
import org.veridger.admin.web.AdminProblems;
import org.veridger.domain.error.AdminCode;
import org.veridger.domain.error.AdminException;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.stereotype.Component;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.DefaultRedirectStrategy;
import org.springframework.security.web.RedirectStrategy;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.authentication.AuthenticationFailureHandler;
import org.springframework.security.web.csrf.CsrfException;
import org.springframework.security.web.util.matcher.MediaTypeRequestMatcher;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.servlet.LocaleResolver;

/**
 * Every refusal of the security chain ends here and nothing is written here: the failure is handed to the
 * {@link HandlerExceptionResolver}, so the one HTTP error advice renders the problem detail or HTML error page
 * (principle 3.8). The only thing decided here is where a browser goes after a failed login form: back to the login
 * page (with the code of the failure), while any other refusal flows through {@link HandlerExceptionResolver}. A failed
 * OpenID Connect sign-in is told apart by its cause ({@link #oidcToken}): a browser goes back to the login page, which says
 * what to do, and any other client gets a 403 problem with the same token.
 */
@Component
public final class SecurityFailures implements AuthenticationEntryPoint, AuthenticationFailureHandler,
        AccessDeniedHandler {

    /** The provider answered with {@code access_denied}: the person cancelled or the provider refused. */
    static final String OIDC_CANCELLED = "OIDC_CANCELLED";
    /** The provider did not verify the e-mail address. */
    static final String OIDC_EMAIL_UNVERIFIED = "OIDC_EMAIL_UNVERIFIED";
    /** A verified address that is not the owner's at the configured issuer. */
    static final String OIDC_NOT_OWNER = "OIDC_NOT_OWNER";
    /** The callback found no sign-in it started: it expired, was used already, or began in another browser. */
    static final String OIDC_SIGN_IN_EXPIRED = "OIDC_SIGN_IN_EXPIRED";
    /** Any other failure of the answer of the provider (ID token, nonce, token endpoint). */
    static final String OIDC_FAILED = "OIDC_FAILED";

    /** The token of each error code that names a cause; every other code is {@link #OIDC_FAILED}. */
    private static final Map<String, String> OIDC_TOKENS = Map.of(
            OAuth2ErrorCodes.ACCESS_DENIED, OIDC_CANCELLED,
            OwnerOidcUserService.EMAIL_UNVERIFIED, OIDC_EMAIL_UNVERIFIED,
            OwnerOidcUserService.NOT_OWNER, OIDC_NOT_OWNER,
            "authorization_request_not_found", OIDC_SIGN_IN_EXPIRED,
            "invalid_state_parameter", OIDC_SIGN_IN_EXPIRED);

    private final HandlerExceptionResolver resolver;
    private final LocaleResolver locales;
    private final AdminProblems problems;
    private final AdminMode mode;
    private final MediaTypeRequestMatcher browser = new MediaTypeRequestMatcher(MediaType.TEXT_HTML);
    private final RedirectStrategy redirects = new DefaultRedirectStrategy();

    public SecurityFailures(@Qualifier("handlerExceptionResolver") HandlerExceptionResolver resolver,
            LocaleResolver locales, AdminProblems problems, AdminMode mode) {
        this.resolver = resolver;
        this.locales = locales;
        this.problems = problems;
        this.mode = mode;
        this.browser.setIgnoredMediaTypes(Set.of(MediaType.ALL));
    }

    /** No credentials, for a client that wants a problem (the JSON endpoints): 401. */
    @Override
    public void commence(HttpServletRequest request, HttpServletResponse response, AuthenticationException failure) {
        resolver.resolveException(request, response, null, exception(failure));
    }

    /** A refusal of the ledger itself (an {@link AdminException}) that a filter met before the controllers: the problem it is. */
    public void refuse(HttpServletRequest request, HttpServletResponse response, AdminException refusal) {
        resolver.resolveException(request, response, null, refusal);
    }

    /** A failed sign-in (login form, bearer token, OpenID Connect). */
    @Override
    public void onAuthenticationFailure(HttpServletRequest request, HttpServletResponse response,
            AuthenticationException failure) throws IOException {
        if (failure instanceof OAuth2AuthenticationException oauth) {
            String token = oidcToken(oauth.getError().getErrorCode());
            if (browser.matches(request)) {
                redirects.sendRedirect(request, response, "/login?error=" + token);
                return;
            }
            resolver.resolveException(request, response, null, new ErrorResponseException(HttpStatus.FORBIDDEN,
                    problems.problem(HttpStatus.FORBIDDEN, token, locales.resolveLocale(request)), oauth));
            return;
        }
        AdminException problem = exception(failure);
        if (browser.matches(request)) {
            redirects.sendRedirect(request, response, "/login?error=" + problem.code().token());
            return;
        }
        resolver.resolveException(request, response, null, problem);
    }

    /** A request that is allowed to run only with something it does not have: the CSRF token, or the setup mode. */
    @Override
    public void handle(HttpServletRequest request, HttpServletResponse response, AccessDeniedException failure)
            throws IOException {
        if (!(failure instanceof CsrfException) && mode == AdminMode.CONSOLE
                && HttpMethod.GET.matches(request.getMethod()) && browser.matches(request)
                && OwnerAccounts.isEnrolmentOnly(SecurityContextHolder.getContext().getAuthentication())) {
            redirects.sendRedirect(request, response, "/passkeys");
            return;
        }
        Exception problem;
        if (failure instanceof CsrfException) {
            problem = new AdminException(AdminCode.CSRF_REJECTED, List.of());
        } else if (mode == AdminMode.SETUP) {
            problem = new InfrastructureException(InfrastructureCode.DRIVER_NOT_CONFIGURED, List.of());
        } else {
            // somebody is signed in (an anonymous request goes to the entry point), but with an authority that does not
            // reach this path: the enrolment session of a one-time code, or a bearer of the read-only endpoints
            problem = new ErrorResponseException(HttpStatus.FORBIDDEN,
                    problems.problem(HttpStatus.FORBIDDEN, AdminProblems.FORBIDDEN, locales.resolveLocale(request)),
                    failure);
        }
        resolver.resolveException(request, response, null, problem);
    }

    /** The token of the cause of a failed OpenID Connect sign-in, by the error code Spring Security or the owner rule set. */
    static String oidcToken(String errorCode) {
        return OIDC_TOKENS.getOrDefault(errorCode, OIDC_FAILED);
    }

    private static AdminException exception(AuthenticationException failure) {
        return failure instanceof AdminAuthenticationException admin ? new AdminException(admin.code(), List.of())
                : new AdminException(AdminCode.UNAUTHORIZED, List.of());
    }
}
