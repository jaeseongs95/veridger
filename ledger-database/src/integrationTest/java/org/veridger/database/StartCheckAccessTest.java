// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.time.Clock;
import java.util.List;
import java.util.Objects;
import javax.sql.DataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.BeanCreationException;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.schema.GrantTemplate;
import org.veridger.database.schema.SchemaGuard;
import org.veridger.database.schema.SchemaProperties;
import org.veridger.database.support.RecordingDataSource;
import org.veridger.database.support.SchemaCopy;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.testing.database.TestSchemaServices;
import org.veridger.testplatform.database.SchemaDataSource;
import org.veridger.testplatform.database.TestDatabases;

/**
 * The start check of the application account on a schema of all the files of this build (the check the MCP server and the admin
 * web run through {@link SchemaGuard}, and that the command line tool runs on demand): every table of the grant template must be
 * readable, and a configured schema that the account may not use is named as such instead of a missing table.
 */
@VeridgerKind("INT")
class StartCheckAccessTest {

    /** The application account of the tests. */
    private static final String ACCOUNT = TestDatabases.shared().settings().appUser();

    private static SchemaProperties properties(String schema) {
        return new SchemaProperties(SchemaProperties.DEFAULT_LOCATION, true, schema);
    }

    /** A schema of every file of this build, with the grants of the template given to the application account. */
    private static SchemaCopy migratedAndGranted() {
        SchemaCopy schema = SchemaCopy.latest();
        TestSchemaServices.grants(schema.dataSource()).apply(ACCOUNT);
        return schema;
    }

    private static InfrastructureException refusal(Runnable check) {
        Throwable thrown = catchThrowable(check::run);
        assertThat(thrown).isInstanceOf(InfrastructureException.class);
        return (InfrastructureException) thrown;
    }

    /** The start check over the connections of the application account, which runs when the container makes the guard. */
    private static void startCheck(DataSource app, String schema) {
        TestSchemaServices.startCheck(app, properties(schema), Clock.systemUTC());
    }

    /** What stops the start of the container that makes the guard. */
    private static InfrastructureException refusedStart(DataSource app, String schema) {
        Throwable stopped = catchThrowable(() -> startCheck(app, schema));
        assertThat(stopped).isInstanceOf(BeanCreationException.class).cause().isInstanceOf(InfrastructureException.class);
        return (InfrastructureException) Objects.requireNonNull(Objects.requireNonNull(stopped).getCause());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0314")
    @Test
    @DisplayName("FUP-30: on a schema of every file, the start check of the application account stops with SCHEMA_TABLE_NOT_GRANTED naming the table whose read is refused to it; the check reads every table of the grant template, and with every grant it passes")
    void everyTableOfTheTemplateIsChecked() {
        try (SchemaCopy schema = migratedAndGranted()) {
            schema.allowUsage(ACCOUNT);
            RecordingDataSource app = new RecordingDataSource(schema.app());
            startCheck(app, schema.name());

            List<String> tables = GrantTemplate.packaged().tables();
            assertThat(tables).allSatisfy(table -> assertThat(app.statements())
                    .anyMatch(sql -> sql.contains("FROM " + table + " WHERE 1 = 0")));
            // the history is read alone, every other table together with the rest
            for (String table : List.of("schema_history", "project")) {
                schema.revokeSelect(ACCOUNT, table);
                try {
                    InfrastructureException refused = refusedStart(app, schema.name());
                    assertThat(refused.code()).as(table).isEqualTo(InfrastructureCode.SCHEMA_TABLE_NOT_GRANTED);
                    assertThat(refused.args()).as(table).containsExactly(table);
                } finally {
                    schema.grantSelect(ACCOUNT, table);
                }
            }
            startCheck(app, schema.name());
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0315")
    @Test
    @DisplayName("FUP-31: a schema with its history and every table grant but without the right of the application account to use the schema stops the start check of that account (the guard of the servers and the verifier of the command line tool) with SCHEMA_NOT_USABLE naming the account and the schema, not a missing relation; once the account may use the schema it passes")
    void aSchemaTheAccountMayNotUseIsNamed() {
        try (SchemaCopy schema = migratedAndGranted()) {
            schema.revokeUsage(ACCOUNT);
            DataSource app = schema.app();

            InfrastructureException guarded = refusedStart(app, schema.name());
            assertThat(guarded.code()).isEqualTo(InfrastructureCode.SCHEMA_NOT_USABLE);
            assertThat(guarded.args()).containsExactly(ACCOUNT, schema.name());
            InfrastructureException verified = refusal(
                    TestSchemaServices.verifier(app, properties(schema.name()))::verify);
            assertThat(verified.code()).isEqualTo(InfrastructureCode.SCHEMA_NOT_USABLE);
            assertThat(verified.args()).containsExactly(ACCOUNT, schema.name());

            schema.allowUsage(ACCOUNT);
            startCheck(app, schema.name());
            TestSchemaServices.verifier(app, properties(schema.name())).verify();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0316")
    @Test
    @DisplayName("FUP-32: the history is looked for in the configured schema only: a configured schema that does not exist is SCHEMA_HISTORY_MISSING although another schema of the database, which the account may use, has a history table of the same name")
    void aHistoryOfAnotherSchemaIsNotCounted() {
        try (SchemaCopy schema = migratedAndGranted()) {
            schema.allowUsage(ACCOUNT);
            String missing = "ledger_absent";
            DataSource app = SchemaDataSource.of(schema.app(), missing);

            InfrastructureException refused = refusal(TestSchemaServices.verifier(app, properties(missing))::verify);
            assertThat(refused.code()).isEqualTo(InfrastructureCode.SCHEMA_HISTORY_MISSING);
            assertThat(refused.args()).isEmpty();
        }
    }
}
