// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.web;

import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.stream.Stream;
import org.veridger.admin.app.LedgerAdminProperties;
import org.veridger.application.workrule.WorkRuleDraftService;
import org.veridger.domain.error.AdminCode;
import org.veridger.domain.error.AdminException;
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
 * an import accepts has to fit. The limit of every other route stays, because the filter also runs for a caller who is not signed
 * in.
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

    public RequestSizeFilter(LedgerAdminProperties properties,
            @Qualifier("handlerExceptionResolver") HandlerExceptionResolver errors) {
        super(properties.maxRequestSize().toBytes(), errors);
    }

    @Override
    protected long limit(HttpServletRequest request) {
        return TAKES_A_DOCUMENT.matches(request) ? Math.min(maxBytes() + DOCUMENT_BYTES, RequestBodyLimit.MAX_BYTES)
                : maxBytes();
    }

    @Override
    protected Exception tooLarge() {
        return new AdminException(AdminCode.PAYLOAD_TOO_LARGE, List.of());
    }
}
