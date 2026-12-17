// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Clock;
import javax.sql.DataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.database.schema.MigrationFile;
import org.veridger.database.schema.SchemaMigrator;
import org.veridger.database.schema.SchemaProperties;
import org.veridger.database.schema.WorkRuleFill;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.LedgerDatabaseExtension;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.Seed;
import org.veridger.domain.model.Project;
import org.veridger.testing.database.TestDatabase;
import org.veridger.testing.database.TestSchema;
import org.veridger.testing.database.TestSchemaServices;

/**
 * Verifies PostgreSQL 18 constraints for work-rule tables: draft FK/CHECK scoping to own set, issue_rule code conflict
 * refusal both on migration and on insert, and backfill of existing projects.
 */
@DatabaseTest
@ExtendWith(LedgerDatabaseExtension.class)
class WorkRuleSchemaTest {

    private static String sqlState(Throwable e) {
        return ((SQLException) NestedExceptionUtils.getMostSpecificCause(e)).getSQLState();
    }

    @Test
    @DisplayName("Draft FK/CHECK refuses CHANGE/RETIRE referencing another set or mismatched ref_rule_id, and RELATION_KIND refuses issue_rule")
    void draftAndRelationCodeConstraintsEnforced(LedgerTestContext ctx) {
        JdbcClient jdbc = JdbcClient.create(ctx.pool());
        Seed seed = new Seed(ctx);
        Project p1 = seed.project();
        Project p2 = seed.project();
        for (String sql : WorkRuleFill.statements()) {
            jdbc.sql(sql).update();
        }
        String rule1 = p1.code().value() + "-R-0001";
        jdbc.sql("INSERT INTO work_rule (rule_id, set_code, ver_no, state, version) VALUES (:id, :set, 1, 'ACTIVE', 0)")
                .param("id", rule1).param("set", p1.code().value()).update();

        // Cross-set CHANGE draft must fail composite FK (ref_rule_id, set_code) -> work_rule(rule_id, set_code)
        Throwable crossSet = catchThrowable(() -> jdbc.sql(
                "INSERT INTO work_rule_draft (rule_id, set_code, ref_rule_id, action, level, role, kind_code, "
                        + "sort_order, title, body, phases, version) VALUES (:id, :set, :ref, 'CHANGE', 'MUST', "
                        + "'ALL', 'PROCESS', 1, 'T', 'B', 'GENERAL', 0)")
                .param("id", rule1).param("set", p2.code().value()).param("ref", rule1).update());
        assertThat(crossSet).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(sqlState(crossSet)).startsWith("23");

        // Mismatched ref_rule_id on CHANGE must fail CHECK
        Throwable mismatchedRef = catchThrowable(() -> jdbc.sql(
                "INSERT INTO work_rule_draft (rule_id, set_code, ref_rule_id, action, level, role, kind_code, "
                        + "sort_order, title, body, phases, version) VALUES (:id, :set, NULL, 'CHANGE', 'MUST', "
                        + "'ALL', 'PROCESS', 1, 'T', 'B', 'GENERAL', 0)")
                .param("id", rule1).param("set", p1.code().value()).update());
        assertThat(mismatchedRef).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(sqlState(mismatchedRef)).startsWith("23");

        // Inserting RELATION_KIND/issue_rule must fail CHECK ck_cc_no_issue_rule
        Throwable issueRuleCode = catchThrowable(() -> jdbc.sql(
                "INSERT INTO common_code (code_group, code, name_ko, name_en, sort_order, state, created_by) "
                        + "VALUES ('RELATION_KIND', 'issue_rule', '규칙', 'Rule', 99, 'ACTIVE', 'user:owner')")
                .update());
        assertThat(issueRuleCode).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(sqlState(issueRuleCode)).startsWith("23");
    }

    @TempDir
    Path temp;

    private Path shippedFilesUpTo(int version) throws IOException {
        Path dir = Files.createDirectories(temp.resolve("up-to-" + version));
        for (MigrationFile file : MigrationFile.load(new PathMatchingResourcePatternResolver(),
                SchemaProperties.DEFAULT_LOCATION)) {
            if (file.version() <= version) {
                Files.writeString(dir.resolve(file.fileName()), file.text(), StandardCharsets.UTF_8);
            }
        }
        return dir;
    }

    @Test
    @DisplayName("Existing projects receive code_namespace, PROJECT set, and rev-0 head on V52 upgrade, and existing issue_rule RELATION_KIND fails V52 migration")
    void upgradeBackfillAndIssueRuleConflict() throws IOException {
        Path throughV51 = shippedFilesUpTo(51);
        Path throughV52 = shippedFilesUpTo(52);

        // 1. Upgrade path with an existing project before V52
        try (TestSchema schema = TestDatabase.shared().newSchema()) {
            DataSource ds = schema.dataSource();
            TestSchemaServices.migrator(ds, new SchemaProperties(throughV51.toUri().toString(), true, schema.name()),
                    Clock.systemUTC()).migrate();
            JdbcClient jdbc = JdbcClient.create(ds);
            jdbc.sql("INSERT INTO project (id, code, title, display_name, next_issue_no, next_spec_no, next_task_no, "
                    + "version, created_by) VALUES ('legacy-1', 'LEGACY', 'Legacy', 'Legacy Project', 0, 0, 0, 0, 'user:owner')")
                    .update();

            TestSchemaServices.migrator(ds, new SchemaProperties(throughV52.toUri().toString(), true, schema.name()),
                    Clock.systemUTC()).migrate();

            assertThat(jdbc.sql("SELECT kind FROM code_namespace WHERE code = 'LEGACY'").query(String.class).single())
                    .isEqualTo("PROJECT");
            assertThat(jdbc.sql("SELECT kind FROM work_rule_set WHERE set_code = 'LEGACY' AND project_id = 'legacy-1'")
                    .query(String.class).single()).isEqualTo("PROJECT");
            assertThat(jdbc.sql("SELECT rev_no FROM project_rules_head WHERE project_id = 'legacy-1'")
                    .query(Long.class).single()).isZero();
            assertThat(jdbc.sql("SELECT sha256 FROM project_rules_head WHERE project_id = 'legacy-1'")
                    .query((rs, row) -> java.util.Optional.ofNullable(rs.getString(1))).single()).isEmpty();
        }

        // 2. Existing DB with RELATION_KIND/issue_rule must fail V52 migration
        try (TestSchema schema = TestDatabase.shared().newSchema()) {
            DataSource ds = schema.dataSource();
            TestSchemaServices.migrator(ds, new SchemaProperties(throughV51.toUri().toString(), true, schema.name()),
                    Clock.systemUTC()).migrate();
            JdbcClient jdbc = JdbcClient.create(ds);
            jdbc.sql("INSERT INTO common_code (code_group, code, name_ko, name_en, sort_order, state, created_by) "
                    + "VALUES ('RELATION_KIND', 'issue_rule', '기존 규칙', 'Existing', 99, 'ACTIVE', 'user:owner')")
                    .update();

            SchemaMigrator migrator = TestSchemaServices.migrator(ds,
                    new SchemaProperties(throughV52.toUri().toString(), true, schema.name()), Clock.systemUTC());
            Throwable failed = catchThrowable(migrator::migrate);
            assertThat(failed).isInstanceOfSatisfying(org.veridger.domain.error.InfrastructureException.class,
                    e -> assertThat(e.code()).isEqualTo(org.veridger.domain.error.InfrastructureCode.SCHEMA_MIGRATION_FAILED));
            Throwable root = failed;
            while (root.getCause() != null) {
                root = root.getCause();
            }
            assertThat(root).isInstanceOfSatisfying(java.sql.SQLException.class,
                    sql -> assertThat(sql.getSQLState()).startsWith("23"));
            assertThat(jdbc.sql("SELECT COUNT(*) FROM schema_history WHERE version = 52 AND outcome = 'SUCCEEDED'")
                    .query(Long.class).single()).isZero();
            assertThat(jdbc.sql("SELECT COUNT(*) FROM common_code WHERE code_group = 'RELATION_KIND' AND code = 'issue_rule'")
                    .query(Long.class).single()).isOne();
        }
    }
}
