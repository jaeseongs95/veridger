// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import javax.sql.DataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.database.schema.ApplicationAccountAccess;
import org.veridger.database.schema.SchemaProperties;
import org.veridger.database.support.Databases;
import org.veridger.database.support.DatabaseTest;
import org.veridger.testing.database.TestDatabase;
import org.veridger.testing.database.TestSchema;
import org.veridger.testing.database.TestSchemaServices;
import org.springframework.jdbc.datasource.AbstractDataSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * SET-021: whether the application account can use the schema, asked over a connection of that account (the login of
 * {@code ledger.test.app-user} of the test PostgreSQL) in a schema of its own that the owner account migrated. True only when
 * the account can read the schema history table as the servers do at their start; false, without an exception, in every other
 * case: no right to use the schema (the step of the operator), no table grants, no connection, no account.
 */
@VeridgerKind("INT")
@DatabaseTest
class ApplicationAccountAccessTest {

    private static SchemaProperties properties(TestSchema schema) {
        return new SchemaProperties(SchemaProperties.DEFAULT_LOCATION, true, schema.name());
    }

    /** A migrated schema of its own; the application account has no right on it yet. */
    private static TestSchema migrated(Databases databases) {
        TestSchema schema = databases.newSchema();
        TestSchemaServices.migrator(schema.dataSource(), properties(schema), Clock.systemUTC()).migrate();
        return schema;
    }

    private static String appAccount() {
        return TestDatabase.shared().settings().appUser();
    }

    private static DataSource applicationConnections(TestSchema schema) {
        return TestDatabase.scoped(TestDatabase.shared().appPool(), schema.name());
    }

    private static ApplicationAccountAccess access(String account, DataSource connections, TestSchema schema) {
        return new ApplicationAccountAccess(account, TestSchemaServices.verifier(connections, properties(schema)));
    }

    private static ApplicationAccountAccess access(TestSchema schema) {
        return access(appAccount(), applicationConnections(schema), schema);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0397")
    @Test
    @DisplayName("SET-021 without the right to use the schema, or with it but without the table grants, the answer is no; with both it is yes")
    void theSchemaAndTheGrantsAreBothNeeded(Databases databases) {
        TestSchema schema = migrated(databases);

        assertThat(access(schema).canUseSchema()).as("nothing was done for the account").isFalse();

        schema.allowUsage(appAccount());
        assertThat(access(schema).canUseSchema()).as("it may use the schema but read no table").isFalse();

        databaseRevokeAndApply(schema);
        assertThat(access(schema).canUseSchema()).as("the step of the operator and the grants are done").isTrue();
        assertThat(access(schema).account()).isEqualTo(appAccount());
    }

    /** Revokes schema usage first to prove GrantApplier grants both schema usage and table rights. */
    private static void databaseRevokeAndApply(TestSchema schema) {
        TestDatabase.shared().revokeSchemaUsage(schema.name(), appAccount());
        TestSchemaServices.grants(schema.dataSource()).apply(appAccount());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0396")
    @Test
    @DisplayName("SET-021 an account that cannot connect, and no account at all, are no (not an exception)")
    void noConnectionAndNoAccount(Databases databases) {
        TestSchema schema = migrated(databases);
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

        assertThat(access("ledger_app", refusing, schema).canUseSchema()).isFalse();
        ApplicationAccountAccess unconfigured = ApplicationAccountAccess.notConfigured();
        assertThat(unconfigured.canUseSchema()).isFalse();
        assertThat(unconfigured.account()).isEqualTo("(not configured)");
        assertThat(access(" ", applicationConnections(schema), schema).canUseSchema()).isFalse();
    }
}
