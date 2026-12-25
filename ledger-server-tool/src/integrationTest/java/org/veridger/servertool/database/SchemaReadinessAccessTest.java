// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.text.MessageFormat;
import java.time.Clock;
import java.util.List;
import java.util.Properties;
import javax.sql.DataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.commandline.CliException;
import org.veridger.commandline.FailureException;
import org.veridger.commandline.OperatorStepException;
import org.veridger.database.schema.SchemaProperties;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.servertool.ServerErrorCode;
import org.veridger.servertool.support.TestLedgerDatabase;
import org.veridger.testing.database.TestSchemaServices;

/**
 * The readiness check of the owner commands on a ledger schema that the application account, which those commands connect
 * as, may not use: the operator's step, named with the account and the schema, instead of a raw failure of the database.
 */
@VeridgerKind("INT")
class SchemaReadinessAccessTest {

    private static SchemaReadiness readiness(DataSource app, String schema) {
        SchemaProperties properties = new SchemaProperties(SchemaProperties.DEFAULT_LOCATION, true, schema);
        return new SchemaReadiness(TestSchemaServices.verifier(app, properties),
                TestSchemaServices.utcCheck(app, Clock.systemUTC()), properties);
    }

    private static Properties bundle(String name) throws IOException {
        Properties texts = new Properties();
        try (InputStream in = new ClassPathResource(name).getInputStream()) {
            texts.load(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
        return texts;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9128")
    @Test
    @DisplayName("FUP-34: an owner command on a migrated and granted schema that the application account may not use stops with the operator step SCHEMA_NOT_USABLE (exit code 3) naming the account and the schema, whose guidance in both languages names migrate --app-account; once the account may use the schema the check passes")
    void anUnusableSchemaIsTheOperatorsStep() throws IOException {
        try (TestLedgerDatabase database = TestLedgerDatabase.migrated()) {
            String account = database.appAccount();
            TestSchemaServices.grants(database.dataSource()).apply(account);
            // GrantApplier grants schema usage too; revoke it to test the operator-step refusal path.
            database.revokeUsage(account);
            DataSource app = database.applicationDataSource(false);

            Throwable refused = catchThrowable(readiness(app, database.schemaName())::require);

            assertThat(refused).isInstanceOf(OperatorStepException.class);
            CliException step = (CliException) refused;
            assertThat(step.code()).isEqualTo(ServerErrorCode.SCHEMA_NOT_USABLE);
            assertThat(step.arguments()).containsExactly(account, database.schemaName());
            for (String name : List.of("server-messages.properties", "server-messages_ko.properties")) {
                String text = bundle(name).getProperty(ServerErrorCode.SCHEMA_NOT_USABLE.messageKey());
                String shown = new MessageFormat(text).format(step.arguments().toArray());
                assertThat(shown).as(name).contains(account, database.schemaName(), "migrate --app-account=", "setup");
            }

            readiness(database.applicationDataSource(true), database.schemaName()).require();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9129")
    @Test
    @DisplayName("FUP-34: any other failure of the schema check stays SCHEMA_NOT_READY with the failure as its cause")
    void anyOtherFailureIsNotReady() {
        InfrastructureException pending = new InfrastructureException(InfrastructureCode.SCHEMA_PENDING,
                List.of("38", "V38__verification.sql"));

        CliException refused = SchemaReadiness.refusal(pending);

        assertThat(refused).isInstanceOf(FailureException.class);
        assertThat(refused.code()).isEqualTo(ServerErrorCode.SCHEMA_NOT_READY);
        assertThat(refused.getCause()).isSameAs(pending);
    }
}
