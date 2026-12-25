// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.security.autoconfigure.web.servlet.SecurityFilterProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.stereotype.Component;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * ADM-PRN-09 (the registration part; the 413 answers are ADM-034 and ADM-080 in {@code FormsTest}): the size filter is a component
 * whose registration bean names the URL pattern of every path and the order, in front of the security chain.
 */
@VeridgerKind("UNIT")
class SizeFilterRegistrationTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0108")
    @Test
    @DisplayName("ADM-PRN-09: the size filter is a component; its registration bean holds the URL pattern /* and the order in front of the security chain")
    void theRegistrationHoldsThePatternAndTheOrder() {
        assertThat(RequestSizeFilter.class.isAnnotationPresent(Component.class)).isTrue();
        RequestSizeFilter filter = RequestSizeFilterUnitTest.filter(16L, new AtomicReference<>());

        FilterRegistrationBean<RequestSizeFilter> registration = AdminWebConfiguration.requestSizeFilterRegistration(filter);

        assertThat(registration.getFilter()).isSameAs(filter);
        assertThat(registration.getUrlPatterns()).containsExactly("/*");
        assertThat(registration.getOrder()).isEqualTo(SecurityFilterProperties.DEFAULT_FILTER_ORDER - 1);
        assertThat(registration.isEnabled()).isTrue();
    }
}
