// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.web;

import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Objects;
import org.springframework.context.MessageSource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.LocaleResolver;
import org.thymeleaf.context.Context;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.veridger.domain.error.AdminCode;

/**
 * Renders a localized, session-free HTML 403 error response for {@link AdminHttpExceptionAdvice} when a browser
 * navigation is refused at the security filter chain (expired CSRF token or failed OIDC sign-in), keeping HTTP 403
 * and avoiding raw {@code application/problem+json} responses in browsers while honoring Principle 3.8.
 */
@Component
public final class SecurityErrorPages {

    private static final String SPA_HEADER = "X-Veridger-Spa";
    private static final MediaType HTML_UTF8 = new MediaType(MediaType.TEXT_HTML, StandardCharsets.UTF_8);

    private final SpringTemplateEngine templates;
    private final MessageSource messages;
    private final LocaleResolver locales;

    public SecurityErrorPages(SpringTemplateEngine templates, MessageSource messages, LocaleResolver locales) {
        this.templates = templates;
        this.messages = messages;
        this.locales = locales;
    }

    /** True when the request is a SPA fetch that expects a JSON problem detail rather than an HTML page. */
    public boolean isSpaRequest(HttpServletRequest request) {
        return "1".equals(request.getHeader(SPA_HEADER));
    }

    /** Builds a 403 HTML response for a CSRF rejection without creating an HTTP session. */
    public ResponseEntity<Object> csrfForbidden(HttpServletRequest request) {
        Locale locale = locales.resolveLocale(request);
        String code = AdminCode.CSRF_REJECTED.token();
        String detail = msg("error.admin." + code, locale, "The security token expired. Go back and try again.");
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        boolean signedIn = auth != null && auth.isAuthenticated() && !(auth instanceof AnonymousAuthenticationToken);
        String uri = request.getRequestURI();
        boolean loginPath = uri != null && (uri.endsWith("/login") || uri.endsWith("/login/ott"));
        String actionPath = (!signedIn || loginPath) ? "/login" : "/";
        String actionLabel = (!signedIn || loginPath)
                ? msg("login.title", locale, "Sign in")
                : msg("error.page.home", locale, "Back to the start");
        return renderHtml(request, locale, HttpStatus.FORBIDDEN, code, detail, actionPath, actionLabel);
    }

    /** Builds a 403 HTML response for an OIDC authentication refusal with a cause-specific message. */
    public ResponseEntity<Object> oidcForbidden(HttpServletRequest request, OAuth2AuthenticationException failure) {
        Locale locale = locales.resolveLocale(request);
        String oauthCode = failure.getError() != null && failure.getError().getErrorCode() != null
                ? failure.getError().getErrorCode() : "";
        String lower = oauthCode.toLowerCase(Locale.ROOT);
        String desc = failure.getError() != null && failure.getError().getDescription() != null
                ? failure.getError().getDescription().toLowerCase(Locale.ROOT) : "";
        String code;
        String messageKey;
        if ("access_denied".equals(lower)) {
            code = "OIDC_CANCELLED";
            messageKey = "login.error.oidcCancelled";
        } else if (lower.contains("unverified") || desc.contains("unverified")) {
            code = "OIDC_EMAIL_UNVERIFIED";
            messageKey = "login.error.oidcEmailUnverified";
        } else {
            code = "OIDC_NOT_OWNER";
            messageKey = "login.error.oidcNotOwner";
        }
        String detail = msg(messageKey, locale, "Sign-in could not be completed. Try again.");
        String actionLabel = msg("login.title", locale, "Sign in");
        return renderHtml(request, locale, HttpStatus.FORBIDDEN, code, detail, "/login", actionLabel);
    }

    private ResponseEntity<Object> renderHtml(HttpServletRequest request, Locale locale, HttpStatus status,
            String code, String detail, String actionPath, String actionLabel) {
        String ctxPath = Objects.requireNonNullElse(request.getContextPath(), "");
        Context ctx = new Context(locale);
        ctx.setVariable("ctx", ctxPath);
        ctx.setVariable("lang", locale.getLanguage());
        ctx.setVariable("title", msg("error.page.title", locale, "Something went wrong"));
        ctx.setVariable("appName", msg("app.name", locale, "Ledger admin"));
        ctx.setVariable("status", status.value());
        ctx.setVariable("code", code);
        ctx.setVariable("detail", detail);
        ctx.setVariable("actionHref", ctxPath + actionPath);
        ctx.setVariable("actionLabel", actionLabel);
        ctx.setVariable("backLabel", msg("common.back", locale, "Go back"));
        String html = templates.process("security-error", ctx);
        return ResponseEntity.status(status).contentType(HTML_UTF8).body(html);
    }

    private String msg(String key, Locale locale, String fallback) {
        return messages.getMessage(key, null, fallback, locale);
    }
}
