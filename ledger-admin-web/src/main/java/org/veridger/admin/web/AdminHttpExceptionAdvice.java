// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.web;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Optional;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.veridger.admin.api.RequestFields;
import org.veridger.application.admin.RefusedPages;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ErrorCode;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.propertyeditors.CustomCollectionEditor;
import org.springframework.beans.propertyeditors.StringTrimmerEditor;
import org.springframework.web.util.UriComponentsBuilder;
import org.springframework.web.context.request.ServletWebRequest;
import org.veridger.domain.error.AdminCode;
import org.veridger.domain.error.AdminException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.WebDataBinder;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.InitBinder;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.DispatcherServlet;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.LocaleResolver;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/**
 * The one handler of HTTP errors of the admin web. The handler of Spring renders the standard exceptions (and the
 * {@code ErrorResponseException} of the size check) as problem details; this class adds the business failures of
 * {@link LedgerException} (also the ones that the security filters hand over through the
 * {@code HandlerExceptionResolver}), the integrity violations and a last catch-all that logs the failure with a trace
 * id and answers with a plain sentence.
 *
 * <p>A browser that navigates (the request accepts {@code text/html}) gets the {@code error} page with the same
 * status. When a POST form handler registered an HTML recovery target via {@link #recoverHtml} and the failure is a 4xx
 * client error, it gets that form page again, with the inline error banner and the preserved user input. Everything else
 * gets the problem detail. The page can only be rendered inside the dispatcher: a failure that a filter hands over
 * before the dispatcher runs is always a problem detail. A refused input of the administration API is named as its request names
 * it ({@link RequestFields}). A standard Spring exception that a navigation meets gets the
 * page before it reaches this class ({@link NavigationErrorPages}).
 */
@RestControllerAdvice
@Slf4j
@RequiredArgsConstructor
public class AdminHttpExceptionAdvice extends ResponseEntityExceptionHandler {
    private static final String RECOVERY_ATTRIBUTE = AdminHttpExceptionAdvice.class.getName() + ".htmlFormRecovery";
    static final String ERROR_VIEW = "error";
    /** In the inputs of a form that marks them: the input whose value has to be free, marked when the value is taken. */
    public static final String TAKEN_VALUE = ConflictCode.DUPLICATE_KEY.token();
    /**
     * The headers that the problem of a standard Spring exception carries: the methods of a 405 ({@code Allow}) and the
     * media types of a 415 or a 406 ({@code Accept}, {@code Accept-Patch}). No other header of the base handler's response
     * is copied into the problem response.
     */
    private static final List<String> PROBLEM_HEADERS =
            List.of(HttpHeaders.ALLOW, HttpHeaders.ACCEPT, HttpHeaders.ACCEPT_PATCH);
    /** The refusals that are only about inputs, which a page names by their labels. */
    private static final Set<ErrorCode> NAMES_ITS_INPUTS =
            Set.of(ValidationCode.VALIDATION_FAILED, ValidationCode.REASON_INVALID);

    /**
     * {@code inputs} maps the wire path of a failed input to the name of its input in the form (empty when the form does not mark
     * inputs); {@code saves} tells that reading the page also saves what its form needs to be sent again.
     */
    private record HtmlRecovery(String view, Supplier<Map<String, @Nullable Object>> model, Map<String, String> inputs, boolean saves) {
    }

    private final AdminProblems problems;
    private final LocaleResolver locales;
    private final SecurityErrorPages securityPages;
    /** Only the console has it: the page of the setup mode is read without a transaction, for there is no database. */
    private final ObjectProvider<RefusedPages> refusedPages;

    /**
     * Registers a form page to re-render with an inline error banner and preserved inputs if this request fails with a
     * 4xx {@link LedgerException} for a browser accepting {@code text/html}. JSON clients are completely unaffected. When the
     * content changed after the page was opened, the page says that in one sentence without the names of the store, and
     * {@code formOutdated} lets its alert offer the present content ({@code fragments :: refusal}).
     */
    public static void recoverHtml(HttpServletRequest request, String view,
            Supplier<Map<String, @Nullable Object>> model) {
        request.setAttribute(RECOVERY_ATTRIBUTE, new HtmlRecovery(view, model, Map.of(), false));
    }

    /**
     * As {@link #recoverHtml(HttpServletRequest, String, Supplier)} for a form that marks its failed inputs. For a validation
     * failure with a path in {@code inputs} (the wire path of the failure to the name of the input) the page gets
     * {@code fieldErrors} (input name to a sentence for a person, in the order of the failures), {@code firstErrorField} (the
     * input to focus) and a banner that points at the marked inputs. The banner names what is wrong with every other path
     * itself ({@link AdminProblems#unmarkedMessage}), here as for a form that marks no input. Another failure has no path: its
     * input is the one named for its code and what it is about ({@link #refused}), or for its code alone, as for
     * {@link #TAKEN_VALUE}.
     */
    public static void recoverHtml(HttpServletRequest request, String view,
            Supplier<Map<String, @Nullable Object>> model, Map<String, String> inputs) {
        request.setAttribute(RECOVERY_ATTRIBUTE, new HtmlRecovery(view, model, Map.copyOf(inputs), false));
    }

    /** As {@link #recoverHtml(HttpServletRequest, String, Supplier, Map)} for a page that saves what its form needs to be sent again. */
    public static void recoverHtmlAndSave(HttpServletRequest request, String view,
            Supplier<Map<String, @Nullable Object>> model, Map<String, String> inputs) {
        request.setAttribute(RECOVERY_ATTRIBUTE, new HtmlRecovery(view, model, Map.copyOf(inputs), true));
    }

    /** Every text field of a form is trimmed, and a field that is left empty is absent (null), so that "required" means it. */
    @InitBinder
    void trimText(WebDataBinder binder) {
        binder.registerCustomEditor(String.class, new StringTrimmerEditor(true));
    }

    /**
     * A filter of a list may name a parameter several times, once for each chosen value. A value alone is one value and not
     * a comma-separated list of them: an author ID or a tag may hold a comma.
     */
    @InitBinder("filter")
    void oneValueEachInFilters(WebDataBinder binder) {
        binder.registerCustomEditor(List.class, new CustomCollectionEditor(List.class));
    }

    @ExceptionHandler(LedgerException.class)
    Object ledger(LedgerException refusal, HttpServletRequest request) {
        LedgerException failure = refusal instanceof ValidationException invalid
                ? RequestFields.named(invalid, request.getAttribute(HandlerMapping.BEST_MATCHING_HANDLER_ATTRIBUTE)) : refusal;
        ProblemDetail problem = problems.problem(failure, locales.resolveLocale(request));
        if (failure instanceof InfrastructureException infrastructure
                && infrastructure.code() != InfrastructureCode.DRIVER_INVALID
                && infrastructure.code() != InfrastructureCode.DRIVER_NOT_CONFIGURED) {
            String traceId = problems.newTraceId();
            problem.setProperty("traceId", traceId);
            LOG.error("the request failed with {} (trace {})", failure.code().token(), traceId, failure);
        } else {
            LOG.debug("the request was refused with {}", failure.code().token(), failure);
        }
        return render(problem, request, failure);
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    Object integrity(DataIntegrityViolationException failure, HttpServletRequest request) {
        return ledger(new InfrastructureException(InfrastructureCode.INTEGRITY_VIOLATION, List.of(), failure),
                request);
    }

    /** The boundary: anything unexpected is logged with its cause and answered without any internal detail. */
    @ExceptionHandler(Exception.class)
    Object unexpected(Exception failure, HttpServletRequest request) {
        return ledger(new InfrastructureException(InfrastructureCode.INTERNAL_ERROR, List.of(), failure),
                request);
    }

    @Override
    protected @Nullable ResponseEntity<Object> handleExceptionInternal(Exception failure, @Nullable Object body,
            HttpHeaders headers,
            HttpStatusCode status, WebRequest request) {
        ResponseEntity<Object> response = super.handleExceptionInternal(failure, body, headers, status, request);
        // the base class makes the problem of a standard exception here (the body that is passed in is null), so the
        // code is added to what it answers with, and Content-Type is forced to application/problem+json so strict
        // Accept headers cannot convert a 4xx problem detail into 406 Not Acceptable; of the headers of the base class's
        // response only the ones a problem is meant to carry are kept
        if (response != null && response.getBody() instanceof ProblemDetail problem) {
            if (problem.getProperties() == null) {
                problem.setProperty("code", HttpErrorCode.of(status).name());
            }
            // a browser refused before the dispatcher (a filter) gets a page, never the raw problem
            if (request instanceof ServletWebRequest swr && refusedBeforeDispatcher(swr.getRequest())) {
                Map<String, Object> properties = problem.getProperties();
                Object code = properties == null ? null : properties.get("code");
                return securityPages.refused(swr.getRequest(), problem.getStatus(), code == null ? null : code.toString(),
                        problem.getDetail());
            }
            HttpHeaders updated = new HttpHeaders();
            for (String name : PROBLEM_HEADERS) {
                List<String> values = response.getHeaders().getOrEmpty(name);
                if (!values.isEmpty()) {
                    updated.addAll(name, values);
                }
            }
            updated.setContentType(MediaType.APPLICATION_PROBLEM_JSON);
            return new ResponseEntity<>(problem, updated, response.getStatusCode());
        }
        return response;
    }

    private Object render(ProblemDetail problem, HttpServletRequest request, LedgerException failure) {
        if (inDispatcher(request) && BrowserNavigation.navigates(request)) {
            int status = problem.getStatus();
            Locale locale = locales.resolveLocale(request);
            String detail = problems.pageDetail(failure, problem, locale);
            // the problem of a ledger failure always has its code, and its status is a client or a server error
            // (AdminProblems.problem)
            Map<String, Object> properties = problem.getProperties();
            Object code = properties == null ? null : properties.get("code");
            Object traceId = properties == null ? null : properties.get("traceId");
            if (status < 500
                    && request.getAttribute(RECOVERY_ATTRIBUTE) instanceof HtmlRecovery(var view, var model, var inputs, var saves)) {
                Map<String, @Nullable Object> page = new LinkedHashMap<>(
                        recovered(model, saves));
                page.put("formErrorDetail", detail);
                page.put("formErrorCode", code);
                if (AdminProblems.isOutdated(failure)) {
                    page.put("formOutdated", true);
                }
                explain(page, failure, detail, inputs, locale);
                uncheckedRecords(failure).ifPresent(link -> page.put("formRefusalLink", link));
                return new ModelAndView(view, page, HttpStatus.valueOf(status));
            }
            return new ModelAndView(ERROR_VIEW, errorModel(status, code, detail, traceId),
                    HttpStatus.valueOf(status));
        }
        if (refusedBeforeDispatcher(request)) {
            if (failure instanceof AdminException admin && admin.code() == AdminCode.CSRF_REJECTED) {
                return securityPages.csrfForbidden(request);
            }
            Map<String, Object> properties = problem.getProperties();
            Object code = properties == null ? null : properties.get("code");
            return securityPages.refused(request, problem.getStatus(), code == null ? null : code.toString(),
                    problem.getDetail());
        }
        return ResponseEntity.status(problem.getStatus()).contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(problem);
    }

    private Map<String, @Nullable Object> recovered(Supplier<Map<String, @Nullable Object>> model, boolean saves) {
        RefusedPages pages = refusedPages.getIfAvailable();
        if (pages == null) {
            return model.get();
        }
        return saves ? pages.readAndSave(model) : pages.read(model);
    }

    /**
     * A browser navigation that a filter refused before the dispatcher ran, so no view can be rendered: it gets the page
     * of {@link SecurityErrorPages}.
     */
    private boolean refusedBeforeDispatcher(HttpServletRequest request) {
        return !inDispatcher(request) && BrowserNavigation.navigates(request);
    }

    /** What is wrong with the inputs, by the path of the failure; nothing for a failure that is not about an input. */
    private Map<String, String> inputSentences(LedgerException failure, @Nullable String detail, Map<String, String> inputs,
            Locale locale) {
        if (failure instanceof ValidationException invalid) {
            return problems.fieldMessages(invalid, locale);
        }
        if (detail == null) {
            return Map.of();
        }
        String code = failure.code().token();
        return failure.args().isEmpty() ? Map.of(code, detail)
                : Map.of(inputs.containsKey(refused(failure.code(), failure.args().getFirst()))
                        ? refused(failure.code(), failure.args().getFirst()) : code, detail);
    }

    /** The key of a form's inputs for a failure without a path that is about {@code subject}, the first argument of the failure. */
    public static String refused(ErrorCode code, String subject) {
        return code.token() + ":" + subject;
    }

    /** Puts the sentences of the failed inputs on the page: next to the inputs of the form, and in its banner for the others. */
    private void explain(Map<String, @Nullable Object> model, LedgerException failure, @Nullable String detail,
            Map<String, String> inputs, Locale locale) {
        Map<String, String> byInput = new LinkedHashMap<>();
        inputSentences(failure, detail, inputs, locale).forEach((path, sentence) -> {
            String input = resolveInputName(path, inputs);
            if (input != null) {
                byInput.putIfAbsent(input, sentence);
            }
        });
        List<String> banner = new ArrayList<>();
        if (!byInput.isEmpty()) {
            model.put("fieldErrors", byInput);
            model.put("firstErrorField", byInput.keySet().iterator().next());
            banner.add(problems.formSummary(locale));
        }
        if (failure instanceof ValidationException invalid && NAMES_ITS_INPUTS.contains(invalid.code())) {
            banner.add(problems.unmarkedMessage(invalid, path -> resolveInputName(path, inputs) != null, locale));
        }
        String text = String.join(" ", banner).strip();
        if (!text.isEmpty()) {
            model.put("formErrorDetail", text);
        }
    }

    /** Where the records that a refused change of a milestone names can be read, one by one. */
    private static Optional<String> uncheckedRecords(LedgerException failure) {
        return failure.details().getOrDefault("unchecked_milestone", List.of()).stream().findFirst()
                .map(milestone -> UriComponentsBuilder.fromPath("/coverage")
                        .queryParam("project", "{project}").queryParam("milestone", "{milestone}")
                        .encode().buildAndExpand(failure.details().get("project").getFirst(), milestone).toUriString());
    }

    private static @Nullable String resolveInputName(String path, Map<String, String> inputs) {
        String exact = inputs.get(path);
        if (exact != null) {
            return exact;
        }
        int bracket = path.indexOf('[');
        if (bracket > 0) {
            return inputs.get(path.substring(0, bracket));
        }
        return null;
    }

    /** The model of the {@code error} page. */
    static Map<String, @Nullable Object> errorModel(int status, @Nullable Object code, @Nullable String detail,
            @Nullable Object traceId) {
        Map<String, @Nullable Object> model = new LinkedHashMap<>();
        model.put("status", status);
        model.put("code", code);
        model.put("detail", detail);
        model.put("traceId", traceId);
        return model;
    }

    /** A page can be rendered only inside the dispatcher, not for a failure that a filter hands over before it runs. */
    static boolean inDispatcher(HttpServletRequest request) {
        return request.getAttribute(DispatcherServlet.WEB_APPLICATION_CONTEXT_ATTRIBUTE) != null;
    }
}
