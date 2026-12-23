// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.testing.SourceRules;
import org.springframework.boot.security.autoconfigure.web.servlet.SecurityFilterProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.stereotype.Component;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * ADM-PRN-09 (the registration part; the 413 answers are ADM-034 and ADM-080 in {@code FormsTest}): the size filter is a component
 * that knows nothing of where it runs, and its registration bean is the only place that names the URL pattern of every path and the
 * order, in front of the security chain.
 */
@VeridgerKind("UNIT")
class SizeFilterRegistrationTest {

    private static final Path MAIN_JAVA = Path.of("src", "main", "java");

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0108")
    @Test
    @DisplayName("ADM-PRN-09: the size filter is a component; its registration bean holds the URL pattern /* and the order in front of the security chain")
    void theRegistrationHoldsThePatternAndTheOrder() {
        assertThat(RequestSizeFilter.class.isAnnotationPresent(Component.class)).isTrue();
        RequestSizeFilter filter = mock(RequestSizeFilter.class);

        FilterRegistrationBean<RequestSizeFilter> registration = AdminWebConfiguration.requestSizeFilterRegistration(filter);

        assertThat(registration.getFilter()).isSameAs(filter);
        assertThat(registration.getUrlPatterns()).containsExactly("/*");
        assertThat(registration.getOrder()).isEqualTo(SecurityFilterProperties.DEFAULT_FILTER_ORDER - 1);
        assertThat(registration.isEnabled()).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0107")
    @Test
    @DisplayName("ADM-PRN-09: no other source of the admin web names the URL pattern /* or the order of the size filter, and the filter itself names neither")
    void onlyTheRegistrationNamesThePatternAndTheOrder() throws IOException {
        String filter = Files.readString(MAIN_JAVA.resolve(Path.of("org", "veridger", "admin", "web", "RequestSizeFilter.java")));
        assertThat(filter).doesNotContain("FilterRegistrationBean").doesNotContain("addUrlPatterns")
                .doesNotContain("setOrder").doesNotContain("DEFAULT_FILTER_ORDER").doesNotContain("\"/*\"");

        List<String> naming = SourceRules.javaFiles(MAIN_JAVA).stream().filter(file -> {
            try {
                String text = Files.readString(file);
                return text.contains("addUrlPatterns(") || text.contains("DEFAULT_FILTER_ORDER");
            } catch (IOException failure) {
                throw new java.io.UncheckedIOException(failure);
            }
        }).map(file -> file.getFileName().toString()).toList();
        assertThat(naming).containsExactly("AdminWebConfiguration.java");
    }
}
