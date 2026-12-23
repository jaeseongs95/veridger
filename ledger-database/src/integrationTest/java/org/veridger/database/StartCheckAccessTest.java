// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.schema.GrantTemplate;
import org.veridger.database.schema.SchemaGuard;
import org.veridger.database.schema.SchemaProperties;
import org.veridger.database.support.LedgerDatabaseExtension;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.testing.database.TestDatabase;
import org.veridger.testing.database.TestSchema;
import org.veridger.testing.database.TestSchemaServices;

/**
 * The start check of the application account on a schema of all the files of this build (the check the MCP server and the admin
 * web run through {@link SchemaGuard}, and that the command line tool runs on demand): every table of the grant template must be
 * readable, and a configured schema that the account may not use is named as such instead of a missing table.
 */
@VeridgerKind("INT")
@ExtendWith(LedgerDatabaseExtension.class)
class StartCheckAccessTest {

    private static final Instant T0 = Instant.parse("2026-12-07T09:00:00Z");

    private static SchemaProperties properties(String schema) {
        return new SchemaProperties(SchemaProperties.DEFAULT_LOCATION, true, schema);
    }

    /** A schema of every file of this build, with the grants of the template given to the application account. */
    private static TestSchema migratedAndGranted(TestDatabase database) {
        TestSchema schema = database.newSchema();
        TestSchemaServices.migrator(schema.dataSource(), properties(schema.name()), Clock.fixed(T0, ZoneOffset.UTC))
                .migrate();
        TestSchemaServices.grants(schema.dataSource()).apply(database.settings().appUser());
        return schema;
    }

    private static InfrastructureException refusal(Runnable check) {
        Throwable thrown = catchThrowable(check::run);
        assertThat(thrown).isInstanceOf(InfrastructureException.class);
        return (InfrastructureException) thrown;
    }

    private static SchemaGuard guard(DataSource app, String schema) {
        return new SchemaGuard(TestSchemaServices.verifier(app, properties(schema)),
                TestSchemaServices.utcCheck(app, Clock.systemUTC()), properties(schema));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0314")
    @Test
    @DisplayName("FUP-30: on a schema of every file, the start check of the application account stops with SCHEMA_TABLE_NOT_GRANTED naming each table of the grant template whose read is refused to it, one table at a time, the tables 15.0.0 added included; with every grant it passes")
    void everyTableOfTheTemplateIsChecked() {
        TestDatabase database = TestDatabase.shared();
        String account = database.settings().appUser();
        try (TestSchema schema = migratedAndGranted(database)) {
            schema.allowUsage(account);
            DataSource app = TestDatabase.scoped(database.appPool(), schema.name());
            guard(app, schema.name()).afterPropertiesSet();

            List<String> tables = GrantTemplate.packaged().tables();
            assertThat(tables).contains("adr", "adr_link", "verification", "verification_waiver");
            for (String table : tables) {
                database.revokeTableSelect(schema.name(), table, account);
                try {
                    InfrastructureException refused = refusal(guard(app, schema.name())::afterPropertiesSet);
                    assertThat(refused.code()).as(table).isEqualTo(InfrastructureCode.SCHEMA_TABLE_NOT_GRANTED);
                    assertThat(refused.args()).as(table).containsExactly(table);
                } finally {
                    schema.grantSelect(account, table);
                }
            }
            guard(app, schema.name()).afterPropertiesSet();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0315")
    @Test
    @DisplayName("FUP-31: a schema with its history and every table grant but without the right of the application account to use the schema stops the start check of that account (the guard of the servers and the verifier of the command line tool) with SCHEMA_NOT_USABLE naming the account and the schema, not a missing relation; once the account may use the schema it passes")
    void aSchemaTheAccountMayNotUseIsNamed() {
        TestDatabase database = TestDatabase.shared();
        String account = database.settings().appUser();
        try (TestSchema schema = migratedAndGranted(database)) {
            database.revokeSchemaUsage(schema.name(), account);
            DataSource app = TestDatabase.scoped(database.appPool(), schema.name());

            InfrastructureException guarded = refusal(guard(app, schema.name())::afterPropertiesSet);
            assertThat(guarded.code()).isEqualTo(InfrastructureCode.SCHEMA_NOT_USABLE);
            assertThat(guarded.args()).containsExactly(account, schema.name());
            InfrastructureException verified = refusal(
                    TestSchemaServices.verifier(app, properties(schema.name()))::verify);
            assertThat(verified.code()).isEqualTo(InfrastructureCode.SCHEMA_NOT_USABLE);
            assertThat(verified.args()).containsExactly(account, schema.name());

            schema.allowUsage(account);
            guard(app, schema.name()).afterPropertiesSet();
            TestSchemaServices.verifier(app, properties(schema.name())).verify();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0316")
    @Test
    @DisplayName("FUP-32: the history is looked for in the configured schema only: a configured schema that does not exist is SCHEMA_HISTORY_MISSING although another schema of the database, which the account may use, has a history table of the same name")
    void aHistoryOfAnotherSchemaIsNotCounted() {
        TestDatabase database = TestDatabase.shared();
        String account = database.settings().appUser();
        try (TestSchema schema = migratedAndGranted(database)) {
            schema.allowUsage(account);
            String missing = database.reserveSchemaName();
            DataSource app = TestDatabase.scoped(database.appPool(), missing);

            InfrastructureException refused = refusal(TestSchemaServices.verifier(app, properties(missing))::verify);
            assertThat(refused.code()).isEqualTo(InfrastructureCode.SCHEMA_HISTORY_MISSING);
            assertThat(refused.args()).isEmpty();
        }
    }
}
