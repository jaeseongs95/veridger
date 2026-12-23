// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.session;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.webauthn.authentication.WebAuthnAuthentication;
import org.springframework.stereotype.Component;
import org.veridger.admin.security.AdminTokenProvider;
import org.veridger.admin.security.OwnerActorResolver;
import org.veridger.application.admin.AdminSessionService;
import org.veridger.application.admin.AdminSessionService.IssuedSession;
import org.veridger.domain.rule.AdminSignInMethod;

/**
 * Delegates {@link HttpSession} persistence while issuing a server-tracked persistent session family and single-use
 * rotating {@code LEDGER_ADMIN_AUTH} cookie whenever an owner completes primary authentication (Passkey, OIDC, or
 * owner token form). Never issues persistent cookies for enrollment-only or bearer API authentications.
 */
@Component
public class AdminSessionContextRepository extends HttpSessionSecurityContextRepository {

    private final ObjectProvider<AdminSessionService> sessions;
    private final OwnerActorResolver owners;
    private final AdminSessionCookies cookies;
    private final SessionSignIn signIn;

    public AdminSessionContextRepository(ObjectProvider<AdminSessionService> sessions, OwnerActorResolver owners,
            AdminSessionCookies cookies, SessionSignIn signIn) {
        this.sessions = sessions;
        this.owners = owners;
        this.cookies = cookies;
        this.signIn = signIn;
    }

    @Override
    public void saveContext(SecurityContext context, HttpServletRequest request, HttpServletResponse response) {
        AdminSessionService service = sessions.getIfAvailable();
        Authentication auth = context.getAuthentication();
        if (service == null || !hasOwnerAuthority(auth) || auth instanceof RestoredOwnerAuthentication
                || hasFamily(request.getSession(false))) {
            super.saveContext(context, request, response);
            return;
        }
        // the family first: when it cannot be opened the sign-in fails and leaves no signed-in session without one
        IssuedSession issued = service.createSession(owners.of(auth), auth.getName(),
                signIn.forSignIn(signInMethod(auth)), ClientFingerprint.classify(request));
        super.saveContext(context, request, response);
        request.getSession().setAttribute(AdminSessionCookies.FAMILY_ID_ATTR, issued.familyId());
        cookies.writeAuthCookie(response, issued.rawToken(), issued.maxAgeSeconds());
        String staleToken = cookies.extractRawToken(request);
        if (staleToken != null && !staleToken.isBlank()) {
            service.revokeOnLogout(null, staleToken);
        }
    }

    private static boolean hasFamily(@Nullable HttpSession session) {
        return session != null && session.getAttribute(AdminSessionCookies.FAMILY_ID_ATTR) != null;
    }

    public static boolean hasOwnerAuthority(@Nullable Authentication authentication) {
        if (authentication == null || !authentication.isAuthenticated()) {
            return false;
        }
        return authentication.getAuthorities().stream()
                .anyMatch(granted -> Objects.equals(AdminTokenProvider.OWNER_AUTHORITY, granted.getAuthority()));
    }

    private static AdminSignInMethod signInMethod(Authentication authentication) {
        if (authentication instanceof WebAuthnAuthentication) {
            return AdminSignInMethod.PASSKEY;
        }
        if (authentication instanceof OAuth2AuthenticationToken) {
            return AdminSignInMethod.OIDC;
        }
        return AdminSignInMethod.TOKEN;
    }
}
