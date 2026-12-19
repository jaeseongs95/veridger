// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.session;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.authentication.logout.LogoutHandler;
import org.springframework.stereotype.Component;
import org.veridger.application.admin.AdminSessionService;

/**
 * Revokes the backing server session family and clears the persistent {@code LEDGER_ADMIN_AUTH} cookie on logout.
 */
@Component
public class AdminSessionLogoutHandler implements LogoutHandler {

    private final ObjectProvider<AdminSessionService> sessions;
    private final AdminSessionCookies cookies;

    public AdminSessionLogoutHandler(ObjectProvider<AdminSessionService> sessions, AdminSessionCookies cookies) {
        this.sessions = sessions;
        this.cookies = cookies;
    }

    @Override
    public void logout(HttpServletRequest request, HttpServletResponse response, @Nullable Authentication authentication) {
        AdminSessionService service = sessions.getIfAvailable();
        if (service != null) {
            HttpSession session = request.getSession(false);
            String familyId = session != null
                    && session.getAttribute(AdminSessionCookies.FAMILY_ID_ATTR) instanceof String id ? id : null;
            service.revokeOnLogout(familyId, cookies.extractRawToken(request));
        }
        cookies.clearAuthCookie(response);
    }
}
