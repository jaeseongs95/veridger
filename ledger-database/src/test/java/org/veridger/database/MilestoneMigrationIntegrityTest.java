// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.database.repository.CriterionVersionLinkRepository;
import org.veridger.database.repository.CriterionVersionLinkRepository.Decision;
import org.veridger.database.repository.ProjectVersionIdRepair;
import org.veridger.database.schema.MigrationFile;
import org.veridger.database.schema.SchemaMigrator;
import org.veridger.database.schema.SchemaProperties;
import org.veridger.database.support.Databases;
import org.veridger.database.support.LedgerDatabaseExtension;
import org.veridger.database.support.Parallel;
import org.veridger.database.support.TestClock;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.rule.ActorAssurance;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.value.ActorId;
import org.veridger.domain.value.JsonDocument;
import org.veridger.domain.value.OperationKey;
import org.veridger.testing.database.LockWaits;
import org.veridger.testing.database.TestSchema;
import org.veridger.testing.database.TestSchemaServices;

/**
 * The upgrade of a 12.x database (schema V31) through the unification of project versions and milestones (V32) and the project
 * keys of milestones (V33) on the PostgreSQL of the test PC, one schema per test: every row V32 would not carry stops the run
 * before V32 starts, with nothing changed; data V32 carries arrives whole; after V33 the database refuses a link or a criterion
 * that names a milestone of another project, and a database that already holds one is not upgraded silently.
 */
@ExtendWith(LedgerDatabaseExtension.class)
class MilestoneMigrationIntegrityTest {

    private static final Instant T0 = Instant.parse("2026-12-04T09:00:00Z");
    private static final String V32_FILE = "V32__unify_milestones.sql";
    private static final String V33_FILE = "V33__milestone_project_keys.sql";

    @TempDir
    Path temp;

    private DataSource pool;
    private String schema;
    private JdbcClient jdbc;
    private int directories;

    @BeforeEach
    void setUp(Databases databases) {
        TestSchema created = databases.newSchema();
        pool = created.dataSource();
        schema = created.name();
        jdbc = JdbcClient.create(pool);
    }

    /** A migrator over the shipped schema files up to {@code last}, copied into a directory of their own. */
    private SchemaMigrator upTo(int last) {
        Map<String, String> files = new LinkedHashMap<>();
        for (MigrationFile file : MigrationFile.load(new PathMatchingResourcePatternResolver(), SchemaProperties.DEFAULT_LOCATION)) {
            if (file.version() <= last) {
                files.put(file.fileName(), file.text());
            }
        }
        try {
            Path dir = Files.createDirectories(temp.resolve("d" + directories++));
            for (var entry : files.entrySet()) {
                Files.writeString(dir.resolve(entry.getKey()), entry.getValue(), StandardCharsets.UTF_8);
            }
            return TestSchemaServices.migrator(pool, new SchemaProperties(dir.toUri().toString(), true, null),
                    new TestClock(T0));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private void project(String id) {
        jdbc.sql("""
                INSERT INTO project (id, code, title, display_name, next_issue_no, version, created_by)
                VALUES (:id, :code, :id, :id, 0, 1, 'user:owner')
                """).param("id", id).param("code", id.toUpperCase(java.util.Locale.ROOT)).update();
    }

    private void version(String project, String id, String name, String description) {
        jdbc.sql("INSERT INTO project_version (project_id, id, name, description) VALUES (:p, :id, :name, :d)")
                .param("p", project).param("id", id).param("name", name).param("d", description).update();
    }

    private void link(String project, String version, String kind, String item) {
        jdbc.sql("INSERT INTO project_version_item (project_id, version_id, item_kind, item_id) VALUES (:p, :v, :k, :i)")
                .param("p", project).param("v", version).param("k", kind).param("i", item).update();
    }

    private void criterion(String project, String id, String milestoneName, String code) {
        jdbc.sql("""
                INSERT INTO milestone_criterion (id, id_key, project_id, milestone_name, code, criterion_text, state,
                                                 version, created_by)
                VALUES (:id, :id, :p, :name, :code, 'gate', 'UNKNOWN', 1, 'claude:a')
                """).param("id", id).param("p", project).param("name", milestoneName).param("code", code).update();
    }

    private void archive(String project, String name, int archived) {
        jdbc.sql("INSERT INTO milestone_archive (project_id, milestone_name, archived) VALUES (:p, :n, :a)")
                .param("p", project).param("n", name).param("a", archived).update();
    }

    private List<String> rows(String sql) {
        return jdbc.sql(sql).query((rs, n) -> {
            StringBuilder row = new StringBuilder();
            for (int c = 1; c <= rs.getMetaData().getColumnCount(); c++) {
                row.append(c == 1 ? "" : "|").append(rs.getString(c));
            }
            return row.toString();
        }).list();
    }

    private long count(String sql) {
        return jdbc.sql(sql).query(Long.class).single();
    }

    private boolean tableExists(String name) {
        return count("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = '" + schema
                + "' AND table_name = '" + name + "'") > 0;
    }

    private List<Integer> appliedVersions() {
        return jdbc.sql("SELECT version FROM schema_history WHERE outcome = 'SUCCEEDED' ORDER BY version")
                .query(Integer.class).list();
    }

    /** The V31 state as it is before the upgrade, to compare with the state after a refused run. */
    private List<String> legacyState() {
        return Stream.of(
                rows("SELECT project_id, id, name, description FROM project_version ORDER BY project_id, id, name"),
                rows("SELECT project_id, version_id, item_kind, item_id FROM project_version_item "
                        + "ORDER BY project_id, version_id, item_kind, item_id"),
                rows("SELECT project_id, milestone_name, archived FROM milestone_archive ORDER BY project_id, milestone_name"))
                .flatMap(List::stream).toList();
    }

    private static int backendOf(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement();
                ResultSet rs = statement.executeQuery("SELECT pg_backend_pid()")) {
            rs.next();
            return rs.getInt(1);
        }
    }

    private InfrastructureException refused(SchemaMigrator migrator) {
        return refused(migrator, Decision.NONE);
    }

    private InfrastructureException refused(SchemaMigrator migrator, Decision decision) {
        InfrastructureException refused = catchThrowableOfType(InfrastructureException.class,
                () -> migrator.migrate(decision));
        assertThat(refused).as("the run is refused").isNotNull();
        assertThat(refused.code()).isEqualTo(InfrastructureCode.SCHEMA_DATA_CONFLICT);
        return refused;
    }

    @Test
    @DisplayName("I0177-01: two projects with one version id each are both carried: the version V32 keeps keeps the id, the other gets a deterministic id of its own, and every link arrives in its project")
    void aVersionIdInTwoProjectsIsCarriedForBoth() {
        upTo(31).migrate();
        project("p1");
        project("p2");
        version("p1", "shared-id", "1.0", "first project");
        version("p2", "shared-id", "2.0", "second project");
        link("p1", "shared-id", "issue", "P1-I-0001");
        link("p2", "shared-id", "issue", "P2-I-0001");
        link("p2", "shared-id", "task", "P2-T-0001");
        String p2Id = ProjectVersionIdRepair.candidateId("p2", "shared-id", "2.0", 0);

        assertThat(upTo(33).migrate()).containsExactly(32, 33);

        assertThat(rows("SELECT project_id, id, name, description FROM milestone ORDER BY project_id, name")).containsExactly(
                "p1|shared-id|1.0|first project", "p2|" + p2Id + "|2.0|second project");
        assertThat(rows("SELECT project_id, milestone_id, item_kind, item_id FROM milestone_item "
                + "ORDER BY project_id, item_kind, item_id")).containsExactly("p1|shared-id|issue|P1-I-0001",
                "p2|" + p2Id + "|issue|P2-I-0001", "p2|" + p2Id + "|task|P2-T-0001");
        assertThat(p2Id).matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
    }

    @Test
    @DisplayName("I0177-05: one version id with two names in one project, and in a second project with two names again: every (project, name) becomes a milestone, the issue, spec and task links of the id reach every name of it in its project, a criterion link moves to the version of its milestone")
    void aVersionIdWithSeveralNamesIsCarriedForEveryName() {
        upTo(31).migrate();
        project("p1");
        project("p2");
        version("p1", "v-1", "1.0", null);
        version("p1", "v-1", "1.1", "second name");
        version("p2", "v-1", "2.0", null);
        version("p2", "v-1", "2.1", null);
        link("p1", "v-1", "issue", "P1-I-0001");
        link("p2", "v-1", "spec", "P2-S-0001");
        criterion("p1", "P1-C-1", "1.1", "G-1");
        link("p1", "v-1", "criterion", "P1-C-1");
        criterion("p2", "P2-C-1", "2.1", "G-1");
        link("p2", "v-1", "criterion", "P2-C-1");
        String p1Second = ProjectVersionIdRepair.candidateId("p1", "v-1", "1.1", 0);
        String p2First = ProjectVersionIdRepair.candidateId("p2", "v-1", "2.0", 0);
        String p2Second = ProjectVersionIdRepair.candidateId("p2", "v-1", "2.1", 0);

        assertThat(upTo(33).migrate()).containsExactly(32, 33);

        assertThat(rows("SELECT project_id, name, id, description FROM milestone ORDER BY project_id, name")).containsExactly(
                "p1|1.0|v-1|null", "p1|1.1|" + p1Second + "|second name", "p2|2.0|" + p2First + "|null",
                "p2|2.1|" + p2Second + "|null");
        assertThat(rows("SELECT project_id, milestone_id, item_kind, item_id FROM milestone_item "
                + "ORDER BY project_id, milestone_id, item_kind, item_id")).containsExactlyInAnyOrder(
                "p1|v-1|issue|P1-I-0001", "p1|" + p1Second + "|issue|P1-I-0001", "p2|" + p2First + "|spec|P2-S-0001",
                "p2|" + p2Second + "|spec|P2-S-0001");
        assertThat(rows("SELECT id, milestone_id FROM milestone_criterion ORDER BY id"))
                .containsExactly("P1-C-1|" + p1Second, "P2-C-1|" + p2Second);
    }

    @Test
    @DisplayName("I0177-06: a version name whose lowest id is held by another project is carried under its other id; a new id that a version already has is not given again (the next attempt is)")
    void aNameWhoseLowestIdIsSharedAndATakenCandidateAreCarried() {
        upTo(31).migrate();
        project("p1");
        project("p2");
        project("p3");
        version("p1", "a", "1.0", null);
        version("p2", "a", "2.0", null);
        version("p2", "b", "2.0", null);
        link("p2", "a", "issue", "P2-I-0001");
        link("p2", "b", "issue", "P2-I-0002");
        String taken = ProjectVersionIdRepair.candidateId("p2", "a", "2.0", 0);
        version("p3", taken, "3.0", null);
        String p2Id = ProjectVersionIdRepair.candidateId("p2", "a", "2.0", 1);

        assertThat(upTo(33).migrate()).containsExactly(32, 33);

        assertThat(rows("SELECT project_id, name FROM milestone ORDER BY project_id, name"))
                .containsExactly("p1|1.0", "p2|2.0", "p3|3.0");
        assertThat(rows("SELECT id FROM milestone WHERE project_id = 'p3'")).containsExactly(taken);
        assertThat(rows("SELECT item_id FROM milestone_item WHERE project_id = 'p2' ORDER BY item_id"))
                .containsExactly("P2-I-0001", "P2-I-0002");
        assertThat(rows("SELECT DISTINCT milestone_id FROM milestone_item WHERE project_id = 'p2'"))
                .containsExactly(p2Id.compareTo("b") < 0 ? p2Id : "b");
    }

    @Test
    @DisplayName("I0177-07: the new ids are undone with the attempt when another check refuses V32: SCHEMA_DATA_CONFLICT names only that check and the legacy rows are as they were")
    void theNewIdsAreUndoneWhenAnotherCheckRefusesV32() {
        upTo(31).migrate();
        project("p1");
        project("p2");
        version("p1", "shared-id", "1.0", null);
        version("p2", "shared-id", "2.0", null);
        link("p2", "shared-id", "issue", "P2-I-0001");
        link("p2", "v-missing", "issue", "P2-I-0002");
        List<String> before = legacyState();

        InfrastructureException refused = refused(upTo(33));

        assertThat(refused.args()).containsExactly("32", V32_FILE, "project_version_item.not_carried=1", "1");
        assertThat(appliedVersions()).hasSize(31);
        assertThat(legacyState()).isEqualTo(before);
    }

    @Test
    @DisplayName("I0177-08: a criterion link to a shared version id whose names are none of the criterion's milestone stays for the checks: the run stops with project_version_item.not_carried and nothing is changed")
    void aCriterionLinkOfNoNameOfItsIdStaysForTheChecks() {
        upTo(31).migrate();
        project("p1");
        project("p2");
        version("p1", "shared-id", "1.0", null);
        version("p2", "shared-id", "2.0", null);
        criterion("p2", "P2-C-1", "3.0", "G-1");
        link("p2", "shared-id", "criterion", "P2-C-1");
        List<String> before = legacyState();

        InfrastructureException refused = refused(upTo(33));

        assertThat(refused.args()).containsExactly("32", V32_FILE, "project_version_item.not_carried=1", "1");
        assertThat(legacyState()).isEqualTo(before);
    }

    static Stream<Arguments> rowsV32WouldNotCarry() {
        return Stream.of(
                Arguments.of("a version without id", List.of(
                        "INSERT INTO project_version (project_id, id, name) VALUES ('p1', NULL, 'unnamed id')"),
                        "project_version.incomplete=1"),
                Arguments.of("a version of a project that does not exist", List.of(
                        "INSERT INTO project_version (project_id, id, name) VALUES ('gone', 'v-9', '9.0')"),
                        "project_version.incomplete=1"),
                Arguments.of("a second description of one version name", List.of(
                        "INSERT INTO project_version (project_id, id, name, description) VALUES "
                                + "('p1', 'v-a', '1.0', 'kept'), ('p1', 'v-b', '1.0', 'other text')"),
                        "project_version.description_dropped=1"),
                Arguments.of("a link of a kind V32 does not carry", List.of(
                        "INSERT INTO project_version (project_id, id, name) VALUES ('p1', 'v-1', '1.0')",
                        "INSERT INTO project_version_item (project_id, version_id, item_kind, item_id) "
                                + "VALUES ('p1', 'v-1', 'deliverable', '42')"),
                        "project_version_item.not_carried=1"),
                Arguments.of("a link to a version that does not exist", List.of(
                        "INSERT INTO project_version_item (project_id, version_id, item_kind, item_id) "
                                + "VALUES ('p1', 'v-missing', 'issue', 'P1-I-0001')"),
                        "project_version_item.not_carried=1"),
                Arguments.of("a criterion linked to a version other than its own milestone", List.of(
                        "INSERT INTO project_version (project_id, id, name) VALUES ('p1', 'v-1', '1.0')",
                        "INSERT INTO milestone_criterion (id, id_key, project_id, milestone_name, code, state, version, "
                                + "created_by) VALUES ('P1-C-1', 'P1-C-1', 'p1', '2.0', 'G', 'UNKNOWN', 1, 'claude:a')",
                        "INSERT INTO project_version_item (project_id, version_id, item_kind, item_id) "
                                + "VALUES ('p1', 'v-1', 'criterion', 'P1-C-1')"),
                        "project_version_item.not_carried=1"),
                Arguments.of("an archive flag of a project that does not exist", List.of(
                        "INSERT INTO milestone_archive (project_id, milestone_name, archived) VALUES ('gone', '1.0', 1)"),
                        "milestone_archive.unknown_project=1"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("rowsV32WouldNotCarry")
    @DisplayName("I0177-02: every other row V32 would drop stops the upgrade before V32 with the check that found it; nothing is changed")
    void everyRowV32WouldDropStopsTheUpgrade(String label, List<String> statements, String check) {
        upTo(31).migrate();
        project("p1");
        statements.forEach(statement -> jdbc.sql(statement).update());
        List<String> before = legacyState();

        InfrastructureException refused = refused(upTo(33));

        assertThat(refused.args()).as(label).containsExactly("32", V32_FILE, check, check.substring(check.indexOf('=') + 1));
        assertThat(appliedVersions()).hasSize(31);
        assertThat(legacyState()).isEqualTo(before);
    }

    @Test
    @DisplayName("I0223-01: a row V32 would drop that another transaction writes while the upgrade starts is either seen by the data checks or waits for the attempt: the run stops with SCHEMA_DATA_CONFLICT, nothing is changed and the row is kept")
    void aRowWrittenWhileTheUpgradeStartsIsCheckedBeforeV32() throws Exception {
        upTo(31).migrate();
        project("p1");
        version("p1", "v-1", "1.0", null);
        criterion("p1", "P1-C-1", "2.0", "G-1");
        SchemaMigrator upgrade = upTo(33);
        Throwable outcome;
        try (Connection writer = pool.getConnection()) {
            writer.setAutoCommit(false);
            try (Statement statement = writer.createStatement()) {
                // a 12.x service links the criterion to a version other than its own milestone, and has not committed yet
                statement.executeUpdate("INSERT INTO project_version_item (project_id, version_id, item_kind, item_id) "
                        + "VALUES ('p1', 'v-1', 'criterion', 'P1-C-1')");
            }
            int writerBackend = backendOf(writer);
            Future<List<Integer>> run = Parallel.start(upgrade::migrate);
            LockWaits.awaitWaitingFor(jdbc, writerBackend);
            writer.commit();
            outcome = catchThrowable(() -> run.get(60, TimeUnit.SECONDS));
        }

        assertThat(outcome).as("the upgrade did not drop the row silently").isInstanceOf(ExecutionException.class);
        assertThat(outcome.getCause()).isInstanceOfSatisfying(InfrastructureException.class, refused -> {
            assertThat(refused.code()).isEqualTo(InfrastructureCode.SCHEMA_DATA_CONFLICT);
            assertThat(refused.args()).containsExactly("32", V32_FILE, "project_version_item.not_carried=1", "1");
        });
        assertThat(appliedVersions()).hasSize(31);
        assertThat(count("SELECT COUNT(*) FROM schema_history WHERE version = 32")).isZero();
        assertThat(rows("SELECT project_id, version_id, item_kind, item_id FROM project_version_item"))
                .containsExactly("p1|v-1|criterion|P1-C-1");
    }

    @Test
    @DisplayName("I0177-03: legacy data V32 can carry arrives whole: every version name of every project is a milestone, every carried link and status is there, and the data checks let the run through")
    void carriableLegacyDataArrivesWhole() {
        upTo(31).migrate();
        project("p1");
        project("p2");
        version("p1", "a1", "1.0", "first");
        version("p1", "a2", "2.0", null);
        version("p1", "a3", "2.0", null);
        version("p2", "b1", "1.0", "same name, other project");
        link("p1", "a1", "issue", "P1-I-0001");
        link("p1", "a1", "spec", "P1-S-0001");
        link("p1", "a3", "task", "P1-T-0001");
        link("p2", "b1", "issue", "P2-I-0001");
        link("p1", "a1", "issue", null);
        criterion("p1", "P1-C-1", "1.0", "G-1");
        link("p1", "a1", "criterion", "P1-C-1");
        criterion("p2", "P2-C-1", "3.0", "G-1");
        archive("p1", "2.0", 1);
        archive("p2", "old", 1);

        assertThat(upTo(33).migrate()).containsExactly(32, 33);

        assertThat(rows("SELECT project_id, id, name, description, status FROM milestone ORDER BY project_id, name"))
                .containsExactly("p1|a1|1.0|first|ACTIVE", "p1|a2|2.0|null|ARCHIVED",
                        "p2|b1|1.0|same name, other project|ACTIVE", "p2|ms:p2:3.0|3.0|null|ACTIVE",
                        "p2|ms:p2:old|old|null|ARCHIVED");
        assertThat(rows("SELECT project_id, milestone_id, item_kind, item_id FROM milestone_item "
                + "ORDER BY project_id, milestone_id, item_kind, item_id"))
                .containsExactly("p1|a1|issue|P1-I-0001", "p1|a1|spec|P1-S-0001", "p1|a2|task|P1-T-0001",
                        "p2|b1|issue|P2-I-0001");
        assertThat(rows("SELECT id, milestone_id FROM milestone_criterion ORDER BY id"))
                .containsExactly("P1-C-1|a1", "P2-C-1|ms:p2:3.0");
    }

    @Test
    @DisplayName("I0176-04: a 110-character version name and criterion milestone names with white space at an end or of white space only arrive unchanged through V32 and V33 (the name repair of migrate makes them addressable)")
    void carriedNamesArriveUnchanged() {
        upTo(31).migrate();
        project("p1");
        String longName = "n".repeat(110);
        version("p1", "v-long", longName, null);
        version("p1", "v-10", "1.0", null);
        criterion("p1", "P1-C-1", " 1.0", "G-1");
        criterion("p1", "P1-C-2", "1.0 ", "G-1");
        criterion("p1", "P1-C-3", "   ", "G-1");

        assertThat(upTo(33).migrate()).containsExactly(32, 33);

        assertThat(rows("SELECT id, name FROM milestone ORDER BY id")).containsExactly(
                "ms:p1:   |   ", "ms:p1: 1.0| 1.0", "ms:p1:1.0 |1.0 ", "v-10|1.0", "v-long|" + longName);
        assertThat(rows("SELECT id, milestone_id FROM milestone_criterion ORDER BY id"))
                .containsExactly("P1-C-1|ms:p1: 1.0", "P1-C-2|ms:p1:1.0 ", "P1-C-3|ms:p1:   ");
    }

    @Test
    @DisplayName("I0179-11: after V33 the database refuses a milestone link and a release criterion that name a milestone of another project (SQLState class 23); the same rows in the own project are accepted")
    void theDatabaseRefusesAMilestoneOfAnotherProject() {
        upTo(33).migrate();
        project("p1");
        project("p2");
        jdbc.sql("INSERT INTO milestone (id, project_id, name, status) VALUES ('m1', 'p1', '1.0', 'ACTIVE'), "
                + "('m2', 'p2', '1.0', 'ACTIVE')").update();
        jdbc.sql("INSERT INTO milestone_criterion (id, id_key, project_id, milestone_name, code, state, version, created_by, "
                + "milestone_id) VALUES ('P2-C-1', 'P2-C-1', 'p2', '1.0', 'G', 'UNKNOWN', 1, 'claude:a', 'm2')").update();

        assertClass23(() -> jdbc.sql("INSERT INTO milestone_item (project_id, milestone_id, item_kind, item_id) "
                + "VALUES ('p2', 'm1', 'issue', 'P2-I-0001')").update());
        assertClass23(() -> jdbc.sql("UPDATE milestone_criterion SET milestone_id = 'm1' WHERE id = 'P2-C-1'").update());

        jdbc.sql("INSERT INTO milestone_item (project_id, milestone_id, item_kind, item_id) "
                + "VALUES ('p2', 'm2', 'issue', 'P2-I-0001')").update();
        assertThat(count("SELECT COUNT(*) FROM milestone_item")).isEqualTo(1);
        assertThat(rows("SELECT milestone_id FROM milestone_criterion")).containsExactly("m2");
    }

    private static void assertClass23(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        Throwable thrown = catchThrowable(call);
        assertThat(thrown).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(((SQLException) NestedExceptionUtils.getMostSpecificCause(thrown)).getSQLState()).startsWith("23");
    }

    @Test
    @DisplayName("I0179-12: a V32 database that already holds a link or a criterion naming a milestone of another project stops before V33 with SCHEMA_DATA_CONFLICT; nothing is changed")
    void existingRowsOfAnotherProjectStopTheUpgrade() {
        upTo(32).migrate();
        project("p1");
        project("p2");
        jdbc.sql("INSERT INTO milestone (id, project_id, name, status) VALUES ('m1', 'p1', '1.0', 'ACTIVE')").update();
        jdbc.sql("INSERT INTO milestone_item (project_id, milestone_id, item_kind, item_id) "
                + "VALUES ('p2', 'm1', 'issue', 'P2-I-0001')").update();
        jdbc.sql("INSERT INTO milestone_criterion (id, id_key, project_id, milestone_name, code, state, version, created_by, "
                + "milestone_id) VALUES ('P2-C-1', 'P2-C-1', 'p2', '1.0', 'G', 'UNKNOWN', 1, 'claude:a', 'm1')").update();

        InfrastructureException refused = refused(upTo(33));

        assertThat(refused.args()).containsExactly("33", V33_FILE,
                "milestone_item.other_project=1, milestone_criterion.other_project=1", "2");
        assertThat(appliedVersions()).hasSize(32);
        assertThat(count("SELECT COUNT(*) FROM schema_history WHERE version = 33")).isZero();
        assertThat(count("SELECT COUNT(*) FROM milestone_item")).isEqualTo(1);
    }

    /** The history rows of the ledger, in order: what the decision on criterion version links wrote. */
    private List<String> historyRows() {
        return rows("SELECT id, occurred_at, author_id, login, actor_assurance, entity, entity_id, op, from_state, to_state, "
                + "changes, before_data, reason, project_id, owner_key, corrects_id, source_ref FROM history ORDER BY id");
    }

    private static String historyRow(long id, String criterion, HistoryOp op, String changes, String reason, String project) {
        return id + "|2026-12-04 09:00:00|user:owner|ledger_admin|DECLARED|CRITERION|" + criterion + "|" + op
                + "|null|null|" + changes + "|null|" + reason + "|" + project + "|null|null|null";
    }

    private static String unlinked(String versionId, String versionName) {
        return "{\"project_version\":[\"" + versionName + "\",null],\"project_version_id\":[\"" + versionId
                + "\",null],\"criterion_version_link\":[null,\"discard\"]}";
    }

    private static String kept(String versionId, String versionName) {
        return "{\"project_version\":[null,\"" + versionName + "\"],\"project_version_id\":[null,\"" + versionId
                + "\"],\"criterion_version_link\":[null,\"keep\"]}";
    }

    private long issuedHistoryIds() {
        return count("SELECT issued_no FROM id_counter WHERE name = 'HISTORY'");
    }

    /** Every history row reads back as the ledger reads it: the checks of a native row (author, reason, key) hold. */
    private void assertReadable() {
        jdbc.sql("SELECT id, author_id, login, entity, entity_id, op, changes, reason, operation_key, project_id FROM history")
                .query((rs, n) -> new HistoryEntry(rs.getLong(1), T0, ActorId.ofStored(rs.getString(2)), rs.getString(3),
                        ActorAssurance.DECLARED, HistoryEntity.valueOf(rs.getString(4)), rs.getString(5),
                        HistoryOp.valueOf(rs.getString(6)), null, null, JsonDocument.of(rs.getString(7)), null,
                        rs.getString(8), null, null, null, OperationKey.parse(rs.getString(9)), null, null, null,
                        rs.getString(10)))
                .list();
        assertThat(count("SELECT COUNT(DISTINCT operation_key) FROM history")).as("one operation key for the run").isOne();
    }

    /** A V31 project with three versions and a criterion of the second linked to the first and the third, once twice. */
    private void criterionLinkedToOtherVersions() {
        project("p1");
        version("p1", "v-1", "1.0", null);
        version("p1", "v-2", "2.0", null);
        version("p1", "v-3", "3.0", null);
        criterion("p1", "P1-C-1", "2.0", "G-1");
        link("p1", "v-1", "criterion", "P1-C-1");
        link("p1", "v-1", "criterion", "P1-C-1");
        link("p1", "v-3", "criterion", "P1-C-1");
        link("p1", "v-2", "criterion", "P1-C-1");
        link("p1", "v-1", "issue", "P1-I-0001");
    }

    @Test
    @DisplayName("I0221-01: without a decision a release criterion linked to a version other than its own milestone stops the upgrade before V32 as before: SCHEMA_DATA_CONFLICT with project_version_item.not_carried, nothing changed, no history row")
    void withoutADecisionACriterionLinkToAnotherVersionStopsTheUpgrade() {
        upTo(31).migrate();
        criterionLinkedToOtherVersions();
        List<String> before = legacyState();

        InfrastructureException refused = refused(upTo(33));

        assertThat(refused.args()).containsExactly("32", V32_FILE, "project_version_item.not_carried=3", "3");
        assertThat(appliedVersions()).hasSize(31);
        assertThat(legacyState()).isEqualTo(before);
        assertThat(historyRows()).isEmpty();
        assertThat(issuedHistoryIds()).isZero();
    }

    @Test
    @DisplayName("I0221-02: discard removes every release criterion link to another version and records each in one UNLINK history row of its criterion (version id and name, the decision, the owner through the admin channel, the reason, the project); the upgrade runs through V33 and the criterion stays in its own milestone")
    void discardRecordsAndRemovesEveryCriterionLinkToAnotherVersion() {
        upTo(31).migrate();
        criterionLinkedToOtherVersions();

        assertThat(upTo(33).migrate(Decision.DISCARD)).containsExactly(32, 33);

        assertThat(historyRows()).containsExactly(
                historyRow(1, "P1-C-1", HistoryOp.UNLINK, unlinked("v-1", "1.0"),
                        CriterionVersionLinkRepository.DISCARD_REASON, "p1"),
                historyRow(2, "P1-C-1", HistoryOp.UNLINK, unlinked("v-3", "3.0"),
                        CriterionVersionLinkRepository.DISCARD_REASON, "p1"));
        assertThat(issuedHistoryIds()).isEqualTo(2);
        assertReadable();
        assertThat(rows("SELECT id, milestone_id FROM milestone_criterion")).containsExactly("P1-C-1|v-2");
        assertThat(rows("SELECT project_id, milestone_id, item_kind, item_id FROM milestone_item"))
                .containsExactly("p1|v-1|issue|P1-I-0001");
    }

    @Test
    @DisplayName("I0221-03: when another check refuses V32 the decision is undone with the attempt: SCHEMA_DATA_CONFLICT names only that row, the criterion links are still there, no history row is left and no history id is used")
    void theDecisionIsUndoneWhenAnotherCheckRefusesV32() {
        upTo(31).migrate();
        criterionLinkedToOtherVersions();
        link("p1", "v-missing", "issue", "P1-I-0002");
        List<String> before = legacyState();

        InfrastructureException refused = refused(upTo(33), Decision.DISCARD);

        assertThat(refused.args()).containsExactly("32", V32_FILE, "project_version_item.not_carried=1", "1");
        assertThat(appliedVersions()).hasSize(31);
        assertThat(legacyState()).isEqualTo(before);
        assertThat(historyRows()).isEmpty();
        assertThat(issuedHistoryIds()).isZero();
    }

    @Test
    @DisplayName("I0221-04: keep records every release criterion link to another version in one LINK history row of its criterion with criterion_version_link=keep, the version id and name; the upgrade runs through V33, the criterion stays in its own milestone and the links go with the legacy tables")
    void keepRecordsEveryCriterionLinkToAnotherVersion() {
        upTo(31).migrate();
        criterionLinkedToOtherVersions();

        assertThat(upTo(33).migrate(Decision.KEEP)).containsExactly(32, 33);

        assertThat(historyRows()).containsExactly(
                historyRow(1, "P1-C-1", HistoryOp.LINK, kept("v-1", "1.0"), CriterionVersionLinkRepository.KEEP_REASON, "p1"),
                historyRow(2, "P1-C-1", HistoryOp.LINK, kept("v-3", "3.0"), CriterionVersionLinkRepository.KEEP_REASON, "p1"));
        assertReadable();
        assertThat(rows("SELECT id, milestone_id FROM milestone_criterion")).containsExactly("P1-C-1|v-2");
        assertThat(rows("SELECT project_id, milestone_id, item_kind, item_id FROM milestone_item"))
                .containsExactly("p1|v-1|issue|P1-I-0001");
    }

    @ParameterizedTest
    @EnumSource(value = Decision.class, names = {"DISCARD", "KEEP"})
    @DisplayName("I0221-05: with the repair of shared version ids: a criterion link to a version id that another project also holds, and one to a version id with two names in its project, none of them the criterion's milestone, are settled under the id 12.x stored with one row per name; the versions still get their ids and the criteria their milestones")
    void theDecisionSettlesTheLinksTheRepairLeaves(Decision decision) {
        upTo(31).migrate();
        project("p1");
        project("p2");
        version("p1", "shared-id", "1.0", null);
        version("p2", "shared-id", "2.0", null);
        version("p2", "v-m", "4.0", null);
        version("p2", "v-m", "4.1", null);
        criterion("p2", "P2-C-1", "3.0", "G-1");
        link("p2", "shared-id", "criterion", "P2-C-1");
        link("p2", "v-m", "criterion", "P2-C-1");
        link("p2", "shared-id", "issue", "P2-I-0001");
        boolean discard = decision == Decision.DISCARD;
        HistoryOp op = discard ? HistoryOp.UNLINK : HistoryOp.LINK;
        String reason = discard ? CriterionVersionLinkRepository.DISCARD_REASON : CriterionVersionLinkRepository.KEEP_REASON;
        String p2Id = ProjectVersionIdRepair.candidateId("p2", "shared-id", "2.0", 0);
        String second = ProjectVersionIdRepair.candidateId("p2", "v-m", "4.1", 0);

        assertThat(upTo(33).migrate(decision)).containsExactly(32, 33);

        assertThat(historyRows()).containsExactly(
                historyRow(1, "P2-C-1", op, discard ? unlinked("shared-id", "2.0") : kept("shared-id", "2.0"), reason, "p2"),
                historyRow(2, "P2-C-1", op, discard ? unlinked("v-m", "4.0") : kept("v-m", "4.0"), reason, "p2"),
                historyRow(3, "P2-C-1", op, discard ? unlinked("v-m", "4.1") : kept("v-m", "4.1"), reason, "p2"));
        assertReadable();
        assertThat(rows("SELECT project_id, name, id FROM milestone ORDER BY project_id, name")).containsExactly(
                "p1|1.0|shared-id", "p2|2.0|" + p2Id, "p2|3.0|ms:p2:3.0", "p2|4.0|v-m", "p2|4.1|" + second);
        assertThat(rows("SELECT project_id, milestone_id, item_kind, item_id FROM milestone_item"))
                .containsExactly("p2|" + p2Id + "|issue|P2-I-0001");
        assertThat(rows("SELECT id, milestone_id FROM milestone_criterion")).containsExactly("P2-C-1|ms:p2:3.0");
    }

    @Test
    @DisplayName("I0221-06: the decision is settled after the lock of the tables: a criterion link to another version that another transaction writes while the upgrade starts waits for the attempt to see it, and is recorded and removed instead of stopping the run")
    void aLinkWrittenWhileTheUpgradeStartsIsSettledByTheDecision() throws Exception {
        upTo(31).migrate();
        project("p1");
        version("p1", "v-1", "1.0", null);
        criterion("p1", "P1-C-1", "2.0", "G-1");
        SchemaMigrator upgrade = upTo(33);
        List<Integer> applied;
        try (Connection writer = pool.getConnection()) {
            writer.setAutoCommit(false);
            try (Statement statement = writer.createStatement()) {
                statement.executeUpdate("INSERT INTO project_version_item (project_id, version_id, item_kind, item_id) "
                        + "VALUES ('p1', 'v-1', 'criterion', 'P1-C-1')");
            }
            int writerBackend = backendOf(writer);
            Future<List<Integer>> run = Parallel.start(() -> upgrade.migrate(Decision.DISCARD));
            LockWaits.awaitWaitingFor(jdbc, writerBackend);
            writer.commit();
            applied = run.get(60, TimeUnit.SECONDS);
        }

        assertThat(applied).containsExactly(32, 33);
        assertThat(historyRows()).containsExactly(historyRow(1, "P1-C-1", HistoryOp.UNLINK, unlinked("v-1", "1.0"),
                CriterionVersionLinkRepository.DISCARD_REASON, "p1"));
    }

    @Test
    @DisplayName("I0221-09: a decision on a database without a criterion link to another version writes nothing: the upgrade runs as without it, no history row, no history id used")
    void aDecisionWithoutSuchLinksWritesNothing() {
        upTo(31).migrate();
        project("p1");
        version("p1", "v-1", "1.0", null);
        criterion("p1", "P1-C-1", "1.0", "G-1");
        link("p1", "v-1", "criterion", "P1-C-1");

        assertThat(upTo(33).migrate(Decision.KEEP)).containsExactly(32, 33);

        assertThat(historyRows()).isEmpty();
        assertThat(issuedHistoryIds()).isZero();
        assertThat(rows("SELECT id, milestone_id FROM milestone_criterion")).containsExactly("P1-C-1|v-1");
    }
}
