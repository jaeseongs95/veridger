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
import org.veridger.database.schema.HistoryOwnerKeyFill;
import org.veridger.database.schema.MigrationFile;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.value.Sha256;
import org.springframework.core.io.ClassPathResource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * (, edition 12.0.0): the fill of {@code history.owner_key} that the import of a 1.x ledger runs is
 * the one of the schema file, read from it and not copied.
 */
@VeridgerKind("UNIT")
class HistoryOwnerKeyFillTest {

    private static final String FILE = "db/V28__history_owner_key.sql";
    private static final Pattern UPDATE_LINE = Pattern.compile("(?m)^UPDATE history SET owner_key = ");

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6498")
    @Test
    @DisplayName("the statements of the fill are the UPDATE statements of the schema file that adds history.owner_key, each one "
            + "a statement that sets the column only on a row that has none, in the order of the file, with no DDL and no comment")
    void theFillIsTheUpdatesOfTheSchemaFile() throws IOException {
        String text = new ClassPathResource(FILE).getContentAsString(StandardCharsets.UTF_8);
        // the statements keep the white space of the file: compare the two with single spaces
        String file = text.replaceAll("\\s+", " ");

        List<String> statements = HistoryOwnerKeyFill.statements();

        long updates = UPDATE_LINE.matcher(text).results().count();
        assertThat(updates).isGreaterThan(1);
        assertThat(statements).hasSize((int) updates);
        int from = 0;
        for (String written : statements) {
            String statement = written.replaceAll("\\s+", " ");
            assertThat(statement).startsWith("UPDATE history SET owner_key = ").contains("owner_key IS NULL")
                    .doesNotContain(";").doesNotContain("--").doesNotContain("ALTER ").doesNotContain("CREATE ");
            // the text of the statement is in the file, after the one before it, and ends at the semicolon
            int at = file.indexOf(statement, from);
            assertThat(at).as(statement).isGreaterThanOrEqualTo(from);
            from = at + statement.length();
            assertThat(file.charAt(from)).as("the statement ends at the separator").isEqualTo(';');
        }
        assertThat(statements).doesNotHaveDuplicates();
        // the other statements of the file, the column and its index, are no part of the fill
        assertThat(text).contains("ALTER TABLE history ADD COLUMN owner_key").contains("CREATE INDEX ix_history_owner");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6499")
    @Test
    @DisplayName("fill: only the guarded statements of the file that ends in __history_owner_key.sql are the fill; no such file, "
            + "or one without a guarded statement, is a defect of the build and never an empty fill")
    void theFillIsOnlyTheGuardedStatementsOfThatFile() {
        String text = """
                -- a; comment
                ALTER TABLE history ADD COLUMN owner_key VARCHAR(300);
                UPDATE history SET owner_key = 'a;b' WHERE owner_key IS NULL;
                UPDATE history SET owner_key = 'c' WHERE entity = 'X' AND owner_key IS NULL;
                CREATE INDEX ix ON history (id);""";
        MigrationFile fill = new MigrationFile(28, "V28__history_owner_key.sql", text, Sha256.ofText(text));
        MigrationFile other = new MigrationFile(29, "V29__other.sql", text, Sha256.ofText(text));
        MigrationFile unguarded = new MigrationFile(30, "V30__history_owner_key.sql", "UPDATE history SET owner_key = 'x';",
                Sha256.ofText("UPDATE history SET owner_key = 'x';"));

        assertThat(HistoryOwnerKeyFill.statementsOf(List.of(other, fill))).containsExactly(
                "UPDATE history SET owner_key = 'a;b' WHERE owner_key IS NULL",
                "UPDATE history SET owner_key = 'c' WHERE entity = 'X' AND owner_key IS NULL");
        for (List<MigrationFile> files : List.of(List.<MigrationFile>of(), List.of(other), List.of(unguarded))) {
            assertThatThrownBy(() -> HistoryOwnerKeyFill.statementsOf(files)).isInstanceOfSatisfying(InfrastructureException.class,
                    e -> assertThat(e.code()).isEqualTo(InfrastructureCode.SCHEMA_FILES_UNREADABLE));
        }
    }
}
