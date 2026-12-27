// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** The tables of the console have the number of a record in the same place. */
@VeridgerKind("UNIT")
class RecordNumberColumnTest {

    private static final Pattern HEAD = Pattern.compile("<thead.*?</thead>", Pattern.DOTALL);
    private static final Pattern COLUMN = Pattern.compile("<th\\b.*?(?:th:text|label)=\"?#\\{([^}(]+)", Pattern.DOTALL);

    /** The titles of a column of numbers or IDs of records. */
    private static final Set<String> NUMBERS = Set.of("col.id", "col.no", "milestones.number", "adrs.col.number",
            "tests.runs.run");

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8149")
    @Test
    @DisplayName("In every table of the console that has a column of numbers or IDs of the records, that column is the first one")
    void theNumberComesFirst() throws IOException {
        List<String> late = new ArrayList<>();
        int numbered = 0;
        try (var templates = Files.newDirectoryStream(Path.of("src/main/resources/templates"), "*.html")) {
            for (Path template : templates) {
                Matcher head = HEAD.matcher(Files.readString(template));
                while (head.find()) {
                    List<String> columns = COLUMN.matcher(head.group()).results().map(column -> column.group(1)).toList();
                    if (columns.stream().anyMatch(NUMBERS::contains)) {
                        numbered++;
                        if (!NUMBERS.contains(columns.getFirst())) {
                            late.add(template.getFileName() + ": " + columns);
                        }
                    }
                }
            }
        }
        assertThat(numbered).as("tables with numbers were found").isPositive();
        assertThat(late).isEmpty();
    }
}
