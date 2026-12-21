// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.driver;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.Driver;
import java.sql.SQLException;
import java.util.Properties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;

/**
 * Unit tests for {@link BackupConnections} verifying null-password handling and suppressed rollback-exception
 * preservation on read-only backup connections.
 */
class BackupConnectionsTest {

    private static final String URL = "jdbc:postgresql://127.0.0.1:5432/backup_copy";

    private static RegisteredDriver registeredDriver(Driver driver) {
        RegisteredDriver registered = mock(RegisteredDriver.class);
        when(registered.driver()).thenReturn(driver);
        return registered;
    }

    private static Connection mockConnection() throws SQLException {
        Connection connection = mock(Connection.class);
        when(connection.getMetaData()).thenReturn(mock(DatabaseMetaData.class));
        return connection;
    }

    @Test
    @DisplayName("omits password property when char[] password is null instead of throwing NullPointerException")
    void omitsPasswordPropertyWhenPasswordArrayIsNull() throws SQLException {
        Driver driver = mock(Driver.class);
        Connection connection = mockConnection();
        RegisteredDriver registered = registeredDriver(driver);
        when(driver.connect(eq(URL), any(Properties.class))).thenReturn(connection);

        String result = BackupConnections.read(registered, URL, "reader", null, "ledger", conn -> "ok");

        assertThat(result).isEqualTo("ok");
        ArgumentCaptor<Properties> props = ArgumentCaptor.forClass(Properties.class);
        verify(driver).connect(eq(URL), props.capture());
        assertThat(props.getValue().getProperty("user")).isEqualTo("reader");
        assertThat(props.getValue().containsKey("password")).isFalse();
        verify(connection).setReadOnly(true);
        verify(connection).setAutoCommit(false);
        verify(connection).setSchema("ledger");
        verify(connection).rollback();
    }

    @Test
    @DisplayName("a read uses the driver the application has already loaded and leaves it open: the read loads no driver of its own and closes none, so the class loader and the private copy of the application stay as they are")
    void aReadUsesTheLoadedDriverAndLeavesItOpen() throws SQLException {
        Driver driver = mock(Driver.class);
        Connection connection = mockConnection();
        RegisteredDriver registered = registeredDriver(driver);
        when(driver.connect(eq(URL), any(Properties.class))).thenReturn(connection);

        String first = BackupConnections.read(registered, URL, "reader", null, "ledger", conn -> "first");
        String second = BackupConnections.read(registered, URL, "reader", null, "ledger", conn -> "second");

        assertThat(first).isEqualTo("first");
        assertThat(second).isEqualTo("second");

        verify(registered, never()).close();
        verify(connection, times(2)).close();
    }

    @Test
    @DisplayName("preserves original SQLException and attaches rollback SQLException as suppressed")
    void preservesOriginalSqlExceptionWhenFinallyRollbackAlsoFails() throws SQLException {
        Driver driver = mock(Driver.class);
        Connection connection = mockConnection();
        RegisteredDriver registered = registeredDriver(driver);
        when(driver.connect(eq(URL), any(Properties.class))).thenReturn(connection);

        SQLException workFailure = new SQLException("read query failed", "42P01");
        SQLException rollbackFailure = new SQLException("connection reset during rollback", "08006");
        doThrow(rollbackFailure).when(connection).rollback();

        assertThatThrownBy(() -> BackupConnections.read(registered, URL, "reader", "pw".toCharArray(), "ledger",
                conn -> {
                    throw workFailure;
                }))
                .isInstanceOfSatisfying(InfrastructureException.class, ex -> {
                    assertThat(ex.code()).isEqualTo(InfrastructureCode.SCHEMA_DATABASE_UNREACHABLE);
                    assertThat(ex.getCause()).isSameAs(workFailure);
                    assertThat(workFailure.getSuppressed()).containsExactly(rollbackFailure);
                });
    }

    @Test
    @DisplayName("propagates rollback SQLException when work succeeds")
    void propagatesRollbackSqlExceptionWhenWorkSucceeds() throws SQLException {
        Driver driver = mock(Driver.class);
        Connection connection = mockConnection();
        RegisteredDriver registered = registeredDriver(driver);
        when(driver.connect(eq(URL), any(Properties.class))).thenReturn(connection);

        SQLException rollbackFailure = new SQLException("rollback failed", "08006");
        doThrow(rollbackFailure).when(connection).rollback();

        assertThatThrownBy(() -> BackupConnections.read(registered, URL, "reader", "pw".toCharArray(), "ledger",
                conn -> "done"))
                .isInstanceOfSatisfying(InfrastructureException.class, ex -> {
                    assertThat(ex.code()).isEqualTo(InfrastructureCode.SCHEMA_DATABASE_UNREACHABLE);
                    assertThat(ex.getCause()).isSameAs(rollbackFailure);
                });
    }

    @Test
    @DisplayName("preserves RuntimeException from work and attaches rollback SQLException as suppressed")
    void preservesRuntimeExceptionWhenRollbackAlsoFails() throws SQLException {
        Driver driver = mock(Driver.class);
        Connection connection = mockConnection();
        RegisteredDriver registered = registeredDriver(driver);
        when(driver.connect(eq(URL), any(Properties.class))).thenReturn(connection);

        IllegalStateException workFailure = new IllegalStateException("unexpected work failure");
        SQLException rollbackFailure = new SQLException("rollback failed after runtime failure", "08006");
        doThrow(rollbackFailure).when(connection).rollback();

        assertThatThrownBy(() -> BackupConnections.read(registered, URL, "reader", "pw".toCharArray(), "ledger",
                conn -> {
                    throw workFailure;
                }))
                .isSameAs(workFailure)
                .satisfies(ex -> assertThat(ex.getSuppressed()).containsExactly(rollbackFailure));
        verify(connection).rollback();
    }

    @Test
    @DisplayName("rolls back and rethrows RuntimeException when rollback succeeds")
    void rollsBackAndRethrowsRuntimeExceptionWhenRollbackSucceeds() throws SQLException {
        Driver driver = mock(Driver.class);
        Connection connection = mockConnection();
        RegisteredDriver registered = registeredDriver(driver);
        when(driver.connect(eq(URL), any(Properties.class))).thenReturn(connection);

        IllegalArgumentException workFailure = new IllegalArgumentException("bad work state");

        assertThatThrownBy(() -> BackupConnections.read(registered, URL, "reader", "pw".toCharArray(), "ledger",
                conn -> {
                    throw workFailure;
                }))
                .isSameAs(workFailure)
                .satisfies(ex -> assertThat(ex.getSuppressed()).isEmpty());
        verify(connection).rollback();
    }
}
