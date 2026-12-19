// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.web;

import java.util.List;
import java.util.Objects;
import org.veridger.admin.app.LedgerAdminProperties;
import org.veridger.domain.error.AdminCode;
import org.veridger.domain.error.AdminException;
import org.veridger.web.BoundedBodyFilter;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerExceptionResolver;

/**
 * The request body limit of the admin web, {@code ledger.admin.max-request-size}: the shared {@link BoundedBodyFilter} (where the
 * reasons for a filter of ours and the reading of a body without a length are written down) with the refusal of the admin web,
 * {@link AdminCode#PAYLOAD_TOO_LARGE}. The filter stands in front of the security chain, which reads the CSRF token of a form from
 * the parameters of the body that the filter decoded.
 *
 * <p>The filter is a component; {@code AdminWebConfiguration} registers it (URL pattern and order).
 */
@Component
public final class RequestSizeFilter extends BoundedBodyFilter {

    public RequestSizeFilter(LedgerAdminProperties properties,
            @Qualifier("handlerExceptionResolver") HandlerExceptionResolver errors) {
        super(Objects.requireNonNull(properties, "properties").maxRequestSize().toBytes(), errors);
    }

    @Override
    protected Exception tooLarge() {
        return new AdminException(AdminCode.PAYLOAD_TOO_LARGE, List.of());
    }
}
