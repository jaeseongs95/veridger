// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import jakarta.servlet.http.HttpServletRequest;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.admin.web.AdminHttpExceptionAdvice;
import org.veridger.application.admin.FailurePage;
import org.veridger.application.admin.PageModel;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.ModelAndView;

/**
 * How a console handler hands what its screen service answered to the template, and how it names the page that a refusal falls
 * back to. The handler makes one call, to the service of its screen, and gives the answer here; the page of a refusal is read
 * later, in one transaction ({@link AdminHttpExceptionAdvice}). The display names of the sessions that the answer carries are given to the
 * page ({@link SessionNames}) on both ways, so a page that is shown again after a refusal labels its authors as the page itself
 * does.
 */
@Component
@RequiredArgsConstructor
public class Pages {

    /** The inputs of a form that asks for a reason, by the wire path of the failure that names them. */
    static final Map<String, String> REASON_INPUTS = Map.of("reason", "reason", "verification_waived_reason",
            "verificationWaivedReason", "tests_waived_reason", "testsWaivedReason", "rules_waived_reason",
            "rulesWaivedReason");

    /** The failure of the input that was found before the service was called: none. */
    private static final Runnable NO_PENDING_FAILURE = () -> {
    };

    private final SessionNames sessionNames;
    private final SafeMarkdown markdown;

    /** The answer of a handler that shows {@code page} with the template {@code view}. */
    public ModelAndView page(String view, PageModel page) {
        return new ModelAndView(view, attributes(page));
    }

    /** What the template reads: the page, the Markdown renderer and the input limits; the labels take the sessions of the page. */
    private Map<String, @Nullable Object> attributes(PageModel page) {
        sessionNames.use(page.sessions());
        Map<String, @Nullable Object> attributes = new LinkedHashMap<>(page.attributes());
        attributes.put("markdown", markdown);
        attributes.put("limits", InputLimits.OF_THE_SERVER);
        return attributes;
    }

    /** The page of {@code view} that a refusal of the request shows again, as the screen service answers it. */
    public FailurePage<PageModel> failure(HttpServletRequest request, String view) {
        return failure(request, view, null, NO_PENDING_FAILURE, Function.identity());
    }

    /**
     * As {@link #failure(HttpServletRequest, String)} for a form that marks its failed inputs ({@code inputs}: the wire path of
     * a failure to the name of its input in the form).
     */
    public FailurePage<PageModel> failure(HttpServletRequest request, String view, Map<String, String> inputs) {
        return failure(request, view, inputs, NO_PENDING_FAILURE, Function.identity());
    }

    /**
     * As {@link #failure(HttpServletRequest, String, Map)} for a page that saves what its form needs to be sent again, as the
     * consent page does with the consent that its answer is bound to.
     */
    public FailurePage<PageModel> failureThatSaves(HttpServletRequest request, String view, Map<String, String> inputs) {
        return page -> AdminHttpExceptionAdvice.recoverHtmlAndSave(request, view, () -> attributes(page.get()), inputs);
    }

    /**
     * As {@link #failure(HttpServletRequest, String)} for a form whose input may have failed before the service was called:
     * {@code pending} raises that failure, and it runs when the service has registered the page, so the page shows it.
     */
    public FailurePage<PageModel> failureAfter(HttpServletRequest request, String view, Runnable pending) {
        return failure(request, view, null, pending, Function.identity());
    }

    /**
     * As {@link #failureAfter(HttpServletRequest, String, Runnable)} for a form that marks failed inputs named in
     * {@code inputs}.
     */
    public FailurePage<PageModel> failureAfter(HttpServletRequest request, String view, Map<String, String> inputs,
            Runnable pending) {
        return failure(request, view, inputs, pending, Function.identity());
    }

    /**
     * As {@link #failure(HttpServletRequest, String, Map)} for a screen whose page {@code present} completes with what the
     * console adds to it.
     */
    public FailurePage<PageModel> failure(HttpServletRequest request, String view, @Nullable Map<String, String> inputs,
            UnaryOperator<PageModel> present) {
        return failure(request, view, inputs, NO_PENDING_FAILURE, present);
    }

    /** The page with {@code value} as {@code name}: what a refused form held, so the page shows it in the form again. */
    static UnaryOperator<PageModel> keeping(String name, @Nullable Object value) {
        return page -> {
            Map<String, @Nullable Object> attributes = new LinkedHashMap<>(page.attributes());
            attributes.put(name, value);
            return new PageModel(attributes, page.sessions());
        };
    }

    /** As {@link #failure(HttpServletRequest, String)} for a screen whose answer {@code present} turns into the page. */
    public <T> FailurePage<T> failureFrom(HttpServletRequest request, String view, Function<T, PageModel> present) {
        return failure(request, view, null, NO_PENDING_FAILURE, present);
    }

    /** As {@link #failureFrom(HttpServletRequest, String, Function)} with wire-path to form-input error mapping. */
    public <T> FailurePage<T> failureFrom(HttpServletRequest request, String view, Map<String, String> inputs,
            Function<T, PageModel> present) {
        return failure(request, view, inputs, NO_PENDING_FAILURE, present);
    }

    private <T> FailurePage<T> failure(HttpServletRequest request, String view, @Nullable Map<String, String> inputs,
            Runnable pending, Function<T, PageModel> present) {
        return page -> {
            register(request, view, inputs, () -> present.apply(page.get()));
            pending.run();
        };
    }

    private void register(HttpServletRequest request, String view, @Nullable Map<String, String> inputs,
            Supplier<PageModel> page) {
        Supplier<Map<String, @Nullable Object>> model = () -> attributes(page.get());
        if (inputs == null) {
            AdminHttpExceptionAdvice.recoverHtml(request, view, model);
        } else {
            AdminHttpExceptionAdvice.recoverHtml(request, view, model, inputs);
        }
    }
}
