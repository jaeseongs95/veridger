// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import javax.sql.DataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.testplatform.database.ClonedDatabase;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** Section 1.4a: the tests of this module run on the PostgreSQL of the test PC, on the real schema files. */
@VeridgerKind("INT")
@McpServerTest
class TestDatabaseTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7506")
    @Test
    @DisplayName("TDB-001: the tests really run on PostgreSQL 18 or later, in the database copied for the context, session in UTC")
    void theDatabaseIsPostgreSql(@Autowired DataSource dataSource, @Autowired ClonedDatabase ledgerTestDatabase) throws SQLException {
        String expectedDb = ledgerTestDatabase.name();
        try (Connection connection = dataSource.getConnection()) {
            DatabaseMetaData meta = connection.getMetaData();

            assertThat(meta.getDatabaseProductName()).isEqualTo("PostgreSQL");
            assertThat(meta.getDatabaseMajorVersion()).isGreaterThanOrEqualTo(18);
            assertThat(connection.getCatalog()).isNotBlank().isNotEqualTo("postgres").isEqualTo(expectedDb);
        }
        String zone = JdbcClient.create(dataSource).sql("SHOW TIME ZONE").query(String.class).single();
        assertThat(zone).isEqualTo("UTC");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0727")
    @Test
    @DisplayName("1.4a: the schema of the copied template was built by the real V files, every attempt succeeded")
    void theSchemaIsBuiltByTheRealFiles(@Autowired DataSource dataSource) {
        long failed = JdbcClient.create(dataSource).sql("SELECT COUNT(*) FROM schema_history WHERE outcome <> 'SUCCEEDED'")
                .query(Long.class).single();
        long built = JdbcClient.create(dataSource).sql("SELECT COUNT(*) FROM schema_history WHERE outcome = 'SUCCEEDED'")
                .query(Long.class).single();

        assertThat(failed).isZero();
        assertThat(built).isPositive();
    }
}
