// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.beans.PropertyEditor;
import java.net.URI;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.context.MessageSource;
import org.springframework.context.support.StaticMessageSource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.util.IdGenerator;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.WebDataBinder;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.servlet.DispatcherServlet;
import org.springframework.web.servlet.LocaleResolver;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.i18n.AcceptHeaderLocaleResolver;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.AdminTestBeans;
import org.veridger.admin.page.PageRenderer;
import org.veridger.application.admin.RefusedPages;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;

/**
 * Verifies {@link HttpErrorCode} status mapping and every representation, recovery, binding, and internal-error
 * branch of {@link AdminHttpExceptionAdvice}.
 */
@VeridgerKind("UNIT")
class HttpErrorAndExceptionAdviceTest {

    private static final UUID FIXED_TRACE = UUID.fromString("00000000-0000-4000-8000-000000000042");

    @AutoClose
    private final AdminTestBeans beans = new AdminTestBeans();

    private AdminHttpExceptionAdvice advice() {
        StaticMessageSource messages = new StaticMessageSource();
        messages.addMessage("form.error.summary", Locale.ENGLISH, "Check the highlighted fields.");
        messages.addMessage("form.error.code.REQUIRED", Locale.ENGLISH, "Enter a code.");
        messages.addMessage("form.error.REQUIRED", Locale.ENGLISH, "Enter a value.");
        messages.addMessage("form.error.family_ids.REQUIRED", Locale.ENGLISH, "Select a connection.");
        messages.addMessage("form.error.sentValue", Locale.ENGLISH, "Load the page again ({0}).");
        messages.addMessage("form.outdated", Locale.ENGLISH, "The content changed.");
        messages.addMessage("form.taken", Locale.ENGLISH, "Enter another one.");
        messages.addMessage("form.notFound", Locale.ENGLISH, "{0} is not there.");
        messages.addMessage("projects.attributes", Locale.ENGLISH, "Attributes");
        messages.addMessage("col.title", Locale.ENGLISH, "Title");
        messages.addMessage("error.page.title", Locale.ENGLISH, "The request failed.");
        messages.addMessage("error.DUPLICATE_KEY", Locale.ENGLISH, "{0} is taken.");
        AcceptHeaderLocaleResolver locales = new AcceptHeaderLocaleResolver();
        locales.setDefaultLocale(Locale.ENGLISH);
        return beans.open(givens -> {
            givens.registerBean("messageSource", MessageSource.class, () -> messages);
            givens.registerBean(IdGenerator.class, () -> () -> FIXED_TRACE);
            givens.registerBean(LocaleResolver.class, () -> locales);
            givens.registerBean(PageRenderer.class, HttpErrorAndExceptionAdviceTest::errorPageRenderer);
            givens.registerBean(RefusedPages.class);
        }, AdminTestBeans.ErrorAnswers.class).getBean(AdminHttpExceptionAdvice.class);
    }

    /** A renderer that answers every page as an HTML document; what it writes is the page's own test. */
    private static PageRenderer errorPageRenderer() {
        PageRenderer pages = mock(PageRenderer.class);
        when(pages.render(eq("error"), anyMap(), any(), any()))
                .thenReturn(new PageRenderer.Rendered(MediaType.TEXT_HTML, new HttpHeaders(), "<!DOCTYPE html>"));
        return pages;
    }

    private static MockHttpServletRequest dispatcherRequest(String accept) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setAttribute(DispatcherServlet.WEB_APPLICATION_CONTEXT_ATTRIBUTE, Boolean.TRUE);
        request.addHeader(HttpHeaders.ACCEPT, accept);
        return request;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6001")
    @ParameterizedTest
    @CsvSource({
            "400, VALIDATION_FAILED",
            "403, HTTP_403",
            "404, NOT_FOUND",
            "405, HTTP_405",
            "406, HTTP_406",
            "413, HTTP_413",
            "415, HTTP_415",
            "500, HTTP_500",
            "503, HTTP_503",
            "418, HTTP_OTHER",
            "429, HTTP_OTHER",
            "502, HTTP_OTHER"
    })
    @DisplayName("HTTP error code maps standard Spring MVC status numbers and falls back to HTTP_OTHER")
    void httpErrorCodeMapsEveryStatusAndDefault(int statusCode, HttpErrorCode expected) {
        assertThat(HttpErrorCode.of(HttpStatusCode.valueOf(statusCode))).isEqualTo(expected);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0322")
    @Test
    @DisplayName("Exception advice binder trims text inputs and converts blank strings to null")
    void adviceBinderTrimsTextAndConvertsBlankToNull() {
        AdminHttpExceptionAdvice advice = advice();
        WebDataBinder binder = new WebDataBinder(new Object());
        advice.trimText(binder);

        PropertyEditor editor = binder.findCustomEditor(String.class, null);
        assertThat(editor).isNotNull();
        editor.setAsText("  trimmed value  ");
        assertThat(editor.getValue()).isEqualTo("trimmed value");
        editor.setAsText("   ");
        assertThat(editor.getValue()).isNull();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0321")
    @Test
    @DisplayName("Exception advice adds trace ids only for server infrastructure failures and handles integrity and unexpected errors")
    void adviceTraceIdIntegrityAndUnexpectedHandlers() {
        AdminHttpExceptionAdvice advice = advice();
        MockHttpServletRequest jsonRequest = dispatcherRequest(MediaType.APPLICATION_JSON_VALUE);

        ResponseEntity<?> driverInvalid = (ResponseEntity<?>) advice.ledger(
                new InfrastructureException(InfrastructureCode.DRIVER_INVALID, List.of("bad")), jsonRequest);
        assertThat(driverInvalid.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(((ProblemDetail) Objects.requireNonNull(driverInvalid.getBody())).getProperties())
                .containsEntry("code", "DRIVER_INVALID")
                .doesNotContainKey("traceId");

        ResponseEntity<?> driverMissing = (ResponseEntity<?>) advice.ledger(
                new InfrastructureException(InfrastructureCode.DRIVER_NOT_CONFIGURED, List.of()), jsonRequest);
        assertThat(driverMissing.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(((ProblemDetail) Objects.requireNonNull(driverMissing.getBody())).getProperties())
                .containsEntry("code", "DRIVER_NOT_CONFIGURED")
                .doesNotContainKey("traceId");

        ResponseEntity<?> integrity = (ResponseEntity<?>) advice.integrity(
                new DataIntegrityViolationException("duplicate key"), jsonRequest);
        assertThat(integrity.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(integrity.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat(((ProblemDetail) Objects.requireNonNull(integrity.getBody())).getProperties())
                .containsEntry("code", "INTEGRITY_VIOLATION")
                .containsEntry("traceId", FIXED_TRACE.toString());

        ResponseEntity<?> unexpected = (ResponseEntity<?>) advice.unexpected(
                new IllegalStateException("internal boom"), jsonRequest);
        assertThat(unexpected.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat(((ProblemDetail) Objects.requireNonNull(unexpected.getBody())).getProperties())
                .containsEntry("code", "INTERNAL_ERROR")
                .containsEntry("traceId", FIXED_TRACE.toString());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0323")
    @Test
    @DisplayName("Exception advice handleExceptionInternal adds missing codes, preserves existing properties, and passes non-problem bodies")
    void adviceHandleExceptionInternalCoversProblemAndNonProblemBodies() {
        AdminHttpExceptionAdvice advice = advice();
        ServletWebRequest webRequest = new ServletWebRequest(dispatcherRequest(MediaType.APPLICATION_JSON_VALUE));

        // Fresh ProblemDetail created by base class (properties == null) receives HttpErrorCode and problem+json
        ResponseEntity<Object> created = advice.handleExceptionInternal(
                new ErrorResponseException(HttpStatus.METHOD_NOT_ALLOWED), null, new HttpHeaders(),
                HttpStatus.METHOD_NOT_ALLOWED, webRequest);
        assertThat(created).isNotNull();
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.METHOD_NOT_ALLOWED);
        assertThat(created.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat(((ProblemDetail) Objects.requireNonNull(created.getBody())).getProperties()).containsEntry("code", "HTTP_405");

        // ProblemDetail that already carries properties is not overwritten
        ProblemDetail existing = ProblemDetail.forStatus(HttpStatus.CONTENT_TOO_LARGE);
        existing.setProperty("code", "PAYLOAD_TOO_LARGE");
        ResponseEntity<Object> preserved = advice.handleExceptionInternal(
                new IllegalArgumentException("too big"), existing, new HttpHeaders(),
                HttpStatus.CONTENT_TOO_LARGE, webRequest);
        assertThat(preserved).isNotNull();
        assertThat(preserved.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat(((ProblemDetail) Objects.requireNonNull(preserved.getBody())).getProperties()).containsEntry("code", "PAYLOAD_TOO_LARGE");

        // Non-ProblemDetail body is returned as-is
        ResponseEntity<Object> plain = advice.handleExceptionInternal(
                new IllegalArgumentException("plain"), "plain-body", new HttpHeaders(),
                HttpStatus.BAD_REQUEST, webRequest);
        assertThat(plain).isNotNull();
        assertThat(plain.getBody()).isEqualTo("plain-body");

        // A response that is already committed gets nothing more
        MockHttpServletResponse committed = new MockHttpServletResponse();
        committed.setCommitted(true);
        assertThat(advice.handleExceptionInternal(new ErrorResponseException(HttpStatus.NOT_FOUND), null,
                new HttpHeaders(), HttpStatus.NOT_FOUND,
                new ServletWebRequest(dispatcherRequest(MediaType.TEXT_HTML_VALUE), committed))).isNull();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7486")
    @Test
    @DisplayName("Exception advice keeps Allow on a 405 and Accept on a 415 and forwards no other header of the base response")
    void adviceForwardsOnlyTheHeadersAProblemCarries() throws Exception {
        AdminHttpExceptionAdvice advice = advice();
        ServletWebRequest webRequest = new ServletWebRequest(dispatcherRequest(MediaType.APPLICATION_JSON_VALUE));

        ResponseEntity<Object> notAllowed = advice.handleException(
                new HttpRequestMethodNotSupportedException("DELETE", List.of("GET", "POST")), webRequest);
        assertThat(notAllowed).isNotNull();
        assertThat(notAllowed.getStatusCode()).isEqualTo(HttpStatus.METHOD_NOT_ALLOWED);
        assertThat(notAllowed.getHeaders().getOrEmpty(HttpHeaders.ALLOW)).containsExactly("GET, POST");
        assertThat(notAllowed.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);

        ResponseEntity<Object> unsupported = advice.handleException(new HttpMediaTypeNotSupportedException(
                MediaType.TEXT_PLAIN, List.of(MediaType.APPLICATION_JSON), HttpMethod.PATCH), webRequest);
        assertThat(unsupported).isNotNull();
        assertThat(unsupported.getStatusCode()).isEqualTo(HttpStatus.UNSUPPORTED_MEDIA_TYPE);
        assertThat(unsupported.getHeaders().getAccept()).containsExactly(MediaType.APPLICATION_JSON);
        assertThat(unsupported.getHeaders().getOrEmpty(HttpHeaders.ACCEPT_PATCH))
                .containsExactly(MediaType.APPLICATION_JSON_VALUE);
        assertThat(unsupported.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);

        ErrorResponseException withLocation = new ErrorResponseException(HttpStatus.BAD_REQUEST);
        withLocation.getHeaders().setLocation(URI.create("https://elsewhere.invalid/"));
        withLocation.getHeaders().add(HttpHeaders.ALLOW, "GET");
        ResponseEntity<Object> filtered = advice.handleException(withLocation, webRequest);
        assertThat(filtered).isNotNull();
        assertThat(filtered.getHeaders().containsHeader(HttpHeaders.LOCATION)).isFalse();
        assertThat(filtered.getHeaders().getOrEmpty(HttpHeaders.ALLOW)).containsExactly("GET");
        assertThat(filtered.getHeaders().headerNames())
                .containsExactlyInAnyOrder(HttpHeaders.ALLOW, HttpHeaders.CONTENT_TYPE);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0324")
    @Test
    @DisplayName("Exception advice chooses JSON or HTML error views and applies form recovery field marking rules")
    void adviceRenderNegotiationAndHtmlRecoveryBranches() {
        AdminHttpExceptionAdvice advice = advice();

        // Malformed Accept header falls back cleanly to problem+json
        MockHttpServletRequest malformedAccept = dispatcherRequest("not/a/valid/media;type");
        Object malformedResult = advice.ledger(new LookupException(LookupCode.NOT_FOUND, List.of("project", "p1")),
                malformedAccept);
        assertProblem(malformedResult, HttpStatus.NOT_FOUND);

        // Browser HTML navigation without recovery renders generic error view
        MockHttpServletRequest htmlError = dispatcherRequest(MediaType.TEXT_HTML_VALUE);
        ModelAndView errorView = (ModelAndView) advice.unexpected(new IllegalStateException("boom"), htmlError);
        assertThat(errorView.getViewName()).isEqualTo("error");
        assertThat(errorView.getStatus()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat(errorView.getModel()).containsEntry("status", 500)
                .containsEntry("code", "INTERNAL_ERROR")
                .containsEntry("traceId", FIXED_TRACE.toString());

        // 3-arg recoverHtml re-renders form for 4xx LookupException and ValidationException without fieldErrors
        MockHttpServletRequest lookupRecoveryReq = dispatcherRequest(MediaType.TEXT_HTML_VALUE);
        AdminHttpExceptionAdvice.recoverHtml(lookupRecoveryReq, "projects", () -> Map.of("draft", "demo"));
        ModelAndView lookupRecovery = (ModelAndView) advice.ledger(
                new LookupException(LookupCode.NOT_FOUND, List.of("project", "demo")), lookupRecoveryReq);
        assertThat(lookupRecovery.getViewName()).isEqualTo("projects");
        assertThat(lookupRecovery.getStatus()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(lookupRecovery.getModel()).containsEntry("draft", "demo")
                .containsEntry("formErrorCode", "NOT_FOUND").containsEntry("formErrorDetail", "demo is not there.")
                .doesNotContainKey("fieldErrors");

        MockHttpServletRequest validationNoInputsReq = dispatcherRequest(MediaType.TEXT_HTML_VALUE);
        AdminHttpExceptionAdvice.recoverHtml(validationNoInputsReq, "projects", () -> Map.of("draft", "demo"));
        ModelAndView validationNoInputs = (ModelAndView) advice.ledger(
                ValidationException.invalid("code", ValidationReason.REQUIRED), validationNoInputsReq);
        assertThat(validationNoInputs.getViewName()).isEqualTo("projects");
        assertThat(validationNoInputs.getModel()).doesNotContainKey("fieldErrors");

        // 4-arg recoverHtml marks inputs when every failed path is in inputs
        MockHttpServletRequest markedReq = dispatcherRequest(MediaType.TEXT_HTML_VALUE);
        AdminHttpExceptionAdvice.recoverHtml(markedReq, "projects", () -> Map.of("draft", "demo"),
                Map.of("code", "projectCode"));
        ModelAndView markedView = (ModelAndView) advice.ledger(
                ValidationException.invalid("code", ValidationReason.REQUIRED), markedReq);
        assertThat(markedView.getViewName()).isEqualTo("projects");
        assertThat(markedView.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(markedView.getModel()).containsEntry("firstErrorField", "projectCode")
                .containsEntry("formErrorDetail", "Check the highlighted fields.");
        assertThat(markedView.getModel().get("fieldErrors")).isEqualTo(Map.of("projectCode", "Enter a code."));

        // 4-arg recoverHtml leaves fieldErrors absent when ValidationException has empty issues or unmapped path
        MockHttpServletRequest emptyIssuesReq = dispatcherRequest(MediaType.TEXT_HTML_VALUE);
        AdminHttpExceptionAdvice.recoverHtml(emptyIssuesReq, "projects", Map::of, Map.of("code", "projectCode"));
        ModelAndView emptyIssuesView = (ModelAndView) advice.ledger(
                new ValidationException(ValidationCode.REASON_INVALID, List.of(), List.of(), Map.of(), null), emptyIssuesReq);
        assertThat(emptyIssuesView.getViewName()).isEqualTo("projects");
        assertThat(emptyIssuesView.getModel()).doesNotContainKey("fieldErrors");

        MockHttpServletRequest unmappedPathReq = dispatcherRequest(MediaType.TEXT_HTML_VALUE);
        AdminHttpExceptionAdvice.recoverHtml(unmappedPathReq, "projects", Map::of, Map.of("code", "projectCode"));
        ModelAndView unmappedPathView = (ModelAndView) advice.ledger(
                ValidationException.invalid("otherField", ValidationReason.REQUIRED), unmappedPathReq);
        assertThat(unmappedPathView.getViewName()).isEqualTo("projects");
        assertThat(unmappedPathView.getModel()).doesNotContainKey("fieldErrors")
                .containsEntry("formErrorDetail", "Load the page again (Enter a value.).");

        // a value that is taken marks the input that the form names for it, and only that conflict does
        MockHttpServletRequest takenReq = dispatcherRequest(MediaType.TEXT_HTML_VALUE);
        AdminHttpExceptionAdvice.recoverHtml(takenReq, "projects", Map::of,
                Map.of(AdminHttpExceptionAdvice.TAKEN_VALUE, "projectCode"));
        ModelAndView takenView = (ModelAndView) advice.ledger(
                new ConflictException(ConflictCode.DUPLICATE_KEY, List.of("demo")), takenReq);
        assertThat(takenView.getStatus()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(takenView.getModel()).containsEntry("firstErrorField", "projectCode")
                .containsEntry("fieldErrors", Map.of("projectCode", "Enter another one."))
                .containsEntry("formErrorDetail", "Check the highlighted fields.");
        ModelAndView staleView = (ModelAndView) advice.ledger(
                new ConflictException(ConflictCode.VERSION_CONFLICT, List.of("project", "demo", "1", "2")), takenReq);
        assertThat(staleView.getModel()).doesNotContainKey("fieldErrors")
                .containsEntry("formErrorDetail", "The content changed.");

        // a page without a form says the same, and a client that is no browser still gets the names of the entity
        ModelAndView errorPage = (ModelAndView) advice.ledger(
                new ConflictException(ConflictCode.VERSION_CONFLICT, List.of("project", "demo", "1", "2")),
                dispatcherRequest(MediaType.TEXT_HTML_VALUE));
        assertThat(errorPage.getModel()).containsEntry("detail", "The content changed.");
        ResponseEntity<?> forClient = (ResponseEntity<?>) advice.ledger(
                new ConflictException(ConflictCode.DUPLICATE_KEY, List.of("demo")),
                dispatcherRequest(MediaType.APPLICATION_JSON_VALUE));
        assertThat(forClient.getBody()).isInstanceOfSatisfying(ProblemDetail.class,
                problem -> assertThat(problem.getDetail()).isEqualTo("demo is taken."));

        // 5xx failure ignores registered 4xx HTML recovery and renders error view
        MockHttpServletRequest serverErrorWithRecovery = dispatcherRequest(MediaType.TEXT_HTML_VALUE);
        AdminHttpExceptionAdvice.recoverHtml(serverErrorWithRecovery, "projects", Map::of,
                Map.of("code", "projectCode"));
        ModelAndView serverErrorView = (ModelAndView) advice.ledger(
                new InfrastructureException(InfrastructureCode.INTERNAL_ERROR, List.of()), serverErrorWithRecovery);
        assertThat(serverErrorView.getViewName()).isEqualTo("error");
        assertThat(serverErrorView.getStatus()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
    }

    /** A request that a filter refused before the dispatcher ran, for a client that accepts the given media type. */
    private static MockHttpServletRequest beforeDispatcher(String accept) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(HttpHeaders.ACCEPT, accept);
        return request;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7487")
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "title | Title: Enter a value.",
        "attributes.kind | Attributes (kind): Enter a value.",
        "family_ids | Select a connection.",
        "version | Load the page again (Enter a value.)."
    })
    @DisplayName("a failed input that the page does not mark is told in the alert of the form by its label or a sentence of its "
            + "own, never by its wire path, next to the inputs that the page marks")
    void anUnmarkedInputIsToldInTheAlert(String path, String told) {
        AdminHttpExceptionAdvice advice = advice();
        MockHttpServletRequest unmarked = dispatcherRequest(MediaType.TEXT_HTML_VALUE);
        AdminHttpExceptionAdvice.recoverHtml(unmarked, "projects", Map::of);
        assertThat(((ModelAndView) advice.ledger(ValidationException.invalid(path, ValidationReason.REQUIRED), unmarked))
                .getModel()).doesNotContainKey("fieldErrors").containsEntry("formErrorDetail", told);

        MockHttpServletRequest mixed = dispatcherRequest(MediaType.TEXT_HTML_VALUE);
        AdminHttpExceptionAdvice.recoverHtml(mixed, "projects", Map::of, Map.of("code", "projectCode"));
        List<ValidationIssue> issues = List.of(new ValidationIssue("code", ValidationReason.REQUIRED, List.of()),
                new ValidationIssue(path, ValidationReason.REQUIRED, List.of()));
        assertThat(((ModelAndView) advice.ledger(new ValidationException(ValidationCode.VALIDATION_FAILED, List.of("code"),
                issues, Map.of(), null), mixed)).getModel())
                .containsEntry("fieldErrors", Map.of("projectCode", "Enter a code."))
                .containsEntry("formErrorDetail", "Check the highlighted fields. " + told);
    }

    private static void assertPage(@Nullable Object answer, HttpStatus status) {
        assertThat(answer).isInstanceOfSatisfying(ResponseEntity.class, response -> {
            assertThat(response.getStatusCode()).isEqualTo(status);
            assertThat(MediaType.TEXT_HTML.isCompatibleWith(response.getHeaders().getContentType()))
                    .as("an HTML page, not %s", response.getHeaders().getContentType()).isTrue();
            assertThat(response.getBody()).isInstanceOf(String.class);
        });
    }

    private static void assertProblem(@Nullable Object answer, HttpStatus status) {
        assertThat(answer).isInstanceOfSatisfying(ResponseEntity.class, response -> {
            assertThat(response.getStatusCode()).isEqualTo(status);
            assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
            assertThat(response.getBody()).isInstanceOf(ProblemDetail.class);
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7488")
    @Test
    @DisplayName("a browser navigation that a filter refused before the dispatcher gets the HTML page with the status of every "
            + "refusal (a ledger failure, the missing driver, a standard 403 or 413), never the raw problem; text/html;q=0 and a "
            + "JSON client keep the problem")
    void aRefusalBeforeTheDispatcherIsAPageForABrowserOnly() {
        AdminHttpExceptionAdvice advice = advice();
        String browser = "text/html,application/xhtml+xml,*/*;q=0.8";

        assertPage(advice.ledger(new LookupException(LookupCode.NOT_FOUND, List.of("project", "p1")),
                beforeDispatcher(browser)), HttpStatus.NOT_FOUND);
        assertPage(advice.ledger(new InfrastructureException(InfrastructureCode.DRIVER_NOT_CONFIGURED, List.of()),
                beforeDispatcher(browser)), HttpStatus.SERVICE_UNAVAILABLE);
        assertPage(advice.handleExceptionInternal(new ErrorResponseException(HttpStatus.FORBIDDEN), null,
                new HttpHeaders(), HttpStatus.FORBIDDEN, new ServletWebRequest(beforeDispatcher(browser))),
                HttpStatus.FORBIDDEN);
        assertPage(advice.handleExceptionInternal(new ErrorResponseException(HttpStatus.CONTENT_TOO_LARGE), null,
                new HttpHeaders(), HttpStatus.CONTENT_TOO_LARGE, new ServletWebRequest(beforeDispatcher(browser))),
                HttpStatus.CONTENT_TOO_LARGE);

        assertProblem(advice.ledger(new InfrastructureException(InfrastructureCode.DRIVER_NOT_CONFIGURED, List.of()),
                beforeDispatcher("text/html;q=0, application/json")), HttpStatus.SERVICE_UNAVAILABLE);
        assertProblem(advice.ledger(new InfrastructureException(InfrastructureCode.DRIVER_NOT_CONFIGURED, List.of()),
                beforeDispatcher(MediaType.APPLICATION_JSON_VALUE)), HttpStatus.SERVICE_UNAVAILABLE);
    }
}
