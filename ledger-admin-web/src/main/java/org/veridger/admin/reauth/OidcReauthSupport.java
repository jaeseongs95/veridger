// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.reauth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.MessageSource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.client.authentication.OAuth2LoginAuthenticationToken;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.DefaultOAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestCustomizers;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.web.authentication.AuthenticationFailureHandler;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;
import org.springframework.security.web.savedrequest.HttpSessionRequestCache;
import org.springframework.security.web.savedrequest.RequestCache;
import org.springframework.security.web.savedrequest.SavedRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.LocaleResolver;
import org.springframework.web.util.HtmlUtils;
import org.springframework.web.util.UriComponentsBuilder;
import org.veridger.admin.security.CorrelatedAuthorizationRequestRepository;
import org.veridger.admin.security.OwnerActorResolver;
import org.veridger.admin.session.AdminSessionCookies;
import org.veridger.application.admin.AdminSessionService;
import org.veridger.application.admin.StepUpState;

/**
 * The OpenID Connect sign-in's two additions to Spring Security: the step-up re-authentication started by
 * {@code GET /reauth/oidc}, and the page that ends a sign-in.
 *
 * <p><b>Step-up.</b> {@link ReauthService#beginOidc} marks the session; the authorization request of that session gets
 * {@code max_age=0} and {@code prompt=login} and carries a {@link StepUp} (who, where back to, when it started, the
 * {@code auth_time} of the sign-in it re-authenticates and the session family it continues), written as text attributes of
 * the request. The step-up rides on the request, which {@link CorrelatedAuthorizationRequestRepository} seals into a cookie
 * of the browser, because the cross-site callback brings no session cookie. On the callback the step-up holds only for the
 * same owner and an ID token whose {@code auth_time} (OIDC Core
 * §3.1.2.1) is fresh: strictly after the {@code auth_time} of the sign-in being re-authenticated (within minimal clock skew
 * after the step-up start), or no earlier than the step-up second when no prior {@code auth_time} is recorded.
 *
 * <p>That is decided in {@link #signInResult}, while the callback is still being authenticated. A refused answer is a failed
 * authentication, so no session, session family or cookie is made or changed for it, and the browser returns to its page,
 * still signed in as before, with the {@link StepUpRefusal} in the address so that the failure is always visible. An
 * accepted one replaces the session family it continues, so a browser keeps one family.
 *
 * <p><b>The end of a sign-in.</b> The callback is a navigation the provider's page started, and a browser keeps treating the
 * redirects of such a navigation as cross-site, so the {@code SameSite=Strict} session cookie set by the callback would not
 * come with an immediate redirect. The callback therefore answers with a small page of this application that moves on to
 * the target itself (a refresh and a link): that navigation starts on this site and brings the cookie.
 */
@Component
public final class OidcReauthSupport {

    /** Minimal allowed clock skew between this relying party and the OIDC provider when checking {@code auth_time}. */
    static final Duration AUTH_TIME_CLOCK_SKEW = Duration.ofSeconds(5);

    /** Maximum age of an {@code auth_time} claim accepted for a {@code max_age=0} step-up authentication. */
    static final Duration MAX_STEP_UP_AUTH_AGE = Duration.ofMinutes(5);

    /** The start of the names of the attributes of the authorization request that carry a {@link StepUp}. */
    static final String STEP_UP_ATTRIBUTE = OidcReauthSupport.class.getName() + ".stepUp";
    private static final String ACTOR = STEP_UP_ATTRIBUTE + ".actor";
    private static final String RETURN_TO = STEP_UP_ATTRIBUTE + ".returnTo";
    private static final String STARTED_AT = STEP_UP_ATTRIBUTE + ".startedAt";
    private static final String PRIOR_AUTH_TIME = STEP_UP_ATTRIBUTE + ".priorAuthTime";
    private static final String FAMILY = STEP_UP_ATTRIBUTE + ".family";
    /** The message key of the title of the page that ends an accepted sign-in or step-up. */
    private static final String SIGNED_IN = "login.continue.title";

    private static final Logger LOG = LoggerFactory.getLogger(OidcReauthSupport.class);

    /**
     * A step-up re-authentication in progress: the owner it is for, the page to return to, when it started, the
     * {@code auth_time} of the OpenID Connect sign-in it re-authenticates ({@code null} when the session has none), and the
     * session family it was started in ({@code null} when the session has none). It travels as text attributes of the
     * authorization request ({@link #writeTo}, {@link #readFrom}), the one kind of value the request keeps in its cookie.
     */
    record StepUp(String actor, String returnTo, Instant startedAt, @Nullable Instant priorAuthTime,
            @Nullable String family) {

        /** Writes this step-up into the attributes of an authorization request. */
        void writeTo(Map<String, Object> attributes) {
            attributes.put(ACTOR, actor);
            attributes.put(RETURN_TO, returnTo);
            attributes.put(STARTED_AT, startedAt.toString());
            if (priorAuthTime != null) {
                attributes.put(PRIOR_AUTH_TIME, priorAuthTime.toString());
            }
            if (family != null) {
                attributes.put(FAMILY, family);
            }
        }

        /**
         * The step-up the attributes of an authorization request carry, or null when they carry none or only a part of one:
         * a sign-in that is no complete step-up is an ordinary sign-in, never a re-authentication.
         */
        static @Nullable StepUp readFrom(Map<String, Object> attributes) {
            if (!(attributes.get(ACTOR) instanceof String actor) || !(attributes.get(RETURN_TO) instanceof String returnTo)
                    || !(attributes.get(STARTED_AT) instanceof String startedAt)) {
                return null;
            }
            Object prior = attributes.get(PRIOR_AUTH_TIME);
            try {
                return new StepUp(actor, returnTo, Instant.parse(startedAt),
                        prior instanceof String priorText ? Instant.parse(priorText) : null,
                        attributes.get(FAMILY) instanceof String family ? family : null);
            } catch (DateTimeParseException unreadable) {
                return null;
            }
        }
    }

    private final OwnerActorResolver owners;
    private final Clock clock;
    private final ObjectProvider<AdminSessionService> sessions;
    private final MessageSource messages;
    private final LocaleResolver locales;
    private final RequestCache savedPages = new HttpSessionRequestCache();

    public OidcReauthSupport(OwnerActorResolver owners, Clock clock, ObjectProvider<AdminSessionService> sessions,
            MessageSource messages, LocaleResolver locales) {
        this.owners = owners;
        this.clock = clock;
        this.sessions = sessions;
        this.messages = messages;
        this.locales = locales;
    }

    /** Creates the PKCE-enabled OIDC authorization request resolver that appends {@code max_age=0} & {@code prompt=login} on step-up. */
    public OAuth2AuthorizationRequestResolver authorizationRequestResolver(ClientRegistrationRepository registrations) {
        DefaultOAuth2AuthorizationRequestResolver delegate = new DefaultOAuth2AuthorizationRequestResolver(
                registrations, "/oauth2/authorization");
        delegate.setAuthorizationRequestCustomizer(OAuth2AuthorizationRequestCustomizers.withPkce());
        return new OAuth2AuthorizationRequestResolver() {
            @Override
            public @Nullable OAuth2AuthorizationRequest resolve(HttpServletRequest request) {
                return applyStepUp(request, delegate.resolve(request));
            }

            @Override
            public @Nullable OAuth2AuthorizationRequest resolve(HttpServletRequest request, String clientRegistrationId) {
                return applyStepUp(request, delegate.resolve(request, clientRegistrationId));
            }
        };
    }

    /**
     * The signed-in owner of an answer that the tokens of the provider proved, before anything of it is stored. The answer
     * to a step-up must be the re-authentication it asked for.
     *
     * @throws StepUpRefusedException when it is not: another identity, or no fresh {@code auth_time}
     */
    public OAuth2AuthenticationToken signInResult(OAuth2LoginAuthenticationToken answer) {
        OAuth2AuthenticationToken signedIn = new OAuth2AuthenticationToken(
                Objects.requireNonNull(answer.getPrincipal(), "principal"), answer.getAuthorities(),
                answer.getClientRegistration().getRegistrationId());
        StepUp stepUp = StepUp.readFrom(answer.getAuthorizationExchange().getAuthorizationRequest().getAttributes());
        if (stepUp != null) {
            if (!Objects.equals(stepUp.actor(), owners.of(signedIn).value())) {
                throw new StepUpRefusedException(StepUpRefusal.OIDC_OTHER_ACCOUNT, stepUp.returnTo());
            }
            if (!hasFreshAuthTime(signedIn, stepUp, clock.instant())) {
                throw new StepUpRefusedException(StepUpRefusal.OIDC_AUTH_TIME_STALE, stepUp.returnTo());
            }
        }
        return signedIn;
    }

    /** The failure handler of the OIDC login: a refused step-up returns to its page, any other failure goes to {@code others}. */
    public AuthenticationFailureHandler failureHandler(AuthenticationFailureHandler others) {
        return (request, response, failure) -> {
            if (failure instanceof StepUpRefusedException refused) {
                LOG.info("an OpenID Connect step-up was refused: {}", refused.refusal());
                continueTo(request, response, withReauthError(ReauthSession.safeReturnTo(refused.returnTo()),
                        refused.refusal()), refused.refusal().messageKey());
                return;
            }
            others.onAuthenticationFailure(request, response, failure);
        };
    }

    /** Creates the OIDC login success handler: it completes a sign-in, or a step-up that {@link #signInResult} accepted. */
    public AuthenticationSuccessHandler successHandler() {
        return (HttpServletRequest request, HttpServletResponse response, Authentication _) -> {
            OAuth2AuthorizationRequest taken = CorrelatedAuthorizationRequestRepository.taken(request);
            StepUp stepUp = taken == null ? null : StepUp.readFrom(taken.getAttributes());
            if (stepUp != null) {
                completeStepUp(request, response, stepUp);
                return;
            }
            continueTo(request, response, savedPage(request, response), SIGNED_IN);
        };
    }

    private void completeStepUp(HttpServletRequest request, HttpServletResponse response, StepUp stepUp)
            throws IOException {
        HttpSession session = request.getSession();
        ReauthSession.markVerified(session, StepUpState.METHOD_OIDC, clock.instant());
        AdminSessionService service = sessions.getIfAvailable();
        if (service != null && stepUp.family() != null
                && !Objects.equals(stepUp.family(), session.getAttribute(AdminSessionCookies.FAMILY_ID_ATTR))) {
            // the callback came without the session of the step-up and got a family of its own, which replaces that one
            service.revokeOnLogout(stepUp.family(), null);
        }
        continueTo(request, response, withoutReauthError(ReauthSession.safeReturnTo(stepUp.returnTo())), SIGNED_IN);
    }

    /**
     * Enforces OIDC Core §3.1.2.1 for {@code max_age=0}: the ID token MUST carry an {@code auth_time} that is not in the
     * future (beyond minimal skew), not older than {@link #MAX_STEP_UP_AUTH_AGE}, no earlier than the step-up second when
     * no prior {@code auth_time} exists (preventing reuse of pre-request tokens), and otherwise not before the step-up start
     * (within minimal skew) and strictly after the {@code auth_time} of the sign-in being re-authenticated.
     */
    static boolean hasFreshAuthTime(Authentication authentication, StepUp stepUp, Instant now) {
        if (!(authentication.getPrincipal() instanceof OidcUser oidcUser)) {
            return false;
        }
        Instant authTime = oidcUser.getIdToken().getAuthenticatedAt();
        if (authTime == null || authTime.isAfter(now.plus(AUTH_TIME_CLOCK_SKEW))
                || authTime.isBefore(now.minus(MAX_STEP_UP_AUTH_AGE))) {
            return false;
        }
        if (stepUp.priorAuthTime() == null) {
            return !authTime.isBefore(stepUp.startedAt().truncatedTo(ChronoUnit.SECONDS));
        }
        return !authTime.isBefore(stepUp.startedAt().minus(AUTH_TIME_CLOCK_SKEW))
                && authTime.isAfter(stepUp.priorAuthTime());
    }

    static String withReauthError(String target, StepUpRefusal refusal) {
        return UriComponentsBuilder.fromUriString(target)
                .replaceQueryParam(StepUpRefusal.PARAMETER, refusal.name())
                .build().toUriString();
    }

    static String withoutReauthError(String target) {
        return UriComponentsBuilder.fromUriString(target)
                .replaceQueryParam(StepUpRefusal.PARAMETER)
                .build().toUriString();
    }

    private @Nullable OAuth2AuthorizationRequest applyStepUp(HttpServletRequest request,
            @Nullable OAuth2AuthorizationRequest base) {
        if (base == null) {
            return null;
        }
        HttpSession session = request.getSession(false);
        if (session == null) {
            return base;
        }
        // the pending mark is used once: the step-up now rides on this authorization request
        ReauthSession.PendingOidc pending = ReauthSession.takeOidc(session);
        if (pending == null) {
            return base;
        }
        StepUp stepUp = new StepUp(pending.actor(), pending.returnTo(), clock.instant(), currentAuthTime(),
                session.getAttribute(AdminSessionCookies.FAMILY_ID_ATTR) instanceof String family ? family : null);
        Map<String, Object> extra = new LinkedHashMap<>(base.getAdditionalParameters());
        extra.put("max_age", "0");
        extra.put("prompt", "login");
        return OAuth2AuthorizationRequest.from(base).additionalParameters(extra)
                .attributes(stepUp::writeTo).build();
    }

    /** The {@code auth_time} of the OpenID Connect sign-in of the current session, or null when it is not one. */
    private static @Nullable Instant currentAuthTime() {
        Authentication current = SecurityContextHolder.getContext().getAuthentication();
        return current != null && current.getPrincipal() instanceof OidcUser user ? user.getIdToken().getAuthenticatedAt()
                : null;
    }

    /** The page asked for before the sign-in, as a path of this application, or the start page. */
    private String savedPage(HttpServletRequest request, HttpServletResponse response) {
        SavedRequest saved = savedPages.getRequest(request, response);
        if (saved == null) {
            return "/";
        }
        savedPages.removeRequest(request, response);
        URI uri = URI.create(saved.getRedirectUrl());
        String path = uri.getRawPath() + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery());
        return ReauthSession.safeReturnTo(path);
    }

    /**
     * Answers with the page that moves the browser on to {@code target} (a path of this application) from this site, under
     * the sentence of {@code titleKey}.
     */
    private void continueTo(HttpServletRequest request, HttpServletResponse response, String target, String titleKey)
            throws IOException {
        Locale locale = locales.resolveLocale(request);
        String href = HtmlUtils.htmlEscape(target, StandardCharsets.UTF_8.name());
        String title = HtmlUtils.htmlEscape(messages.getMessage(titleKey, null, locale));
        String link = HtmlUtils.htmlEscape(messages.getMessage("login.continue.link", null, locale));
        String page = "<!DOCTYPE html><html lang=\"" + HtmlUtils.htmlEscape(locale.toLanguageTag()) + "\"><head>"
                + "<meta charset=\"utf-8\"><meta http-equiv=\"refresh\" content=\"0;url=" + href + "\">"
                + "<title>" + title + "</title></head><body><main><h1>" + title + "</h1><p><a href=\"" + href + "\">"
                + link + "</a></p></main></body></html>";
        response.setStatus(HttpServletResponse.SC_OK);
        response.setContentType(MediaType.TEXT_HTML_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        response.getWriter().write(page);
    }
}
