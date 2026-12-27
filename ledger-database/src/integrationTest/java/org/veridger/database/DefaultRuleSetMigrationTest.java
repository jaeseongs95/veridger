// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.support.SchemaCopy;
import org.veridger.database.support.SchemaFiles;
import org.veridger.testplatform.database.TestSql;

/** The upgrade that gives a server a rule set for all projects ({@code V77__a_rule_set_for_all_projects.sql}). */
@VeridgerKind("MIG")
class DefaultRuleSetMigrationTest {

    @TempDir
    Path temp;

    @VeridgerCase("PG_LEDGER_MCP-TC-MIG-0440")
    @ParameterizedTest
    @CsvSource(textBlock = """
            # who has the code COMMON before, whether its set is for all projects, the sets for all projects after
            ,        0, COMMON
            SHARED,  0, ALL_PROJECTS
            SHARED,  1, COMMON
            PROJECT, 0, ALL_PROJECTS
            """)
    @DisplayName("a server gets a rule set for all projects with the code COMMON, or ALL_PROJECTS when a project has that code; a server that has such a set gets no second one")
    void aServerHasOneSetForAllProjects(String owner, int forAll, String expected) {
        try (SchemaCopy schema = SchemaCopy.at(76)) {
            JdbcClient jdbc = TestSql.client(schema.dataSource());
            if (owner != null) {
                jdbc.sql("INSERT INTO code_namespace (code, kind) VALUES ('COMMON', :kind)").param("kind", owner).update();
            }
            if ("SHARED".equals(owner)) {
                jdbc.sql("INSERT INTO work_rule_set (set_code, kind, name, all_projects, next_rule_no, next_proposal_no, draft_rev, "
                        + "state, version) VALUES ('COMMON', 'SHARED', 'Ours', :all, 3, 0, 5, 'ACTIVE', 7)").param("all", forAll).update();
            }

            assertThat(SchemaFiles.migrator(schema.dataSource(), schema.name(), SchemaFiles.shippedUpTo(temp.resolve("v77"), 77)
                    .toUri().toString(), Instant.parse("2026-12-27T09:00:00Z")).migrate()).containsExactly(77);

            List<String> sets = jdbc.sql("SELECT set_code FROM work_rule_set WHERE all_projects = 1 AND state = 'ACTIVE'")
                    .query(String.class).list();
            assertThat(sets).containsExactly(expected);
            assertThat(jdbc.sql("SELECT name FROM work_rule_set WHERE set_code = :code").param("code", expected)
                    .query(String.class).single()).isEqualTo(forAll == 1 ? "Ours" : "All projects");
        }
    }
}
