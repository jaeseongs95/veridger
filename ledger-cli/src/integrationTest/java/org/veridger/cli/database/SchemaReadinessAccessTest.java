// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.database;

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
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.veridger.cli.CliException;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.FailureException;
import org.veridger.cli.OperatorStepException;
import org.veridger.cli.support.TestLedgerDatabase;
import org.veridger.database.schema.GrantApplier;
import org.veridger.database.schema.SchemaProperties;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.testing.database.TestSchemaServices;

/**
 * The readiness check of the owner commands on a ledger schema that the application account, which those commands connect
 * as, may not use: the operator's step, named with the account and the schema, instead of a raw failure of the database.
 */
class SchemaReadinessAccessTest {

    private static final Pattern DBMS = Pattern.compile("(?i)postgres|mysql|mariadb|oracle|sql server|h2|sqlite|db2");
    private static final Pattern SCHEMA_USAGE_SQL = Pattern.compile("(?i)GRANT\\s+USAGE|USAGE\\s+ON\\s+SCHEMA");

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

    @Test
    @DisplayName("FUP-34: an owner command on a migrated and granted schema that the application account may not use stops with the operator step SCHEMA_NOT_USABLE (exit code 3) naming the account and the schema, whose guidance in both languages names neither migrate nor a DBMS; once the account may use the schema the check passes")
    void anUnusableSchemaIsTheOperatorsStep() throws IOException {
        try (TestLedgerDatabase database = TestLedgerDatabase.migrated()) {
            String account = database.appAccount();
            new GrantApplier(database.dataSource()).apply(account);
            DataSource app = database.applicationDataSource(false);

            Throwable refused = catchThrowable(readiness(app, database.schemaName())::require);

            assertThat(refused).isInstanceOf(OperatorStepException.class);
            CliException step = (CliException) refused;
            assertThat(step.code()).isEqualTo(ErrorCode.SCHEMA_NOT_USABLE);
            assertThat(step.arguments()).containsExactly(account, database.schemaName());
            for (String name : List.of("messages.properties", "messages_ko.properties")) {
                String text = bundle(name).getProperty(ErrorCode.SCHEMA_NOT_USABLE.messageKey());
                String shown = new MessageFormat(text).format(step.arguments().toArray());
                assertThat(shown).as(name).contains(account, database.schemaName(), "setup").doesNotContain("migrate");
                assertThat(DBMS.matcher(text).find()).as(name).isFalse();
                assertThat(SCHEMA_USAGE_SQL.matcher(text).find()).as(name).isFalse();
            }

            readiness(database.applicationDataSource(true), database.schemaName()).require();
        }
    }

    @Test
    @DisplayName("FUP-34: any other failure of the schema check stays SCHEMA_NOT_READY with the failure as its cause")
    void anyOtherFailureIsNotReady() {
        InfrastructureException pending = new InfrastructureException(InfrastructureCode.SCHEMA_PENDING,
                List.of("38", "V38__verification.sql"));

        CliException refused = SchemaReadiness.refusal(pending);

        assertThat(refused).isInstanceOf(FailureException.class);
        assertThat(refused.code()).isEqualTo(ErrorCode.SCHEMA_NOT_READY);
        assertThat(refused.getCause()).isSameAs(pending);
    }
}
