// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.database.schema.HistoryOwnerKeyFill;
import org.springframework.core.io.ClassPathResource;

/**
 * T0013B-08 (PG_LEDGER_MCP-T-0013, edition 11.1.0): the fill of {@code history.owner_key} that the import of a 1.x ledger runs is
 * the one of the schema file, read from it and not copied.
 */
class HistoryOwnerKeyFillTest {

    private static final String FILE = "db/V28__history_owner_key.sql";
    private static final Pattern UPDATE_LINE = Pattern.compile("(?m)^UPDATE history SET owner_key = ");

    @Test
    @DisplayName("T0013B-08 the statements of the fill are the UPDATE statements of the schema file that adds history.owner_key, each one "
            + "a statement that sets the column only on a row that has none, in the order of the file, with no DDL and no comment")
    void theFillIsTheUpdatesOfTheSchemaFile() throws IOException {
        String text = new ClassPathResource(FILE).getContentAsString(StandardCharsets.UTF_8);
        // the script reader of Spring joins the white space of a statement to single spaces: compare with the file the same way
        String file = text.replaceAll("\\s+", " ");

        List<String> statements = HistoryOwnerKeyFill.statements();

        long updates = UPDATE_LINE.matcher(text).results().count();
        assertThat(updates).isGreaterThan(1);
        assertThat(statements).hasSize((int) updates);
        int from = 0;
        for (String statement : statements) {
            assertThat(statement).startsWith("UPDATE history SET owner_key = ").contains("owner_key IS NULL")
                    .doesNotContain(";").doesNotContain("--").doesNotContain("ALTER ").doesNotContain("CREATE ");
            // the text of the statement is in the file, after the one before it, and ends at the semicolon
            int at = file.indexOf(statement, from);
            assertThat(at).as(statement).isGreaterThanOrEqualTo(from);
            from = at + statement.length();
            assertThat(file.charAt(from)).as("the statement ends at the separator").isEqualTo(';');
        }
        assertThat(statements).doesNotHaveDuplicates();
    }
}
