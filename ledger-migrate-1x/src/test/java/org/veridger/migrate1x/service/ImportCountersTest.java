// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.migrate1x.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.migrate1x.database.LegacyRow;
import org.veridger.migrate1x.database.LegacyTable;

/**
 * The project counters that the import continues from: every legacy id that the server would issue again must be counted, so
 * that the counter is never behind the records (an issued number that a record holds is refused as an integrity failure).
 */
class ImportCountersTest {

    private static LegacyRow row(@Nullable Object... kv) {
        Map<String, @Nullable Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return new LegacyRow(m);
    }

    private static ImportCounters twoProjects() {
        ImportCounters counters = new ImportCounters();
        counters.collect(LegacyTable.PROJECT, row("id", "a", "code", "AAA"));
        counters.collect(LegacyTable.PROJECT, row("id", "b", "code", "BBB"));
        return counters;
    }

    @Test
    @DisplayName("a task id in another case counts by its key: aaa-t-0005 is the id AAA-T-0005 the server would issue")
    void aTaskIdCountsByItsKey() {
        ImportCounters counters = twoProjects();
        counters.collect(LegacyTable.TASK, row("id", "aaa-t-0005", "project_id", "a"));
        counters.collect(LegacyTable.TASK, row("id", "AAA-T-0002", "project_id", "a"));

        assertThat(counters.taskNumber("a")).isEqualTo(5);
    }

    @Test
    @DisplayName("an issue or task id counts for the project its code names, not for the project that holds the row")
    void anIdCountsForTheProjectOfItsCode() {
        ImportCounters counters = twoProjects();
        counters.collect(LegacyTable.DEFECT, row("id", "BBB-D-0007", "project_id", "a"));
        counters.collect(LegacyTable.DEFECT, row("id", "AAA-D-0002", "project_id", "a"));
        counters.collect(LegacyTable.TASK, row("id", "BBB-T-0009", "project_id", "a"));

        assertThat(counters.issueNumber("b")).isEqualTo(7);
        assertThat(counters.issueNumber("a")).isEqualTo(2);
        assertThat(counters.taskNumber("b")).isEqualTo(9);
        assertThat(counters.taskNumber("a")).isZero();
    }

    @Test
    @DisplayName("a free task id, one with fewer than four digits and an unknown project count for nothing")
    void freeIdsCountForNothing() {
        ImportCounters counters = twoProjects();
        counters.collect(LegacyTable.TASK, row("id", "AAA-T-1", "project_id", "a"));
        counters.collect(LegacyTable.TASK, row("id", "AAA-T-UNKNOWN", "project_id", "a"));
        counters.collect(LegacyTable.TASK, row("id", "aaa-t-lower", "project_id", "a"));
        counters.collect(LegacyTable.DEFECT, row("id", "CCC-D-0004", "project_id", "a"));

        assertThat(counters.taskNumber("a")).isZero();
        assertThat(counters.issueNumber("a")).isZero();
        assertThat(counters.issueNumber("c")).isZero();
        assertThat(counters.issueNumber(null)).isZero();
    }
}
