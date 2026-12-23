// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.session;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.util.Collections;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.DefaultRedirectStrategy;
import org.springframework.security.web.RedirectStrategy;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.veridger.admin.passkey.OwnerAccounts;
import org.veridger.application.admin.AdminSessionService;
import org.veridger.application.admin.AdminSessionService.RestoreResult;
import org.veridger.application.admin.AdminSessionService.RestoreStatus;
import org.veridger.application.admin.AdminSessionService.VerifyResult;
import org.veridger.application.admin.AdminSessionService.VerifyStatus;
import org.veridger.domain.value.OwnerIdentity;

/**
 * Enforces real-time server-side revocation and client-fingerprint binding for active owner {@link HttpSession}s,
 * transparently restores valid pre-expiry sessions from {@code LEDGER_ADMIN_AUTH} cookies with single-use token
 * rotation, and redirects already-authenticated owners away from {@code GET /login}.
 */
@Component
public final class AdminSessionFilter extends OncePerRequestFilter {

    private final ObjectProvider<AdminSessionService> sessions;
    private final AdminSessionCookies cookies;
    private final SessionSignIn signIn;
    private final HttpSessionSecurityContextRepository httpSessions = new HttpSessionSecurityContextRepository();
    private final RedirectStrategy redirects = new DefaultRedirectStrategy();

    public AdminSessionFilter(ObjectProvider<AdminSessionService> sessions, AdminSessionCookies cookies,
            SessionSignIn signIn) {
        this.sessions = sessions;
        this.cookies = cookies;
        this.signIn = signIn;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = path(request);
        if ("/healthz".equals(path) || "/logout".equals(path) || "/login/ott".equals(path)
                || "/login/webauthn".equals(path) || "/favicon.ico".equals(path) || "/favicon.svg".equals(path)
                || path.startsWith("/css/") || path.startsWith("/js/")
                || path.startsWith("/oauth2/") || path.startsWith("/login/oauth2/")) {
            return true;
        }
        return "/login".equals(path) && !HttpMethod.GET.matches(request.getMethod());
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        AdminSessionService service = sessions.getIfAvailable();
        Authentication current = SecurityContextHolder.getContext().getAuthentication();
        if (AdminSessionContextRepository.hasOwnerAuthority(current)) {
            if (handleActiveOwner(request, response, service)) {
                return;
            }
            chain.doFilter(request, response);
            return;
        }
        if (service != null && !OwnerAccounts.isEnrolmentOnly(current)
                && request.getHeader(HttpHeaders.AUTHORIZATION) == null
                && (HttpMethod.GET.matches(request.getMethod()) || HttpMethod.HEAD.matches(request.getMethod()))) {
            String rawToken = cookies.extractRawToken(request);
            if (rawToken != null && !rawToken.isBlank()
                    && handleCookieRestore(request, response, service, rawToken)) {
                return;
            }
        }
        chain.doFilter(request, response);
    }

    private boolean handleActiveOwner(HttpServletRequest request, HttpServletResponse response,
            @Nullable AdminSessionService service) throws IOException {
        HttpSession session = request.getSession(false);
        Object familyObj = session == null ? null : session.getAttribute(AdminSessionCookies.FAMILY_ID_ATTR);
        if (service != null && familyObj instanceof String familyId && !familyId.isBlank()) {
            VerifyResult verified = service.verifyAndTouch(familyId, ClientFingerprint.classify(request));
            if (verified.status() != VerifyStatus.VALID) {
                cookies.invalidateCurrent(request, response);
                return false;
            }
        }
        if (isBrowserGetLogin(request)) {
            redirects.sendRedirect(request, response, "/");
            return true;
        }
        return false;
    }

    private boolean handleCookieRestore(HttpServletRequest request, HttpServletResponse response,
            AdminSessionService service, String rawToken) throws IOException {
        RestoreResult restored = service.restoreAndRotate(rawToken, ClientFingerprint.classify(request),
                signIn.configured());
        if (restored.status() != RestoreStatus.RESTORED && restored.status() != RestoreStatus.RESTORED_GRACE) {
            cookies.clearAuthCookie(response);
            return false;
        }
        OwnerIdentity ownerIdentity = Objects.requireNonNull(restored.ownerIdentity(), "ownerIdentity");
        RestoredOwnerAuthentication auth = new RestoredOwnerAuthentication(ownerIdentity,
                restored.principalName(), restored.signInMethod());
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(auth);
        SecurityContextHolder.setContext(context);
        HttpSession fresh = newSession(request);
        fresh.setAttribute(AdminSessionCookies.FAMILY_ID_ATTR, restored.familyId());
        httpSessions.saveContext(context, request, response);
        if (restored.status() == RestoreStatus.RESTORED && restored.newRawToken() != null) {
            cookies.writeAuthCookie(response, restored.newRawToken(), restored.maxAgeSeconds());
        }
        if (isBrowserGetLogin(request)) {
            redirects.sendRedirect(request, response, "/");
            return true;
        }
        return false;
    }

    /**
     * The server session that receives a restored sign-in, under an id that the server issues in this response. A session
     * that the request already carries (one made before the sign-in, whatever its origin) loses every attribute it holds
     * (its CSRF token among them) and gets a new id, as the fixation protection of the sign-in forms does
     * ({@code changeSessionId}); the earlier id then names no session.
     */
    private static HttpSession newSession(HttpServletRequest request) {
        HttpSession carried = request.getSession(false);
        if (carried == null) {
            return request.getSession(true);
        }
        for (String name : Collections.list(carried.getAttributeNames())) {
            carried.removeAttribute(name);
        }
        request.changeSessionId();
        return request.getSession(true);
    }

    private static boolean isBrowserGetLogin(HttpServletRequest request) {
        return HttpMethod.GET.matches(request.getMethod()) && "/login".equals(path(request));
    }

    private static String path(HttpServletRequest request) {
        String contextPath = request.getContextPath();
        String uri = request.getRequestURI();
        if (contextPath != null && !contextPath.isEmpty() && uri.startsWith(contextPath)) {
            return uri.substring(contextPath.length());
        }
        return uri;
    }
}
