// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.veridger.admin.app.LedgerAdminProperties;
import org.veridger.admin.app.SignInMethod;
import org.veridger.admin.security.AdminSecurityConfiguration;
import org.veridger.admin.security.AdminTokenProvider;
import org.veridger.domain.error.AdminCode;
import org.veridger.domain.error.AdminException;

/**
 * Single-use re-authentication guard for high-impact console actions (global work-rule set toggling and global
 * work-rule set publishing). Fresh proofs are stamped onto the current {@link HttpSession} by the unified
 * {@code /reauth/*} endpoints ({@link org.veridger.admin.reauth.ReauthController}), remain valid for at most
 * {@link #REAUTH_WINDOW}, and are consumed on use.
 */
@Service
public class OwnerReauthService {

    /** Maximum age of an explicit re-authentication proof before it must be renewed. */
    public static final Duration REAUTH_WINDOW = Duration.ofMinutes(5);

    private final LedgerAdminProperties properties;
    private final AdminTokenProvider tokenProvider;
    private final Clock clock;

    public OwnerReauthService(LedgerAdminProperties properties, AdminTokenProvider tokenProvider, Clock clock) {
        this.properties = properties;
        this.tokenProvider = tokenProvider;
        this.clock = clock;
    }

    /** Active sign-in method configured for this admin web instance. */
    public SignInMethod activeMethod() {
        return properties.effectiveSignIn();
    }

    /** Whether the current HTTP session already holds an unexpired explicit re-auth stamp. */
    public boolean hasFreshReauth(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session == null) {
            return false;
        }
        Object stamped = session.getAttribute(AdminSecurityConfiguration.REAUTH_AT_ATTR);
        if (!(stamped instanceof Instant at)) {
            return false;
        }
        Instant now = clock.instant();
        return !at.isAfter(now) && !at.plus(REAUTH_WINDOW).isBefore(now);
    }

    /**
     * Requires and consumes fresh owner re-authentication for the active sign-in method.
     * For {@link SignInMethod#TOKEN}, an inline {@code inlineToken} submitted on the form is verified directly
     * without requiring a separate round-trip; otherwise a fresh session proof from {@code /reauth/*} is consumed.
     */
    public void requireAndConsume(HttpServletRequest request, @Nullable String inlineToken) {
        SignInMethod method = activeMethod();
        if (method == SignInMethod.TOKEN && inlineToken != null && !inlineToken.isBlank()) {
            if (!tokenProvider.verifyOwnerToken(inlineToken)) {
                throw new AdminException(AdminCode.REAUTH_INVALID, List.of());
            }
            clearStamp(request);
            return;
        }
        if (hasFreshReauth(request)) {
            clearStamp(request);
            return;
        }
        throw new AdminException(AdminCode.REAUTH_REQUIRED, List.of());
    }

    private static void clearStamp(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session != null) {
            session.removeAttribute(AdminSecurityConfiguration.REAUTH_AT_ATTR);
        }
    }
}
