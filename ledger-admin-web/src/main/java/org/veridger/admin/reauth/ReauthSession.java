// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.reauth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.io.Serial;
import java.io.Serializable;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.web.util.WebUtils;
import org.veridger.application.admin.StepUpState;
import org.veridger.domain.value.OwnerIdentity;

/**
 * The one owner of the step-up re-authentication state of an owner HTTP session. A completed re-authentication
 * ({@link ReauthService}, {@link OidcReauthSupport}) stores one {@link Proof} in the session; every sensitive action
 * spends it through {@link StepUpState#requireAndConsume()}, so one re-authentication authorizes exactly one sensitive
 * action. A proof is valid for {@link #REAUTH_TTL} and strictly bound to the owner's current sign-in method
 * ({@code passkey}, {@code token}, or {@code oidc}).
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class ReauthSession {

    /** Validity window of a completed step-up re-authentication in the current owner HTTP session. */
    public static final Duration REAUTH_TTL = Duration.ofMinutes(5);

    /** The session attribute that holds the {@link Proof} of the latest completed re-authentication. */
    public static final String PROOF_ATTR = ReauthSession.class.getName() + ".proof";
    public static final String PASSKEY_OPTIONS_ATTR = ReauthSession.class.getName() + ".passkeyOptions";
    /** The session attribute that holds the {@link PendingOidc} the next authorization request of the session takes. */
    static final String OIDC_PENDING_ATTR = ReauthSession.class.getName() + ".oidcPending";
    /** The request attribute that says that this request spent the proof of its session. */
    public static final String SPENT_ATTR = ReauthSession.class.getName() + ".spent";

    /**
     * An OpenID Connect step-up the owner asked for and the browser has not started yet: who asked and the page to return
     * to. One value, so no request can read the owner of one step-up with the page of another. Serializable because it
     * lives in the HTTP session.
     */
    record PendingOidc(String actor, String returnTo) implements Serializable {

        @Serial
        private static final long serialVersionUID = 1L;
    }

    /**
     * A completed step-up re-authentication: the sign-in method it used and when it completed. Serializable because it
     * lives in the HTTP session.
     */
    public record Proof(String method, Instant verifiedAt) implements Serializable {

        @Serial
        private static final long serialVersionUID = 1L;

        /** Whether the proof was made with {@code currentMethod} and {@code now} lies in {@code [verifiedAt, verifiedAt + TTL)}. */
        boolean freshFor(String currentMethod, Instant now) {
            return Objects.equals(currentMethod, method) && !verifiedAt.isAfter(now)
                    && now.isBefore(verifiedAt.plus(REAUTH_TTL));
        }
    }

    /** Extracts the canonical sign-in method token from an {@link OwnerIdentity} prefix. */
    public static String methodOf(OwnerIdentity actor) {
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

    /**
     * The step-up state of {@code request} for {@code actor}: whether it holds a fresh proof matching {@code actor}'s
     * sign-in method now, and the gate that spends that proof. The gate reads the session again when it is called, so a
     * proof stored later in the same request can be spent, and a proof spent meanwhile by another request cannot.
     */
    public static StepUpState resolve(@Nullable HttpServletRequest request, OwnerIdentity actor, Clock clock) {
        String currentMethod = methodOf(actor);
        if (request == null || Objects.equals(StepUpState.METHOD_UNKNOWN, currentMethod)) {
            return StepUpState.unverified(currentMethod);
        }
        StepUpState.Proof gate = () -> spend(request, currentMethod, clock);
        Proof proof = freshProof(request.getSession(false), currentMethod, clock.instant());
        if (proof == null) {
            return new StepUpState(false, currentMethod, null, gate);
        }
        return StepUpState.verified(currentMethod, proof.verifiedAt(), gate);
    }

    /** Stores a completed step-up re-authentication made with {@code method} at {@code now}, replacing an earlier one. */
    public static void markVerified(HttpSession session, String method, Instant now) {
        synchronized (WebUtils.getSessionMutex(session)) {
            session.setAttribute(PROOF_ATTR, new Proof(method, now));
        }
    }

    /** Marks the session for an OpenID Connect step-up of {@code actor}, replacing one that was not started yet. */
    static void requestOidc(HttpSession session, OwnerIdentity actor, @Nullable String returnTo) {
        synchronized (WebUtils.getSessionMutex(session)) {
            session.setAttribute(OIDC_PENDING_ATTR, new PendingOidc(actor.value(), safeReturnTo(returnTo)));
        }
    }

    /** Takes the pending OpenID Connect step-up out of the session, so exactly one authorization request carries it. */
    static @Nullable PendingOidc takeOidc(HttpSession session) {
        synchronized (WebUtils.getSessionMutex(session)) {
            if (!(session.getAttribute(OIDC_PENDING_ATTR) instanceof PendingOidc pending)) {
                return null;
            }
            session.removeAttribute(OIDC_PENDING_ATTR);
            return pending;
        }
    }

    /** Removes a fresh proof atomically for the session, so two requests of one session cannot both spend it. */
    private static boolean spend(HttpServletRequest request, String currentMethod, Clock clock) {
        HttpSession session = request.getSession(false);
        if (session == null) {
            return false;
        }
        synchronized (WebUtils.getSessionMutex(session)) {
            if (freshProof(session, currentMethod, clock.instant()) == null) {
                return false;
            }
            session.removeAttribute(PROOF_ATTR);
        }
        request.setAttribute(SPENT_ATTR, true);
        return true;
    }

    /** Whether {@code request} spent the proof of its session: also when the action it was spent for was refused then. */
    public static boolean spentIn(HttpServletRequest request) {
        return Boolean.TRUE.equals(request.getAttribute(SPENT_ATTR));
    }

    private static @Nullable Proof freshProof(@Nullable HttpSession session, String currentMethod, Instant now) {
        if (session != null && session.getAttribute(PROOF_ATTR) instanceof Proof proof
                && proof.freshFor(currentMethod, now)) {
            return proof;
        }
        return null;
    }

    /** Restricts post-reauth redirects to safe same-origin relative paths (default {@code /oauth}). */
    public static String safeReturnTo(@Nullable String raw) {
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
