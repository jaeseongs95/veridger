// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.migrate1x.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.migrate1x.fixture.LegacyFixtures;
import org.veridger.migrate1x.fixture.LegacyLedger;
import org.veridger.migrate1x.support.ImportRunners;
import org.veridger.testing.TestOwners;
import tools.jackson.databind.json.JsonMapper;

/**
 * MIG-025: PostgreSQL to PostgreSQL, the 1.x ledger and the new schema in the one database. The cases MIG-001 .. MIG-003
 * ({@code LegacyImportTest}) run on that pair on the PostgreSQL of the test PC; this case shows what the pair is: one
 * database, two schemas, the 1.x columns of the types {@code jsonb}, {@code uuid} and {@code timestamptz}, which the import
 * reads as text (the first two) and as an instant (the last), and the rows that arrive are equal on both sides.
 */
class LegacyPostgresSourceTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static String text(Map<String, @Nullable Object> row, String column) {
        return String.valueOf(row.get(column));
    }

    @Test
    @DisplayName("MIG-025: the 1.x ledger and the new schema are two schemas of one PostgreSQL database; the 1.x history has jsonb, uuid and timestamptz columns; every row arrives with the same text of changes, the same request id as operation key and the same UTC instant")
    void mig025_oneDatabaseTwoSchemas() {
        LegacyLedger legacy = LegacyFixtures.rich();
        try (legacy) {
            ImportRunners.importingInTheLegacyDatabase(legacy, legacy.reader(), ctx -> {
                ImportReport report = ctx.bean(LegacyImportService.class).importLegacy(TestOwners.OWNER);
                assertThat(report.tables()).isNotEmpty().allMatch(TableCheck::matches);

                String targetDatabase = ctx.jdbc().sql("SELECT current_database()").query(String.class).single();
                String sourceDatabase = text(legacy.rows("SELECT current_database() AS db").getFirst(), "db");
                assertThat(sourceDatabase).isEqualTo(targetDatabase);
                String targetSchema = ctx.jdbc().sql("SELECT current_schema()").query(String.class).single();
                assertThat(legacy.schema()).isNotEqualTo(targetSchema);

                List<Map<String, @Nullable Object>> types = legacy.rows("SELECT column_name, data_type FROM information_schema.columns "
                        + "WHERE table_schema = ? AND table_name = 'history' AND column_name IN ('changes', 'request_id', 'at') "
                        + "ORDER BY column_name", legacy.schema());
                assertThat(types).extracting(row -> text(row, "column_name") + ":" + text(row, "data_type"))
                        .containsExactly("at:timestamp with time zone", "changes:jsonb", "request_id:uuid");

                List<Map<String, @Nullable Object>> legacyRows = legacy.rows(
                        "SELECT id, changes::text AS changes, request_id::text AS key, "
                        + "to_char(\"at\" AT TIME ZONE 'UTC', 'YYYY-MM-DD HH24:MI:SS.US') AS instant FROM " + legacy.schema()
                        + ".history ORDER BY id");
                List<Map<String, @Nullable Object>> rows = ctx.jdbc().sql("SELECT id, changes AS changes, operation_key AS key, "
                        + "to_char(occurred_at, 'YYYY-MM-DD HH24:MI:SS.US') AS instant FROM history ORDER BY id")
                        .query().listOfRows();
                assertThat(rows).as("every legacy history row arrives").hasSameSizeAs(legacyRows).isNotEmpty();
                for (int i = 0; i < rows.size(); i++) {
                    Map<String, @Nullable Object> source = legacyRows.get(i);
                    Map<String, @Nullable Object> target = rows.get(i);
                    assertThat(text(target, "id")).as("id of row %d", i).isEqualTo(text(source, "id"));
                    assertThat((Object) JSON.readTree(text(target, "changes"))).as("changes of row %d", i)
                            .isEqualTo(JSON.readTree(text(source, "changes")));
                    assertThat(text(target, "key")).as("operation key of row %d", i).isEqualTo(text(source, "key"));
                    assertThat(text(target, "instant")).as("UTC instant of row %d", i).isEqualTo(text(source, "instant"));
                }
            });
        }
    }
}
