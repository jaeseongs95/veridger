// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.web;

import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.context.MessageSource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.LocaleResolver;
import org.thymeleaf.context.Context;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.veridger.domain.error.AdminCode;

/**
 * Renders a localized, session-free HTML error page for {@link AdminHttpExceptionAdvice} when a browser navigation is
 * refused before the dispatcher runs (a filter of the security chain or of the request size). The page keeps the status of
 * the refusal, and a person never sees a raw {@code application/problem+json} body (principle 3.8). A failed
 * OpenID Connect sign-in never comes here: the security chain sends a browser back to the login page with its cause.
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

    /** True when the request wants an HTML page; false for an SPA fetch, which expects a JSON problem detail. */
    public boolean wantsPage(HttpServletRequest request) {
        return !"1".equals(request.getHeader(SPA_HEADER));
    }

    /** Builds a 403 HTML response for a CSRF rejection without creating an HTTP session. */
    public ResponseEntity<Object> csrfForbidden(HttpServletRequest request) {
        Locale locale = locales.resolveLocale(request);
        String code = AdminCode.CSRF_REJECTED.token();
        String detail = msg("error.admin." + code, locale, "The security token expired. Go back and try again.");
        return refused(request, HttpStatus.FORBIDDEN.value(), code, detail);
    }

    /**
     * Builds the HTML page of a refusal with its {@code status}, {@code code} and {@code detail} (the problem the refusal
     * is), without creating an HTTP session. Its main action is the sign-in when nobody is signed in, the request was a
     * sign-in or the refusal is a missing sign-in (401), else the start page; its second action goes back in the history
     * of the browser, so what was typed into the page before is still there.
     */
    public ResponseEntity<Object> refused(HttpServletRequest request, int status, @Nullable String code,
            @Nullable String detail) {
        Locale locale = locales.resolveLocale(request);
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        boolean signedIn = auth != null && auth.isAuthenticated() && !(auth instanceof AnonymousAuthenticationToken);
        String uri = request.getRequestURI();
        boolean loginPath = uri != null && (uri.endsWith("/login") || uri.endsWith("/login/ott"));
        boolean toSignIn = !signedIn || loginPath || status == HttpStatus.UNAUTHORIZED.value();
        String actionPath = toSignIn ? "/login" : "/";
        String actionLabel = toSignIn
                ? msg("login.title", locale, "Sign in")
                : msg("error.page.home", locale, "Back to the start");
        String ctxPath = Objects.requireNonNullElse(request.getContextPath(), "");
        Context ctx = new Context(locale);
        ctx.setVariable("ctx", ctxPath);
        ctx.setVariable("lang", locale.getLanguage());
        ctx.setVariable("title", msg("error.page.title", locale, "Something went wrong"));
        ctx.setVariable("appName", msg("app.name", locale, "Ledger admin"));
        ctx.setVariable("status", status);
        ctx.setVariable("code", code);
        ctx.setVariable("detail", detail != null ? detail : msg("error.page.title", locale, "Something went wrong"));
        ctx.setVariable("actionHref", ctxPath + actionPath);
        ctx.setVariable("actionLabel", actionLabel);
        ctx.setVariable("backLabel", msg("common.back", locale, "Go back"));
        String html = templates.process("security-error", ctx);
        return ResponseEntity.status(status).contentType(HTML_UTF8).cacheControl(CacheControl.noStore()).body(html);
    }

    private String msg(String key, Locale locale, String fallback) {
        return Objects.requireNonNullElse(messages.getMessage(key, null, fallback, locale), fallback);
    }
}
