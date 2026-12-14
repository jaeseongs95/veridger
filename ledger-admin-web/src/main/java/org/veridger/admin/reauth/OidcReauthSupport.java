// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.reauth;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.DefaultOAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestCustomizers;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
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
 * initiated via {@code GET /reauth/oidc}, and stamps fresh step-up state on return before redirecting to the target page.
 */
@Component
public final class OidcReauthSupport {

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
                session.removeAttribute(ReauthSession.OIDC_ACTOR_ATTR);
                session.removeAttribute(ReauthSession.OIDC_RETURN_ATTR);
                OwnerIdentity current = owners.of(authentication);
                if (expectedActor instanceof String expected && Objects.equals(expected, current.value())) {
                    ReauthSession.markVerified(session, StepUpState.METHOD_OIDC, clock.instant());
                }
                redirects.sendRedirect(request, response,
                        ReauthSession.safeReturnTo(returnTo instanceof String path ? path : "/oauth"));
                return;
            }
            normalLogin.onAuthenticationSuccess(request, response, authentication);
        };
    }

    private static OAuth2AuthorizationRequest applyStepUpParameters(HttpServletRequest request,
            OAuth2AuthorizationRequest base) {
        if (base == null || request == null) {
            return base;
        }
        HttpSession session = request.getSession(false);
        if (session == null || !Boolean.TRUE.equals(session.getAttribute(ReauthSession.OIDC_PENDING_ATTR))) {
            return base;
        }
        Map<String, Object> extra = new LinkedHashMap<>(base.getAdditionalParameters());
        extra.put("max_age", "0");
        extra.put("prompt", "login");
        return OAuth2AuthorizationRequest.from(base).additionalParameters(extra).build();
    }
}
