// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.model.ProjectAttrDef;
import org.veridger.domain.rule.AttributeFormat;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.rule.Scope;

/** Every parameter that {@link StateParameters} names in a fragment is bound to the stored value of its constant. */
@VeridgerKind("UNIT")
class StateParametersTest {

    private static Map<String, Object> bound() {
        JdbcClient jdbc = mock(JdbcClient.class);
        JdbcClient.StatementSpec spec = mock(JdbcClient.StatementSpec.class);
        when(jdbc.sql("SELECT 1 FROM project")).thenReturn(spec);
        when(spec.params(anyMap())).thenReturn(spec);
        assertThat(StateParameters.binding(jdbc).sql("SELECT 1 FROM project")).isSameAs(spec);
        ArgumentCaptor<Map<String, Object>> values = ArgumentCaptor.captor();
        verify(spec).params(values.capture());
        return values.getValue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7578")
    @Test
    @DisplayName("a state is bound to its stored name, and several are a list of parameters")
    void aStateIsBoundToItsName() {
        assertThat(StateParameters.of(IssueStatus.OPEN, IssueStatus.RESOLVED))
                .isEqualTo(":state_IssueStatus_OPEN, :state_IssueStatus_RESOLVED");
        assertThat(bound()).containsEntry("state_IssueStatus_OPEN", "OPEN").containsEntry("state_IssueStatus_RESOLVED", "RESOLVED");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7579")
    @Test
    @DisplayName("the kind of a milestone item is bound to its token, for every kind")
    void aKindIsBoundToItsToken() {
        assertThat(StateParameters.token(HistoryEntity.ISSUE, HistoryEntity.TASK)).isEqualTo(":token_ISSUE, :token_TASK");
        Map<String, Object> values = bound();
        for (HistoryEntity kind : HistoryEntity.values()) {
            assertThat(values).containsEntry(StateParameters.token(kind).substring(1), kind.token());
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7580")
    @Test
    @DisplayName("a project attribute read as a flag is bound to its name and its value when it is on")
    void aFlagIsBoundToTheNameOfItsAttribute() {
        Map<String, Object> values = bound();
        for (String attribute : new String[] {ProjectAttrDef.TEST_CASES, ProjectAttrDef.TEST_GATE, ProjectAttrDef.TEST_CI_GATE}) {
            assertThat(values).containsEntry(StateParameters.flag(attribute).substring(1), attribute);
        }
        assertThat(values).containsEntry(StateParameters.ON.substring(1), AttributeFormat.YES);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7581")
    @Test
    @DisplayName("a constant or an attribute that no statement binds is refused when the fragment is made")
    void anUnboundNameIsRefused() {
        assertThatThrownBy(() -> StateParameters.of(Scope.READ)).isInstanceOf(IllegalArgumentException.class)
                .hasMessage("not a bound state: " + Scope.class.getName());
        assertThatThrownBy(() -> StateParameters.flag("other")).isInstanceOf(IllegalArgumentException.class)
                .hasMessage("not a bound attribute: other");
    }
}
