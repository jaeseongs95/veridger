// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.SQLException;
import javax.sql.DataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.database.schema.ApplicationAccountAccess;
import org.veridger.database.schema.SchemaProperties;
import org.veridger.database.support.SchemaCopy;
import org.veridger.testing.database.TestSchemaServices;
import org.veridger.testplatform.database.TestDatabases;
import org.springframework.jdbc.datasource.AbstractDataSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * SET-021: whether the application account can use the schema, asked over a connection of that account (the login of
 * {@code ledger.test.app-user} of the test PostgreSQL) on a copy of the schema that the owner account migrated. True only when
 * the account can read the schema history table as the servers do at their start; false, without an exception, in every other
 * case: no right to use the schema (the step of the operator), no table grants, no connection, no account.
 */
@VeridgerKind("INT")
class ApplicationAccountAccessTest {

    /** The application account of the tests; it has no right on a new copy of the schema yet. */
    private static final String ACCOUNT = TestDatabases.shared().settings().appUser();

    private static ApplicationAccountAccess access(String account, DataSource connections, String schema) {
        return new ApplicationAccountAccess(account, TestSchemaServices.verifier(connections,
                new SchemaProperties(SchemaProperties.DEFAULT_LOCATION, true, schema)));
    }

    private static ApplicationAccountAccess access(SchemaCopy schema) {
        return access(ACCOUNT, schema.app(), schema.name());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0397")
    @Test
    @DisplayName("SET-021 without the right to use the schema, or with it but without the table grants, the answer is no; with both it is yes, but not for a blank account name")
    void theSchemaAndTheGrantsAreBothNeeded() {
        try (SchemaCopy schema = SchemaCopy.latest()) {
            assertThat(access(schema).canUseSchema()).as("nothing was done for the account").isFalse();

            schema.allowUsage(ACCOUNT);
            assertThat(access(schema).canUseSchema()).as("it may use the schema but read no table").isFalse();

            // without the right on the schema again: the grant step gives both that right and those on the tables
            schema.revokeUsage(ACCOUNT);
            TestSchemaServices.grants(schema.dataSource()).apply(ACCOUNT);
            assertThat(access(schema).canUseSchema()).as("the step of the operator and the grants are done").isTrue();
            assertThat(access(schema).account()).isEqualTo(ACCOUNT);
            assertThat(access(" ", schema.app(), schema.name()).canUseSchema()).as("a blank name is no account").isFalse();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0396")
    @Test
    @DisplayName("SET-021 an account that cannot connect, and no account at all, are no (not an exception)")
    void noConnectionAndNoAccount() {
        DataSource refusing = new AbstractDataSource() {
            @Override
            public Connection getConnection() throws SQLException {
                throw new SQLException("authentication failed");
            }

            @Override
            public Connection getConnection(String username, String password) throws SQLException {
                throw new SQLException("authentication failed");
            }
        };

        ApplicationAccountAccess unconfigured = ApplicationAccountAccess.notConfigured();
        assertThat(unconfigured.canUseSchema()).isFalse();
        assertThat(unconfigured.account()).isEqualTo("(not configured)");
        assertThat(access("ledger_app", refusing, SchemaProperties.DEFAULT_NAME).canUseSchema()).isFalse();
    }
}
