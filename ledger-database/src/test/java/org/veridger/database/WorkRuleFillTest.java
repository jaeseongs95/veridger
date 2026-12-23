// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.schema.MigrationFile;
import org.veridger.database.schema.WorkRuleFill;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.value.Sha256;

/** Verifies {@link WorkRuleFill} extracts the exact guarded backfill statements from {@code *__work_rules.sql}. */
@VeridgerKind("UNIT")
class WorkRuleFillTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6515")
    @Test
    @DisplayName("WorkRuleFill reads the three wrf_src backfill statements from the packaged migration file")
    void extractsStatementsFromPackagedMigration() {
        List<String> statements = WorkRuleFill.statements();

        assertThat(statements).hasSize(3);
        assertThat(statements.get(0)).contains("INSERT INTO code_namespace", "wrf_src", "NOT EXISTS");
        assertThat(statements.get(1)).contains("INSERT INTO work_rule_set", "wrf_src", "NOT EXISTS");
        assertThat(statements.get(2)).contains("INSERT INTO project_rules_head", "wrf_src", "NOT EXISTS");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6516")
    @Test
    @DisplayName("WorkRuleFill fails with SCHEMA_FILES_UNREADABLE when no matching file or guard exists")
    void failsWhenMissing() {
        MigrationFile other = new MigrationFile(1, "V1__other.sql", "CREATE TABLE x (id INT);",
                Sha256.ofText("CREATE TABLE x (id INT);"));
        MigrationFile noGuard = new MigrationFile(50, "V50__work_rules.sql", "CREATE TABLE y (id INT);",
                Sha256.ofText("CREATE TABLE y (id INT);"));

        assertThatThrownBy(() -> WorkRuleFill.statementsOf(List.of(other)))
                .isInstanceOf(InfrastructureException.class)
                .extracting(e -> ((InfrastructureException) e).code())
                .isEqualTo(InfrastructureCode.SCHEMA_FILES_UNREADABLE);
        assertThatThrownBy(() -> WorkRuleFill.statementsOf(List.of(other, noGuard)))
                .isInstanceOf(InfrastructureException.class)
                .extracting(e -> ((InfrastructureException) e).code())
                .isEqualTo(InfrastructureCode.SCHEMA_FILES_UNREADABLE);
    }
}
