// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.stream.IntStream;
import javax.sql.DataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.database.repository.SchemaHistoryRepository.Outcome;
import org.veridger.database.repository.SchemaHistoryRepository.Row;
import org.veridger.database.schema.MigrationFile;
import org.veridger.database.schema.SchemaHistory;
import org.veridger.database.schema.SchemaMigrator;
import org.veridger.database.schema.SchemaProperties;
import org.veridger.database.schema.UpgradePath;
import org.veridger.database.support.Databases;
import org.veridger.testplatform.database.ClonedDatabase;
import org.veridger.database.support.LedgerDatabaseExtension;
import org.veridger.database.support.TestClock;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.value.Sha256;
import org.veridger.testing.database.TestSchema;
import org.veridger.testing.database.TestSchemaServices;

/**
 * CMP-13 .. CMP-16: {@code migrate} upgrades a database only from the last release of the previous major version
 * ({@link UpgradePath}): a database that an older release migrated last (its highest schema version is below the one of that
 * release) is refused before anything is changed, with the release to upgrade to first; a database of that release, a database
 * of this major version and a new database are migrated. The older databases are made on the PostgreSQL of the test PC by the
 * shipped files of their releases (the files up to their last schema version) with a row of data each.
 */
@ExtendWith(LedgerDatabaseExtension.class)
class UpgradePathMigrationTest {

    private static final Instant T0 = Instant.parse("2026-12-07T09:00:00Z");
    private static final List<MigrationFile> SHIPPED = MigrationFile.load(new PathMatchingResourcePatternResolver(),
            SchemaProperties.DEFAULT_LOCATION);
    private static final int NEWEST = SHIPPED.getLast().version();

    @TempDir
    Path temp;

    private int directories;

    /** A directory with the shipped schema files up to {@code last}: the files of the release whose schema that is. */
    private Path filesUpTo(int last) {
        try {
            Path dir = Files.createDirectories(temp.resolve("d" + directories++));
            for (MigrationFile file : SHIPPED) {
                if (file.version() <= last) {
                    Files.writeString(dir.resolve(file.fileName()), file.text(), StandardCharsets.UTF_8);
                }
            }
            return dir;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The tables of a test: a schema name and the owner account's connections to it. */
    private record Target(String name, DataSource dataSource) {
    }

    /** A database that the shipped files up to {@code last} made (a copy of the template of that version). */
    private static Target at(Databases databases, int last) {
        ClonedDatabase copy = databases.newDatabaseAt(last);
        return new Target(copy.schema(), Databases.tablesOf(copy));
    }

    /** An empty schema of its own. */
    private static Target empty(Databases databases) {
        TestSchema schema = databases.newSchema();
        return new Target(schema.name(), schema.dataSource());
    }

    private SchemaMigrator upTo(Target schema, int last) {
        return TestSchemaServices.migrator(schema.dataSource(),
                new SchemaProperties(filesUpTo(last).toUri().toString(), true, schema.name()), new TestClock(T0));
    }

    /** The migrator of this release: every shipped file. */
    private static SchemaMigrator shipped(Target schema) {
        return TestSchemaServices.migrator(schema.dataSource(),
                new SchemaProperties(SchemaProperties.DEFAULT_LOCATION, true, schema.name()), new TestClock(T0));
    }

    private static List<String> history(DataSource dataSource) {
        return JdbcClient.create(dataSource).sql("SELECT version, attempt, outcome, digest FROM schema_history "
                + "ORDER BY version, attempt").query((rs, n) -> rs.getInt(1) + "/" + rs.getInt(2) + "/" + rs.getString(3)
                        + "/" + rs.getString(4)).list();
    }

    private static List<String> tables(DataSource dataSource, String schema) {
        return JdbcClient.create(dataSource).sql("SELECT table_name FROM information_schema.tables WHERE table_schema = ? "
                + "ORDER BY table_name").param(schema).query(String.class).list();
    }

    private static void project(DataSource dataSource) {
        JdbcClient.create(dataSource).sql("INSERT INTO project (id, code, title, version, created_by) "
                + "VALUES ('P1', 'LEDGER', 'Ledger', 1, 'user:owner')").update();
    }

    private static List<String> projects(DataSource dataSource) {
        return JdbcClient.create(dataSource).sql("SELECT id || ':' || title FROM project ORDER BY id").query(String.class).list();
    }

    @ParameterizedTest(name = "a database whose highest schema version is V{0}")
    @ValueSource(ints = {28, 32, 35, 41, 54})
    @DisplayName("CMP-13 a database that a release before the last of the previous major version migrated (12.x V28, 13.x/14.0 V32, 14.2 V35, 15.0.4 V41, 16.0 V54) is refused with SCHEMA_UPGRADE_PATH naming its version, 16.1.0 and V55, and nothing is changed: no history row, no table, the data as it was")
    void anOlderDatabaseIsRefusedBeforeAnyChange(int last, Databases databases) {
        Target schema = at(databases, last);
        project(schema.dataSource());
        List<String> historyBefore = history(schema.dataSource());
        List<String> tablesBefore = tables(schema.dataSource(), schema.name());

        InfrastructureException refused = catchThrowableOfType(InfrastructureException.class, shipped(schema)::migrate);

        assertThat(refused.code()).isEqualTo(InfrastructureCode.SCHEMA_UPGRADE_PATH);
        assertThat(refused.args()).containsExactly(String.valueOf(last), "16.1.0", "55");
        assertThat(history(schema.dataSource())).isEqualTo(historyBefore);
        assertThat(tables(schema.dataSource(), schema.name())).isEqualTo(tablesBefore);
        assertThat(projects(schema.dataSource())).containsExactly("P1:Ledger");
    }

    @Test
    @DisplayName("CMP-13 a 16.1 upgrade that stopped at V55 (its attempt FAILED, V54 the highest applied) is refused too: the operator finishes it with 16.1.0 first")
    void aStoppedUpgradeOf16IsRefused(Databases databases) {
        Target schema = at(databases, 54);
        project(schema.dataSource());
        MigrationFile v55 = SHIPPED.get(54);
        TestSchemaServices.history(schema.dataSource())
                .append(new Row(55, 1, v55.fileName(), v55.digest(), T0, Outcome.FAILED));
        List<String> historyBefore = history(schema.dataSource());

        assertThatThrownBy(shipped(schema)::migrate).isInstanceOfSatisfying(InfrastructureException.class,
                refused -> assertThat(refused.args()).containsExactly("54", "16.1.0", "55"));
        assertThat(history(schema.dataSource())).isEqualTo(historyBefore);
    }

    @Test
    @DisplayName("CMP-13 an older database without ledger data (no project) is migrated like a new installation: it holds nothing that the upgrade could carry wrongly, and a second migrate of an empty database that starts while the first is still at an early version sees the same history")
    void anOlderDatabaseWithoutDataIsMigratedLikeANewOne(Databases databases) {
        Target schema = at(databases, 54);
        assertThat(TestSchemaServices.history(schema.dataSource()).holdsProject()).isFalse();

        assertThat(shipped(schema).migrate()).containsExactlyElementsOf(IntStream.rangeClosed(55, NEWEST).boxed().toList());
        project(schema.dataSource());
        assertThat(TestSchemaServices.history(schema.dataSource()).holdsProject()).isTrue();
    }

    @Test
    @DisplayName("CMP-14 a database of 16.1.0 (V55 without a release-line mark) is migrated by 17.x to its newest version and keeps its data, and the new versions are recorded as usual")
    void theLastReleaseOfThePreviousMajorIsUpgraded(Databases databases) {
        Target schema = at(databases, 55);
        project(schema.dataSource());

        assertThat(shipped(schema).migrate()).containsExactlyElementsOf(IntStream.rangeClosed(56, NEWEST).boxed().toList());
        assertThat(projects(schema.dataSource())).containsExactly("P1:Ledger");
        assertThat(shipped(schema).migrate()).isEmpty();
        TestSchemaServices.verifier(schema.dataSource(),
                new SchemaProperties(SchemaProperties.DEFAULT_LOCATION, true, schema.name())).verify();
        assertThat(history(schema.dataSource())).filteredOn(row -> row.startsWith("56/")).containsExactly(
                "56/1/SUCCEEDED/" + SHIPPED.get(55).digest().hex());
    }

    @Test
    @DisplayName("CMP-26 a database with ledger data at V35 even with the 14.2.2 release-line mark is refused by 17.x (below V55) before any change")
    void aV35DatabaseIsRefusedBy17x(Databases databases) {
        Target schema = at(databases, 35);
        TestSchemaServices.markAs1422(schema.dataSource(), T0);
        project(schema.dataSource());
        List<String> historyBefore = history(schema.dataSource());
        List<String> tablesBefore = tables(schema.dataSource(), schema.name());

        InfrastructureException refused = catchThrowableOfType(InfrastructureException.class, shipped(schema)::migrate);

        assertThat(refused.code()).isEqualTo(InfrastructureCode.SCHEMA_UPGRADE_PATH);
        assertThat(refused.args()).containsExactly("35", "16.1.0", "55");
        assertThat(history(schema.dataSource())).isEqualTo(historyBefore);
        assertThat(tables(schema.dataSource(), schema.name())).isEqualTo(tablesBefore);
        assertThat(projects(schema.dataSource())).containsExactly("P1:Ledger");
    }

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
                + "WHERE script LIKE 'release-line:%' ORDER BY version, attempt").query((rs, n) -> rs.getInt(1) + "/"
                        + rs.getInt(2) + "/" + rs.getString(3) + "/" + rs.getString(4) + "/" + rs.getString(5)).list();
    }

    @Test
    @DisplayName("CMP-14 a database of this major version (at V55/V56) is migrated on; an up-to-date one applies nothing; a new database gets every version")
    void thisMajorVersionAndANewDatabaseAreMigrated(Databases databases) {
        Target partial = at(databases, 55);
        project(partial.dataSource());
        assertThat(shipped(partial).migrate()).containsExactlyElementsOf(IntStream.rangeClosed(56, NEWEST).boxed().toList());
        assertThat(shipped(partial).migrate()).isEmpty();

        Target fresh = empty(databases);
        assertThat(shipped(fresh).migrate()).hasSize(NEWEST);
    }

    @Test
    @DisplayName("CMP-15 the files of an earlier release (up to V55) still migrate an older database: the check guards the files of this major version only")
    void theFilesOfAnEarlierReleaseAreNotRefused(Databases databases) {
        Target schema = at(databases, 41);
        project(schema.dataSource());
        assertThat(upTo(schema, 55).migrate()).containsExactlyElementsOf(IntStream.rangeClosed(42, 55).boxed().toList());
        assertThat(shipped(schema).migrate()).containsExactlyElementsOf(IntStream.rangeClosed(56, NEWEST).boxed().toList());
    }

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
        assertThat(UpgradePath.CURRENT).isEqualTo(new UpgradePath(55, "16.1.0", false));
        UpgradePath unmarked = new UpgradePath(55, "16.1.0", false);
        List<MigrationFile> beyond55 = SHIPPED.subList(0, 56);
        SchemaHistory at55 = new SchemaHistory(List.of(new Row(55, 1, "V55", SHIPPED.get(54).digest(), T0, Outcome.SUCCEEDED)));
        unmarked.require(at55, beyond55, notAsked);
        assertThatThrownBy(() -> new UpgradePath(0, "14.2.2")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new UpgradePath(35, " ")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new UpgradePath(35, null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("CMP-16 the minimum of this release is the schema version of the last release of 16.x: a shipped file, below the newest one")
    void theMinimumIsAShippedVersionBelowTheNewest() {
        assertThat(SHIPPED.stream().map(MigrationFile::version)).contains(UpgradePath.CURRENT.minimumVersion());
        assertThat(UpgradePath.CURRENT.minimumVersion()).isLessThan(NEWEST);
    }

    @Test
    @DisplayName("V56 precheck refuses cross-project case references in test_plan_member and test_case_waiver with SCHEMA_DATA_CONFLICT before mutating tables")
    void v56PrecheckRefusesCrossProjectCaseReferencesBeforeMutatingTables(Databases databases) {
        Target schema = at(databases, 55);
        JdbcClient jdbc = JdbcClient.create(schema.dataSource());
        jdbc.sql("INSERT INTO project (id, code, title, version, created_by) VALUES ('PA', 'PA', 'Proj A', 1, 'user:owner')").update();
        jdbc.sql("INSERT INTO project (id, code, title, version, created_by) VALUES ('PB', 'PB', 'Proj B', 1, 'user:owner')").update();
        jdbc.sql("INSERT INTO milestone (id, project_id, name, sort_order, status) "
                + "VALUES ('ms-pa', 'PA', '1.0.0', 1, 'ACTIVE')").update();
        jdbc.sql("INSERT INTO test_plan_rev (id, project_id, milestone_id, rev_no, manifest_sha256, source_ref, "
                + "member_count, added_count, removed_count, renamed_count, disabled_count, state, created_by, created_at) "
                + "VALUES ('PA-TP-0001', 'PA', 'ms-pa', 1, '0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef', "
                + "'s', 1, 1, 0, 0, 0, 'PUBLISHED', 'user:owner', CURRENT_TIMESTAMP)").update();
        jdbc.sql("INSERT INTO test_plan_head (project_id, milestone_id, head_rev_id, head_seq, publish_seq, version) "
                + "VALUES ('PA', 'ms-pa', 'PA-TP-0001', 1, 1, 1)").update();
        // Case owned by PB referenced from PA's test_plan_member and PA's test_case_waiver
        jdbc.sql("INSERT INTO test_case (id, project_id, case_no, case_key, key_hash, display_name, first_rev_id, state, "
                + "created_by, created_at) VALUES ('PB-TC-000001', 'PB', 1, 'b::one', "
                + "'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa', 'b::one', 'PA-TP-0001', 'ACTIVE', "
                + "'user:owner', CURRENT_TIMESTAMP)").update();
        jdbc.sql("INSERT INTO test_plan_member (rev_id, case_id, disabled_flag) VALUES ('PA-TP-0001', 'PB-TC-000001', 0)").update();
        jdbc.sql("INSERT INTO test_case_waiver (id, project_id, milestone_id, plan_rev_id, case_id, waiver_kind, reason, "
                + "state, requested_by, requested_at, version) VALUES ('00000000-0000-0000-0000-000000000001', 'PA', 'ms-pa', "
                + "'PA-TP-0001', 'PB-TC-000001', 'FAIL', 'r', 'REQUESTED', 'user:owner', CURRENT_TIMESTAMP, 0)").update();

        List<String> tablesBefore = tables(schema.dataSource(), schema.name());
        InfrastructureException conflict = catchThrowableOfType(InfrastructureException.class, shipped(schema)::migrate);
        assertThat(conflict).isNotNull();
        assertThat(conflict.code()).isEqualTo(InfrastructureCode.SCHEMA_DATA_CONFLICT);
        assertThat(conflict.args().toString())
                .contains("test_plan_member.case_other_project")
                .contains("test_case_waiver.case_other_project");
        assertThat(tables(schema.dataSource(), schema.name())).isEqualTo(tablesBefore);
    }
}
