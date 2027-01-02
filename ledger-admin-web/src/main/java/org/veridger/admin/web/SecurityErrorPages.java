// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.web;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Locale;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.context.MessageSource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.LocaleResolver;
import org.veridger.admin.page.PageRenderer;
import org.veridger.domain.error.AdminCode;

/**
 * The error page of a browser navigation that a filter refused before the dispatcher ran (one of the security chain or of the
 * request size), for {@link AdminHttpExceptionAdvice}. The page keeps the status of the refusal, and a person never sees a raw
 * {@code application/problem+json} body (principle 3.8). A failed OpenID Connect sign-in never comes here: the security chain
 * sends a browser back to the login page with its cause.
 */
@Component
@RequiredArgsConstructor
public final class SecurityErrorPages {

    private final PageRenderer pages;
    private final MessageSource messages;
    private final LocaleResolver locales;

    /** The page of a form whose security token is missing or expired. */
    public ResponseEntity<Object> csrfForbidden(HttpServletRequest request) {
        return refused(request, HttpStatus.FORBIDDEN.value(), AdminCode.CSRF_REJECTED.token(),
                message(AdminCode.CSRF_REJECTED.messageKey(), locales.resolveLocale(request)));
    }

    /** The page of a refusal with its {@code status}, {@code code} and {@code detail}. */
    public ResponseEntity<Object> refused(HttpServletRequest request, int status, @Nullable String code,
            @Nullable String detail) {
        Locale locale = locales.resolveLocale(request);
        PageRenderer.Rendered page = pages.render(AdminHttpExceptionAdvice.ERROR_VIEW,
                AdminHttpExceptionAdvice.errorModel(status, code,
                        Objects.requireNonNullElseGet(detail, () -> message("error.page.title", locale)), null),
                request, locale);
        HttpHeaders headers = page.headers();
        // an HTML page says how it is kept; the JSON of a page does not, and a refusal is not stored
        if (headers.getCacheControl() == null) {
            headers.setCacheControl(CacheControl.noStore());
        }
        return ResponseEntity.status(status).headers(headers).contentType(page.type()).body(page.body());
    }

    private String message(String key, Locale locale) {
        return messages.getMessage(key, null, locale);
    }
}
