// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.schema.GrantTemplate;

/**
 * The fixed read statements of the start check and the grant template stay one list: every table the template grants has its
 * statement, no statement is kept for a table the template does not grant, and each statement reads no row of its own table.
 */
@VeridgerKind("UNIT")
class TableReadProbesTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6527")
    @Test
    @DisplayName("FUP-35: every table of the packaged grant template has a fixed read statement of that table that reads no row, and no statement is kept for another table; a table without a statement is refused before any statement")
    void everyGrantedTableHasItsFixedReadStatement() {
        List<String> granted = GrantTemplate.packaged().tables();
        assertThat(TableReadProbes.tables()).as("the tables with a statement are the tables of the template")
                .containsExactlyInAnyOrderElementsOf(granted);
        for (String table : granted) {
            assertThat(TableReadProbes.of(table)).as(table).isEqualTo("SELECT COUNT(*) FROM " + table + " WHERE 1 = 0");
        }

        for (String unknown : List.of("no_such_table", "Milestone Criterion", "")) {
            assertThatThrownBy(() -> TableReadProbes.of(unknown)).as(unknown).isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("no read probe");
            assertThatThrownBy(() -> new SchemaHistoryRepository(mock(JdbcClient.class), mock(DataSource.class))
                    .probeRead(unknown)).as(unknown)
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7582")
    @Test
    @DisplayName("several tables are read with one statement, their fixed read statements joined in the order asked; with a table that has no statement among them nothing is sent")
    void severalTablesAreReadWithOneStatement() {
        JdbcClient jdbc = mock(JdbcClient.class, RETURNS_DEEP_STUBS);
        new SchemaHistoryRepository(jdbc, mock(DataSource.class)).probeReads(List.of("project", "adr", "history"));
        verify(jdbc).sql(TableReadProbes.of("project") + " UNION ALL " + TableReadProbes.of("adr") + " UNION ALL "
                + TableReadProbes.of("history"));

        JdbcClient unasked = mock(JdbcClient.class);
        SchemaHistoryRepository repository = new SchemaHistoryRepository(unasked, mock(DataSource.class));
        assertThatThrownBy(() -> repository.probeReads(List.of("project", "no_such_table")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("no read probe");
        verify(unasked, never()).sql(anyString());
    }
}
