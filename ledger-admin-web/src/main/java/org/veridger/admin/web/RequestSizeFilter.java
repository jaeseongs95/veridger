// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.web;

import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.stream.Stream;
import org.veridger.admin.app.LedgerAdminProperties;
import org.veridger.application.workrule.WorkRuleDraftService;
import org.veridger.domain.error.AdminCode;
import org.veridger.domain.error.AdminException;
import org.veridger.domain.model.ReviewGuidelines;
import org.veridger.web.BoundedBodyFilter;
import org.veridger.web.RequestBodyLimit;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpMethod;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerExceptionResolver;

/**
 * The request body limit of the admin web, {@code ledger.admin.max-request-size}: the shared {@link BoundedBodyFilter} (where the
 * reasons for a filter of ours and the reading of a body without a length are written down) with the refusal of the admin web,
 * {@link AdminCode#PAYLOAD_TOO_LARGE}. The filter stands in front of the security chain, which reads the CSRF token of a form from
 * the parameters of the body that the filter decoded.
 *
 * <p>The routes of the API that take a rule document ({@link #TAKES_A_DOCUMENT}) have a higher limit: the largest document that
 * an import accepts has to fit. So has the form that saves the review guidelines ({@link #TAKES_THE_GUIDELINES}): the longest
 * text that the page accepts has to fit. The limit of every other route stays, because the filter also runs for a caller who is
 * not signed in.
 *
 * <p>The filter is a component; {@code AdminWebConfiguration} registers it (URL pattern and order).
 */
@Component
public final class RequestSizeFilter extends BoundedBodyFilter {

    /**
     * Room for the document as a JSON string beside the other fields, which have the configured limit: a line break, a quote and a
     * backslash are two bytes there.
     */
    private static final long DOCUMENT_BYTES = 2L * WorkRuleDraftService.MAX_IMPORT_BYTES;

    private static final RequestMatcher TAKES_A_DOCUMENT = new OrRequestMatcher(
            Stream.of("/api/rule-sets/{setCode}/imports", "/api/rule-sets/{setCode}/imports/preview",
                            "/api/projects/{projectId}/rules/export/check")
                    .map(path -> (RequestMatcher) PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, path))
                    .toList());

    /**
     * Room for the text of the review guidelines in a URL encoded form, beside the other fields, which have the configured limit.
     * The page limits the text to {@link ReviewGuidelines#MAX_LENGTH} UTF-16 units, and a unit takes at most nine bytes there: a
     * character of three UTF-8 bytes is three {@code %XX}. A line break ({@code %0D%0A}) takes six, and the two units of a
     * character of four bytes take twelve. With the default configured limit the sum stays within the 2 MB that the container
     * reads of a form.
     */
    private static final long GUIDELINES_BYTES = 9L * ReviewGuidelines.MAX_LENGTH;

    private static final RequestMatcher TAKES_THE_GUIDELINES =
            PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/reviews/guidelines");

    public RequestSizeFilter(LedgerAdminProperties properties,
            @Qualifier("handlerExceptionResolver") HandlerExceptionResolver errors) {
        super(properties.maxRequestSize().toBytes(), errors);
    }

    @Override
    protected long limit(HttpServletRequest request) {
        if (TAKES_A_DOCUMENT.matches(request)) {
            return raisedBy(DOCUMENT_BYTES);
        }
        return TAKES_THE_GUIDELINES.matches(request) ? raisedBy(GUIDELINES_BYTES) : maxBytes();
    }

    private long raisedBy(long room) {
        return Math.min(maxBytes() + room, RequestBodyLimit.MAX_BYTES);
    }

    @Override
    protected Exception tooLarge() {
        return new AdminException(AdminCode.PAYLOAD_TOO_LARGE, List.of());
    }
}
