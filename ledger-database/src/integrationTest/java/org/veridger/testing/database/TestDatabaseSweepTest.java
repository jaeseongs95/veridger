// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testing.database;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.sql.Connection;
import java.sql.SQLException;
import javax.sql.DataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** The sweep of the leftover test schemas fails closed: when it cannot tell which schemas are in use, it drops nothing. */
@VeridgerKind("INT")
class TestDatabaseSweepTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10056")
    @Test
    @DisplayName("TDB-004 a failure to read the sessions that use a schema is thrown with its cause, never taken as no schema in use")
    void aFailureToReadTheActiveSchemasIsThrown() throws SQLException {
        DataSource unreachable = mock(DataSource.class);
        SQLException lost = new SQLException("connection lost");
        when(unreachable.getConnection()).thenThrow(lost);

        assertThatThrownBy(() -> TestDatabase.activeSchemasOfOtherSessions(unreachable))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("nothing is swept").hasCause(lost);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10057")
    @Test
    @DisplayName("TDB-004 a query of the catalog that fails is thrown with its cause too")
    void aFailingCatalogQueryIsThrown() throws SQLException {
        DataSource pool = mock(DataSource.class);
        Connection connection = mock(Connection.class);
        SQLException refused = new SQLException("permission denied for view pg_locks");
        when(pool.getConnection()).thenReturn(connection);
        when(connection.prepareStatement(anyString())).thenThrow(refused);

        assertThatThrownBy(() -> TestDatabase.activeSchemasOfOtherSessions(pool))
                .isInstanceOf(IllegalStateException.class).hasCause(refused);
    }
}
