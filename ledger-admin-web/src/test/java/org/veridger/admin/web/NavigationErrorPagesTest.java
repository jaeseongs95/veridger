// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.TypeMismatchException;
import org.springframework.context.support.StaticMessageSource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.servlet.DispatcherServlet;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.i18n.AcceptHeaderLocaleResolver;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

@VeridgerKind("UNIT")
class NavigationErrorPagesTest {

    private final NavigationErrorPages pages = pages();

    private static NavigationErrorPages pages() {
        StaticMessageSource messages = new StaticMessageSource();
        messages.addMessage("error.page.http.HTTP_405", Locale.ENGLISH, "Use the page instead.");
        messages.addMessage("error.page.http.HTTP_405", Locale.KOREAN, "화면에서 진행하세요.");
        messages.addMessage("error.page.http.VALIDATION_FAILED", Locale.ENGLISH, "The request could not be read.");
        AcceptHeaderLocaleResolver locales = new AcceptHeaderLocaleResolver();
        locales.setDefaultLocale(Locale.ENGLISH);
        locales.setSupportedLocales(List.of(Locale.ENGLISH, Locale.KOREAN));
        return new NavigationErrorPages(messages, locales);
    }

    private static MockHttpServletRequest request(boolean dispatcher, String accept) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        if (dispatcher) {
            request.setAttribute(DispatcherServlet.WEB_APPLICATION_CONTEXT_ATTRIBUTE, Boolean.TRUE);
        }
        request.addHeader(HttpHeaders.ACCEPT, accept);
        return request;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0162")
    @Test
    @DisplayName("AWF-07: a standard exception that a navigation meets inside the dispatcher is the error view with its status, its headers, the code of its problem (its own, else the one of its status) and the sentence of that code in the language of the request (else the detail of the problem); a wrong parameter type is 400 VALIDATION_FAILED; a request before the dispatcher, an API request and any other exception are left to the next resolver")
    void awf07_standardExceptionsOfANavigationAreTheErrorPage() {
        MockHttpServletResponse allowed = new MockHttpServletResponse();
        MockHttpServletRequest korean = request(true, "text/html,*/*;q=0.8");
        korean.addHeader(HttpHeaders.ACCEPT_LANGUAGE, "ko");
        ModelAndView method = Objects.requireNonNull(pages.resolveException(korean, allowed, null,
                new HttpRequestMethodNotSupportedException("PUT", List.of("GET", "POST"))));
        assertThat(method.getViewName()).isEqualTo("error");
        assertThat(method.getStatus()).isEqualTo(HttpStatus.METHOD_NOT_ALLOWED);
        assertThat(method.getModel()).containsEntry("status", 405).containsEntry("code", "HTTP_405")
                .containsEntry("detail", "화면에서 진행하세요.").containsKey("traceId");
        assertThat(method.getModel()).extractingByKey("traceId").isNull();
        assertThat(allowed.getHeader(HttpHeaders.ALLOW)).isEqualTo("GET, POST");

        ProblemDetail own = ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN, "Not for this identity.");
        own.setProperty("code", "FORBIDDEN");
        ModelAndView forbidden = Objects.requireNonNull(pages.resolveException(request(true, MediaType.TEXT_HTML_VALUE),
                new MockHttpServletResponse(), null, new ErrorResponseException(HttpStatus.FORBIDDEN, own, null)));
        assertThat(forbidden.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(forbidden.getModel()).containsEntry("code", "FORBIDDEN").containsEntry("detail", "Not for this identity.");

        ModelAndView mismatch = Objects.requireNonNull(pages.resolveException(request(true, MediaType.TEXT_HTML_VALUE),
                new MockHttpServletResponse(), null, new TypeMismatchException("yes", Boolean.class)));
        assertThat(mismatch.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(mismatch.getModel()).containsEntry("status", 400).containsEntry("code", "VALIDATION_FAILED")
                .containsEntry("detail", "The request could not be read.");

        ErrorResponseException notFound = new ErrorResponseException(HttpStatus.NOT_FOUND);
        assertThat(pages.resolveException(request(false, MediaType.TEXT_HTML_VALUE), new MockHttpServletResponse(), null,
                notFound)).isNull();
        assertThat(pages.resolveException(request(true, MediaType.APPLICATION_JSON_VALUE), new MockHttpServletResponse(),
                null, notFound)).isNull();
        assertThat(pages.resolveException(request(true, MediaType.TEXT_HTML_VALUE), new MockHttpServletResponse(), null,
                new IllegalStateException("not a standard exception"))).isNull();
    }
}
