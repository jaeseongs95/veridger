// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Locale;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.TypeMismatchException;
import org.springframework.context.MessageSource;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Component;
import org.springframework.web.ErrorResponse;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.servlet.LocaleResolver;
import org.springframework.web.servlet.ModelAndView;

/**
 * The {@code error} page for a standard exception of Spring MVC (a path that does not exist, a method a page does not take,
 * a parameter that is missing or of the wrong type) that a browser navigation meets inside the dispatcher. The handler of
 * Spring that {@link AdminHttpExceptionAdvice} extends answers these with a problem detail only, so this resolver runs
 * before it: a navigation gets the page of the console with the status, the headers (such as {@code Allow}) and the code
 * of the problem, and a sentence of the console in the language of the request. Everything else (an API client, a failure
 * that a filter hands over before the dispatcher runs, any other exception) is left to the advice.
 */
@Component
public class NavigationErrorPages implements HandlerExceptionResolver {

    private final MessageSource messages;
    private final LocaleResolver locales;

    public NavigationErrorPages(MessageSource messages, LocaleResolver locales) {
        this.messages = messages;
        this.locales = locales;
    }

    @Override
    public @Nullable ModelAndView resolveException(HttpServletRequest request, HttpServletResponse response,
            @Nullable Object handler, Exception failure) {
        if (!AdminHttpExceptionAdvice.inDispatcher(request) || !AdminHttpExceptionAdvice.navigates(request)) {
            return null;
        }
        return switch (failure) {
            case ErrorResponse standard -> {
                standard.getHeaders().forEach((name, values) -> values.forEach(value -> response.addHeader(name, value)));
                yield page(standard.getStatusCode(), standard.getBody(), request);
            }
            case TypeMismatchException mismatch -> page(HttpStatus.BAD_REQUEST, ProblemDetail.forStatusAndDetail(
                    HttpStatus.BAD_REQUEST, mismatch.getMessage()), request);
            default -> null;
        };
    }

    /** The code is the one the problem detail would carry: its own, or the one of its status. */
    private ModelAndView page(HttpStatusCode status, ProblemDetail problem, HttpServletRequest request) {
        Map<String, Object> properties = problem.getProperties();
        Object code = properties == null ? HttpErrorCode.of(status).name() : properties.get("code");
        Locale locale = locales.resolveLocale(request);
        String detail = messages.getMessage("error.page.http." + code, null, problem.getDetail(), locale);
        return new ModelAndView(AdminHttpExceptionAdvice.ERROR_VIEW,
                AdminHttpExceptionAdvice.errorModel(status.value(), code, detail, null), status);
    }
}
