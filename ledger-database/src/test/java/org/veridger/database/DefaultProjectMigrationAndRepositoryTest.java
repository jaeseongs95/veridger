// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.database.repository.DefaultProjectRepository;
import org.veridger.database.schema.GrantApplier;
import org.veridger.database.schema.MigrationFile;
import org.veridger.database.schema.SchemaMigrator;
import org.veridger.database.schema.SchemaProperties;
import org.veridger.database.support.Databases;
import org.veridger.database.support.LedgerDatabaseExtension;
import org.veridger.database.support.TestClock;
import org.veridger.testing.database.TestDatabase;
import org.veridger.testing.database.TestSchema;
import org.veridger.testing.database.TestSchemaServices;

/**
 * Verifies V55 ({@code V55__default_project.sql}) upgrade from V54, singleton CHECK/FK constraints,
 * {@link DefaultProjectRepository} active-only read semantics, and least-privilege application account grants.
 */
@ExtendWith(LedgerDatabaseExtension.class)
class DefaultProjectMigrationAndRepositoryTest {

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
    @DisplayName("V54 -> V55 upgrade seeds singleton default_project row, enforces CHECK/FK constraints, filters inactive projects, and grants SELECT/UPDATE only to the app account")
    void v54ToV55UpgradeRepositoryAndLeastPrivilege(Databases databases) {
        TestSchema schema = databases.newSchema();
        SchemaMigrator to54 = TestSchemaServices.migrator(schema.dataSource(),
                new SchemaProperties(filesUpTo(54).toUri().toString(), true, schema.name()), new TestClock(T0));
        assertThat(to54.migrate()).hasSize(54);

        JdbcClient ownerJdbc = JdbcClient.create(schema.dataSource());
        ownerJdbc.sql("INSERT INTO project (id, code, title, version, created_by) VALUES ('p1', 'P1', 'First', 1, 'user:owner')")
                .update();
        ownerJdbc.sql("INSERT INTO project (id, code, title, version, created_by) VALUES ('p2', 'P2', 'Second', 1, 'user:owner')")
                .update();

        SchemaMigrator to55 = TestSchemaServices.migrator(schema.dataSource(),
                new SchemaProperties(filesUpTo(55).toUri().toString(), true, schema.name()), new TestClock(T0));
        assertThat(to55.migrate()).containsExactly(55);
        SchemaMigrator toLatest = TestSchemaServices.migrator(schema.dataSource(),
                new SchemaProperties(SchemaProperties.DEFAULT_LOCATION, true, schema.name()), new TestClock(T0));
        toLatest.migrate();

        String appAccount = TestDatabase.shared().settings().appUser();
        schema.allowUsage(appAccount);
        new GrantApplier(schema.dataSource()).apply(appAccount);

        // Singleton CHECK (id = 1) and FK constraints
        assertThatThrownBy(() -> ownerJdbc.sql("INSERT INTO default_project (id, project_id) VALUES (2, NULL)").update())
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> ownerJdbc.sql("UPDATE default_project SET project_id = 'unknown' WHERE id = 1").update())
                .isInstanceOf(DataIntegrityViolationException.class);

        // Least-privilege application account can SELECT and UPDATE, never INSERT or DELETE
        DataSource appDs = TestDatabase.scoped(TestDatabase.shared().appPool(), schema.name());
        JdbcClient appJdbc = JdbcClient.create(appDs);
        DefaultProjectRepository repo = new DefaultProjectRepository(appJdbc);

        assertThat(repo.findDefaultProjectId()).isEmpty();
        repo.setDefaultProjectId("p1");
        assertThat(repo.findDefaultProjectId()).contains("p1");

        // Switch default pointer to p2
        repo.setDefaultProjectId("p2");
        assertThat(repo.findDefaultProjectId()).contains("p2");

        // clearIfMatches ignores non-matching project id and clears matching id
        assertThat(repo.clearIfMatches("p1")).isFalse();
        assertThat(repo.findDefaultProjectId()).contains("p2");
        assertThat(repo.clearIfMatches("p2")).isTrue();
        assertThat(repo.findDefaultProjectId()).isEmpty();
        assertThat(repo.clearIfMatches("p2")).isFalse();

        // Active-only join guard: deactivating the project hides it even if pointer still references it
        repo.setDefaultProjectId("p1");
        assertThat(repo.findDefaultProjectId()).contains("p1");
        ownerJdbc.sql("UPDATE project SET active = 0 WHERE id = 'p1'").update();
        assertThat(repo.findDefaultProjectId()).isEmpty();

        // Setting null clears pointer cleanly
        repo.setDefaultProjectId(null);
        assertThat(ownerJdbc.sql("SELECT project_id FROM default_project WHERE id = 1").query(String.class).optional())
                .isEmpty();

        // App account cannot DELETE or INSERT into default_project
        assertThatThrownBy(() -> appJdbc.sql("DELETE FROM default_project WHERE id = 1").update())
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> appJdbc.sql("INSERT INTO default_project (id, project_id) VALUES (1, NULL)").update())
                .isInstanceOf(DataAccessException.class);
    }
}
