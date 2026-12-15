// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.database.repository.GrantPresetRepository;
import org.veridger.database.schema.GrantApplier;
import org.veridger.database.schema.MigrationFile;
import org.veridger.database.schema.SchemaMigrator;
import org.veridger.database.schema.SchemaProperties;
import org.veridger.database.support.Databases;
import org.veridger.database.support.LedgerDatabaseExtension;
import org.veridger.database.support.TestClock;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.model.GrantPreset;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.domain.rule.Scope;
import org.veridger.testing.database.TestDatabase;
import org.veridger.testing.database.TestSchema;
import org.veridger.testing.database.TestSchemaServices;

/**
 * Verifies V54 ({@code V54__grant_presets.sql}) upgrade from V53, CHECK/UNIQUE/CASCADE constraints,
 * {@link GrantPresetRepository} CRUD + optimistic version locking, and {@code owner_audit} actions.
 */
@ExtendWith(LedgerDatabaseExtension.class)
class GrantPresetMigrationAndRepositoryTest {

    private static final Instant T0 = Instant.parse("2026-12-15T00:00:00Z");
    private static final List<MigrationFile> SHIPPED = MigrationFile.load(new PathMatchingResourcePatternResolver(),
            SchemaProperties.DEFAULT_LOCATION);

    @TempDir
    Path temp;

    private Path filesUpTo(int last) {
        try {
            Path dir = Files.createDirectories(temp.resolve("v" + last));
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

    @Test
    @DisplayName("V53 -> V54 upgrade creates grant_preset tables, preserves existing grants, enforces DB constraints, and supports repository CRUD")
    void v53ToV54UpgradeAndRepositoryCrud(Databases databases) {
        TestSchema schema = databases.newSchema();
        SchemaMigrator to53 = TestSchemaServices.migrator(schema.dataSource(),
                new SchemaProperties(filesUpTo(53).toUri().toString(), true, schema.name()), new TestClock(T0));
        assertThat(to53.migrate()).hasSize(53);

        JdbcClient jdbc = JdbcClient.create(schema.dataSource());
        jdbc.sql("INSERT INTO project (id, code, title, version, created_by) VALUES ('P1', 'P1', 'One', 1, 'user:owner')")
                .update();
        jdbc.sql("INSERT INTO session_grant (id, author_id, project_id, grant_scope, granted_by, granted_at, active_key, session_no) "
                + "VALUES (1, 'claude:live', 'P1', 'READ', 'user:owner', :ts, 'claude:live|P1|read', 1)")
                .param("ts", UtcTime.toDb(T0)).update();

        SchemaMigrator to54 = TestSchemaServices.migrator(schema.dataSource(),
                new SchemaProperties(filesUpTo(54).toUri().toString(), true, schema.name()), new TestClock(T0));
        assertThat(to54.migrate()).containsExactly(54);
        SchemaMigrator toLatest = TestSchemaServices.migrator(schema.dataSource(),
                new SchemaProperties(SchemaProperties.DEFAULT_LOCATION, true, schema.name()), new TestClock(T0));
        toLatest.migrate();

        // Existing session_grant untouched
        assertThat(jdbc.sql("SELECT COUNT(*) FROM session_grant WHERE author_id = 'claude:live'")
                .query(Integer.class).single()).isEqualTo(1);

        // Apply least-privilege grants including V54 tables
        new GrantApplier(schema.dataSource()).apply(TestDatabase.shared().settings().appUser());

        // New owner_audit operations accepted
        long auditId = 500;
        for (OwnerAction action : List.of(OwnerAction.GRANT_PRESET_ADD, OwnerAction.GRANT_PRESET_EDIT,
                OwnerAction.GRANT_PRESET_DEL)) {
            assertThat(jdbc.sql("INSERT INTO owner_audit (id, occurred_at, actor, operation, subject) "
                    + "VALUES (:id, :ts, 'token:owner', :op, 'gp1')")
                    .param("id", auditId++).param("ts", Timestamp.from(T0)).param("op", action.name()).update())
                    .isEqualTo(1);
        }

        // Repository CRUD + ordering + optimistic locking + cascade delete
        GrantPresetRepository repo = new GrantPresetRepository(jdbc);
        assertThat(repo.findAll()).isEmpty();
        assertThat(repo.findById("missing")).isEmpty();

        GrantPreset p1 = new GrantPreset("gp-1", "구현 에이전트", "표준 개발 권한",
                List.of(Scope.READ, Scope.ISSUE_CREATE, Scope.TASK_UPDATE), 30, 1L, T0, T0);
        GrantPreset p2 = new GrantPreset("gp-2", "Audit Reviewer", null,
                List.of(Scope.READ, Scope.VERIFY, Scope.TEST_REVIEW), null, 1L, T0, T0);
        repo.insert(p1, GrantPreset.normalizeNameKey(p1.name()));
        repo.insert(p2, GrantPreset.normalizeNameKey(p2.name()));

        assertThat(repo.count()).isEqualTo(2);
        assertThat(repo.existsByNameKey("audit reviewer", null)).isTrue();
        assertThat(repo.existsByNameKey("audit reviewer", "gp-2")).isFalse();
        assertThat(repo.existsByNameKey("audit reviewer", "gp-1")).isTrue();
        assertThat(repo.findAll()).extracting(GrantPreset::id).containsExactly("gp-2", "gp-1");
        assertThat(repo.findById("gp-1")).get().satisfies(found -> {
            assertThat(found.name()).isEqualTo("구현 에이전트");
            assertThat(found.description()).isEqualTo("표준 개발 권한");
            assertThat(found.defaultExpiryDays()).isEqualTo(30);
            assertThat(found.scopes()).containsExactly(Scope.READ, Scope.ISSUE_CREATE, Scope.TASK_UPDATE);
            assertThat(found.version()).isEqualTo(1L);
        });

        // Optimistic lock mismatch rejects update & delete
        assertThat(repo.update("gp-1", "Changed", "changed", null, 7, List.of(Scope.READ), 99L, T0.plusSeconds(5)))
                .isFalse();
        assertThat(repo.delete("gp-1", 99L)).isFalse();

        // Matching version updates header + replaces scopes + increments version
        assertThat(repo.update("gp-1", "구현 에이전트 v2", "구현 에이전트 v2", "업데이트됨", 14,
                List.of(Scope.READ, Scope.SPEC_UPDATE), 1L, T0.plusSeconds(10))).isTrue();
        assertThat(repo.findById("gp-1")).get().satisfies(updated -> {
            assertThat(updated.version()).isEqualTo(2L);
            assertThat(updated.defaultExpiryDays()).isEqualTo(14);
            assertThat(updated.scopes()).containsExactly(Scope.READ, Scope.SPEC_UPDATE);
        });

        // DB CHECK constraints reject invalid default_expiry_days and invalid/bundled grant_scope
        assertThatThrownBy(() -> jdbc.sql("INSERT INTO grant_preset (preset_id, name, name_key, default_expiry_days, "
                + "version, created_at, updated_at) VALUES ('bad1', 'Bad1', 'bad1', 0, 1, :ts, :ts)")
                .param("ts", UtcTime.toDb(T0)).update()).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.sql("INSERT INTO grant_preset (preset_id, name, name_key, default_expiry_days, "
                + "version, created_at, updated_at) VALUES ('bad2', 'Bad2', 'bad2', 3651, 1, :ts, :ts)")
                .param("ts", UtcTime.toDb(T0)).update()).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.sql("INSERT INTO grant_preset_scope (preset_id, grant_scope) VALUES ('gp-1', 'ISSUE')")
                .update()).isInstanceOf(DataIntegrityViolationException.class);

        // Cascade delete removes child scope rows without affecting session_grant
        assertThat(repo.delete("gp-1", 2L)).isTrue();
        assertThat(jdbc.sql("SELECT COUNT(*) FROM grant_preset_scope WHERE preset_id = 'gp-1'")
                .query(Integer.class).single()).isZero();
        assertThat(jdbc.sql("SELECT COUNT(*) FROM session_grant WHERE author_id = 'claude:live'")
                .query(Integer.class).single()).isEqualTo(1);
    }
}
