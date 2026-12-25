// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ClassPathResource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.commandline.ExitStatus;
import org.veridger.commandline.testing.EnglishMessages;
import org.veridger.commandline.testing.OpenCli;
import org.veridger.commandline.testing.Outcome;
import org.veridger.commandline.testing.RecordingOutput;
import org.veridger.seed.SeedBundle;
import org.veridger.seed.SeedCode;
import org.veridger.servertool.support.CliExtension;
import org.veridger.servertool.support.CliExtension.Cli;
import org.veridger.servertool.support.TestLedgerDatabase;

/**
 * SET-010 to SET-014, SET-019, SET-020: {@code setup}, the first setup of the ledger database, over the test PostgreSQL. The tests
 * of the first migration start from an empty schema; the others copy a migrated one, or one that lacks the newest file. The
 * refused command lines are in {@link MigrateAndSetupUsageTest}. The connection of the run is the owner account of the test
 * database (the DDL account); the application account of the tests ({@code ledger.test.app-user}) is the account whose right to
 * use the schema the command checks over a connection of its own. The seed is the bundle that the build made.
 */
@VeridgerKind("INT")
@ExtendWith({ CliExtension.class, EnglishMessages.class })
class SetupCommandTest {

    private static final Pattern DIGESTS = Pattern
            .compile("digest of the seed ([0-9a-f]{64}), digest of the same codes in the database ([0-9a-f]{64})\\.");
    /** what the report says about a code that differs from the seed (the operator changed it, or it was imported). */
    private static final String KEPT_REASON = "changed by the operator or imported";
    private static final String CODES = "SELECT code_group, code, name_ko, name_en, description_ko, description_en, sort_order, state "
            + "FROM common_code WHERE code_group = 'ISSUE_CATEGORY' ORDER BY sort_order, code";

    @TempDir
    Path tmp;

    /** @param accountMayUseTheSchema whether the operator has done the step that lets the application account into the schema */
    private static Cli configured(Cli cli, TestLedgerDatabase database, boolean accountMayUseTheSchema) {
        return cli.withDatabase(database.dataSource()).withApplicationAccount(database.applicationDataSource(accountMayUseTheSchema))
                .withArguments("--ledger.schema.name=" + database.schemaName())
                .asProcessUser("alice");
    }

    private Outcome run(Cli cli, TestLedgerDatabase database, RecordingOutput output, boolean accountMayUseTheSchema, String... args) {
        return configured(cli, database, accountMayUseTheSchema).run(tmp.resolve("secrets"), null, output, args);
    }

    /** The first setup of the ledger, in a program that stays open for the lines that come after it. */
    private OpenCli firstSetup(Cli cli, TestLedgerDatabase database, RecordingOutput output) {
        return configured(cli, database, true).open(tmp.resolve("secrets"), null, output, "setup", "--app-account=" + database.appAccount());
    }

    private static List<SeedCode> codesOfTheDatabase(TestLedgerDatabase database) {
        return database.jdbc().sql(CODES).query().listOfRows().stream()
                .map(row -> new SeedCode(
                        Objects.requireNonNull((String) row.get("code_group")),
                        Objects.requireNonNull((String) row.get("code")),
                        Objects.requireNonNull((String) row.get("name_ko")),
                        Objects.requireNonNull((String) row.get("name_en")),
                        Objects.requireNonNull((String) row.get("description_ko")),
                        Objects.requireNonNull((String) row.get("description_en")),
                        ((Number) Objects.requireNonNull(row.get("sort_order"))).intValue(),
                        Objects.requireNonNull((String) row.get("state"))))
                .toList();
    }

    /** Everything a run of setup could change: the codes, their revision, the audit trail and the history. */
    private static List<Object> state(TestLedgerDatabase database) {
        return List.of(database.jdbc().sql("SELECT * FROM common_code ORDER BY code_group, code").query().listOfRows(),
                database.jdbc().sql("SELECT revision FROM code_revision WHERE id = 1").query(Long.class).single(),
                database.jdbc().sql("SELECT COUNT(*) FROM owner_audit").query(Long.class).single(),
                database.jdbc().sql("SELECT COUNT(*) FROM history").query(Long.class).single());
    }

    private static String report(RecordingOutput output) {
        return output.info().lines().filter(line -> line.startsWith("Seed check:")).findFirst().orElseThrow();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9082")
    @Test
    @DisplayName("SET-010 setup on a migrated-by-itself schema: schema, grants, the 14 codes of the seed through the code service (revision and audit trail kept), and a report with equal counts and digests")
    void set010_theFirstSetup(Cli cli) {
        try (TestLedgerDatabase database = TestLedgerDatabase.empty()) {
            RecordingOutput output = new RecordingOutput();
            List<SeedCode> seed = SeedBundle.packaged().codes();

            Outcome result = run(cli, database, output, true, "setup", "--app-account=" + database.appAccount());

            assertThat(result.exitCode()).isZero();
            assertThat(result.failure()).isNull();
            assertThat(seed).hasSize(14);
            assertThat(codesOfTheDatabase(database)).isEqualTo(seed);
            assertThat(database.jdbc().sql("SELECT revision FROM code_revision WHERE id = 1").query(Long.class).single())
                    .isEqualTo(14);
            List<Map<String, @Nullable Object>> audit = database.jdbc()
                    .sql("SELECT actor, subject FROM owner_audit WHERE operation = 'CODE_SET' ORDER BY id")
                    .query().listOfRows();
            assertThat(audit).hasSize(14).allSatisfy(row -> assertThat(row.get("actor")).isEqualTo("cli:alice"));
            assertThat(audit.stream().map(row -> (String) row.get("subject"))).containsExactlyInAnyOrderElementsOf(
                    seed.stream().map(code -> "ISSUE_CATEGORY/" + code.code()).toList());
            assertThat(output.info()).contains("Applied ").contains("grants").contains("Added 14 seed code(s)");
            String report = report(output);
            assertThat(report).startsWith("Seed check: 14 codes in the seed, 14 present in the database, 14 equal to the seed, 0 differ from the seed and were kept (" + KEPT_REASON + ")");
            Matcher digests = DIGESTS.matcher(report);
            assertThat(digests.find()).isTrue();
            assertThat(digests.group(1)).isEqualTo(digests.group(2)).isEqualTo(SeedBundle.packaged().digest());
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9083")
    @Test
    @DisplayName("SET-011 a second setup changes nothing (codes, revision, audit trail, history) and prints the same report")
    void set011_aSecondRunChangesNothing(Cli cli) {
        try (TestLedgerDatabase database = TestLedgerDatabase.migrated()) {
            RecordingOutput first = new RecordingOutput();
            try (OpenCli program = firstSetup(cli, database, first)) {
                List<Object> before = state(database);
                RecordingOutput second = new RecordingOutput();

                Outcome again = program.run(second, "setup", "--app-account=" + database.appAccount());

                assertThat(again.exitCode()).isZero();
                assertThat(state(database)).isEqualTo(before);
                assertThat(report(second)).isEqualTo(report(first));
                assertThat(second.info()).contains("Added 0 seed code(s)").contains("up to date");
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9084")
    @Test
    @DisplayName("SET-012 a code the owner changed or retired is kept as he left it, his own code is untouched, nothing is audited, and the report says 12 equal and 2 changed")
    void set012_aChangedCodeIsKept(Cli cli) {
        try (TestLedgerDatabase database = TestLedgerDatabase.migrated()) {
            try (OpenCli program = firstSetup(cli, database, new RecordingOutput())) {
                for (Outcome changed : List.of(program.run(new RecordingOutput(), "code-set", "ISSUE_CATEGORY", "ARC", "내 이름"),
                        program.run(new RecordingOutput(), "code-set", "ISSUE_CATEGORY", "CON", "동시성·원자성", "--inactive"),
                        program.run(new RecordingOutput(), "code-set", "ISSUE_CATEGORY", "MINE", "내 분류"))) {
                    assertThat(changed.exitCode()).isZero();
                }
            }
            List<Object> before = state(database);
            RecordingOutput output = new RecordingOutput();

            Outcome result = run(cli, database, output, true, "setup", "--app-account=" + database.appAccount());

            assertThat(result.exitCode()).isZero();
            assertThat(state(database)).as("not a row, the revision or the audit trail changed").isEqualTo(before);
            assertThat(database.jdbc().sql("SELECT name_ko, state FROM common_code WHERE code = 'ARC'").query().singleRow())
                    .containsEntry("name_ko", "내 이름").containsEntry("state", "ACTIVE");
            assertThat(database.jdbc().sql("SELECT state FROM common_code WHERE code = 'CON'").query().singleRow())
                    .containsEntry("state", "INACTIVE");
            assertThat(report(output)).startsWith("Seed check: 14 codes in the seed, 14 present in the database, 12 equal to the seed, 2 differ from the seed and were kept (" + KEPT_REASON + ")");
            Matcher digests = DIGESTS.matcher(report(output));
            assertThat(digests.find()).isTrue();
            assertThat(digests.group(2)).isNotEqualTo(digests.group(1));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9085")
    @Test
    @DisplayName("after the categories were replaced as an import of a ledger with other categories leaves them (two codes with the names and the order of the old ledger, written without the code service), setup keeps them and says 12 equal and 2 differ; the exit code is 0 and nothing changes")
    void reh4Seed01_categoriesThatAnImportReplaced(Cli cli) {
        try (TestLedgerDatabase database = TestLedgerDatabase.migrated()) {
            run(cli, database, new RecordingOutput(), true, "setup", "--app-account=" + database.appAccount());
            // what an import writes over the seed: the names, the descriptions and the order of two categories
            database.jdbc().sql("UPDATE common_code SET name_ko = ?, name_en = ?, sort_order = ? WHERE code_group = 'ISSUE_CATEGORY' AND code = ?")
                    .params("옛 구조", "Old structure", 91, "ARC").update();
            database.jdbc().sql("UPDATE common_code SET name_ko = ?, name_en = ?, sort_order = ? WHERE code_group = 'ISSUE_CATEGORY' AND code = ?")
                    .params("옛 동시성", "Old concurrency", 92, "CON").update();
            List<Object> before = state(database);
            RecordingOutput output = new RecordingOutput();

            Outcome result = run(cli, database, output, true, "setup", "--app-account=" + database.appAccount());

            assertThat(result.exitCode()).isZero();
            assertThat(state(database)).as("the second setup changes no row, revision or audit row").isEqualTo(before);
            assertThat(database.jdbc().sql("SELECT sort_order FROM common_code WHERE code = 'ARC'").query(Long.class).single())
                    .isEqualTo(91);
            assertThat(database.jdbc().sql("SELECT name_ko FROM common_code WHERE code = 'ARC'").query().singleRow())
                    .containsEntry("name_ko", "옛 구조");
            assertThat(report(output)).startsWith("Seed check: 14 codes in the seed, 14 present in the database, 12 equal to the seed, 2 differ from the seed and were kept (" + KEPT_REASON + ")");
            Matcher digests = DIGESTS.matcher(report(output));
            assertThat(digests.find()).isTrue();
            assertThat(digests.group(2)).isNotEqualTo(digests.group(1));
        }
    }

    private static Properties bundle() throws IOException {
        Properties properties = new Properties();
        try (InputStream stream = new ClassPathResource("server-messages.properties").getInputStream()) {
            properties.load(new InputStreamReader(stream, StandardCharsets.UTF_8));
        }
        return properties;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9086")
    @Test
    @DisplayName("SET-013 the application account may not use the schema yet (setup run without --app-account): exit 3, the account is named, the guidance points to --app-account, the schema is migrated and no code is added")
    void set013_theOperatorStepIsMissing(Cli cli) throws IOException {
        try (TestLedgerDatabase database = TestLedgerDatabase.empty()) {
            Outcome result = run(cli, database, new RecordingOutput(), false, "setup");

            assertThat(result.exitCode()).isEqualTo(ExitStatus.OPERATOR_STEP.code());
            assertThat(result.code()).contains(ServerErrorCode.APP_ACCOUNT_NO_ACCESS);
            assertThat(result.refusal().orElseThrow().arguments()).containsExactly(CliExtension.APPLICATION_ACCOUNT_NAME);
            assertThat(database.jdbc().sql("SELECT COUNT(*) FROM schema_history").query(Long.class).single()).isPositive();
            assertThat(database.jdbc().sql("SELECT COUNT(*) FROM common_code WHERE code_group = 'ISSUE_CATEGORY'")
                    .query(Long.class).single()).isZero();
            assertThat(database.jdbc().sql("SELECT revision FROM code_revision WHERE id = 1").query(Long.class).single())
                    .isZero();
            assertThat(database.jdbc().sql("SELECT COUNT(*) FROM owner_audit").query(Long.class).single()).isZero();
            String guidance = bundle().getProperty(ServerErrorCode.APP_ACCOUNT_NO_ACCESS.messageKey());
            assertThat(guidance).contains("setup --app-account=").contains("migrate --app-account=")
                    .contains("let this account use the schema");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9087")
    @Test
    @DisplayName("SET-014 after setup stopped without --app-account, running setup --app-account grants schema usage and finishes what the one before stopped: the result of SET-010")
    void set014_aRerunFinishesTheStoppedRun(Cli cli) {
        try (TestLedgerDatabase database = TestLedgerDatabase.empty()) {
            run(cli, database, new RecordingOutput(), false, "setup");
            RecordingOutput output = new RecordingOutput();

            Outcome result = run(cli, database, output, false, "setup", "--app-account=" + database.appAccount());

            assertThat(result.exitCode()).isZero();
            assertThat(codesOfTheDatabase(database)).isEqualTo(SeedBundle.packaged().codes());
            assertThat(report(output)).startsWith("Seed check: 14 codes in the seed, 14 present in the database, 14 equal to the seed, 0 differ from the seed and were kept (" + KEPT_REASON + ")");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9088")
    @Test
    @DisplayName("the Korean report says that a code that differs from the seed was kept whether the operator changed it or it was imported, with the same six values")
    void reh4Seed02_theKoreanReport() throws IOException {
        Properties korean = new Properties();
        try (InputStream stream = new ClassPathResource("server-messages_ko.properties").getInputStream()) {
            korean.load(new InputStreamReader(stream, StandardCharsets.UTF_8));
        }
        String text = korean.getProperty("setup.report");

        assertThat(text).contains("가져온 것").contains("시드와 다르지만 그대로 둔")
                .contains("{0}").contains("{1}").contains("{2}").contains("{3}").contains("{4}").contains("{5}");
        assertThat(bundle().getProperty("setup.report")).contains(KEPT_REASON);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9090")
    @Test
    @DisplayName("SET-019 an application account the DBMS does not know is GRANT_FAILED (exit 1) after the schema was migrated, no code is added, and setup with the right account finishes")
    void set019_anUnknownAccount(Cli cli) {
        try (TestLedgerDatabase database = TestLedgerDatabase.oneFileBehind()) {

            Outcome refused = run(cli, database, new RecordingOutput(), true, "setup", "--app-account=NO_SUCH_ACCOUNT");

            assertThat(refused.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
            assertThat(refused.code()).contains(ServerErrorCode.GRANT_FAILED);
            assertThat(database.jdbc().sql("SELECT COUNT(*) FROM common_code WHERE code_group = 'ISSUE_CATEGORY'")
                    .query(Long.class).single()).isZero();

            Outcome finished = run(cli, database, new RecordingOutput(), true, "setup", "--app-account=" + database.appAccount());

            assertThat(finished.exitCode()).isZero();
            assertThat(codesOfTheDatabase(database)).isEqualTo(SeedBundle.packaged().codes());
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9091")
    @Test
    @DisplayName("SET-020 setup without options after a migrate --app-account: the same check and the same complete seed")
    void set020_withoutOptions(Cli cli) {
        try (TestLedgerDatabase database = TestLedgerDatabase.oneFileBehind()) {
            run(cli, database, new RecordingOutput(), true, "migrate", "--app-account=" + database.appAccount());
            RecordingOutput output = new RecordingOutput();

            Outcome result = run(cli, database, output, true, "setup");

            assertThat(result.exitCode()).isZero();
            assertThat(codesOfTheDatabase(database)).isEqualTo(SeedBundle.packaged().codes());
            assertThat(report(output)).contains("14 equal to the seed");
        }
    }
}
