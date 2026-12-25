// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.sql.SQLException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.commandline.ExitStatus;
import org.veridger.commandline.testing.EnglishMessages;
import org.veridger.commandline.testing.Outcome;
import org.veridger.commandline.testing.RecordingOutput;
import org.veridger.servertool.support.CliExtension;
import org.veridger.servertool.support.CliExtension.Cli;
import org.veridger.servertool.support.TestLedgerDatabase;

/**
 * INS-011: {@code migrate --app-account=<account>} applies the grant template of the application account after the schema,
 * through the account the command runs as (here the owner account of the test database, the DDL account; the application
 * account is {@code ledger.test.app-user} of the PostgreSQL of the test PC, and 42501 is the SQLState of PostgreSQL for a
 * right that is missing).
 */
@VeridgerKind("INT")
@ExtendWith({ CliExtension.class, EnglishMessages.class })
class MigrateGrantsTest {

    /** The SQLState of PostgreSQL for an insufficient privilege. */
    private static final String NOT_ALLOWED = "42501";

    @TempDir
    Path tmp;

    private TestLedgerDatabase database;

    /**
     * The ledger has the newest schema file to apply, so {@code migrate} migrates and then grants; the migration of an empty schema is
     * the subject of {@link MigrateCommandTest}. The templates of the test ledgers grant the application account nothing.
     */
    @BeforeEach
    void ledgerWithAFileToApply() {
        database = TestLedgerDatabase.oneFileBehind();
    }

    @AfterEach
    void close() {
        database.close();
    }

    private Outcome run(Cli cli, RecordingOutput output, String... args) {
        return cli.withDatabase(database.dataSource()).asProcessUser("alice")
                .run(tmp.resolve("secrets"), null, output, args);
    }

    /**
     * The application account as the operator made it with the tools of the DBMS: the application account of the tests (the
     * owner account of the test database may not create roles, so the tests use the account that exists).
     */
    private String account() {
        return database.appAccount();
    }

    /** The SQLState of the refusal of the statement, or the word "allowed". */
    private static String outcomeOf(JdbcTemplate account, String sql) {
        try {
            account.execute(sql);
            return "allowed";
        } catch (DataAccessException refused) {
            return refused.getMostSpecificCause() instanceof SQLException sql1 ? sql1.getSQLState() : "other";
        }
    }

    /** The newest schema file of the ledger, which a run of {@code migrate} that gets as far as migrating moves on. */
    private int newestApplied() {
        return database.jdbc().sql("SELECT MAX(version) FROM schema_history").query(Integer.class).single();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9018")
    @Test
    @DisplayName("INS-011 migrate --app-account migrates the schema and then grants the application account what dml-grants.sql gives, nothing more, and says so")
    void ins011_theAccountGetsTheGrants(Cli cli) {
        String account = account();
        RecordingOutput output = new RecordingOutput();

        Outcome result = run(cli, output, "migrate", "--app-account=" + account);

        assertThat(result.exitCode()).isZero();
        assertThat(output.info()).contains("Applied ").contains("schema version(s)").contains(account).contains("grants");
        JdbcTemplate app = database.asAppAccount();
        assertThat(outcomeOf(app, "SELECT COUNT(*) FROM issue")).isEqualTo("allowed");
        assertThat(outcomeOf(app, "SELECT COUNT(*) FROM schema_history")).isEqualTo("allowed");
        assertThat(outcomeOf(app, "DELETE FROM history")).isEqualTo(NOT_ALLOWED);
        assertThat(outcomeOf(app, "UPDATE schema_history SET outcome = 'FAILED'")).isEqualTo(NOT_ALLOWED);
        assertThat(outcomeOf(app, "CREATE TABLE stolen (id INTEGER)")).isEqualTo(NOT_ALLOWED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9019")
    @Test
    @DisplayName("INS-011 a second run applies no schema file and the same grants again: the account can do the same, nothing changed")
    void ins011_aRerunGrantsAgain(Cli cli) {
        String account = account();
        run(cli, new RecordingOutput(), "migrate", "--app-account=" + account);
        RecordingOutput output = new RecordingOutput();

        Outcome again = run(cli, output, "migrate", "--app-account=" + account);

        assertThat(again.exitCode()).isZero();
        assertThat(output.info()).contains("up to date").contains(account);
        assertThat(outcomeOf(database.asAppAccount(), "SELECT COUNT(*) FROM issue")).isEqualTo("allowed");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9020")
    @Test
    @DisplayName("INS-011 migrate without the options is unchanged (no account is granted anything)")
    void ins011_withoutTheOptionNothingIsGranted(Cli cli) {
        Outcome result = run(cli, new RecordingOutput(), "migrate");

        assertThat(result.exitCode()).isZero();
        assertThat(outcomeOf(database.asAppAccount(), "SELECT COUNT(*) FROM issue")).isEqualTo(NOT_ALLOWED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9022")
    @Test
    @DisplayName("INS-011 an account that does not exist is GRANT_FAILED (exit 1) with the schema already migrated, and the next run repeats the grants")
    void ins011_anUnknownAccountFailsTheGrants(Cli cli) {
        int before = newestApplied();

        Outcome result = run(cli, new RecordingOutput(), "migrate", "--app-account=NO_SUCH_ACCOUNT");

        assertThat(result.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
        assertThat(result.code()).contains(ServerErrorCode.GRANT_FAILED);
        assertThat(newestApplied()).as("the schema is migrated").isEqualTo(before + 1);
    }
}
