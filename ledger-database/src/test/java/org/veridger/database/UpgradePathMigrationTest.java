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

    private SchemaMigrator upTo(TestSchema schema, int last) {
        return TestSchemaServices.migrator(schema.dataSource(),
                new SchemaProperties(filesUpTo(last).toUri().toString(), true, schema.name()), new TestClock(T0));
    }

    /** The migrator of this release: every shipped file. */
    private static SchemaMigrator shipped(TestSchema schema) {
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
    @ValueSource(ints = {28, 32, 33, 34})
    @DisplayName("CMP-13 a database that a release before the last of the previous major version migrated (12.x V28, 13.x and 14.0.0 V32, 14.0.1 V33, 14.1.0 V34) is refused with SCHEMA_UPGRADE_PATH naming its version, 14.2.2 and V35, and nothing is changed: no history row, no table, the data as it was")
    void anOlderDatabaseIsRefusedBeforeAnyChange(int last, Databases databases) {
        TestSchema schema = databases.newSchema();
        assertThat(upTo(schema, last).migrate()).hasSize(last);
        project(schema.dataSource());
        List<String> historyBefore = history(schema.dataSource());
        List<String> tablesBefore = tables(schema.dataSource(), schema.name());

        InfrastructureException refused = catchThrowableOfType(InfrastructureException.class, shipped(schema)::migrate);

        assertThat(refused.code()).isEqualTo(InfrastructureCode.SCHEMA_UPGRADE_PATH);
        assertThat(refused.args()).containsExactly(String.valueOf(last), "14.2.2", "35");
        assertThat(history(schema.dataSource())).isEqualTo(historyBefore);
        assertThat(tables(schema.dataSource(), schema.name())).isEqualTo(tablesBefore);
        assertThat(projects(schema.dataSource())).containsExactly("P1:Ledger");
    }

    @Test
    @DisplayName("CMP-13 a 14.2 upgrade that stopped at V35 (its attempt FAILED, V34 the highest applied) is refused too: the operator finishes it with 14.2.2 first")
    void aStoppedUpgradeOf14IsRefused(Databases databases) {
        TestSchema schema = databases.newSchema();
        upTo(schema, 34).migrate();
        project(schema.dataSource());
        MigrationFile v35 = SHIPPED.get(34);
        TestSchemaServices.history(schema.dataSource())
                .append(new Row(35, 1, v35.fileName(), v35.digest(), T0, Outcome.FAILED));
        List<String> historyBefore = history(schema.dataSource());

        assertThatThrownBy(shipped(schema)::migrate).isInstanceOfSatisfying(InfrastructureException.class,
                refused -> assertThat(refused.args()).containsExactly("34", "14.2.2", "35"));
        assertThat(history(schema.dataSource())).isEqualTo(historyBefore);
    }

    @Test
    @DisplayName("CMP-13 an older database without ledger data (no project) is migrated like a new installation: it holds nothing that the upgrade could carry wrongly, and a second migrate of an empty database that starts while the first is still at an early version sees the same history")
    void anOlderDatabaseWithoutDataIsMigratedLikeANewOne(Databases databases) {
        TestSchema schema = databases.newSchema();
        upTo(schema, 34).migrate();
        assertThat(TestSchemaServices.history(schema.dataSource()).holdsProject()).isFalse();

        assertThat(shipped(schema).migrate()).containsExactlyElementsOf(IntStream.rangeClosed(35, NEWEST).boxed().toList());
        project(schema.dataSource());
        assertThat(TestSchemaServices.history(schema.dataSource()).holdsProject()).isTrue();
    }

    @Test
    @DisplayName("CMP-14 a database of 14.2.2 (V35 and the mark of its release line) is migrated by this release to its newest version and keeps its data; the mark stays as it was, V35 stays intact for the start check, and the new versions are recorded as usual")
    void theLastReleaseOfThePreviousMajorIsUpgraded(Databases databases) {
        TestSchema schema = databases.newSchema();
        upTo(schema, 35).migrate();
        TestSchemaServices.markAs1422(schema.dataSource(), T0);
        project(schema.dataSource());
        List<String> mark = marks(schema.dataSource());
        assertThat(mark).containsExactly("35/2/release-line:14.2.2/SUCCEEDED/" + SHIPPED.get(34).digest().hex());

        assertThat(shipped(schema).migrate()).containsExactlyElementsOf(IntStream.rangeClosed(36, NEWEST).boxed().toList());
        assertThat(projects(schema.dataSource())).containsExactly("P1:Ledger");
        assertThat(marks(schema.dataSource())).isEqualTo(mark);
        assertThat(shipped(schema).migrate()).isEmpty();
        TestSchemaServices.verifier(schema.dataSource(),
                new SchemaProperties(SchemaProperties.DEFAULT_LOCATION, true, schema.name())).verify();
        assertThat(history(schema.dataSource())).filteredOn(row -> row.startsWith("36/")).containsExactly(
                "36/1/SUCCEEDED/" + SHIPPED.get(35).digest().hex());
    }

    @Test
    @DisplayName("CMP-26 a database with ledger data at V35 without the mark (14.2.0, 14.2.1, or a 14.2.2 run that stopped before the mark) is refused before any change, naming 14.2.2 and that its migrate is to be run once first")
    void aV35DatabaseWithoutTheMarkIsRefused(Databases databases) {
        TestSchema schema = databases.newSchema();
        upTo(schema, 35).migrate();
        project(schema.dataSource());
        List<String> historyBefore = history(schema.dataSource());
        List<String> tablesBefore = tables(schema.dataSource(), schema.name());

        InfrastructureException refused = catchThrowableOfType(InfrastructureException.class, shipped(schema)::migrate);

        assertThat(refused.code()).isEqualTo(InfrastructureCode.SCHEMA_UPGRADE_PATH);
        assertThat(refused.args()).containsExactly("35", "14.2.2", "35");
        assertThat(history(schema.dataSource())).isEqualTo(historyBefore);
        assertThat(tables(schema.dataSource(), schema.name())).isEqualTo(tablesBefore);
        assertThat(projects(schema.dataSource())).containsExactly("P1:Ledger");
    }

    @Test
    @DisplayName("CMP-26 a mark whose digest is not the digest of the V35 file, or whose outcome is FAILED, or that names another release line, is no mark: the database is refused before any change")
    void aMarkOfAnotherFormIsNoMark(Databases databases) {
        Sha256 other = SHIPPED.get(33).digest();
        Sha256 v35 = SHIPPED.get(34).digest();
        for (Row mark : List.of(new Row(35, 2, "release-line:14.2.2", other, T0, Outcome.SUCCEEDED),
                new Row(35, 2, "release-line:14.2.2", v35, T0, Outcome.FAILED),
                new Row(35, 2, "release-line:14.2.1", v35, T0, Outcome.SUCCEEDED))) {
            TestSchema schema = databases.newSchema();
            upTo(schema, 35).migrate();
            TestSchemaServices.history(schema.dataSource()).append(mark);
            project(schema.dataSource());
            List<String> historyBefore = history(schema.dataSource());

            assertThatThrownBy(shipped(schema)::migrate).as(mark.toString()).isInstanceOfSatisfying(
                    InfrastructureException.class, refused -> assertThat(refused.args()).containsExactly("35", "14.2.2", "35"));
            assertThat(history(schema.dataSource())).isEqualTo(historyBefore);
        }
    }

    @Test
    @DisplayName("CMP-26 a database at V35 without the mark and without ledger data is migrated like a new installation")
    void aV35DatabaseWithoutDataIsMigrated(Databases databases) {
        TestSchema schema = databases.newSchema();
        upTo(schema, 35).migrate();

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
    @DisplayName("CMP-14 a database of this major version (an upgrade that applied V36 only) is migrated on; an up-to-date one applies nothing; a new database gets every version")
    void thisMajorVersionAndANewDatabaseAreMigrated(Databases databases) {
        TestSchema partial = databases.newSchema();
        upTo(partial, 35).migrate();
        TestSchemaServices.markAs1422(partial.dataSource(), T0);
        upTo(partial, 36).migrate();
        assertThat(shipped(partial).migrate()).containsExactlyElementsOf(IntStream.rangeClosed(37, NEWEST).boxed().toList());
        assertThat(shipped(partial).migrate()).isEmpty();

        TestSchema fresh = databases.newSchema();
        assertThat(shipped(fresh).migrate()).hasSize(NEWEST);
    }

    @Test
    @DisplayName("CMP-15 the files of an earlier release (up to V35) still migrate an older database: the check guards the files of this major version only")
    void theFilesOfAnEarlierReleaseAreNotRefused(Databases databases) {
        TestSchema schema = databases.newSchema();
        upTo(schema, 32).migrate();
        assertThat(upTo(schema, 35).migrate()).containsExactly(33, 34, 35);
        assertThat(shipped(schema).migrate()).containsExactlyElementsOf(IntStream.rangeClosed(36, NEWEST).boxed().toList());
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
        assertThat(UpgradePath.CURRENT).isEqualTo(new UpgradePath(35, "14.2.2"));
        assertThatThrownBy(() -> new UpgradePath(0, "14.2.2")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new UpgradePath(35, " ")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new UpgradePath(35, null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("CMP-16 the minimum of this release is the schema version of the last release of 14.x: a shipped file, below the newest one")
    void theMinimumIsAShippedVersionBelowTheNewest() {
        assertThat(SHIPPED.stream().map(MigrationFile::version)).contains(UpgradePath.CURRENT.minimumVersion());
        assertThat(UpgradePath.CURRENT.minimumVersion()).isLessThan(NEWEST);
    }
}
