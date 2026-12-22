// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.veridger.database.schema.MigrationFile;
import org.veridger.database.schema.SchemaMigrator;
import org.veridger.database.schema.SchemaProperties;
import org.veridger.database.support.Databases;
import org.veridger.database.support.LedgerDatabaseExtension;
import org.veridger.database.support.Parallel;
import org.veridger.database.support.SchemaFiles;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.value.VisibleText;
import org.veridger.testing.database.LockWaits;
import org.veridger.testplatform.database.ClonedDatabase;

/**
 * The upgrade over V59 on a database that holds test cases: its data checks refuse the rows that its keys and its constraint
 * would refuse and change nothing, a row written while the upgrade starts is among those they read, and after the upgrade the
 * database itself refuses such a row.
 */
@ExtendWith(LedgerDatabaseExtension.class)
class AliasProjectKeysMigrationTest {

    private static final int BEFORE = 58;
    private static final String FILE = "V59__test_case_alias_project_keys.sql";
    private static final Instant T0 = Instant.parse("2026-12-21T00:00:00Z");
    private static final String HANGUL_FILLER = Character.toString(0x3164);
    private static final String BRAILLE_BLANK = Character.toString(0x2800);

    private DataSource owner;
    private JdbcClient jdbc;
    private SchemaMigrator migrator;

    @BeforeEach
    void aLedgerOfTwoProjectsBeforeTheFile(Databases databases) {
        ClonedDatabase copy = databases.newDatabaseAt(BEFORE);
        owner = Databases.tablesOf(copy);
        jdbc = JdbcClient.create(owner);
        migrator = SchemaFiles.migrator(owner, jdbc.sql("SELECT current_schema()").query(String.class).single(),
                SchemaProperties.DEFAULT_LOCATION, T0);
        for (String project : List.of("a", "b")) {
            jdbc.sql("INSERT INTO project (id, code, title, version, created_by) VALUES (:id, :code, 'Project', 1, 'user:owner')")
                    .param("id", project).param("code", "P" + project.toUpperCase(Locale.ROOT)).update();
            testCase(project, 1, "UNIT", "a title", "a purpose");
            testCase(project, 2, "UNIT", "a title", "a purpose");
        }
    }

    /** Inserts the case {@code <project>-<number>}. */
    private void testCase(String project, int number, String kind, String title, String purpose) {
        jdbc.sql("INSERT INTO test_case (id, project_id, kind_code, kind_seq, case_no, title, purpose, test_ref_key, state, "
                + "version, created_by, created_at, updated_by, updated_at) VALUES (:id, :project, :kind, :no, :no, :title, "
                + ":purpose, :id, 'ACTIVE', 0, 'claude:a', :at, 'claude:a', :at)")
                .param("id", project + "-" + number).param("project", project).param("kind", kind).param("no", number)
                .param("title", title).param("purpose", purpose).param("at", UtcTime.toDb(T0)).update();
    }

    private void alias(String project, String oldCase, String newCase) {
        jdbc.sql("INSERT INTO test_case_alias (project_id, old_case_id, new_case_id, recorded_by, recorded_at) "
                + "VALUES (:project, :old, :new, 'claude:a', :at)").param("project", project).param("old", oldCase)
                .param("new", newCase).param("at", UtcTime.toDb(T0)).update();
    }

    /** The rows of the two tables, their constraints and the history: what a refused file must leave alone. */
    private List<List<String>> state() {
        return List.of(
                texts("SELECT id || '|' || kind_code || '|' || title || '|' || purpose FROM test_case ORDER BY id"),
                texts("SELECT project_id || '|' || old_case_id || '|' || new_case_id FROM test_case_alias ORDER BY 1"),
                texts("SELECT conname || '|' || pg_get_constraintdef(oid) FROM pg_constraint WHERE conrelid IN "
                        + "(CAST('test_case' AS regclass), CAST('test_case_alias' AS regclass)) ORDER BY conname"),
                texts("SELECT version || '|' || attempt || '|' || outcome FROM schema_history ORDER BY version, attempt"));
    }

    private List<String> texts(String sql) {
        return jdbc.sql(sql).query((rs, _) -> rs.getString(1)).list();
    }

    private void assertRefused(String checks, String rows) {
        List<List<String>> before = state();
        InfrastructureException refused = catchThrowableOfType(InfrastructureException.class, migrator::migrate);
        assertThat(refused.code()).isEqualTo(InfrastructureCode.SCHEMA_DATA_CONFLICT);
        assertThat(refused.args()).containsExactly("59", FILE, checks, rows);
        assertThat(state()).as("nothing is changed and no attempt is recorded").isEqualTo(before);
    }

    @Test
    @DisplayName("an alias whose old or new case is of another project stops the upgrade before the file, with the number of such aliases")
    void anAliasOfAnotherProjectStopsTheUpgrade() {
        alias("a", "a-1", "a-2");
        alias("a", "a-2", "b-1");
        alias("b", "a-1", "b-2");

        assertRefused("test_case_alias.case_other_project=2", "2");
    }

    @ParameterizedTest
    @ValueSource(ints = {0x20, 0x09, 0x1F, 0xA0, 0x034F, 0x115F, 0x1160, 0x2007, 0x2800, 0x3000, 0x3164, 0xFFA0})
    @DisplayName("a kind, title or purpose of nothing but characters that show nothing stops the upgrade before the file, with the number of such cases")
    void aBlankTextStopsTheUpgrade(int codePoint) {
        String blank = Character.toString(codePoint);
        testCase("a", 3, blank + " " + blank, "a title", "a purpose");
        testCase("a", 4, "UNIT", blank, "a purpose");
        testCase("b", 3, "UNIT", "a title", blank);
        testCase("b", 4, "UNIT", blank + "x" + blank, "a purpose");

        assertRefused("test_case.blank_text=3", "3");
    }

    @Test
    @DisplayName("both kinds of rows are named together, with the sum of the rows")
    void bothChecksAreNamed() {
        alias("a", "a-1", "b-1");
        testCase("b", 3, "UNIT", "\u00A0", HANGUL_FILLER);

        assertRefused("test_case_alias.case_other_project=1, test_case.blank_text=1", "2");
    }

    @Test
    @DisplayName("a row that another transaction has written and not committed when the upgrade starts is waited for and refused by the check, not missed by it")
    void aRowWrittenWhileTheUpgradeStartsIsChecked() throws Exception {
        TransactionTemplate writer = new TransactionTemplate(new DataSourceTransactionManager(owner));
        CountDownLatch written = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger holder = new AtomicInteger();
        Future<Void> writing = Parallel.start(() -> writer.execute(_ -> {
            testCase("a", 3, "UNIT", "\u00A0", "a purpose");
            holder.set(LockWaits.backendPid(jdbc));
            written.countDown();
            awaitRelease(release);
            return null;
        }));
        assertThat(written.await(10, TimeUnit.SECONDS)).isTrue();
        Future<List<Integer>> upgrade = Parallel.start(migrator::migrate);
        LockWaits.awaitWaitingFor(jdbc, holder.get());
        release.countDown();
        writing.get(10, TimeUnit.SECONDS);

        assertThatThrownBy(() -> upgrade.get(60, TimeUnit.SECONDS)).cause()
                .isInstanceOfSatisfying(InfrastructureException.class, refused -> {
                    assertThat(refused.code()).isEqualTo(InfrastructureCode.SCHEMA_DATA_CONFLICT);
                    assertThat(refused.args()).containsExactly("59", FILE, "test_case.blank_text=1", "1");
                });
    }

    private static void awaitRelease(CountDownLatch latch) {
        try {
            assertThat(latch.await(60, TimeUnit.SECONDS)).as("released by the test within 60 seconds").isTrue();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Test
    @DisplayName("a ledger without such rows is upgraded with its rows, and the database then refuses an alias to a case of another project and a blank text")
    void theUpgradedDatabaseRefusesTheRowsItself() {
        alias("a", "a-1", "a-2");
        testCase("a", 3, "UNIT", "\u00A0한글\u00A0", "\uD83D\uDE00");
        List<List<String>> before = state();

        assertThat(migrator.migrate()).startsWith(59);

        assertThat(state().subList(0, 2)).isEqualTo(before.subList(0, 2));
        alias("b", "b-1", "b-2");
        assertThatThrownBy(() -> alias("a", "b-1", "a-2")).isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("fk_tca_old");
        assertThatThrownBy(() -> alias("a", "a-3", "b-2")).isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("fk_tca_new");
        assertThatThrownBy(() -> testCase("b", 5, HANGUL_FILLER, "a title", "a purpose"))
                .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("ck_test_case_text");
        assertThatThrownBy(() -> testCase("b", 5, "UNIT", "\u00A0" + BRAILLE_BLANK, "a purpose"))
                .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("ck_test_case_text");
        assertThatThrownBy(() -> testCase("b", 5, "UNIT", "a title", "\n\t"))
                .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("ck_test_case_text");
        testCase("b", 5, "UNIT", "\u00A0x", "a purpose");
    }

    @Test
    @DisplayName("the pattern of the check is the one of the constraint, and it matches each character that the application strips from the edges of a text and no other")
    void theBlanksOfTheDatabaseAreThoseOfTheApplication() {
        String pattern = MigrationDataCheckRepository.ONLY_BLANKS;
        String file = MigrationFile.load(new PathMatchingResourcePatternResolver(), SchemaProperties.DEFAULT_LOCATION).stream()
                .filter(candidate -> candidate.fileName().equals(FILE)).findFirst().orElseThrow().text();
        assertThat(file.split(Pattern.quote("'" + pattern + "'"), -1)).as("kind, title and purpose").hasSize(4);

        List<Integer> blanks = jdbc.sql("SELECT cp FROM generate_series(1, 1114111) AS cp WHERE cp NOT BETWEEN 55296 AND 57343 "
                + "AND chr(cp) SIMILAR TO CAST(:pattern AS VARCHAR) ORDER BY cp").param("pattern", pattern)
                .query((rs, _) -> rs.getInt(1)).list();

        assertThat(blanks).isEqualTo(IntStream.rangeClosed(1, Character.MAX_CODE_POINT)
                .filter(cp -> cp < Character.MIN_SURROGATE || cp > Character.MAX_SURROGATE)
                .filter(VisibleText::isInvisibleEdge).boxed().toList());
    }
}
