// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.schema.HistoryProjectIdFill;
import org.veridger.database.schema.MigrationFile;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.value.Sha256;

/**
 * Verifies {@link HistoryProjectIdFill} extracts the exact guarded {@code UPDATE} statements from
 * {@code V30__query_tuning_indexes_and_history_project.sql} without DDL, comments, or duplicates.
 */
@VeridgerKind("UNIT")
class HistoryProjectIdFillTest {

    private static final String FILE = "db/V30__query_tuning_indexes_and_history_project.sql";
    private static final Pattern UPDATE_LINE = Pattern.compile("(?m)^UPDATE history SET project_id = ");

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6500")
    @Test
    @DisplayName("statements() extracts the guarded project_id fill UPDATE statements in file order")
    void theFillIsTheUpdatesOfTheSchemaFile() throws IOException {
        String text = new ClassPathResource(FILE).getContentAsString(StandardCharsets.UTF_8);
        String file = text.replaceAll("\\s+", " ");

        List<String> statements = HistoryProjectIdFill.statements();

        long updates = UPDATE_LINE.matcher(text).results().count();
        assertThat(updates).isEqualTo(10L);
        assertThat(statements).hasSize((int) updates);
        int from = 0;
        for (String written : statements) {
            String statement = written.replaceAll("\\s+", " ");
            assertThat(statement).startsWith("UPDATE history SET project_id = ").contains("project_id IS NULL")
                    .doesNotContain(";").doesNotContain("--").doesNotContain("ALTER ").doesNotContain("CREATE ");
            int at = file.indexOf(statement, from);
            assertThat(at).as(statement).isGreaterThanOrEqualTo(from);
            from = at + statement.length();
            assertThat(file.charAt(from)).as("the statement ends at the separator").isEqualTo(';');
        }
        assertThat(statements).doesNotHaveDuplicates();
        assertThat(text).contains("ALTER TABLE history ADD COLUMN project_id")
                .contains("CREATE INDEX ix_history_proj_id");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6501")
    @Test
    @DisplayName("statementsOf() keeps only guarded statements from __query_tuning_indexes_and_history_project.sql and fails otherwise")
    void theFillIsOnlyTheGuardedStatementsOfThatFile() {
        String text = """
                -- comment;
                ALTER TABLE history ADD COLUMN project_id VARCHAR(64);
                UPDATE history SET project_id = 'a;b' WHERE project_id IS NULL;
                UPDATE history SET project_id = 'c' WHERE entity = 'ISSUE' AND project_id IS NULL;
                CREATE INDEX ix_history_proj_id ON history (project_id, id);""";
        MigrationFile fill = new MigrationFile(30, "V30__query_tuning_indexes_and_history_project.sql", text,
                Sha256.ofText(text));
        MigrationFile other = new MigrationFile(29, "V29__other.sql", text, Sha256.ofText(text));
        MigrationFile unguarded = new MigrationFile(30, "V30__query_tuning_indexes_and_history_project.sql",
                "UPDATE history SET project_id = 'x';",
                Sha256.ofText("UPDATE history SET project_id = 'x';"));

        assertThat(HistoryProjectIdFill.statementsOf(List.of(other, fill))).containsExactly(
                "UPDATE history SET project_id = 'a;b' WHERE project_id IS NULL",
                "UPDATE history SET project_id = 'c' WHERE entity = 'ISSUE' AND project_id IS NULL");
        for (List<MigrationFile> files : List.of(List.<MigrationFile>of(), List.of(other), List.of(unguarded))) {
            assertThatThrownBy(() -> HistoryProjectIdFill.statementsOf(files))
                    .isInstanceOfSatisfying(InfrastructureException.class,
                            e -> assertThat(e.code()).isEqualTo(InfrastructureCode.SCHEMA_FILES_UNREADABLE));
        }
    }
}
