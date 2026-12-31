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
import org.veridger.application.read.McpCatalogReadService;
import org.veridger.application.read.Page;
import org.veridger.domain.rule.AdrStatus;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.domain.rule.SpecStatus;
import org.veridger.domain.rule.StateGroup;
import org.veridger.domain.rule.TaskState;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.mcp.tool.ReadOutputs;
import org.veridger.mcp.tool.read.LedgerCodesTool;

/** {@code ledger_codes} also tells the states of the records, made from their enumerations. */
@VeridgerKind("UNIT")
class StateValuesTest {

    private static final Map<StateGroup, Enum<?>[]> ENUMS = Map.of(
            StateGroup.ISSUE_STATUS, IssueStatus.values(),
            StateGroup.SPEC_STATUS, SpecStatus.values(),
            StateGroup.TASK_STATE, TaskState.values(),
            StateGroup.ADR_STATUS, AdrStatus.values(),
            StateGroup.MILESTONE_STATUS, MilestoneStatus.values(),
            StateGroup.TEST_CASE_STATE, TestCaseState.values());

    private static ReadOutputs.CodeItems codes(String group, String cursor) {
        McpCatalogReadService reads = mock(McpCatalogReadService.class);
        when(reads.codes(any(), any())).thenReturn(Page.of(List.of(), false, null));
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("texts", Map.of(
                    "spring.messages.basename", "messages/mcp", "spring.messages.encoding", "UTF-8",
                    "spring.messages.fallback-to-system-locale", "false")));
            context.registerBean(McpCatalogReadService.class, () -> reads);
            context.register(MessageSourceAutoConfiguration.class, LedgerCodesTool.class);
            context.refresh();
            return context.getBean(LedgerCodesTool.class).codes(group, null, null, cursor, null);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWM601")
    @Test
    @DisplayName("ledger_codes lists every value of every state enumeration with its names and meanings in two languages")
    void everyStateIsListed() {
        List<ReadOutputs.StateRow> states = codes(null, null).states();

        assertThat(ENUMS).containsOnlyKeys(StateGroup.values());
        for (StateGroup group : StateGroup.values()) {
            assertThat(states).filteredOn(row -> row.group().equals(group.token()))
                    .extracting(ReadOutputs.StateRow::code)
                    .containsExactlyElementsOf(Arrays.stream(ENUMS.get(group)).map(Enum::name).toList());
        }
        assertThat(states).allSatisfy(row -> {
            assertThat(row.nameEn()).isNotBlank();
            assertThat(row.descriptionEn()).isNotBlank();
            assertThat(row.nameKo()).matches(".*[가-힣].*");
            assertThat(row.descriptionKo()).matches(".*[가-힣].*");
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWM602")
    @Test
    @DisplayName("one state group alone is answered, an active issue is not closed, and later pages carry no states")
    void oneGroupAndTheNextStates() {
        ReadOutputs.CodeItems issues = codes("ISSUE_STATUS", null);

        assertThat(issues.states()).extracting(ReadOutputs.StateRow::group).containsOnly("ISSUE_STATUS");
        assertThat(issues.states()).filteredOn(row -> row.code().equals("ACTIVE")).singleElement().satisfies(row -> {
            assertThat(row.nameEn()).isEqualTo("In progress");
            assertThat(row.nameKo()).isEqualTo("진행 중");
            assertThat(row.closed()).isFalse();
            assertThat(row.next()).containsExactly("OPEN", "RESOLVED", "NOT_AN_ISSUE", "DISPUTED", "MERGED");
        });
        assertThat(codes("ISSUE_CATEGORY", null).states()).isEmpty();
        assertThat(codes(null, "next-page").states()).isEmpty();
    }
}
