// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.support.LedgerDatabaseExtension;
import org.veridger.database.support.LedgerTestContext;

/**
 * The refresh of the planner statistics runs as the application account, which owns no table: without the right MAINTAIN
 * PostgreSQL only warns and skips the ANALYZE, so the statement ends without a failure and nothing is refreshed.
 */
@VeridgerKind("INT")
@ExtendWith(LedgerDatabaseExtension.class)
class PlannerStatisticsTest {

    private static final List<String> TABLES = Arrays.stream(PlannerStatistics.Table.values())
            .map(table -> table.name().toLowerCase(Locale.ROOT)).toList();

    /** The tables of the ledger that an ANALYZE of a session (not of the autovacuum) has read. */
    private static List<String> analyzed(JdbcClient jdbc) {
        return jdbc.sql("SELECT relname FROM pg_stat_all_tables WHERE schemaname = current_schema() "
                + "AND last_analyze IS NOT NULL").query((rs, _) -> rs.getString(1)).list();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9954")
    @Test
    @DisplayName("the application account refreshes the statistics of each table after a large write, and not after a small one")
    void theApplicationAccountRefreshesTheStatistics() {
        try (LedgerTestContext ctx = LedgerTestContext.createForApplicationAccount()) {
            JdbcClient jdbc = ctx.bean(JdbcClient.class);
            for (PlannerStatistics.Table table : PlannerStatistics.Table.values()) {
                ctx.txVoid(() -> PlannerStatistics.refreshAfter(jdbc, table, PlannerStatistics.LARGE_WRITE - 1));
            }
            assertThat(analyzed(jdbc)).isEmpty();

            for (PlannerStatistics.Table table : PlannerStatistics.Table.values()) {
                ctx.txVoid(() -> PlannerStatistics.refreshAfter(jdbc, table, PlannerStatistics.LARGE_WRITE));
            }
            assertThat(analyzed(jdbc)).containsExactlyInAnyOrderElementsOf(TABLES);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9955")
    @Test
    @DisplayName("the application account may maintain those tables and no other one")
    void theApplicationAccountMaintainsNoOtherTable() {
        try (LedgerTestContext ctx = LedgerTestContext.createForApplicationAccount()) {
            assertThat(ctx.bean(JdbcClient.class).sql("SELECT c.relname FROM pg_class c "
                    + "JOIN pg_namespace n ON n.oid = c.relnamespace WHERE n.nspname = current_schema() AND c.relkind = 'r' "
                    + "AND has_table_privilege(c.oid, 'MAINTAIN')").query((rs, _) -> rs.getString(1)).list())
                    .containsExactlyInAnyOrderElementsOf(TABLES);
        }
    }
}
