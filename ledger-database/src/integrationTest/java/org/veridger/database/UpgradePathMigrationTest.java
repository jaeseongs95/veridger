// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.nio.file.Path;
import java.sql.Types;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.stream.IntStream;
import javax.sql.DataSource;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.SchemaHistoryRepository.Outcome;
import org.veridger.database.repository.SchemaHistoryRepository.Row;
import org.veridger.database.schema.MigrationFile;
import org.veridger.database.schema.SchemaHistory;
import org.veridger.database.schema.SchemaMigrator;
import org.veridger.database.schema.SchemaProperties;
import org.veridger.database.schema.UpgradePath;
import org.veridger.database.support.Databases;
import org.veridger.database.support.SchemaFiles;
import org.veridger.testplatform.database.ClonedDatabase;
import org.veridger.database.support.LedgerDatabaseExtension;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.value.Sha256;
import org.veridger.testing.database.TestSchema;
import org.veridger.testing.database.TestSchemaServices;

/**
 * CMP-13 to CMP-16: {@code migrate} upgrades a database only from the last release of the previous major version
 * ({@link UpgradePath}): a database that an older release migrated last (its highest schema version is below the one of that
 * release) is refused before anything is changed, with the release to upgrade to first; a database of that release, a database
 * of this major version and a new database are migrated. The older databases are made on the PostgreSQL of the test PC by the
 * shipped files of their releases (the files up to their last schema version) with a row of data each.
 */
@VeridgerKind("INT")
@ExtendWith(LedgerDatabaseExtension.class)
class UpgradePathMigrationTest {

    private static final Instant T0 = Instant.parse("2026-12-07T09:00:00Z");
    private static final List<MigrationFile> SHIPPED = MigrationFile.load(new PathMatchingResourcePatternResolver(),
            SchemaProperties.DEFAULT_LOCATION);
    private static final int NEWEST = SHIPPED.getLast().version();

    @TempDir
    Path temp;

    private int directories;

    /** The tables of a test: a schema name and the owner account's connections to it. */
    private record Target(String name, DataSource dataSource) {
    }

    /** A database that the shipped files up to {@code last} made (a copy of the template of that version). */
    private static Target at(Databases databases, int last) {
        ClonedDatabase copy = databases.newDatabaseAt(last);
        return new Target(Objects.requireNonNull(copy.schema(), "copy schema"), Databases.tablesOf(copy));
    }

    /** An empty schema of its own. */
    private static Target empty(Databases databases) {
        TestSchema schema = databases.newSchema();
        return new Target(schema.name(), schema.dataSource());
    }

    /** The migrator of 17.0.2, the last release of 17.x: the shipped files up to V56. */
    private SchemaMigrator toV56(Target schema) {
        Path files = SchemaFiles.shippedUpTo(temp.resolve("d" + directories++), 56);
        return SchemaFiles.migrator(schema.dataSource(), schema.name(), files.toUri().toString(), T0);
    }

    /** The migrator of this release: every shipped file. */
    private static SchemaMigrator shipped(Target schema) {
        return SchemaFiles.migrator(schema.dataSource(), schema.name(), SchemaProperties.DEFAULT_LOCATION, T0);
    }

    private static List<String> history(DataSource dataSource) {
        return JdbcClient.create(dataSource).sql("SELECT version, attempt, outcome, digest FROM schema_history "
                + "ORDER BY version, attempt").query((rs, _) -> rs.getInt(1) + "/" + rs.getInt(2) + "/" + rs.getString(3)
                        + "/" + rs.getString(4)).list();
    }

    private static List<String> tables(DataSource dataSource, String schema) {
        return JdbcClient.create(dataSource).sql("SELECT table_name FROM information_schema.tables WHERE table_schema = ? "
                + "ORDER BY table_name").param(schema).query((rs, _) -> rs.getString(1)).list();
    }

    private static void project(DataSource dataSource) {
        JdbcClient.create(dataSource).sql("INSERT INTO project (id, code, title, version, created_by) "
                + "VALUES ('P1', 'LEDGER', 'Ledger', 1, 'user:owner')").update();
    }

    /**
     * With a project in it, the database is refused with SCHEMA_UPGRADE_PATH naming {@code version}, 17.0.2 and V56, and
     * nothing is changed: no history row, no table, the data as it was.
     */
    private static void assertRefusedBeforeTheLastRelease(Target schema, String version) {
        project(schema.dataSource());
        List<String> historyBefore = history(schema.dataSource());
        List<String> tablesBefore = tables(schema.dataSource(), schema.name());

        InfrastructureException refused = catchThrowableOfType(InfrastructureException.class, shipped(schema)::migrate);

        assertThat(refused.code()).isEqualTo(InfrastructureCode.SCHEMA_UPGRADE_PATH);
        assertThat(refused.args()).containsExactly(version, "17.0.2", "56");
        assertThat(history(schema.dataSource())).isEqualTo(historyBefore);
        assertThat(tables(schema.dataSource(), schema.name())).isEqualTo(tablesBefore);
        assertThat(projects(schema.dataSource())).containsExactly("P1:Ledger");
    }

    private static List<String> projects(DataSource dataSource) {
        return JdbcClient.create(dataSource).sql("SELECT id || ':' || title FROM project ORDER BY id")
                .query((rs, _) -> rs.getString(1)).list();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9486")
    @ParameterizedTest(name = "a database whose highest schema version is V{0}")
    @ValueSource(ints = {28, 32, 35, 41, 54, 55})
    @DisplayName("CMP-13 a database that a release before the last of the previous major version migrated (12.x V28, 13.x/14.0 V32, 14.2 V35, 15.0.4 V41, 16.0 V54, 16.1 V55) is refused with SCHEMA_UPGRADE_PATH naming its version, 17.0.2 and V56, and nothing is changed: no history row, no table, the data as it was")
    void anOlderDatabaseIsRefusedBeforeAnyChange(int last, Databases databases) {
        Target schema = at(databases, last);
        assertRefusedBeforeTheLastRelease(schema, String.valueOf(last));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9828")
    @Test
    @DisplayName("CMP-13 a 17.x upgrade that stopped at V56 (its attempt FAILED, V55 the highest applied) is refused too: the operator finishes it with 17.0.2 first")
    void aStoppedUpgradeOf17IsRefused(Databases databases) {
        Target schema = at(databases, 55);
        project(schema.dataSource());
        MigrationFile v56 = SHIPPED.get(55);
        TestSchemaServices.history(schema.dataSource())
                .append(new Row(56, 1, v56.fileName(), v56.digest(), T0, Outcome.FAILED));
        List<String> historyBefore = history(schema.dataSource());

        assertThatThrownBy(shipped(schema)::migrate).isInstanceOfSatisfying(InfrastructureException.class,
                refused -> assertThat(refused.args()).containsExactly("55", "17.0.2", "56"));
        assertThat(history(schema.dataSource())).isEqualTo(historyBefore);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9487")
    @Test
    @DisplayName("CMP-13 an older database without ledger data (no project) is migrated like a new installation: it holds nothing that the upgrade could carry wrongly")
    void anOlderDatabaseWithoutDataIsMigratedLikeANewOne(Databases databases) {
        Target schema = at(databases, 54);
        assertThat(TestSchemaServices.history(schema.dataSource()).holdsProject()).isFalse();

        assertThat(shipped(schema).migrate()).containsExactlyElementsOf(IntStream.rangeClosed(55, NEWEST).boxed().toList());
        project(schema.dataSource());
        assertThat(TestSchemaServices.history(schema.dataSource()).holdsProject()).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9488")
    @Test
    @DisplayName("CMP-14 a database of 17.0.2 (V56 without a release-line mark) is migrated by 18.x to its newest version and keeps its data, and the new versions are recorded as usual")
    void theLastReleaseOfThePreviousMajorIsUpgraded(Databases databases) {
        Target schema = at(databases, 56);
        project(schema.dataSource());

        assertThat(shipped(schema).migrate()).containsExactlyElementsOf(IntStream.rangeClosed(57, NEWEST).boxed().toList());
        assertThat(projects(schema.dataSource())).containsExactly("P1:Ledger");
        assertThat(shipped(schema).migrate()).isEmpty();
        TestSchemaServices.verifier(schema.dataSource(),
                new SchemaProperties(SchemaProperties.DEFAULT_LOCATION, true, schema.name())).verify();
        assertThat(history(schema.dataSource())).filteredOn(row -> row.startsWith("57/")).containsExactly(
                "57/1/SUCCEEDED/" + SHIPPED.get(56).digest().hex());
    }

    /** A test case as V56 and the migrate of 17.0.2 store it: {@code priorId} is the id that it had before 17. */
    private static void testCase(DataSource dataSource, String id, int number, @Nullable String priorId, String title) {
        JdbcClient.create(dataSource).sql("INSERT INTO test_case (id, project_id, kind_code, kind_seq, case_no, title, purpose, "
                + "test_ref_key, prior_id, state, version, created_by, created_at, updated_by, updated_at) VALUES (:id, 'P1', "
                + "'UNIT', :no, :no, :title, 'a purpose', :id, :prior, 'ACTIVE', 0, 'claude:a', :at, 'claude:a', :at)")
                .param("id", id).param("no", number).param("title", title).param("prior", priorId, Types.VARCHAR)
                .param("at", UtcTime.toDb(T0)).update();
    }

    private static List<String> testCases(DataSource dataSource) {
        return JdbcClient.create(dataSource).sql("SELECT id || ':' || COALESCE(prior_id, '-') || ':' || title FROM test_case "
                + "ORDER BY id").query((rs, _) -> rs.getString(1)).list();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9829")
    @Test
    @DisplayName("a database whose upgrade to 17.0.2 stopped before every test case had its number is refused with the number of those cases and the release that finishes it, and nothing is changed: no history row, no table, no constraint, the cases as they were")
    void anUnfinishedNumberingIsRefusedBeforeAnyChange(Databases databases) {
        Target schema = at(databases, 56);
        project(schema.dataSource());
        testCase(schema.dataSource(), "LEDGER-TC-UNIT-0001", 1, "LEDGER-TC-000001", "numbered");
        testCase(schema.dataSource(), "LEDGER-TC-000002", 2, "LEDGER-TC-000002", "not numbered");
        testCase(schema.dataSource(), "LEDGER-TC-000003", 3, "LEDGER-TC-000003", "not numbered");
        // the check as 17.0.2 made it with the table; migrate drops it before the first file of this release
        JdbcClient.create(schema.dataSource()).sql("ALTER TABLE schema_history ADD CONSTRAINT ck_schema_history_outcome "
                + "CHECK (outcome IN ('SUCCEEDED', 'FAILED'))").update();
        List<String> constraintsBefore = constraints(schema);
        List<String> historyBefore = history(schema.dataSource());
        List<String> tablesBefore = tables(schema.dataSource(), schema.name());
        List<String> casesBefore = testCases(schema.dataSource());

        InfrastructureException refused = catchThrowableOfType(InfrastructureException.class, shipped(schema)::migrate);

        assertThat(refused.code()).isEqualTo(InfrastructureCode.SCHEMA_UPGRADE_UNFINISHED);
        assertThat(refused.args()).containsExactly("2", "17.0.2");
        assertThat(history(schema.dataSource())).isEqualTo(historyBefore);
        assertThat(tables(schema.dataSource(), schema.name())).isEqualTo(tablesBefore);
        assertThat(testCases(schema.dataSource())).isEqualTo(casesBefore);
        assertThat(constraints(schema)).isEqualTo(constraintsBefore).contains("schema_history:ck_schema_history_outcome");
    }

    private static List<String> constraints(Target schema) {
        return JdbcClient.create(schema.dataSource()).sql("SELECT table_name || ':' || constraint_name "
                + "FROM information_schema.table_constraints WHERE constraint_schema = ? AND constraint_name LIKE 'ck!_%' ESCAPE '!' "
                + "ORDER BY table_name, constraint_name").param(schema.name()).query((rs, _) -> rs.getString(1)).list();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9830")
    @Test
    @DisplayName("a database whose test cases all have their number is upgraded, also when the texts of a case look like an id of before 17")
    void aFinishedNumberingIsUpgraded(Databases databases) {
        Target schema = at(databases, 56);
        project(schema.dataSource());
        testCase(schema.dataSource(), "LEDGER-TC-UNIT-0001", 1, "LEDGER-TC-000001", "LEDGER-TC-000001");
        testCase(schema.dataSource(), "LEDGER-TC-UNIT-0002", 2, null, "LEDGER-TC-000002");
        List<String> casesBefore = testCases(schema.dataSource());

        assertThat(shipped(schema).migrate()).containsExactlyElementsOf(IntStream.rangeClosed(57, NEWEST).boxed().toList());

        assertThat(testCases(schema.dataSource())).isEqualTo(casesBefore);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9831")
    @Test
    @DisplayName("CMP-26 a database with ledger data at V35 even with the 14.2.2 release-line mark is refused by 18.x (below V56) before any change")
    void aV35DatabaseIsRefusedBy18x(Databases databases) {
        Target schema = at(databases, 35);
        TestSchemaServices.markAs1422(schema.dataSource(), T0);
        assertRefusedBeforeTheLastRelease(schema, "35");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9489")
    @Test
    @DisplayName("CMP-26 an UpgradePath with requireReleaseMark=true rejects a mark whose digest differs, outcome is FAILED, or release line differs")
    void aMarkOfAnotherFormIsNoMark() {
        UpgradePath markedPath = new UpgradePath(35, "14.2.2");
        List<MigrationFile> beyond = SHIPPED.subList(0, 36);
        Sha256 other = SHIPPED.get(33).digest();
        Sha256 v35 = SHIPPED.get(34).digest();
        Row base = new Row(35, 1, "V35", v35, T0, Outcome.SUCCEEDED);
        for (Row mark : List.of(new Row(35, 2, "release-line:14.2.2", other, T0, Outcome.SUCCEEDED),
                new Row(35, 2, "release-line:14.2.2", v35, T0, Outcome.FAILED),
                new Row(35, 2, "release-line:14.2.1", v35, T0, Outcome.SUCCEEDED))) {
            SchemaHistory history = new SchemaHistory(List.of(base, mark));
            assertThatThrownBy(() -> markedPath.require(history, beyond, () -> true)).as(mark.toString())
                    .isInstanceOfSatisfying(InfrastructureException.class,
                            refused -> assertThat(refused.args()).containsExactly("35", "14.2.2", "35"));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9490")
    @Test
    @DisplayName("CMP-26 a database at V35 without ledger data is migrated like a new installation")
    void aV35DatabaseWithoutDataIsMigrated(Databases databases) {
        Target schema = at(databases, 35);

        assertThat(shipped(schema).migrate()).containsExactlyElementsOf(IntStream.rangeClosed(36, NEWEST).boxed().toList());
        assertThat(marks(schema.dataSource())).isEmpty();
    }

    /** The rows of the history that are no file attempt: the marks of a release line. */
    private static List<String> marks(DataSource dataSource) {
        return JdbcClient.create(dataSource).sql("SELECT version, attempt, script, outcome, digest FROM schema_history "
                + "WHERE script LIKE 'release-line:%' ORDER BY version, attempt").query((rs, _) -> rs.getInt(1) + "/"
                        + rs.getInt(2) + "/" + rs.getString(3) + "/" + rs.getString(4) + "/" + rs.getString(5)).list();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9491")
    @Test
    @DisplayName("CMP-14 a database of this major version (at V57) is migrated on; an up-to-date one applies nothing; a new database gets every version")
    void thisMajorVersionAndANewDatabaseAreMigrated(Databases databases) {
        Target partial = at(databases, 57);
        project(partial.dataSource());
        assertThat(shipped(partial).migrate()).containsExactlyElementsOf(IntStream.rangeClosed(58, NEWEST).boxed().toList());
        assertThat(shipped(partial).migrate()).isEmpty();

        Target fresh = empty(databases);
        assertThat(shipped(fresh).migrate()).hasSize(NEWEST);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9492")
    @Test
    @DisplayName("CMP-15 the files of an earlier release (up to V56) still migrate an older database: the check guards the files of this major version only")
    void theFilesOfAnEarlierReleaseAreNotRefused(Databases databases) {
        Target schema = at(databases, 41);
        project(schema.dataSource());
        assertThat(toV56(schema).migrate()).containsExactlyElementsOf(IntStream.rangeClosed(42, 56).boxed().toList());
        assertThat(shipped(schema).migrate()).containsExactlyElementsOf(IntStream.rangeClosed(57, NEWEST).boxed().toList());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9493")
    @Test
    @DisplayName("CMP-16 the rule as a value: no applied version, a run whose newest file is the minimum or below, a database beyond the minimum or at it with the mark of the release, passes; a database below the minimum or at it without the mark is refused only when the run goes beyond it and the database holds data, which is asked only then; FAILED attempts do not count; the path needs a version and a release")
    void theRule() {
        UpgradePath path = new UpgradePath(35, "14.2.2");
        Sha256 digest = SHIPPED.getFirst().digest();
        List<MigrationFile> to35 = SHIPPED.subList(0, 35);
        List<MigrationFile> beyond = SHIPPED.subList(0, 36);
        SchemaHistory none = new SchemaHistory(List.of());
        SchemaHistory at34 = new SchemaHistory(List.of(new Row(34, 1, "V34", digest, T0, Outcome.SUCCEEDED),
                new Row(35, 1, "V35", digest, T0, Outcome.FAILED), new Row(36, 1, "V36", digest, T0, Outcome.FAILED)));
        Sha256 v35 = SHIPPED.get(34).digest();
        SchemaHistory at35 = new SchemaHistory(List.of(new Row(35, 1, "V35", v35, T0, Outcome.SUCCEEDED)));
        SchemaHistory marked = new SchemaHistory(List.of(new Row(35, 1, "V35", v35, T0, Outcome.SUCCEEDED),
                new Row(35, 2, "release-line:14.2.2", v35, T0, Outcome.SUCCEEDED)));
        SchemaHistory at36 = new SchemaHistory(List.of(new Row(35, 1, "V35", v35, T0, Outcome.SUCCEEDED),
                new Row(36, 1, "V36", digest, T0, Outcome.SUCCEEDED)));
        SchemaHistory onlyFailed = new SchemaHistory(List.of(new Row(1, 1, "V1", digest, T0, Outcome.FAILED)));

        assertThat(path.guards(beyond)).isTrue();
        assertThat(path.guards(to35)).isFalse();
        assertThat(path.guards(List.of())).isFalse();
        BooleanSupplier notAsked = () -> {
            throw new AssertionError("the data is asked only for a database below the minimum");
        };
        path.require(none, beyond, notAsked);
        path.require(onlyFailed, beyond, notAsked);
        path.require(at34, to35, notAsked);
        path.require(at34, List.of(), notAsked);
        path.require(marked, beyond, notAsked);
        path.require(at36, beyond, notAsked);
        path.require(at35, to35, notAsked);
        path.require(at35, beyond, () -> false);
        path.require(at34, beyond, () -> false);
        assertThatThrownBy(() -> path.require(at35, beyond, () -> true)).isInstanceOfSatisfying(InfrastructureException.class,
                refused -> assertThat(refused.args()).containsExactly("35", "14.2.2", "35"));
        assertThat(path.markScript()).isEqualTo("release-line:14.2.2");
        assertThat(at34.highestApplied()).isEqualTo(34);
        assertThat(none.highestApplied()).isZero();
        assertThatThrownBy(() -> path.require(at34, beyond, () -> true)).isInstanceOfSatisfying(InfrastructureException.class,
                refused -> assertThat(refused.args()).containsExactly("34", "14.2.2", "35"));
        assertThat(UpgradePath.CURRENT).isEqualTo(new UpgradePath(56, "17.0.2", false));
        UpgradePath unmarked = new UpgradePath(56, "17.0.2", false);
        List<MigrationFile> beyond56 = SHIPPED.subList(0, 57);
        SchemaHistory at56 = new SchemaHistory(List.of(new Row(56, 1, "V56", SHIPPED.get(55).digest(), T0, Outcome.SUCCEEDED)));
        unmarked.require(at56, beyond56, notAsked);
        assertThatThrownBy(() -> new UpgradePath(0, "14.2.2")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new UpgradePath(35, " ")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new UpgradePath(35, null)).isInstanceOf(IllegalArgumentException.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9494")
    @Test
    @DisplayName("CMP-16 the minimum of this release is the schema version of the last release of 17.x: a shipped file, below the newest one")
    void theMinimumIsAShippedVersionBelowTheNewest() {
        assertThat(SHIPPED.stream().map(MigrationFile::version)).contains(UpgradePath.CURRENT.minimumVersion());
        assertThat(UpgradePath.CURRENT.minimumVersion()).isLessThan(NEWEST);
    }
}
