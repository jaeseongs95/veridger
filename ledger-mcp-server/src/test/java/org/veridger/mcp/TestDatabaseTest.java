// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import javax.sql.DataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.testing.database.TestDatabaseSettings;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Section 1.4a: the tests of this module run on the PostgreSQL of the test PC, on the real schema files. */
@McpServerTest
class TestDatabaseTest {

    @Test
    @DisplayName("TDB-001: the tests really run on PostgreSQL 18 or later, in the database ledger_test, session in UTC")
    void theDatabaseIsPostgreSql(@Autowired DataSource dataSource) throws SQLException {
        String expectedDb = configuredDatabase(TestDatabaseSettings.fromSystemProperties().url());
        try (Connection connection = dataSource.getConnection()) {
            DatabaseMetaData meta = connection.getMetaData();

            assertThat(meta.getDatabaseProductName()).isEqualTo("PostgreSQL");
            assertThat(meta.getDatabaseMajorVersion()).isGreaterThanOrEqualTo(18);
            assertThat(connection.getCatalog()).isNotBlank().isNotEqualTo("postgres").isEqualTo(expectedDb);
        }
        String zone = JdbcClient.create(dataSource).sql("SHOW TIME ZONE").query(String.class).single();
        assertThat(zone).isEqualTo("UTC");
    }

    private static String configuredDatabase(String jdbcUrl) {
        String path = URI.create(jdbcUrl.substring("jdbc:".length())).getPath();
        return path != null && path.startsWith("/") ? path.substring(1) : path;
    }

    @Test
    @DisplayName("1.4a: the schema was built by the real V files, every attempt succeeded")
    void theSchemaIsBuiltByTheRealFiles(@Autowired DataSource dataSource) {
        long failed = JdbcClient.create(dataSource).sql("SELECT COUNT(*) FROM schema_history WHERE outcome <> 'SUCCEEDED'")
                .query(Long.class).single();
        long built = JdbcClient.create(dataSource).sql("SELECT COUNT(*) FROM schema_history WHERE outcome = 'SUCCEEDED'")
                .query(Long.class).single();

        assertThat(failed).isZero();
        assertThat(built).isPositive();
    }
}
