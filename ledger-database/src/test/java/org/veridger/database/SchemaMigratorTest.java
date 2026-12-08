// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.awaitility.Awaitility.await;

import com.zaxxer.hikari.HikariDataSource;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.database.repository.DatabaseEncodingRepository;
import org.veridger.database.repository.DatabaseEncodingRepository.EncodingProbe;
import org.veridger.database.repository.SchemaHistoryRepository;
import org.veridger.database.repository.SchemaHistoryRepository.Outcome;
import org.veridger.database.repository.SchemaHistoryRepository.Row;
import org.veridger.database.repository.SqlBuilder;
import org.veridger.database.schema.LedgerSchemaGuardConfiguration;
import org.veridger.database.schema.DatabaseEncoding;
import org.veridger.database.schema.MigrationFile;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.database.schema.SchemaMigrator;
import org.veridger.database.schema.SchemaProperties;
import org.veridger.database.schema.SchemaVerifier;
import org.veridger.database.support.Databases;
import org.veridger.database.support.LedgerDatabaseExtension;
import org.veridger.database.support.Parallel;
import org.veridger.database.support.TestClock;
import org.veridger.domain.value.Sha256;
import org.veridger.testing.database.TestDatabase;
import org.veridger.testing.database.TestSchema;
import org.veridger.testing.database.TestSchemaServices;
import org.springframework.beans.factory.BeanCreationException;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataAccessException;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DelegatingDataSource;

/** SCH-001 .. SCH-011, SCH-015, SCH-020, SCH-021, SCH-034: the schema runner on the PostgreSQL of the test PC, one schema per test. */
@ExtendWith(LedgerDatabaseExtension.class)
class SchemaMigratorTest {

    private static final Instant T0 = Instant.parse("2026-11-05T10:00:00Z");
    private static final String ONE = "CREATE TABLE t_one (id INTEGER NOT NULL, note VARCHAR(50), "
            + "CONSTRAINT pk_t_one PRIMARY KEY (id));\n";
    private static final String TWO = "CREATE TABLE t_two (id INTEGER NOT NULL, CONSTRAINT pk_t_two PRIMARY KEY (id));\n";
    private static final String THREE = "CREATE TABLE t_three (id INTEGER NOT NULL, "
            + "CONSTRAINT pk_t_three PRIMARY KEY (id));\n";
    private static final String FOUR = "CREATE TABLE t_four (id INTEGER NOT NULL, "
            + "CONSTRAINT pk_t_four PRIMARY KEY (id));\n";
    private static final String BROKEN_THREE = "CREATE TABLE t_half (id INTEGER NOT NULL);\n"
            + "INSERT INTO no_such_table (id) VALUES (1);\n";

    @TempDir
    Path temp;

    /** The data source of the schema of this test (every connection uses it); the schema is dropped with {@link Databases}. */
    private DataSource pool;
    private String schema;
    private Databases databases;
    private final TestClock clock = new TestClock(T0);
    private int directories;

    @BeforeEach
    void setUp(Databases fresh) {
        databases = fresh;
        TestSchema created = databases.newSchema();
        schema = created.name();
        pool = created.dataSource();
    }

    /** A directory of schema files, written as UTF-8 exactly as given. */
    private Path files(Map<String, String> content) {
        try {
            Path dir = Files.createDirectories(temp.resolve("d" + directories++));
            for (var entry : content.entrySet()) {
                Files.writeString(dir.resolve(entry.getKey()), entry.getValue(), StandardCharsets.UTF_8);
            }
            return dir;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private SchemaProperties props(Path dir, String schema) {
        return new SchemaProperties(dir.toUri().toString(), true, schema);
    }

    private SchemaMigrator migrator(Path dir) {
        return TestSchemaServices.migrator(pool, props(dir, null), clock);
    }

    private SchemaVerifier verifier(Path dir) {
        return TestSchemaServices.verifier(pool, props(dir, null));
    }

    private List<Row> history() {
        return TestSchemaServices.history(pool).rows();
    }

    private boolean tableExists(String name) {
        return JdbcClient.create(pool).sql("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = "
                + ":schema AND table_name = :name").param("schema", schema).param("name", name)
                .query(Integer.class).single() > 0;
    }

    private static Sha256 digest(String text) {
        return Sha256.ofText(text.replace("\r\n", "\n"));
    }

    /** The code of the failure is the contract: the call must fail with an InfrastructureException of exactly this code. */
    private static InfrastructureException refusedWith(org.assertj.core.api.ThrowableAssert.ThrowingCallable call,
            InfrastructureCode code) {
        InfrastructureException refused = catchThrowableOfType(InfrastructureException.class, call);
        assertThat(refused).as("an InfrastructureException is thrown").isNotNull();
        assertThat(refused.code()).isEqualTo(code);
        return refused;
    }

    private static Row succeeded(int version, int attempt, String file, String text, Instant at) {
        return new Row(version, attempt, file, digest(text), at, Outcome.SUCCEEDED);
    }

    private static Row failed(int version, int attempt, String file, String text, Instant at) {
        return new Row(version, attempt, file, digest(text), at, Outcome.FAILED);
    }

    private static String resource(String name) {
        try {
            return new ClassPathResource(name, SchemaMigratorTest.class.getClassLoader())
                    .getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @DisplayName("SCH-001: a fresh database gets every real file in order with its digest")
    @Test
    void sch001_aFreshDatabaseGetsEveryRealFileInOrderWithItsDigest() {
        SchemaMigrator real = TestSchemaServices.migrator(pool,
                new SchemaProperties(SchemaProperties.DEFAULT_LOCATION, true, null), clock);
        assertThat(real.migrate()).containsExactly(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 22, 23, 24, 25, 26, 27, 28, 29, 30, 31, 32, 33, 34, 35, 36, 37, 38, 39, 40, 41);
        assertThat(history()).isEqualTo(List.of(
                succeeded(1, 1, "V1__core_tables.sql", resource("db/V1__core_tables.sql"), T0),
                succeeded(2, 1, "V2__history_and_receipts.sql", resource("db/V2__history_and_receipts.sql"), T0),
                succeeded(3, 1, "V3__seed_codes.sql", resource("db/V3__seed_codes.sql"), T0),
                succeeded(4, 1, "V4__relation_direction.sql", resource("db/V4__relation_direction.sql"), T0),
                succeeded(5, 1, "V5__common_code_version.sql", resource("db/V5__common_code_version.sql"), T0),
                succeeded(6, 1, "V6__driver_audit_key.sql", resource("db/V6__driver_audit_key.sql"), T0),
                succeeded(7, 1, "V7__owner_passkey.sql", resource("db/V7__owner_passkey.sql"), T0),
                succeeded(8, 1, "V8__attachments.sql", resource("db/V8__attachments.sql"), T0),
                succeeded(9, 1, "V9__spec_parent_and_upload_gate.sql",
                        resource("db/V9__spec_parent_and_upload_gate.sql"), T0),
                succeeded(10, 1, "V10__deliverable_location_key.sql",
                        resource("db/V10__deliverable_location_key.sql"), T0),
                succeeded(11, 1, "V11__deliverable_location_key_non_empty.sql",
                        resource("db/V11__deliverable_location_key_non_empty.sql"), T0),
                succeeded(12, 1, "V12__performance_indexes.sql",
                        resource("db/V12__performance_indexes.sql"), T0),
                succeeded(13, 1, "V13__owner_passkey_counter.sql",
                        resource("db/V13__owner_passkey_counter.sql"), T0),
                succeeded(14, 1, "V14__project_display_name_and_date_indexes.sql",
                        resource("db/V14__project_display_name_and_date_indexes.sql"), T0),
                succeeded(15, 1, "V15__project_versions.sql", resource("db/V15__project_versions.sql"), T0),
                succeeded(16, 1, "V16__project_version_items.sql", resource("db/V16__project_version_items.sql"), T0),
                succeeded(17, 1, "V17__milestone_archive.sql", resource("db/V17__milestone_archive.sql"), T0),
                succeeded(18, 1, "V18__granular_session_grants.sql", resource("db/V18__granular_session_grants.sql"), T0),
                succeeded(19, 1, "V19__session_aliases.sql", resource("db/V19__session_aliases.sql"), T0),
                succeeded(20, 1, "V20__attachment_locations.sql", resource("db/V20__attachment_locations.sql"), T0),
                succeeded(21, 1, "V21__attachment_location_audit.sql", resource("db/V21__attachment_location_audit.sql"), T0),
                succeeded(22, 1, "V22__remove_legacy_issue_versions.sql",
                        resource("db/V22__remove_legacy_issue_versions.sql"), T0),
                succeeded(23, 1, "V23__ledger_sessions.sql", resource("db/V23__ledger_sessions.sql"), T0),
                succeeded(24, 1, "V24__remove_session_aliases.sql", resource("db/V24__remove_session_aliases.sql"), T0),
                succeeded(25, 1, "V25__attachment_manifest_limit.sql", resource("db/V25__attachment_manifest_limit.sql"), T0),
                succeeded(26, 1, "V26__host_keys.sql", resource("db/V26__host_keys.sql"), T0),
                succeeded(27, 1, "V27__upload_quota_counters.sql", resource("db/V27__upload_quota_counters.sql"), T0),
                succeeded(28, 1, "V28__history_owner_key.sql", resource("db/V28__history_owner_key.sql"), T0),
                succeeded(29, 1, "V29__project_active_and_history_index.sql",
                        resource("db/V29__project_active_and_history_index.sql"), T0),
                succeeded(30, 1, "V30__query_tuning_indexes_and_history_project.sql",
                        resource("db/V30__query_tuning_indexes_and_history_project.sql"), T0),
                succeeded(31, 1, "V31__admin_sessions.sql", resource("db/V31__admin_sessions.sql"), T0),
                succeeded(32, 1, "V32__unify_milestones.sql", resource("db/V32__unify_milestones.sql"), T0),
                succeeded(33, 1, "V33__milestone_project_keys.sql", resource("db/V33__milestone_project_keys.sql"), T0),
                succeeded(34, 1, "V34__admin_session_sign_in_binding.sql",
                        resource("db/V34__admin_session_sign_in_binding.sql"), T0),
                succeeded(35, 1, "V35__oauth_server.sql",
                        resource("db/V35__oauth_server.sql"), T0),
                succeeded(36, 1, "V36__milestone_order_and_criterion_keys.sql",
                        resource("db/V36__milestone_order_and_criterion_keys.sql"), T0),
                succeeded(37, 1, "V37__architecture_decision_records.sql",
                        resource("db/V37__architecture_decision_records.sql"), T0),
                succeeded(38, 1, "V38__verification_records.sql",
                        resource("db/V38__verification_records.sql"), T0),
                succeeded(39, 1, "V39__criterion_version_link_archive.sql",
                        resource("db/V39__criterion_version_link_archive.sql"), T0),
                succeeded(40, 1, "V40__verification_global_index.sql",
                        resource("db/V40__verification_global_index.sql"), T0),
                succeeded(41, 1, "V41__oauth_client_edit_audit.sql",
                        resource("db/V41__oauth_client_edit_audit.sql"), T0)));
        assertThat(tableExists("issue")).isTrue();
        assertThat(tableExists("spec")).isTrue();
        assertThat(tableExists("milestone")).isTrue();
        assertThat(tableExists("milestone_item")).isTrue();
        assertThat(tableExists("project_version")).isFalse();
        assertThat(tableExists("issue_project_version")).isFalse();
        assertThat(tableExists("project_version_item")).isFalse();
        assertThat(tableExists("milestone_archive")).isFalse();
        assertThat(tableExists("ledger_session")).isTrue();
        assertThat(tableExists("session_alias")).isFalse();
        JdbcClient jdbc = JdbcClient.create(pool);
        assertThat(jdbc.sql("""
                SELECT COUNT(*) FROM information_schema.table_constraints
                WHERE table_schema = :schema AND table_name IN ('project_version', 'project_version_item', 'milestone_archive')
                """).param("schema", schema).query(Long.class).single()).isZero();
        assertThat(jdbc.sql("""
                SELECT COUNT(*) FROM information_schema.columns
                WHERE table_schema = :schema AND table_name IN ('project_version', 'project_version_item', 'milestone_archive')
                  AND is_nullable = 'NO'
                """).param("schema", schema).query(Long.class).single()).isZero();
    }

    @Test
    @DisplayName("I0230-05: a V33 database with a token, an OpenID Connect and a passkey session family and a revoked one migrates to V34: every family keeps its row and has no credential binding, the revoked one keeps its reason, and the new reason SIGN_IN_CHANGED is accepted while an unknown reason is still refused; a full token digest fits, and the policy keeps its lifetime with no salt yet")
    void v33AdminSessionFamiliesMigrateWithoutABindingInV34() throws IOException {
        var shipped = MigrationFile.load(new PathMatchingResourcePatternResolver(), SchemaProperties.DEFAULT_LOCATION);
        Map<String, String> baseline = new LinkedHashMap<>();
        for (var file : shipped) {
            if (file.version() <= 33) {
                baseline.put(file.fileName(), file.text());
            }
        }
        migrator(files(baseline)).migrate();
        JdbcClient jdbc = JdbcClient.create(pool);
        java.sql.Timestamp ts = java.sql.Timestamp.from(T0);
        java.sql.Timestamp later = java.sql.Timestamp.from(T0.plusSeconds(86_400));
        jdbc.sql("""
                INSERT INTO admin_session_family (family_id, owner_identity, principal_name, sign_in_method, client_family,
                                                  client_hash, created_at, last_seen_at, expires_at, revoked_at, revoked_by,
                                                  revocation_reason)
                VALUES ('f-token', 'token:owner', 'owner', 'TOKEN', 'Chrome / Windows', :hash, :ts, :ts, :later, NULL, NULL, NULL),
                       ('f-oidc', 'oidc:https://idp#s', 'owner', 'OIDC', 'Chrome / Windows', :hash, :ts, :ts, :later, NULL, NULL, NULL),
                       ('f-passkey', 'passkey:owner', 'owner', 'PASSKEY', 'Chrome / Windows', :hash, :ts, :ts, :later, NULL, NULL, NULL),
                       ('f-revoked', 'passkey:owner', 'owner', 'PASSKEY', 'Chrome / Windows', :hash, :ts, :ts, :later, :ts, 'self', 'LOGOUT')
                """).param("hash", "0".repeat(64)).param("ts", ts).param("later", later).update();

        Map<String, String> withV34 = new LinkedHashMap<>(baseline);
        for (var file : shipped) {
            if (file.version() == 34) {
                withV34.put(file.fileName(), file.text());
            }
        }
        migrator(files(withV34)).migrate();

        assertThat(jdbc.sql("""
                SELECT family_id, sign_in_method, credential_binding, revocation_reason FROM admin_session_family
                WHERE family_id LIKE 'f-%' ORDER BY family_id
                """).query((rs, n) -> rs.getString(1) + ":" + rs.getString(2) + ":" + rs.getString(3) + ":"
                        + rs.getString(4)).list())
                .containsExactly("f-oidc:OIDC:null:null", "f-passkey:PASSKEY:null:null", "f-revoked:PASSKEY:null:LOGOUT",
                        "f-token:TOKEN:null:null");
        assertThat(jdbc.sql("""
                UPDATE admin_session_family SET revoked_at = :ts, revoked_by = 'system', revocation_reason = 'SIGN_IN_CHANGED'
                WHERE family_id = 'f-token'
                """).param("ts", ts).update()).isEqualTo(1);
        assertThatThrownBy(() -> jdbc.sql("""
                UPDATE admin_session_family SET revoked_at = :ts, revocation_reason = 'NOT_A_REASON' WHERE family_id = 'f-oidc'
                """).param("ts", ts).update()).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThat(jdbc.sql("UPDATE admin_session_family SET credential_binding = :b WHERE family_id = 'f-oidc'")
                .param("b", "pbkdf2-sha256$600000$" + "a".repeat(32) + "$" + "b".repeat(64)).update()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT credential_salt FROM admin_session_policy WHERE id = 1").query(String.class).optional())
                .as("the salt of the installation is made by the server, not by the migration").isEmpty();
        assertThat(jdbc.sql("SELECT ttl_minutes FROM admin_session_policy WHERE id = 1").query(Integer.class).single())
                .isEqualTo(1440);
    }

    @Test
    void v31DataMigratesCleanlyIntoUnifiedMilestonesInV32() throws IOException {
        var shipped = MigrationFile.load(new PathMatchingResourcePatternResolver(), SchemaProperties.DEFAULT_LOCATION);
        Map<String, String> baseline = new LinkedHashMap<>();
        for (var file : shipped) {
            if (file.version() <= 31) {
                baseline.put(file.fileName(), file.text());
            }
        }
        migrator(files(baseline)).migrate();
        JdbcClient jdbc = JdbcClient.create(pool);
        jdbc.sql("""
                INSERT INTO project (id, code, title, display_name, next_issue_no, version, created_by)
                VALUES ('pm', 'PM', 'Milestone Migration', 'Milestone Migration', 0, 1, 'user:owner')
                """).update();
        // the duplicate row of 1.0.0 has no description of its own: a different one is a row V32 would drop, and the data
        // checks refuse it before V32 (MilestoneMigrationIntegrityTest)
        jdbc.sql("""
                INSERT INTO project_version (id, project_id, name, description)
                VALUES ('pv-1', 'pm', '1.0.0', 'First version'),
                       ('pv-1-dup', 'pm', '1.0.0', NULL),
                       ('pv-arch', 'pm', '0.9.0', 'Archived version')
                """).update();
        jdbc.sql("""
                INSERT INTO milestone_archive (project_id, milestone_name, archived)
                VALUES ('pm', '0.9.0', 1), ('pm', 'legacy-arch', 1)
                """).update();
        jdbc.sql("""
                INSERT INTO issue (id, project_id, title, category, severity, status, symptom, root_cause, version,
                                   created_at, updated_at, created_by)
                VALUES ('PM-I-0001', 'pm', 'Issue 1', 'BUG', 'HIGH', 'OPEN', 'sym', 'cause', 1,
                        :ts, :ts, 'claude:a')
                """).param("ts", java.sql.Timestamp.from(T0)).update();
        jdbc.sql("""
                INSERT INTO project_version_item (project_id, version_id, item_kind, item_id)
                VALUES ('pm', 'pv-1', 'issue', 'PM-I-0001'),
                       ('pm', 'pv-1-dup', 'task', 'PM-T-0001'),
                       ('pm', 'pv-1', 'issue', NULL),
                       ('pm', 'pv-1', 'criterion', 'PM-C-0001')
                """).update();
        jdbc.sql("""
                INSERT INTO milestone_criterion (id, id_key, project_id, milestone_name, code, criterion_text, state,
                                                 version, created_by)
                VALUES ('PM-C-0001', 'PM-C-0001', 'pm', '1.0.0', 'G-1', 'gate 1', 'UNKNOWN', 1, 'claude:a'),
                       ('PM-C-0002', 'PM-C-0002', 'pm', 'orphan-ms', 'G-2', 'gate 2', 'UNKNOWN', 1, 'claude:a')
                """).update();
        jdbc.sql("""
                INSERT INTO session_grant (id, author_id, project_id, grant_scope, granted_by, granted_at, revoked_at,
                                           active_key)
                VALUES (101, 'claude:a', 'pm', 'VERSION_CREATE', 'user:owner', :ts, NULL, 'claude:a|pm|version_create'),
                       (102, 'claude:a', 'pm', 'VERSION_UPDATE', 'user:owner', :ts, NULL, 'claude:a|pm|version_update'),
                       (103, 'claude:b', 'pm', 'VERSION_UPDATE', 'user:owner', :ts, :ts, 'revoked:103')
                """).param("ts", java.sql.Timestamp.from(T0)).update();

        Map<String, String> withV32 = new LinkedHashMap<>(baseline);
        for (var file : shipped) {
            if (file.version() == 32) {
                withV32.put(file.fileName(), file.text());
            }
        }
        migrator(files(withV32)).migrate();

        assertThat(jdbc.sql("SELECT name, status FROM milestone WHERE project_id = 'pm' ORDER BY name")
                .query((rs, n) -> rs.getString(1) + ":" + rs.getString(2)).list())
                .containsExactlyInAnyOrder("0.9.0:ARCHIVED", "1.0.0:ACTIVE", "legacy-arch:ARCHIVED",
                        "orphan-ms:ACTIVE");
        assertThat(jdbc.sql("SELECT milestone_id, item_kind, item_id FROM milestone_item WHERE project_id = 'pm' ORDER BY item_kind")
                .query((rs, n) -> rs.getString(1) + ":" + rs.getString(2) + ":" + rs.getString(3)).list())
                .containsExactly("pv-1:issue:PM-I-0001", "pv-1:task:PM-T-0001");
        assertThat(jdbc.sql("SELECT milestone_id FROM milestone_criterion WHERE id = 'PM-C-0001'").query(String.class)
                .single()).isEqualTo("pv-1");
        assertThat(jdbc.sql("SELECT milestone_id FROM milestone_criterion WHERE id = 'PM-C-0002'").query(String.class)
                .single()).isEqualTo("ms:pm:orphan-ms");
        assertThat(jdbc.sql("SELECT grant_scope, active_key FROM session_grant WHERE id IN (101, 102, 103) ORDER BY id")
                .query((rs, n) -> rs.getString(1) + ":" + rs.getString(2)).list())
                .containsExactly(
                        "MILESTONE_CREATE:claude:a|pm|milestone_create",
                        "MILESTONE_UPDATE:claude:a|pm|milestone_update",
                        "MILESTONE_UPDATE:revoked:103");
        jdbc.sql("INSERT INTO owner_audit (id, occurred_at, actor, operation, subject) "
                + "VALUES (999, :ts, 'token:owner', 'MILESTONE_CLOSED', 'pm|1.0.0')")
                .param("ts", java.sql.Timestamp.from(T0)).update();
    }

    @Test
    void existingAliasesAndClosedGrantsMigrateToTheirFirstSession() throws IOException {
        var shipped = MigrationFile.load(new PathMatchingResourcePatternResolver(), SchemaProperties.DEFAULT_LOCATION);
        Map<String, String> baseline = new LinkedHashMap<>();
        for (var file : shipped) {
            if (file.version() <= 22) {
                baseline.put(file.fileName(), file.text());
            }
        }
        Path dir = files(baseline);
        migrator(dir).migrate();
        JdbcClient jdbc = JdbcClient.create(pool);
        jdbc.sql("INSERT INTO session_alias (author_id, alias) VALUES "
                + "('codex:closed', 'Archived colleague'), ('codex:alias-only', 'Named colleague')").update();
        jdbc.sql("""
                INSERT INTO project (id, code, title, display_name, next_issue_no, version, created_by)
                VALUES ('upgrade', 'UPGRADE', 'Upgrade', 'Upgrade', 0, 1, 'user:owner')
                """).update();
        jdbc.sql("""
                INSERT INTO session_grant (id, author_id, project_id, grant_scope, granted_by, granted_at, revoked_at, active_key)
                VALUES
                  (80, 'codex:closed', 'upgrade', 'ISSUE_CREATE', 'user:owner', :at, :at, 'revoked:80'),
                  (81, 'codex:active', 'upgrade', 'ISSUE_CREATE', 'user:owner', :at, NULL, 'codex:active|upgrade|issue_create')
                """).param("at", java.time.LocalDateTime.of(2026, 11, 1, 0, 0)).update();
        // the way an installation with a project came here: 14.2.2 (V35 and its mark) first, then this major version
        for (var file : shipped) {
            if (file.version() > 22 && file.version() <= 35) {
                Files.writeString(dir.resolve(file.fileName()), file.text());
            }
        }
        assertThat(migrator(dir).migrate()).containsExactly(23, 24, 25, 26, 27, 28, 29, 30, 31, 32, 33, 34, 35);
        // ... and the mark that the migrate of 14.2.2 leaves at V35
        TestSchemaServices.markAs1422(pool, Instant.parse("2026-12-07T09:00:00Z"));
        for (var file : shipped) {
            if (file.version() > 35) {
                Files.writeString(dir.resolve(file.fileName()), file.text());
            }
        }
        assertThat(migrator(dir).migrate()).containsExactly(36, 37, 38, 39, 40, 41);
        assertThat(jdbc.sql("SELECT author_id, session_no, alias, use_yn, del_yn FROM ledger_session ORDER BY author_id")
                .query().listOfRows()).satisfiesExactly(
                        row -> assertThat(row).containsEntry("author_id", "codex:active").containsEntry("use_yn", "Y")
                                .containsEntry("del_yn", "N").containsEntry("session_no", 1L).containsEntry("alias", null),
                        row -> assertThat(row).containsEntry("author_id", "codex:alias-only").containsEntry("use_yn", "N")
                                .containsEntry("alias", "Named colleague"),
                        row -> assertThat(row).containsEntry("author_id", "codex:closed").containsEntry("use_yn", "N")
                                .containsEntry("del_yn", "N").containsEntry("alias", "Archived colleague"));
        assertThat(jdbc.sql("SELECT session_no FROM session_grant ORDER BY id").query(Long.class).list())
                .containsExactly(1L, 1L);
        assertThat(tableExists("session_alias")).isFalse();
    }

    @Test
    void v14BackfillsProjectNamesFromCodesWithoutChangingExistingFields() throws IOException {
        var shipped = MigrationFile.load(new PathMatchingResourcePatternResolver(), SchemaProperties.DEFAULT_LOCATION);
        Map<String, String> throughV13 = new LinkedHashMap<>();
        for (var file : shipped) {
            if (file.version() <= 13) {
                throughV13.put(file.fileName(), file.text());
            }
        }
        Path dir = files(throughV13);
        migrator(dir).migrate();
        JdbcClient jdbc = JdbcClient.create(pool);
        jdbc.sql("INSERT INTO project (id, code, title, next_issue_no, version, created_by) "
                + "VALUES ('old', 'OLD', 'Original description', 7, 2, 'user:owner')").update();
        String v14 = "V14__project_display_name_and_date_indexes.sql";
        Files.writeString(dir.resolve(v14), resource("db/" + v14));
        assertThat(migrator(dir).migrate()).containsExactly(14);
        assertThat(jdbc.sql("SELECT code, title, display_name, next_issue_no, version FROM project WHERE id = 'old'")
                .query().singleRow()).containsEntry("code", "OLD").containsEntry("title", "Original description")
                .containsEntry("display_name", "OLD").containsEntry("next_issue_no", 7L).containsEntry("version", 2L);
    }

    /** T0014-08 (V27): the counters of the upload quota gate start at the sums of the rows of an existing database. */
    @Test
    @DisplayName("T0014-08: V27 starts the counters of the upload quota gate at the sums of the kept files and of the open uploads")
    void v27BackfillsTheQuotaCountersFromTheRowsOfAnExistingDatabase() throws IOException {
        var shipped = MigrationFile.load(new PathMatchingResourcePatternResolver(), SchemaProperties.DEFAULT_LOCATION);
        Map<String, String> throughV26 = new LinkedHashMap<>();
        for (var file : shipped) {
            if (file.version() <= 26) {
                throughV26.put(file.fileName(), file.text());
            }
        }
        Path dir = files(throughV26);
        migrator(dir).migrate();
        JdbcClient jdbc = JdbcClient.create(pool);
        jdbc.sql("INSERT INTO attachment_file (attachment_id, seq, file_name, media_type, size_bytes, content_sha256) VALUES "
                + "('a1', 0, 'a.txt', 'text/plain', 100, '" + "a".repeat(64) + "'), "
                + "('a1', 1, 'b.txt', 'text/plain', 250, '" + "b".repeat(64) + "'), "
                + "('a2', 0, 'c.txt', 'text/plain', 7, '" + "c".repeat(64) + "')").update();
        for (int i = 0; i < 3; i++) {
            String state = i < 2 ? "STAGING" : "COMPLETED";
            jdbc.sql("INSERT INTO upload_staging (id, attachment_id, seq, owner, operation_key, file_name, media_type, declared_size, "
                    + "declared_sha256, received_bytes, stored_bytes, next_sequence, storage_key, key_id, state, expires_at, "
                    + "created_at, updated_at) VALUES (:id, :id, 0, 'claude:a', :id, 'f.txt', 'text/plain', :size, :sha, 0, 0, 0, "
                    + ":key, 'k1', :state, :at, :at, :at)")
                    .param("id", "u" + i).param("size", 1000L * (i + 1)).param("sha", "d".repeat(64))
                    .param("key", String.valueOf(i).repeat(32)).param("state", state)
                    .param("at", java.time.LocalDateTime.of(2026, 11, 1, 0, 0)).update();
        }
        String v27 = "V27__upload_quota_counters.sql";
        Files.writeString(dir.resolve(v27), resource("db/" + v27));

        assertThat(migrator(dir).migrate()).containsExactly(27);

        assertThat(jdbc.sql("SELECT kept_bytes, staging_bytes FROM upload_quota_gate WHERE id = 1").query().singleRow())
                .as("kept: 100 + 250 + 7; open: 1000 + 2000, the finished row of 3000 is not counted")
                .containsEntry("kept_bytes", 357L).containsEntry("staging_bytes", 3000L);
    }

    /**
     * T0013B-01 (V28): a database that has history rows when the column owner_key arrives. The rows whose owner is certain get it
     * (the issue before the first |; the one spec or criterion id that is followed by | and an existing task, issue or spec; the one
     * target that has a deliverable of the key, also when the key was shortened to the column), the rows that two readings fit or
     * that name no existing entity stay NULL, and the rows of an entity itself have none.
     */
    @Test
    @DisplayName("T0013B-01: V28 stores the owner of the history rows of an existing database whose owner is certain and leaves the others NULL")
    void v28BackfillsTheOwnerOfTheHistoryRowsWhoseOwnerIsCertain() throws IOException {
        var shipped = MigrationFile.load(new PathMatchingResourcePatternResolver(), SchemaProperties.DEFAULT_LOCATION);
        Map<String, String> beforeV28 = new LinkedHashMap<>();
        for (var file : shipped) {
            if (file.version() < 28) {
                beforeV28.put(file.fileName(), file.text());
            }
        }
        Path dir = files(beforeV28);
        migrator(dir).migrate();
        JdbcClient jdbc = JdbcClient.create(pool);
        jdbc.sql("INSERT INTO project (id, code, title, display_name, next_issue_no, version, created_by) "
                + "VALUES ('p1', 'P1', 'One', 'One', 0, 1, 'user:owner')").update();
        for (String issue : List.of("P1-I-0001", "P1-I-0002")) {
            jdbc.sql("INSERT INTO issue (id, project_id, title, category, severity, status, version, created_at, "
                    + "updated_at, created_by) VALUES (:id, 'p1', 't', 'bug', 'minor', 'OPEN', 1, "
                    + "TIMESTAMP '2026-11-05 10:00:00', TIMESTAMP '2026-11-05 10:00:00', 'claude:a')")
                    .param("id", issue).update();
        }
        for (String spec : List.of("sa", "sx", "sx|ty", "sp", "sp|q", "sd", "sd@code_change:abc")) {
            jdbc.sql("INSERT INTO spec (id, id_key, project_id, title, status, version, created_at, updated_at, created_by) "
                    + "VALUES (:id, :key, 'p1', 't', 'DRAFT', 1, TIMESTAMP '2026-11-05 10:00:00', "
                    + "TIMESTAMP '2026-11-05 10:00:00', 'claude:a')")
                    .param("id", spec).param("key", spec.toUpperCase(Locale.ROOT)).update();
        }
        for (String task : List.of("ta", "ty|tz", "tz", "tk")) {
            jdbc.sql("INSERT INTO task (id, id_key, project_id, title, state, version, created_at, updated_at, created_by) "
                    + "VALUES (:id, :key, 'p1', 't', 'PLANNED', 1, TIMESTAMP '2026-11-05 10:00:00', "
                    + "TIMESTAMP '2026-11-05 10:00:00', 'claude:a')")
                    .param("id", task).param("key", task.toUpperCase(Locale.ROOT)).update();
        }
        jdbc.sql("INSERT INTO milestone_criterion (id, id_key, project_id, milestone_name, code, state, version, created_by) "
                + "VALUES ('ca', 'CA', 'p1', 'm', 'c1', 'PLANNED', 1, 'claude:a')").update();
        String longRef = "r".repeat(290);
        long deliverableId = 1;
        for (String[] d : new String[][] {{"SPEC", "sa", "code_change", "abc@def"}, {"SPEC", "sa", "code_change", longRef},
                {"TASK", "ta", "document", "r1"}, {"ISSUE", "P1-I-0001", "code_change", "i1"},
                {"SPEC", "sd", "code_change", "abc@document:r"}, {"SPEC", "sd@code_change:abc", "document", "r"}}) {
            jdbc.sql("INSERT INTO deliverable (id, target_entity, target_id, kind, deliverable_ref, summary, recorded_by, "
                    + "recorded_at, origin) VALUES (:id, :target, :targetId, :kind, :ref, 's', 'claude:a', "
                    + "TIMESTAMP '2026-11-05 10:00:00', 'NATIVE')")
                    .param("id", deliverableId++).param("target", d[0]).param("targetId", d[1]).param("kind", d[2])
                    .param("ref", d[3]).update();
        }
        String shortenedKey = ("spec:sa@code_change:" + longRef).substring(0, 235) + "#" + "f".repeat(64);
        assertThat(shortenedKey).hasSize(300);
        // entity, entity_id, the owner that V28 must store (null: none)
        String[][] rows = {
                {"ISSUE", "P1-I-0001", null}, {"SPEC", "sa", null},
                {"ISSUE_CASE", "P1-I-0001|1", "P1-I-0001"}, {"ISSUE_TASK", "P1-I-0001|ta", "P1-I-0001"},
                {"ISSUE_SPEC", "P1-I-0001|sa", "P1-I-0001"}, {"ISSUE_RELATION", "P1-I-0001|P1-I-0002|blocks", "P1-I-0001"},
                {"ISSUE_CASE", "P9-I-0009|1", null},
                {"SPEC_TASK", "sa|ta", "sa"}, {"SPEC_TASK", "sx|ty|tz", null}, {"SPEC_TASK", "sp|q|tk", "sp|q"},
                {"SPEC_TASK", "sa|nobody", null},
                {"CRITERION_LINK", "ca|ta", "ca"}, {"CRITERION_LINK", "ca|P1-I-0001", "ca"},
                {"CRITERION_LINK", "ca|sa", "ca"}, {"CRITERION_LINK", "ca|nobody", null},
                {"DELIVERABLE", "spec:sa@code_change:abc@def", "sa"}, {"DELIVERABLE", "spec:sa@code_change:abc@def", "sa"},
                {"DELIVERABLE", shortenedKey, "sa"}, {"DELIVERABLE", "task:ta@document:r1", "ta"},
                {"DELIVERABLE", "issue:P1-I-0001@code_change:i1", "P1-I-0001"},
                {"DELIVERABLE", "P1-I-0001@fix:legacy", "P1-I-0001"},
                {"DELIVERABLE", "spec:sd@code_change:abc@document:r", null},
                {"DELIVERABLE", "spec:nobody@code_change:x", null}, {"DELIVERABLE", "task:nobody@code_change:x", null}};
        long historyId = 1;
        for (String[] row : rows) {
            jdbc.sql("INSERT INTO history (id, occurred_at, author_id, login, actor_assurance, entity, entity_id, op, "
                    + "changes, reason, operation_key) VALUES (:id, TIMESTAMP '2026-11-05 10:00:00', 'claude:a', "
                    + "'ledger_author', 'DECLARED', :entity, :entityId, 'CREATE', '{}', 'seed', :key)")
                    .param("id", historyId).param("entity", row[0]).param("entityId", row[1])
                    .param("key", "k" + historyId).update();
            historyId++;
        }
        String v28 = "V28__history_owner_key.sql";
        Files.writeString(dir.resolve(v28), resource("db/" + v28));

        assertThat(migrator(dir).migrate()).containsExactly(28);

        List<String> stored = jdbc.sql("SELECT id, owner_key FROM history ORDER BY id")
                .query((rs, n) -> rs.getString("owner_key") == null ? "-" : rs.getString("owner_key")).list();
        assertThat(stored).containsExactly(Stream.of(rows).map(row -> row[2] == null ? "-" : row[2]).toArray(String[]::new));
        jdbc.sql("INSERT INTO history (id, occurred_at, author_id, login, actor_assurance, entity, entity_id, op, changes, "
                + "reason, operation_key, owner_key) VALUES (900, TIMESTAMP '2026-11-05 10:00:00', 'claude:a', "
                + "'ledger_author', 'DECLARED', 'SPEC_TASK', 'sa|tk', 'CREATE', '{}', 'seed', 'k900', 'sa')").update();
        assertThat(jdbc.sql("SELECT owner_key FROM history WHERE id = 900").query(String.class).single()).isEqualTo("sa");
    }

    @Test
    @DisplayName("V30 backfills history.project_id for direct and owner-keyed rows and leaves unkeyed or missing rows NULL")
    void v30BackfillsProjectIdOnHistoryRowsAndCreatesIndexes() throws IOException {
        var shipped = MigrationFile.load(new PathMatchingResourcePatternResolver(), SchemaProperties.DEFAULT_LOCATION);
        Map<String, String> beforeV30 = new LinkedHashMap<>();
        for (var file : shipped) {
            if (file.version() < 30) {
                beforeV30.put(file.fileName(), file.text());
            }
        }
        Path dir = files(beforeV30);
        migrator(dir).migrate();
        JdbcClient jdbc = JdbcClient.create(pool);
        jdbc.sql("INSERT INTO project (id, code, title, display_name, next_issue_no, version, created_by) VALUES "
                + "('p1', 'P1', 'One', 'One', 0, 1, 'user:owner'), "
                + "('p2', 'P2', 'Two', 'Two', 0, 1, 'user:owner')").update();
        jdbc.sql("INSERT INTO issue (id, project_id, title, category, severity, status, version, created_at, "
                + "updated_at, created_by) VALUES ('P1-I-1', 'p1', 't', 'bug', 'minor', 'OPEN', 1, "
                + "TIMESTAMP '2026-11-05 10:00:00', TIMESTAMP '2026-11-05 10:00:00', 'claude:a')").update();
        jdbc.sql("INSERT INTO spec (id, id_key, project_id, title, status, version, created_at, updated_at, created_by) "
                + "VALUES ('sp2', 'SP2', 'p2', 't', 'DRAFT', 1, TIMESTAMP '2026-11-05 10:00:00', "
                + "TIMESTAMP '2026-11-05 10:00:00', 'claude:a')").update();
        jdbc.sql("INSERT INTO task (id, id_key, project_id, title, state, version, created_at, updated_at, created_by) "
                + "VALUES ('tk1', 'TK1', 'p1', 't', 'PLANNED', 1, TIMESTAMP '2026-11-05 10:00:00', "
                + "TIMESTAMP '2026-11-05 10:00:00', 'claude:a')").update();
        jdbc.sql("INSERT INTO milestone_criterion (id, id_key, project_id, milestone_name, code, state, version, created_by) "
                + "VALUES ('cr2', 'CR2', 'p2', 'm', 'c1', 'PLANNED', 1, 'claude:a')").update();
        String[][] rows = {
                {"ISSUE", "P1-I-1", null, "p1"},
                {"SPEC", "sp2", null, "p2"},
                {"TASK", "tk1", null, "p1"},
                {"CRITERION", "cr2", null, "p2"},
                {"ISSUE_CASE", "P1-I-1|1", "P1-I-1", "p1"},
                {"ISSUE_TASK", "P1-I-1|tk1", "P1-I-1", "p1"},
                {"ISSUE_SPEC", "P1-I-1|sp2", "P1-I-1", "p1"},
                {"ISSUE_RELATION", "P1-I-1|P1-I-2|blocks", "P1-I-1", "p1"},
                {"SPEC_TASK", "sp2|tk1", "sp2", "p2"},
                {"CRITERION_LINK", "cr2|tk1", "cr2", "p2"},
                {"DELIVERABLE", "issue:P1-I-1@code_change:a", "P1-I-1", "p1"},
                {"DELIVERABLE", "spec:sp2@code_change:b", "sp2", "p2"},
                {"DELIVERABLE", "task:tk1@code_change:c", "tk1", "p1"},
                {"SPEC_TASK", "sp2|tk1", null, "-"},
                {"DELIVERABLE", "spec:nobody@code_change:x", "nobody", "-"},
                {"ISSUE", "GHOST-I-9", null, "-"}
        };
        long historyId = 1;
        for (String[] row : rows) {
            jdbc.sql("INSERT INTO history (id, occurred_at, author_id, login, actor_assurance, entity, entity_id, op, "
                    + "changes, reason, operation_key, owner_key) VALUES (:id, TIMESTAMP '2026-11-05 10:00:00', "
                    + "'claude:a', 'ledger_author', 'DECLARED', :entity, :entityId, 'CREATE', '{}', 'seed', :key, :owner)")
                    .param("id", historyId).param("entity", row[0]).param("entityId", row[1])
                    .param("key", "k" + historyId).param("owner", row[2]).update();
            historyId++;
        }
        String v30 = "V30__query_tuning_indexes_and_history_project.sql";
        Files.writeString(dir.resolve(v30), resource("db/" + v30));

        assertThat(migrator(dir).migrate()).containsExactly(30);

        List<String> stored = jdbc.sql("SELECT id, project_id FROM history ORDER BY id")
                .query((rs, n) -> rs.getString("project_id") == null ? "-" : rs.getString("project_id")).list();
        assertThat(stored).containsExactly(Stream.of(rows).map(r -> r[3]).toArray(String[]::new));
    }

    /** RUN-004: the declaration that the dialect of SqlBuilder gives for the placeholder on the test PostgreSQL holds a long text. */
    @DisplayName("RUN-004: the long text type of the dialect holds a long text")
    @Test
    void run004_theLongTextTypeOfTheDialectHoldsALongText() {
        String type = new SqlBuilder(pool).longTextType();
        JdbcClient jdbc = JdbcClient.create(pool);
        jdbc.sql("CREATE TABLE t_long (id INTEGER NOT NULL, body " + type + ", CONSTRAINT pk_t_long PRIMARY KEY (id))").update();
        // 40000 characters of mixed Korean and ASCII text
        String text = "긴 text 글 ".repeat(5_715).substring(0, 40_000);
        assertThat(text).hasSize(40_000);
        assertThat(type).as("the declaration of the PostgreSQL dialect").isEqualTo("TEXT");

        jdbc.sql("INSERT INTO t_long (id, body) VALUES (1, :body)").param("body", text).update();

        assertThat(jdbc.sql("SELECT body FROM t_long WHERE id = 1").query(String.class).single()).isEqualTo(text);
        jdbc.sql("DROP TABLE t_long").update();
        // and the files are applied with it: the placeholder is gone from the DDL that ran, and a long text fits the real columns
        Path dir = files(Map.of("V1__long.sql", "CREATE TABLE t_files (id INTEGER NOT NULL, body ${long_text}, "
                + "CONSTRAINT pk_t_files PRIMARY KEY (id));\n"));
        assertThat(migrator(dir).migrate()).containsExactly(1);
        jdbc.sql("INSERT INTO t_files (id, body) VALUES (1, :body)").param("body", text).update();
        assertThat(jdbc.sql("SELECT LENGTH(body) FROM t_files WHERE id = 1").query(Integer.class).single()).isEqualTo(40_000);
        jdbc.sql("INSERT INTO t_files (id, body) VALUES (2, :body)").param("body", text).update();
        assertThat(jdbc.sql("SELECT body FROM t_files WHERE id = 2").query(String.class).single()).isEqualTo(text);
    }

    /**
     * RUN-022: the dialect is asked before any statement that changes the database. The builder of the migrator reports a product
     * that has no dialect (the database itself is the test PostgreSQL), and the migrator names a schema to create: it is refused with
     * DATABASE_PRODUCT_UNSUPPORTED and neither that schema nor the history table exists afterwards.
     */
    @DisplayName("RUN-022: a product without a dialect is refused before any schema or table is made")
    @Test
    void run022_aProductWithoutADialectIsRefusedBeforeAnySchemaOrTableIsMade() throws SQLException {
        DataSource derby = org.mockito.Mockito.mock(DataSource.class);
        Connection connection = org.mockito.Mockito.mock(Connection.class);
        java.sql.DatabaseMetaData metaData = org.mockito.Mockito.mock(java.sql.DatabaseMetaData.class);
        org.mockito.Mockito.when(derby.getConnection()).thenReturn(connection);
        org.mockito.Mockito.when(connection.getMetaData()).thenReturn(metaData);
        org.mockito.Mockito.when(metaData.getDatabaseProductName()).thenReturn("Apache Derby");
        Path dir = files(Map.of("V1__one.sql", ONE));
        String named = "lt4_no_dialect";
        SchemaMigrator refusing = TestSchemaServices.migrator(pool, props(dir, named), clock, new SqlBuilder(derby));

        refusedWith(refusing::migrate, InfrastructureCode.DATABASE_PRODUCT_UNSUPPORTED);

        SchemaHistoryRepository repository = TestSchemaServices.history(pool);
        assertThat(repository.schemaExists(named)).as("the named schema is not created").isFalse();
        assertThat(repository.tableExists()).as("the history table is not created").isFalse();
    }

    @DisplayName("SCH-002: a second run does nothing")
    @Test
    void sch002_aSecondRunDoesNothing() {
        Path dir = files(Map.of("V1__one.sql", ONE, "V2__two.sql", TWO));
        assertThat(migrator(dir).migrate()).containsExactly(1, 2);
        List<Row> before = history();
        assertThat(migrator(dir).migrate()).isEmpty();
        assertThat(history()).isEqualTo(before);
        verifier(dir).verify();
    }

    /**
     * RUN-011: one attempt is one transaction that starts with its own row (FAILED, the claim) and ends by turning that one row to
     * SUCCEEDED. The file reads the history from inside its own transaction: it sees its claim as FAILED, and the version before it
     * already SUCCEEDED; after the commit both are SUCCEEDED, and no other row was touched.
     */
    @Test
    void run011_theFirstStatementClaimsTheAttemptAndTheLastOneTurnsThatRowToSucceeded() {
        String seeing = "CREATE TABLE t_seen (version BIGINT NOT NULL, attempt INTEGER NOT NULL, outcome VARCHAR(10) NOT NULL, "
                + "rows_now INTEGER NOT NULL);\n"
                + "INSERT INTO t_seen (version, attempt, outcome, rows_now) SELECT version, attempt, outcome, "
                + "(SELECT COUNT(*) FROM schema_history) FROM schema_history WHERE version = 2;\n";
        Path dir = files(Map.of("V1__one.sql", ONE, "V2__seeing.sql", seeing));

        assertThat(migrator(dir).migrate()).containsExactly(1, 2);

        assertThat(JdbcClient.create(pool).sql("SELECT version || ':' || attempt || ':' || outcome || ':' || rows_now FROM t_seen")
                .query(String.class).list()).as("seen by V2 itself: its own row FAILED, two rows in all").containsExactly("2:1:FAILED:2");
        assertThat(history()).isEqualTo(List.of(succeeded(1, 1, "V1__one.sql", ONE, T0),
                succeeded(2, 1, "V2__seeing.sql", seeing, T0)));
    }

    /**
     * RUN-012 (SCH-009): the same version by two runners at once. The first runner is held inside its file (its claim is taken and
     * not committed) by a lock the test holds; the second then claims the same (version, attempt) and waits for the first in the
     * database. Both waits are seen in the lock-wait view of the database ({@code pg_blocking_pids}, which names the holder's
     * backend), with a deadline that fails the test; nothing sleeps. When the lock is released the first commits, the second gets
     * the duplicate key, reads the history once, finds the version SUCCEEDED with its digest and skips it.
     */
    @Test
    void run012_twoRunnersOnTheSameVersionTheSecondWaitsInTheDatabaseAndSkips() throws Exception {
        JdbcClient jdbc = JdbcClient.create(pool);
        jdbc.sql("CREATE TABLE t_gate (id INTEGER NOT NULL)").update();
        String gated = "SELECT COUNT(*) FROM t_gate;\n" + ONE;
        Path dir = files(Map.of("V1__one.sql", gated));
        try (Connection holder = pool.getConnection()) {
            holder.setAutoCommit(false);
            try (Statement lock = holder.createStatement()) {
                lock.execute("LOCK TABLE t_gate IN ACCESS EXCLUSIVE MODE");
            }
            int holderBackend = backendOf(holder);
            try {
                Future<List<Integer>> first = Parallel.start(() -> migrator(dir).migrate());
                int firstBackend = awaitBackendBlockedBy(jdbc, holderBackend);
                Future<List<Integer>> second = Parallel.start(() -> migrator(dir).migrate());
                awaitBackendBlockedBy(jdbc, firstBackend);

                holder.commit();

                assertThat(first.get(60, TimeUnit.SECONDS)).as("the first runner applied V1").containsExactly(1);
                assertThat(second.get(60, TimeUnit.SECONDS)).as("the second runner applied nothing").isEmpty();
            } finally {
                holder.rollback();
            }
        }
        assertThat(history()).as("exactly one row, SUCCEEDED").isEqualTo(List.of(succeeded(1, 1, "V1__one.sql", gated, T0)));
        assertThat(tableExists("t_one")).isTrue();
    }

    /**
     * MCR-01: a second runner reaches a file with data checks (the shipped V32) while the first runner is inside that file. The
     * first is held by a lock the test holds on a table that V32 changes late ({@code session_grant}), after it has taken
     * {@code milestone_criterion} exclusively and before it drops {@code project_version_item}; the checks of V32 read both. The
     * second runner must wait for the claim of the attempt (a transaction lock), not for a table of the file while it holds
     * another one: when the first goes on, the two end without a deadlock, every version is applied once by one of them and the
     * history holds one SUCCEEDED row per version.
     */
    @DisplayName("MCR-01: a second runner that reaches a file with data checks while the first runner is inside it waits for the claim, then skips the file; no deadlock")
    @Test
    void mcr01_theDataChecksOfASecondRunnerWaitForTheClaimOfTheFirst() throws Exception {
        List<MigrationFile> shipped = shippedFiles();
        Map<String, String> throughV31 = new LinkedHashMap<>();
        Map<String, String> all = new LinkedHashMap<>();
        for (MigrationFile file : shipped) {
            if (file.version() <= 31) {
                throughV31.put(file.fileName(), file.text());
            }
            all.put(file.fileName(), file.text());
        }
        migrator(files(throughV31)).migrate();
        Path dir = files(all);
        List<Integer> pending = shipped.stream().map(MigrationFile::version).filter(v -> v > 31).toList();
        JdbcClient jdbc = JdbcClient.create(pool);
        String secondWaitsFor;
        List<Integer> first;
        List<Integer> second;
        try (Connection holder = pool.getConnection()) {
            holder.setAutoCommit(false);
            try (Statement lock = holder.createStatement()) {
                lock.execute("LOCK TABLE session_grant IN ACCESS SHARE MODE");
            }
            int holderBackend = backendOf(holder);
            try {
                Future<List<Integer>> firstRun = Parallel.start(() -> migrator(dir).migrate());
                int firstBackend = awaitBackendBlockedBy(jdbc, holderBackend);
                assertThat(grantedModesOn(jdbc, firstBackend, "milestone_criterion"))
                        .as("the first runner is inside V32: it holds milestone_criterion exclusively")
                        .contains("AccessExclusiveLock");
                assertThat(grantedModesOn(jdbc, firstBackend, "project_version_item"))
                        .as("and has not dropped project_version_item yet").doesNotContain("AccessExclusiveLock");
                Future<List<Integer>> secondRun = Parallel.start(() -> migrator(dir).migrate());
                int secondBackend = awaitBackendBlockedBy(jdbc, firstBackend);
                secondWaitsFor = awaitedLockOf(jdbc, secondBackend);

                holder.commit();

                first = firstRun.get(60, TimeUnit.SECONDS);
                second = secondRun.get(60, TimeUnit.SECONDS);
            } finally {
                holder.rollback();
            }
        }
        assertThat(secondWaitsFor).as("the second runner waits for the claim of the first, not for a table of the file")
                .isEqualTo("transactionid");
        assertThat(first).as("the first runner applied V32").startsWith(32);
        assertThat(Stream.concat(first.stream(), second.stream()).sorted().toList())
                .as("each pending version is applied once, by one of the two").isEqualTo(pending);
        assertThat(history()).as("one row per version: attempt 1, SUCCEEDED")
                .allMatch(r -> r.attempt() == 1 && r.outcome() == Outcome.SUCCEEDED);
        assertThat(history().stream().map(Row::version)).containsExactlyElementsOf(
                shipped.stream().map(MigrationFile::version).toList());
        assertThat(tableExists("project_version_item")).isFalse();
        assertThat(tableExists("milestone")).isTrue();
    }

    /** The lock modes that {@code backend} holds on the table {@code table} (of any schema; the backend works in one). */
    private static List<String> grantedModesOn(JdbcClient jdbc, int backend, String table) {
        return jdbc.sql("SELECT l.mode FROM pg_locks l JOIN pg_class c ON c.oid = l.relation "
                + "WHERE l.pid = :pid AND l.granted AND c.relname = :table").param("pid", backend).param("table", table)
                .query(String.class).list();
    }

    /** The kind of the lock that {@code backend} waits for, with the table when it is one ({@code relation:<name>}). */
    private static String awaitedLockOf(JdbcClient jdbc, int backend) {
        return jdbc.sql("SELECT l.locktype || COALESCE(':' || c.relname, '') FROM pg_locks l "
                + "LEFT JOIN pg_class c ON c.oid = l.relation WHERE l.pid = :pid AND NOT l.granted")
                .param("pid", backend).query(String.class).single();
    }

    private static int backendOf(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement(); ResultSet rs = statement.executeQuery("SELECT pg_backend_pid()")) {
            rs.next();
            return rs.getInt(1);
        }
    }

    /** The backends that wait for a lock that the backend {@code holder} holds (the lock-wait view of PostgreSQL). */
    private static List<Integer> backendsBlockedBy(JdbcClient jdbc, int holder) {
        return jdbc.sql("SELECT pid FROM pg_stat_activity WHERE wait_event_type = 'Lock' AND :holder = ANY (pg_blocking_pids(pid))")
                .param("holder", holder).query(Integer.class).list();
    }

    /** Returns the backend that waits for {@code holder}; fails when none does by the deadline. */
    private static int awaitBackendBlockedBy(JdbcClient jdbc, int holder) {
        await().atMost(Duration.ofSeconds(30)).pollInterval(Duration.ofMillis(10))
                .until(() -> !backendsBlockedBy(jdbc, holder).isEmpty());
        return backendsBlockedBy(jdbc, holder).getFirst();
    }

    /**
     * RUN-013 (SCH-003, SCH-021): a changed applied file stops the run before anything is applied, and adds no row to the history (the
     * change of a file is not an attempt). The history stays as it was, so the original files are still intact.
     */
    @DisplayName("SCH-003 / SCH-021: a changed file stops before anything is applied and adds no row")
    @Test
    void sch003_021_run013_aChangedFileStopsBeforeAnythingIsAppliedAndAddsNoRow() {
        Path original = files(Map.of("V1__one.sql", ONE, "V2__two.sql", TWO, "V3__three.sql", THREE));
        String editedTwo = TWO + "-- edited\n";
        Path edited = files(Map.of("V1__one.sql", ONE, "V2__two.sql", editedTwo, "V3__three.sql", THREE, "V4__four.sql", FOUR));
        migrator(original).migrate();
        List<Row> before = history();

        InfrastructureException mismatch = refusedWith(() -> migrator(edited).migrate(),
                InfrastructureCode.SCHEMA_DIGEST_MISMATCH);

        assertThat(mismatch.args()).containsExactly("2", "V2__two.sql", digest(TWO).hex(), digest(editedTwo).hex());
        assertThat(history()).as("no row is added").isEqualTo(before);
        assertThat(tableExists("t_four")).as("the pending V4 was not applied").isFalse();
        refusedWith(() -> verifier(edited).verify(), InfrastructureCode.SCHEMA_DIGEST_MISMATCH);
        verifier(original).verify();
        // and again: still refused, still no row
        refusedWith(() -> migrator(edited).migrate(), InfrastructureCode.SCHEMA_DIGEST_MISMATCH);
        assertThat(history()).isEqualTo(before);
        assertThat(tableExists("t_two")).isTrue();
    }

    /**
     * RUN-015 (SCH-004, SCH-005, SCH-020): a failed file leaves a FAILED row of its attempt; the next run uses the next attempt for
     * the same version and keeps the earlier rows: attempt 1 and 2 stay FAILED, attempt 3 is SUCCEEDED.
     */
    @DisplayName("SCH-004 / SCH-005 / SCH-020: a failed file is retried with the next attempt and every attempt is kept")
    @Test
    void sch004_005_020_run015_aFailedFileIsRetriedWithTheNextAttemptAndEveryAttemptIsKept() {
        Path broken = files(Map.of("V1__one.sql", ONE, "V2__two.sql", TWO, "V3__three.sql", BROKEN_THREE,
                "V4__four.sql", FOUR));
        InfrastructureException failure = refusedWith(() -> migrator(broken).migrate(),
                InfrastructureCode.SCHEMA_MIGRATION_FAILED);
        assertThat(failure.args()).containsExactly("3", "V3__three.sql");
        assertThat(failure.getCause()).as("the database failure is the cause").isNotNull();
        assertThat(history()).isEqualTo(List.of(succeeded(1, 1, "V1__one.sql", ONE, T0),
                succeeded(2, 1, "V2__two.sql", TWO, T0), failed(3, 1, "V3__three.sql", BROKEN_THREE, T0)));
        assertThat(tableExists("t_four")).as("V4 waits for V3").isFalse();
        // PostgreSQL has transactional DDL: the whole file is rolled back, the statement that ran before the failure is gone
        assertThat(tableExists("t_half")).as("no partial V3 objects (transactional DDL)").isFalse();
        refusedWith(() -> verifier(broken).verify(), InfrastructureCode.SCHEMA_RECORDED_FAILED);
        // a second try without a fix is attempt 2: a new row, the first one is kept
        refusedWith(() -> migrator(broken).migrate(), InfrastructureCode.SCHEMA_MIGRATION_FAILED);
        assertThat(history().stream().filter(r -> r.version() == 3).toList()).isEqualTo(List.of(
                failed(3, 1, "V3__three.sql", BROKEN_THREE, T0), failed(3, 2, "V3__three.sql", BROKEN_THREE, T0)));
        // after the fix V3 and V4 apply: attempt 3
        Path fixed = files(Map.of("V1__one.sql", ONE, "V2__two.sql", TWO, "V3__three.sql", THREE, "V4__four.sql",
                FOUR));
        clock.set(T0.plusSeconds(60));
        assertThat(migrator(fixed).migrate()).containsExactly(3, 4);
        assertThat(history().stream().filter(r -> r.version() == 3).toList()).isEqualTo(List.of(
                failed(3, 1, "V3__three.sql", BROKEN_THREE, T0), failed(3, 2, "V3__three.sql", BROKEN_THREE, T0),
                succeeded(3, 3, "V3__three.sql", THREE, T0.plusSeconds(60))));
        assertThat(history().stream().filter(r -> r.version() == 4).toList())
                .containsExactly(succeeded(4, 1, "V4__four.sql", FOUR, T0.plusSeconds(60)));
        verifier(fixed).verify();
        assertThat(tableExists("t_four")).isTrue();
    }

    /** A data source that refuses every connection once a connection of it was rolled back (the database is gone after the failure). */
    private static DataSource refusingAfterRollback(DataSource target) {
        AtomicBoolean rolledBack = new AtomicBoolean();
        return new DelegatingDataSource(target) {
            @Override
            public Connection getConnection() throws SQLException {
                if (rolledBack.get()) {
                    throw new SQLException("the database is not reachable any more (the test took it away)");
                }
                Connection real = super.getConnection();
                return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[] {Connection.class},
                        (proxy, method, args) -> {
                            if ("rollback".equals(method.getName())) {
                                rolledBack.set(true);
                            }
                            try {
                                return method.invoke(real, args);
                            } catch (InvocationTargetException e) {
                                throw e.getCause();
                            }
                        });
            }
        };
    }

    /** SCH-034: a failure while the failure is recorded does not hide the failure of the file. */
    @DisplayName("SCH-034: the cause survives a failure to record the failure")
    @Test
    void sch034_theCauseSurvivesAFailureToRecordTheFailure() {
        // the statement of the file fails, the attempt is rolled back, and then the database cannot be reached any more, so the FAILED
        // row cannot be written: the failure of the file is what the caller learns, the failure of recording it is attached to it
        String failing = "INSERT INTO no_such_table (id) VALUES (1);\n";
        migrator(files(Map.of("V1__one.sql", ONE))).migrate();
        Path dir = files(Map.of("V1__one.sql", ONE, "V2__two.sql", failing));

        InfrastructureException failure = refusedWith(
                () -> TestSchemaServices.migrator(refusingAfterRollback(pool), props(dir, null), clock).migrate(),
                InfrastructureCode.SCHEMA_MIGRATION_FAILED);

        assertThat(failure.args()).containsExactly("2", "V2__two.sql");
        assertThat(failure.getCause()).as("the original failure of the file").isInstanceOf(DataAccessException.class)
                .hasMessageContaining("no_such_table");
        assertThat(failure.getSuppressed()).as("the failure of recording it").hasSize(1);
        assertThat(failure.getSuppressed()[0]).isInstanceOf(DataAccessException.class);
        assertThat(history().stream().filter(r -> r.version() == 2)).as("no row of the failed attempt was written").isEmpty();
    }

    /** RUN-014 (SCH-006): a gap in the files is refused before the database is touched. */
    @DisplayName("SCH-006 / RUN-014: a gap in the files is refused")
    @Test
    void sch006_run014_aGapInTheFilesIsRefused() {
        Path gap = files(Map.of("V1__one.sql", ONE, "V3__three.sql", THREE));
        assertThat(refusedWith(() -> migrator(gap).migrate(), InfrastructureCode.SCHEMA_VERSION_GAP).args())
                .containsExactly("2", "3");
        assertThat(tableExists("schema_history")).as("nothing was created").isFalse();
        assertThat(tableExists("t_one")).isFalse();
    }

    @DisplayName("SCH-006 / RUN-014: a late file below an applied version is refused")
    @Test
    void sch006_run014_aLateFileBelowAnAppliedVersionIsRefused() {
        Path all = files(Map.of("V1__one.sql", ONE, "V2__two.sql", TWO, "V3__three.sql", THREE));
        migrator(files(Map.of("V1__one.sql", ONE))).migrate();
        TestSchemaServices.history(pool).append(succeeded(3, 1, "V3__three.sql", THREE, T0));
        List<Row> before = history();
        assertThat(refusedWith(() -> migrator(all).migrate(), InfrastructureCode.SCHEMA_OUT_OF_ORDER).args())
                .containsExactly("2", "V2__two.sql", "3");
        assertThat(history()).isEqualTo(before);
        assertThat(tableExists("t_two")).isFalse();
    }

    /**
     * RUN-029: the encoding of the test database is proved by the probe query of the dialect of its product: the text of three code
     * points comes back whole, which the judgement accepts, and PostgreSQL has no probe of the schema character set. The real
     * database and the real {@code SqlBuilder} (the product name from the connection) answer; nothing is replaced.
     */
    @DisplayName("RUN-029: the test database answers the encoding probe with the text whole")
    @Test
    void run029_theTestDatabaseAnswersTheEncodingProbeWithTheTextWhole() {
        SqlBuilder dialect = new SqlBuilder(pool);
        DatabaseEncodingRepository encodings = TestSchemaServices.encodings(pool, dialect);

        EncodingProbe probe = encodings.encodingProbe();

        assertThat(probe.value()).as("the probe text, whole").isEqualTo("한글😀").isEqualTo(SqlBuilder.ENCODING_PROBE_TEXT);
        assertThat(probe.length()).as("code points").isEqualTo(3);
        assertThat(dialect.countsCodePoints()).isTrue();
        DatabaseEncoding.requireUtf8(dialect.countsCodePoints(), probe.length(), probe.value());
        assertThat(encodings.schemaCharsets()).as("PostgreSQL has no schema character set probe").isEmpty();
    }

    /**
     * RUN-033: {@code migrate} on the test PostgreSQL with the real migrator and the real repository, and a {@link SqlBuilder} of the test
     * that changes the text of one probe query only (nothing of the product is replaced); the encoding is refused before any DDL: the
     * schema that the properties name is not made and neither is the history table nor a table of the file.
     */
    private InfrastructureException encodingRefusedBeforeAnyDdl(SqlBuilder dialect, String named) {
        Path dir = files(Map.of("V1__one.sql", ONE));
        SchemaMigrator refusing = TestSchemaServices.migrator(pool, props(dir, named), clock, dialect);

        InfrastructureException refused = refusedWith(refusing::migrate, InfrastructureCode.SCHEMA_ENCODING_NOT_UTF8);

        SchemaHistoryRepository repository = TestSchemaServices.history(pool);
        assertThat(repository.schemaExists(named)).as("the named schema is not created").isFalse();
        assertThat(repository.tableExists()).as("the history table is not created").isFalse();
        assertThat(tableExists("t_one")).as("no file is applied").isFalse();
        return refused;
    }

    /** RUN-033 (a): a database that answers with the right length and a text that lost the Korean letters. */
    @DisplayName("RUN-033: a lossy answer is refused before any ddl")
    @Test
    void run033_aLossyAnswerIsRefusedBeforeAnyDdl() {
        SqlBuilder lossy = new SqlBuilder(pool) {
            @Override
            public String generateEncodingProbe() {
                return "SELECT CHAR_LENGTH(CAST(? AS VARCHAR(40))), REPLACE(CAST(? AS VARCHAR(40)), '한글', '??')";
            }
        };

        InfrastructureException refused = encodingRefusedBeforeAnyDdl(lossy, "ep_lossy_value");

        assertThat(refused.args()).containsExactly("length=3, value=??😀");
    }

    /** RUN-033 (b): a probe that fails on the real database with a data exception (22P05: the text has no equivalent in LATIN1). */
    @DisplayName("RUN-033: a data exception of the probe is refused before any ddl")
    @Test
    void run033_aDataExceptionOfTheProbeIsRefusedBeforeAnyDdl() {
        SqlBuilder failing = new SqlBuilder(pool) {
            @Override
            public String generateEncodingProbe() {
                return "SELECT LENGTH(CONVERT_TO(CAST(? AS VARCHAR(40)), 'LATIN1')), CAST(? AS VARCHAR(40))";
            }
        };

        InfrastructureException refused = encodingRefusedBeforeAnyDdl(failing, "ep_data_exception");

        assertThat(refused.args()).containsExactly("SQLSTATE=22P05");
        assertThat(refused.getCause()).as("the failure of the database is the cause").isInstanceOf(DataAccessException.class);
    }

    /**
     * RUN-033 (c): the schema probe gives no row. The dialect of the test stays PostgreSQL, because the query of MariaDB and MySQL
     * ({@code @@character_set_server}, {@code DATABASE()}) does not run on it; the test gives the text of the schema probe only, a query of
     * the same shape (three columns) that finds no row, so the real repository (the list) and the real judgement run.
     */
    @DisplayName("RUN-033: no schema row is refused before any ddl")
    @Test
    void run033_noSchemaRowIsRefusedBeforeAnyDdl() {
        SqlBuilder noRow = new SqlBuilder(pool) {
            @Override
            public Optional<String> generateSchemaCharsetProbe() {
                return Optional.of("SELECT schema_name, schema_name, 1 FROM information_schema.schemata "
                        + "WHERE schema_name = 'ep_no_such_schema_anywhere'");
            }
        };

        InfrastructureException refused = encodingRefusedBeforeAnyDdl(noRow, "ep_no_schema_row");

        assertThat(refused.args()).containsExactly("schema character set=none");
    }

    /** RUN-029: {@code migrate} runs the probe before anything is changed and applies the files on the test database. */
    @DisplayName("RUN-029: migrate proves the encoding and applies")
    @Test
    void run029_migrateProvesTheEncodingAndApplies() {
        Path dir = files(Map.of("V1__one.sql", ONE));

        assertThat(migrator(dir).migrate()).containsExactly(1);
        assertThat(tableExists("t_one")).isTrue();
    }


    @DisplayName("SCH-007: names that do not match are rejected not skipped")
    @ParameterizedTest
    @ValueSource(strings = {"v1__x.sql", "V1_x.sql", "V01__x.sql", "V1__x.txt", "V1__X.sql"})
    void sch007_namesThatDoNotMatchAreRejectedNotSkipped(String name) {
        Path dir = files(Map.of(name, ONE));
        assertThat(refusedWith(() -> migrator(dir).migrate(), InfrastructureCode.SCHEMA_FILE_NAME_INVALID).args())
                .containsExactly(name);
    }

    @DisplayName("SCH-008: comments blank lines and semicolons in literals are split correctly")
    @Test
    void sch008_commentsBlankLinesAndSemicolonsInLiteralsAreSplitCorrectly() {
        String text = "-- a comment with a semicolon; inside\n\nCREATE TABLE t_text (id INTEGER NOT NULL, "
                + "note VARCHAR(50), CONSTRAINT pk_t_text PRIMARY KEY (id));\n\n"
                + "/* block; comment */\nINSERT INTO t_text (id, note) VALUES (1, 'one; two');\n"
                + "INSERT INTO t_text (id, note) VALUES (2, 'it''s');\n";
        migrator(files(Map.of("V1__text.sql", text))).migrate();
        assertThat(JdbcClient.create(pool).sql("SELECT note FROM t_text ORDER BY id").query(String.class).list())
                .containsExactly("one; two", "it's");
    }

    /** Two runners over all the files of the product at the same time (no control of the overlap: RUN-012 makes it certain). */
    private List<List<Integer>> twoMigrationsAtOnce() {
        SchemaProperties real = new SchemaProperties(SchemaProperties.DEFAULT_LOCATION, true, null);
        Callable<List<Integer>> migrate = () -> TestSchemaServices.migrator(pool, real, clock).migrate();
        return Parallel.all(List.of(migrate, migrate));
    }

    @DisplayName("SCH-009: two migrations at once leave the schema whole with one success per version")
    @Test
    void sch009_twoMigrationsAtOnceLeaveTheSchemaWholeWithOneSuccessPerVersion() {
        List<List<Integer>> applied = twoMigrationsAtOnce();
        // the loser of a version gets the duplicate key, finds it SUCCEEDED and goes on: it is never refused, and each version is
        // applied by exactly one of the two
        assertThat(applied.stream().flatMap(List::stream).sorted().toList())
                .containsExactlyElementsOf(shippedFiles().stream().map(MigrationFile::version).toList());
        assertThat(history()).as("one row per version: attempt 1, SUCCEEDED")
                .allMatch(r -> r.attempt() == 1 && r.outcome() == Outcome.SUCCEEDED);
        assertThat(history().stream().map(Row::version))
                .containsExactlyElementsOf(shippedFiles().stream().map(MigrationFile::version).toList());
        assertThat(tableExists("request_receipt")).isTrue();
        assertThat(tableExists("issue")).isTrue();
        assertThat(tableExists("spec")).isTrue();
        assertThat(JdbcClient.create(pool).sql("SELECT COUNT(*) FROM common_code").query(Integer.class).single())
                .isEqualTo(18);
    }

    @Test
    void sch010_anApplicationStartsOnlyOnAnUpToDateSchema() {
        Path two = files(Map.of("V1__one.sql", ONE, "V2__two.sql", TWO));
        migrator(two).migrate();
        Path three = files(Map.of("V1__one.sql", ONE, "V2__two.sql", TWO, "V3__three.sql", THREE));
        assertThat(refusedWith(() -> verifier(three).verify(), InfrastructureCode.SCHEMA_PENDING).args())
                .containsExactly("3", "V3__three.sql");
        verifier(two).verify();
        Path one = files(Map.of("V1__one.sql", ONE));
        assertThat(refusedWith(() -> verifier(one).verify(), InfrastructureCode.SCHEMA_APPLIED_FILE_MISSING).args())
                .containsExactly("2", "V2__two.sql");
    }

    /** A database in some state, the files the starting application carries, and what the refusal must name. */
    private record Refusal(String name, Map<String, String> applied, Map<String, String> running, String message) {
        @Override
        public String toString() {
            return name;
        }
    }

    static Stream<Refusal> refusals() {
        Map<String, String> two = Map.of("V1__one.sql", ONE, "V2__two.sql", TWO);
        return Stream.of(
                new Refusal("a version is pending", two, Map.of("V1__one.sql", ONE, "V2__two.sql", TWO,
                        "V3__three.sql", THREE), "SCHEMA_PENDING [3, V3__three.sql]"),
                new Refusal("a version failed", Map.of("V1__one.sql", ONE, "V2__two.sql", TWO, "V3__three.sql",
                        BROKEN_THREE), Map.of("V1__one.sql", ONE, "V2__two.sql", TWO, "V3__three.sql", BROKEN_THREE),
                        "SCHEMA_RECORDED_FAILED [3, V3__three.sql]"),
                new Refusal("an applied file was edited", two, Map.of("V1__one.sql", ONE, "V2__two.sql",
                        TWO + "-- edited\n"), "SCHEMA_DIGEST_MISMATCH [2, V2__two.sql,"),
                new Refusal("an applied version has no file", two, Map.of("V1__one.sql", ONE),
                        "SCHEMA_APPLIED_FILE_MISSING [2, V2__two.sql]"));
    }

    private ConfigurableApplicationContext startApplication(Path dir) {
        return new SpringApplicationBuilder(LedgerSchemaGuardConfiguration.class).web(WebApplicationType.NONE)
                .properties("spring.main.banner-mode=off", "logging.level.root=WARN",
                        "ledger.schema.location=" + dir.toUri(), "ledger.schema.require-utc=false")
                .initializers(context -> {
                    context.getBeanFactory().registerSingleton("dataSource", pool);
                    context.getBeanFactory().registerSingleton("jdbcClient", JdbcClient.create(pool));
                    context.getBeanFactory().registerSingleton("clock", clock);
                }).run();
    }

    @DisplayName("SCH-003 / SCH-021: the application refuses to start on a schema that is not up to date")
    @ParameterizedTest
    @MethodSource("refusals")
    void sch003_010_theApplicationRefusesToStartOnASchemaThatIsNotUpToDate(Refusal refusal) {
        catchThrowable(() -> migrator(files(refusal.applied())).migrate());
        Path running = files(refusal.running());
        assertThatThrownBy(() -> startApplication(running)).isInstanceOf(BeanCreationException.class)
                .hasStackTraceContaining(refusal.message());
    }

    @Test
    void sch010_theApplicationStartsOnAnUpToDateSchema() {
        Path two = files(Map.of("V1__one.sql", ONE, "V2__two.sql", TWO));
        migrator(two).migrate();
        try (var context = startApplication(two)) {
            assertThat(context.isActive()).isTrue();
        }
    }

    @Test
    void sch010_aDatabaseThatWasNeverMigratedIsRefused() {
        Path two = files(Map.of("V1__one.sql", ONE, "V2__two.sql", TWO));
        DataSource empty = databases.newDataSource();
        refusedWith(() -> TestSchemaServices.verifier(empty, props(two, null))
                .verify(), InfrastructureCode.SCHEMA_HISTORY_MISSING);
    }

    @DisplayName("SCH-011: line endings do not change the digest")
    @Test
    void sch011_lineEndingsDoNotChangeTheDigest() {
        Path lf = files(Map.of("V1__one.sql", ONE));
        Path crlf = files(Map.of("V1__one.sql", ONE.replace("\n", "\r\n")));
        migrator(lf).migrate();
        assertThat(migrator(crlf).migrate()).isEmpty();
        verifier(crlf).verify();
    }

    @DisplayName("SCH-015: a neighbour schema is left untouched")
    @Test
    void sch015_aNeighbourSchemaIsLeftUntouched() {
        // the neighbour schema is another program's schema with a table of its own; the schema of the product is the one the
        // migrator creates
        DataSource database = databases.database().pool();
        String neighbour = databases.newSchema().name();
        String named = databases.reserveSchemaName();
        JdbcClient jdbc = JdbcClient.create(database);
        jdbc.sql("CREATE TABLE " + neighbour + ".defect (id VARCHAR(20) NOT NULL, title VARCHAR(50), "
                + "CONSTRAINT pk_neighbour_defect PRIMARY KEY (id))").update();
        jdbc.sql("INSERT INTO " + neighbour + ".defect (id, title) VALUES ('OLD-D-1', 'old')").update();
        SchemaProperties properties = new SchemaProperties(SchemaProperties.DEFAULT_LOCATION, true, named);
        // the data source of the product names its schema itself: here the schema that the migrator creates
        DataSource product = TestDatabase.scoped(database, named);
        TestSchemaServices.migrator(product, properties, clock).migrate();
        TestSchemaServices.verifier(product, properties).verify();
        assertThat(jdbc.sql("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = :schema")
                .param("schema", neighbour).query(Integer.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT title FROM " + neighbour + ".defect WHERE id = 'OLD-D-1'").query(String.class).single())
                .isEqualTo("old");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = :schema")
                .param("schema", named).query(Integer.class).single()).isEqualTo(SchemaCatalogTest.TABLES.size());
    }

    /** The migration files that the product ships (V1 .. Vn of {@code classpath:db/}), as the migrator reads them. */
    private static List<MigrationFile> shippedFiles() {
        return MigrationFile.load(new PathMatchingResourcePatternResolver(SchemaMigratorTest.class.getClassLoader()),
                SchemaProperties.DEFAULT_LOCATION);
    }

}
