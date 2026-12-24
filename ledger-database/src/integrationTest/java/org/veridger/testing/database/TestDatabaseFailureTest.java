// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testing.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.DateTimeException;
import javax.sql.DataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** The failures of the test database support: the first one is the one a test sees, and a wrong setting is refused before it is sent. */
@VeridgerKind("INT")
class TestDatabaseFailureTest {

    private static final TestDatabaseSettings SETTINGS = new TestDatabaseSettings("jdbc:postgresql://127.0.0.1:1/none", "owner",
            "app", null, null);

    private final DataSource source = mock(DataSource.class);
    private final Connection connection = mock(Connection.class);

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10049")
    @ParameterizedTest
    @ValueSource(strings = {"No/Such_Zone", "", "UTC'", "Asia/Seoul; SELECT 1"})
    @DisplayName("TDB-006 a text that is not the id of a time zone is refused before a pool or a statement is made of it")
    void aTextThatIsNoTimeZoneIsRefused(String zone) {
        assertThatThrownBy(() -> TestDatabase.config(SETTINGS, "owner", null, 1, zone)).isInstanceOf(DateTimeException.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10050")
    @Test
    @DisplayName("TDB-006 the sessions of a pool get the time zone it was asked for")
    void theZoneOfThePoolIsSetForEachSession() {
        HikariConfig config = TestDatabase.config(SETTINGS, "owner", null, 1, "Asia/Seoul");

        assertThat(config.getConnectionInitSql()).isEqualTo("SET TIME ZONE 'Asia/Seoul'; SET synchronous_commit = off");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10051")
    @Test
    @DisplayName("TDB-007 when the rollback of a failed statement fails too, the failure of the statement is thrown with that of the rollback attached")
    void aFailedRollbackDoesNotHideTheFailureOfTheStatement() throws SQLException {
        SQLException refused = new SQLException("statement refused", "42501");
        SQLException rollbackFailed = new SQLException("connection lost", "08006");
        when(source.getConnection()).thenReturn(connection);
        doThrow(rollbackFailed).when(connection).rollback();

        Throwable thrown = catchThrowable(() -> TestDatabase.inTransaction(source, _ -> {
            throw refused;
        }));

        assertThat(thrown).isSameAs(refused);
        assertThat(thrown.getSuppressed()).containsExactly(rollbackFailed);
        verify(connection, never()).commit();
        verify(connection).close();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10052")
    @Test
    @DisplayName("TDB-007 work that ends without a failure is committed and not rolled back")
    void workWithoutAFailureIsCommitted() throws SQLException {
        when(source.getConnection()).thenReturn(connection);

        TestDatabase.inTransaction(source, used -> assertThat(used).isSameAs(connection));

        verify(connection).setAutoCommit(false);
        verify(connection).commit();
        verify(connection, never()).rollback();
        verify(connection).close();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10053")
    @Test
    @DisplayName("TDB-008 when a connection refuses the schema and then fails to close, the refusal is thrown with the failure of the close attached")
    void aFailedCloseDoesNotHideTheRefusedSchema() throws SQLException {
        SQLException refused = new SQLException("schema refused");
        SQLException closeFailed = new SQLException("connection lost");
        when(source.getConnection()).thenReturn(connection);
        when(source.getConnection("other", "pw")).thenReturn(connection);
        doThrow(refused).when(connection).setSchema("t_schema");
        doThrow(closeFailed).when(connection).close();
        DataSource scoped = TestDatabase.scoped(source, "t_schema");

        Throwable thrown = catchThrowable(scoped::getConnection);

        assertThat(thrown).isSameAs(refused);
        assertThat(thrown.getSuppressed()).containsExactly(closeFailed);
        assertThat(catchThrowable(() -> scoped.getConnection("other", "pw"))).isSameAs(refused);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10054")
    @Test
    @DisplayName("TDB-008 a connection that refuses the schema with an unchecked failure is closed and the failure is thrown as it is")
    void anUncheckedFailureClosesTheConnection() throws SQLException {
        IllegalStateException broken = new IllegalStateException("driver broken");
        when(source.getConnection()).thenReturn(connection);
        doThrow(broken).when(connection).setSchema("t_schema");

        assertThat(catchThrowable(TestDatabase.scoped(source, "t_schema")::getConnection)).isSameAs(broken);

        assertThat(broken.getSuppressed()).isEmpty();
        verify(connection).close();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10055")
    @Test
    @DisplayName("TDB-009 the end of the JVM closes both pools after a schema that cannot be dropped and a pool that cannot be closed; the first failure of a close is thrown with the second attached")
    void theEndClosesBothPools() throws SQLException {
        IllegalStateException ownerNotClosed = new IllegalStateException("owner pool");
        IllegalStateException appNotClosed = new IllegalStateException("application pool");
        HikariDataSource owner = mock(HikariDataSource.class);
        HikariDataSource app = mock(HikariDataSource.class);
        when(owner.getConnection()).thenThrow(new IllegalArgumentException("no drop"));
        doThrow(ownerNotClosed).when(owner).close();
        doThrow(appNotClosed).when(app).close();
        TestDatabase database = new TestDatabase(SETTINGS, owner, app);
        database.reserveSchemaName();

        assertThat(catchThrowable(database::shutDown)).isSameAs(ownerNotClosed);

        assertThat(ownerNotClosed.getSuppressed()).containsExactly(appNotClosed);
        verify(owner).getConnection();
        verify(app).close();
        assertThat(database.isOpen()).isFalse();
    }
}
