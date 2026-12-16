// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.reauth;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.DefaultOAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestCustomizers;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.web.DefaultRedirectStrategy;
import org.springframework.security.web.RedirectStrategy;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;
import org.springframework.security.web.authentication.SavedRequestAwareAuthenticationSuccessHandler;
import org.springframework.stereotype.Component;
import org.veridger.admin.security.OwnerActorResolver;
import org.veridger.application.admin.StepUpState;
import org.veridger.domain.value.OwnerIdentity;

/**
 * Adds forced re-authentication parameters ({@code max_age=0} and {@code prompt=login}) to OIDC authorization requests
 * initiated via {@code GET /reauth/oidc}, verifies the returned ID token's {@code auth_time} freshness per OIDC Core
 * §3.1.2.1, and stamps fresh step-up state on return before redirecting to the target page.
 */
@Component
public final class OidcReauthSupport {

    /** Allowed clock skew between this relying party and the OIDC provider when checking {@code auth_time}. */
    static final Duration AUTH_TIME_CLOCK_SKEW = Duration.ofSeconds(60);

    /** Maximum age of an {@code auth_time} claim accepted for a {@code max_age=0} step-up authentication. */
    static final Duration MAX_STEP_UP_AUTH_AGE = Duration.ofMinutes(5);

    private final OwnerActorResolver owners;
    private final Clock clock;
    private final RedirectStrategy redirects = new DefaultRedirectStrategy();

    public OidcReauthSupport(OwnerActorResolver owners, Clock clock) {
        this.owners = owners;
        this.clock = clock;
    }

    /** Creates the PKCE-enabled OIDC authorization request resolver that appends {@code max_age=0} & {@code prompt=login} on step-up. */
    public OAuth2AuthorizationRequestResolver authorizationRequestResolver(ClientRegistrationRepository registrations) {
        DefaultOAuth2AuthorizationRequestResolver delegate = new DefaultOAuth2AuthorizationRequestResolver(
                registrations, "/oauth2/authorization");
        delegate.setAuthorizationRequestCustomizer(OAuth2AuthorizationRequestCustomizers.withPkce());
        return new OAuth2AuthorizationRequestResolver() {
            @Override
            public OAuth2AuthorizationRequest resolve(HttpServletRequest request) {
                return applyStepUpParameters(request, delegate.resolve(request));
            }

            @Override
            public OAuth2AuthorizationRequest resolve(HttpServletRequest request, String clientRegistrationId) {
                return applyStepUpParameters(request, delegate.resolve(request, clientRegistrationId));
            }
        };
    }

    /** Creates the OIDC login success handler that completes pending step-up re-authentication and redirects back. */
    public AuthenticationSuccessHandler successHandler() {
        SavedRequestAwareAuthenticationSuccessHandler normalLogin = new SavedRequestAwareAuthenticationSuccessHandler();
        normalLogin.setDefaultTargetUrl("/");
        return (HttpServletRequest request, HttpServletResponse response, Authentication authentication) -> {
            HttpSession session = request.getSession(false);
            if (session != null && Boolean.TRUE.equals(session.getAttribute(ReauthSession.OIDC_PENDING_ATTR))) {
                session.removeAttribute(ReauthSession.OIDC_PENDING_ATTR);
                Object expectedActor = session.getAttribute(ReauthSession.OIDC_ACTOR_ATTR);
                Object returnTo = session.getAttribute(ReauthSession.OIDC_RETURN_ATTR);
                Object startedAtObj = session.getAttribute(ReauthSession.OIDC_STARTED_AT_ATTR);
                session.removeAttribute(ReauthSession.OIDC_ACTOR_ATTR);
                session.removeAttribute(ReauthSession.OIDC_RETURN_ATTR);
                session.removeAttribute(ReauthSession.OIDC_STARTED_AT_ATTR);
                OwnerIdentity current = owners.of(authentication);
                Instant now = clock.instant();
                Instant startedAt = startedAtObj instanceof Instant started ? started : null;
                if (expectedActor instanceof String expected && Objects.equals(expected, current.value())
                        && hasFreshAuthTime(authentication, startedAt, now)) {
                    ReauthSession.markVerified(session, StepUpState.METHOD_OIDC, now);
                }
                redirects.sendRedirect(request, response,
                        ReauthSession.safeReturnTo(returnTo instanceof String path ? path : "/oauth"));
                return;
            }
            normalLogin.onAuthenticationSuccess(request, response, authentication);
        };
    }

    /**
     * Enforces OIDC Core §3.1.2.1 for {@code max_age=0}: the ID token MUST include an {@code auth_time} claim showing
     * an authentication performed at or after the step-up request started (within clock skew) and not older than
     * {@link #MAX_STEP_UP_AUTH_AGE}.
     */
    static boolean hasFreshAuthTime(Authentication authentication, Instant startedAt, Instant now) {
        if (authentication == null || !(authentication.getPrincipal() instanceof OidcUser oidcUser)) {
            return false;
        }
        OidcIdToken idToken = oidcUser.getIdToken();
        if (idToken == null) {
            return false;
        }
        Instant authTime = idToken.getAuthenticatedAt();
        if (authTime == null) {
            return false;
        }
        if (authTime.isAfter(now.plus(AUTH_TIME_CLOCK_SKEW))) {
            return false;
        }
        Instant oldestAllowed = now.minus(MAX_STEP_UP_AUTH_AGE);
        if (startedAt != null) {
            Instant startedFloor = startedAt.minus(AUTH_TIME_CLOCK_SKEW);
            if (startedFloor.isAfter(oldestAllowed)) {
                oldestAllowed = startedFloor;
            }
        }
        return !authTime.isBefore(oldestAllowed);
    }

    private OAuth2AuthorizationRequest applyStepUpParameters(HttpServletRequest request,
            OAuth2AuthorizationRequest base) {
        if (base == null || request == null) {
            return base;
        }
        HttpSession session = request.getSession(false);
        if (session == null || !Boolean.TRUE.equals(session.getAttribute(ReauthSession.OIDC_PENDING_ATTR))) {
            return base;
        }
        session.setAttribute(ReauthSession.OIDC_STARTED_AT_ATTR, clock.instant());
        Map<String, Object> extra = new LinkedHashMap<>(base.getAdditionalParameters());
        extra.put("max_age", "0");
        extra.put("prompt", "login");
        return OAuth2AuthorizationRequest.from(base).additionalParameters(extra).build();
    }
}
