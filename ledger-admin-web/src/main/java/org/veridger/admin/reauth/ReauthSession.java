// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.reauth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import org.veridger.admin.security.AdminSecurityConfiguration;
import org.veridger.application.admin.StepUpState;
import org.veridger.domain.value.OwnerIdentity;

/**
 * Session-scoped step-up re-authentication state shared by {@link ReauthService}, {@link StepUpReauthResolver}, and
 * {@link OidcReauthSupport}. Valid for {@link #REAUTH_TTL} and strictly bound to the owner's current sign-in method
 * ({@code passkey}, {@code token}, or {@code oidc}).
 */
public final class ReauthSession {

    /** Validity window of a completed step-up re-authentication in the current owner HTTP session. */
    public static final Duration REAUTH_TTL = Duration.ofMinutes(5);

    public static final String VERIFIED_AT_ATTR = ReauthSession.class.getName() + ".verifiedAt";
    public static final String VERIFIED_METHOD_ATTR = ReauthSession.class.getName() + ".verifiedMethod";
    public static final String PASSKEY_OPTIONS_ATTR = ReauthSession.class.getName() + ".passkeyOptions";
    public static final String OIDC_PENDING_ATTR = ReauthSession.class.getName() + ".oidcPending";
    public static final String OIDC_RETURN_ATTR = ReauthSession.class.getName() + ".oidcReturnTo";
    public static final String OIDC_ACTOR_ATTR = ReauthSession.class.getName() + ".oidcActor";
    public static final String OIDC_STARTED_AT_ATTR = ReauthSession.class.getName() + ".oidcStartedAt";

    private ReauthSession() {
    }

    /** Extracts the canonical sign-in method token from an {@link OwnerIdentity} prefix. */
    public static String methodOf(OwnerIdentity actor) {
        if (actor == null) {
            return StepUpState.METHOD_UNKNOWN;
        }
        String value = actor.value();
        if (value.startsWith("passkey:")) {
            return StepUpState.METHOD_PASSKEY;
        }
        if (value.startsWith("oidc:")) {
            return StepUpState.METHOD_OIDC;
        }
        if (value.startsWith("token:")) {
            return StepUpState.METHOD_TOKEN;
        }
        return StepUpState.METHOD_UNKNOWN;
    }

    /** Resolves whether {@code request} currently holds a fresh step-up verification matching {@code actor}'s sign-in method. */
    public static StepUpState resolve(HttpServletRequest request, OwnerIdentity actor, Clock clock) {
        String currentMethod = methodOf(actor);
        if (request == null || Objects.equals(StepUpState.METHOD_UNKNOWN, currentMethod)) {
            return StepUpState.unverified(currentMethod);
        }
        HttpSession session = request.getSession(false);
        if (session == null) {
            return StepUpState.unverified(currentMethod);
        }
        Object atObj = session.getAttribute(VERIFIED_AT_ATTR);
        Object methodObj = session.getAttribute(VERIFIED_METHOD_ATTR);
        if (!(atObj instanceof Instant verifiedAt) || !(methodObj instanceof String verifiedMethod)) {
            return StepUpState.unverified(currentMethod);
        }
        if (!Objects.equals(currentMethod, verifiedMethod)) {
            return StepUpState.unverified(currentMethod);
        }
        Instant now = clock.instant();
        if (verifiedAt.isAfter(now) || !now.isBefore(verifiedAt.plus(REAUTH_TTL))) {
            return StepUpState.unverified(currentMethod);
        }
        return StepUpState.verified(currentMethod, verifiedAt);
    }

    /** Stamps a completed step-up verification onto {@code session}, including the single-use re-auth attribute. */
    public static void markVerified(HttpSession session, String method, Instant now) {
        session.setAttribute(VERIFIED_AT_ATTR, now);
        session.setAttribute(VERIFIED_METHOD_ATTR, method);
        session.setAttribute(AdminSecurityConfiguration.REAUTH_AT_ATTR, now);
    }

    /** Restricts post-reauth redirects to safe same-origin relative paths (default {@code /oauth}). */
    public static String safeReturnTo(String raw) {
        if (raw == null || raw.isBlank() || raw.length() > 512) {
            return "/oauth";
        }
        String trimmed = raw.strip();
        if (!trimmed.startsWith("/") || trimmed.startsWith("//") || trimmed.contains("\\") || trimmed.contains("#")) {
            return "/oauth";
        }
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (c < 0x20 || c == 0x7f) {
                return "/oauth";
            }
        }
        return trimmed;
    }
}
