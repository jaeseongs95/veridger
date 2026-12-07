// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.database.schema.GrantTemplate;

/**
 * The fixed read statements of the start check and the grant template stay one list: every table the template grants has its
 * statement, no statement is kept for a table the template does not grant, and each statement reads no row of its own table.
 */
class TableReadProbesTest {

    @Test
    @DisplayName("FUP-35: every table of the packaged grant template has a fixed read statement of that table that reads no row, and no statement is kept for another table; a table without a statement is refused before any statement")
    void everyGrantedTableHasItsFixedReadStatement() {
        List<String> granted = GrantTemplate.packaged().tables();
        assertThat(TableReadProbes.tables()).as("the tables with a statement are the tables of the template")
                .containsExactlyInAnyOrderElementsOf(granted);
        for (String table : granted) {
            assertThat(TableReadProbes.of(table)).as(table).isEqualTo("SELECT COUNT(*) FROM " + table + " WHERE 1 = 0");
        }

        for (String unknown : List.of("no_such_table", "Milestone Criterion", "")) {
            assertThatThrownBy(() -> TableReadProbes.of(unknown)).as(unknown).isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("no read probe");
            assertThatThrownBy(() -> new SchemaHistoryRepository(null, null).probeRead(unknown)).as(unknown)
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }
}
