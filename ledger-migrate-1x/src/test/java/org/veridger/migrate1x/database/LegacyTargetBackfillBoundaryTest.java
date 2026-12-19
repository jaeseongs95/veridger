// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.migrate1x.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.database.repository.SqlBuilder;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;

/**
 * Boundary tests for {@link LegacyTargetRepository#verifyWorkRuleBackfill()} covering every incomplete-backfill branch.
 */
class LegacyTargetBackfillBoundaryTest {

    @Test
    @DisplayName("verifyWorkRuleBackfill succeeds when all three checks are empty and throws INTEGRITY_VIOLATION on any missing backfill")
    void verifyWorkRuleBackfillCoversAllMissingBranches() {
        JdbcClient jdbc = mock(JdbcClient.class);
        JdbcClient.StatementSpec stmt = mock(JdbcClient.StatementSpec.class);
        JdbcClient.MappedQuerySpec<String> mapped = mock();
        when(jdbc.sql(anyString())).thenReturn(stmt);
        when(stmt.query(String.class)).thenReturn(mapped);

        LegacyTargetRepository repo = new LegacyTargetRepository(jdbc, mock(JdbcTemplate.class), mock(DataSource.class),
                mock(SqlBuilder.class));

        // 1. All three clean -> no exception
        when(mapped.list()).thenReturn(List.of()).thenReturn(List.of()).thenReturn(List.of());
        repo.verifyWorkRuleBackfill();

        // 2. Missing namespace only
        when(mapped.list()).thenReturn(List.of("P1")).thenReturn(List.of()).thenReturn(List.of());
        assertThatThrownBy(repo::verifyWorkRuleBackfill)
                .isInstanceOf(InfrastructureException.class)
                .satisfies(ex -> {
                    InfrastructureException infra = (InfrastructureException) ex;
                    assertThat(infra.code()).isEqualTo(InfrastructureCode.INTEGRITY_VIOLATION);
                    assertThat(infra.args()).containsExactly("work_rule_backfill", "P1", "", "");
                });

        // 3. Missing project set only
        when(mapped.list()).thenReturn(List.of()).thenReturn(List.of("P2")).thenReturn(List.of());
        assertThatThrownBy(repo::verifyWorkRuleBackfill)
                .isInstanceOf(InfrastructureException.class)
                .satisfies(ex -> {
                    InfrastructureException infra = (InfrastructureException) ex;
                    assertThat(infra.code()).isEqualTo(InfrastructureCode.INTEGRITY_VIOLATION);
                    assertThat(infra.args()).containsExactly("work_rule_backfill", "", "P2", "");
                });

        // 4. Missing head rev 0 only
        when(mapped.list()).thenReturn(List.of()).thenReturn(List.of()).thenReturn(List.of("P3"));
        assertThatThrownBy(repo::verifyWorkRuleBackfill)
                .isInstanceOf(InfrastructureException.class)
                .satisfies(ex -> {
                    InfrastructureException infra = (InfrastructureException) ex;
                    assertThat(infra.code()).isEqualTo(InfrastructureCode.INTEGRITY_VIOLATION);
                    assertThat(infra.args()).containsExactly("work_rule_backfill", "", "", "P3");
                });
    }
}
