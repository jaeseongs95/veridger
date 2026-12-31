// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.context.MessageSourceAutoConfiguration;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.read.CatalogService;
import org.veridger.application.read.McpCatalogReadService;
import org.veridger.application.read.Page;
import org.veridger.domain.rule.StateGroup;
import org.veridger.mcp.tool.ReadOutputs;
import org.veridger.mcp.tool.read.LedgerCodesTool;

/** {@code ledger_codes} words the states of records that the service gives it, in two languages. */
@VeridgerKind("UNIT")
class StateValuesTest {

    private static ReadOutputs.CodeItems codes(List<CatalogService.KindState> states) {
        McpCatalogReadService reads = mock(McpCatalogReadService.class);
        when(reads.codes(any(), any()))
                .thenReturn(new CatalogService.CodesWithStates(Page.of(List.of(), false, null), states));
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("texts", Map.of(
                    "spring.messages.basename", "messages/mcp", "spring.messages.encoding", "UTF-8",
                    "spring.messages.fallback-to-system-locale", "false")));
            context.registerBean(McpCatalogReadService.class, () -> reads);
            context.register(MessageSourceAutoConfiguration.class, LedgerCodesTool.class);
            context.refresh();
            return context.getBean(LedgerCodesTool.class).codes(null, null, null, null, null);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8847")
    @Test
    @DisplayName("ledger_codes gives every state of every state enumeration its names and meanings in two languages")
    void everyStateHasItsWords() {
        List<CatalogService.KindState> every = Arrays.stream(StateGroup.values())
                .flatMap(group -> group.states().stream().map(state -> new CatalogService.KindState(group, state)))
                .toList();

        List<ReadOutputs.StateRow> rows = codes(every).states();

        assertThat(rows).hasSameSizeAs(every).allSatisfy(row -> {
            assertThat(row.nameEn()).isNotBlank();
            assertThat(row.descriptionEn()).isNotBlank();
            assertThat(row.nameKo()).matches(".*[가-힣].*");
            assertThat(row.descriptionKo()).matches(".*[가-힣].*");
        });
        assertThat(rows).filteredOn(row -> row.group().equals("ISSUE_STATUS") && row.code().equals("ACTIVE"))
                .singleElement().satisfies(row -> {
                    assertThat(row.nameEn()).isEqualTo("In progress");
                    assertThat(row.nameKo()).isEqualTo("진행 중");
                    assertThat(row.closed()).isFalse();
                    assertThat(row.next()).containsExactly("OPEN", "RESOLVED", "NOT_AN_ISSUE", "DISPUTED", "MERGED");
                });
    }
}
