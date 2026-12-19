// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.migrate1x.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.veridger.application.support.LedgerAppContext;
import org.veridger.application.support.RecordingDataSource;
import org.veridger.migrate1x.database.LegacyRowWriteException;
import org.veridger.migrate1x.database.LegacyTable;
import org.veridger.migrate1x.database.LegacyTargetRepository;
import org.veridger.migrate1x.fixture.LegacyFixtures;
import org.veridger.migrate1x.fixture.LegacyLedger;
import org.veridger.migrate1x.support.ImportRunners;
import org.veridger.testing.TestOwners;

/**
 * The copy pass of the 1.x import writes the rows of a table in JDBC batches: the fixture of the import
 * ({@link LegacyFixtures#rich()}) with so many more history rows that the history fills more than two batches and ends with a
 * part of one. The statements are counted at the recording data source of the context ({@link RecordingDataSource}), which
 * records the SQL text of every prepared statement: one per batch, where a write of each row alone prepares one per row.
 */
class LegacyImportBatchTest {

    /** The history rows of {@link LegacyFixtures#rich()}. */
    private static final int RICH_HISTORY = 10;

    /** The history rows added: with the rows of the fixture two full batches and a part of a third. */
    private static final int ADDED_HISTORY = 2 * LegacyTargetRepository.BATCH + 234;

    /** The first id of the added rows, above every id of the fixture. */
    private static final long FIRST_ADDED_ID = 1000;

    /** An edit of a defect of the fixture by the author of the fixture: a row the validation accepts as it is. */
    private static void history(LegacyLedger l, long id) {
        l.insert("history", "id", id, "at", LegacyLedger.at("2026-11-07T00:00:00Z").plusSeconds(id), "author_id",
                LegacyFixtures.SEED, "login", "ledger_author", "actor_assurance", "DECLARED", "entity", "defect", "entity_id",
                "OLD-D-0001", "op", "EDIT", "from_state", null, "to_state", null, "changes",
                "{\"title\":[\"old\",\"row " + id + "\"]}", "reason", "a row of a long history", "evidence_uri", null,
                "evidence_sha256", null, "corrects_id", null, "request_id",
                UUID.nameUUIDFromBytes(("request-" + id).getBytes(StandardCharsets.UTF_8)), "legacy_ref", null);
    }

    private static LegacyLedger withLongHistory() {
        LegacyLedger l = LegacyFixtures.rich();
        for (int i = 0; i < ADDED_HISTORY; i++) {
            history(l, FIRST_ADDED_ID + i);
        }
        return l;
    }

    private static LegacyImportService importer(LedgerAppContext ctx) {
        return ctx.bean(LegacyImportService.class);
    }

    private static long historyInserts(RecordingDataSource spy) {
        return spy.statements().stream().filter(LegacyTable.HISTORY.targetInsert()::equals).count();
    }

    @Test
    @DisplayName("the copy writes a table of N rows with about N / batch statements: the history of 1244 rows takes 3 prepared "
            + "inserts, not one per row")
    void theHistoryIsWrittenInBatches() {
        try (LegacyLedger legacy = withLongHistory()) {
            ImportRunners.importing(legacy, legacy.reader(), ctx -> {
                long rows = legacy.count("history");
                assertThat(rows).isEqualTo(RICH_HISTORY + ADDED_HISTORY);
                assertThat(rows % LegacyTargetRepository.BATCH).as("the last batch is a part of one").isNotZero();
                RecordingDataSource spy = ctx.spy();
                spy.clear();

                importer(ctx).importLegacy(TestOwners.OWNER);

                assertThat(historyInserts(spy)).isEqualTo((rows + LegacyTargetRepository.BATCH - 1) / LegacyTargetRepository.BATCH);
            });
        }
    }

    @Test
    @DisplayName("a history whose row count is not a multiple of the batch is copied whole: every table has the count and the "
            + "digest of the legacy side, in the import and in verify")
    void aPartLastBatchKeepsTheDigests() {
        try (LegacyLedger legacy = withLongHistory()) {
            ImportRunners.importing(legacy, legacy.reader(), ctx -> {
                ImportReport report = importer(ctx).importLegacy(TestOwners.OWNER);

                assertThat(report.tables()).allMatch(TableCheck::matches);
                assertThat(report.tables()).filteredOn(check -> check.table() == LegacyTable.HISTORY).singleElement()
                        .satisfies(check -> {
                            assertThat(check.sourceRows()).isEqualTo(RICH_HISTORY + ADDED_HISTORY);
                            assertThat(check.targetRows()).isEqualTo(RICH_HISTORY + ADDED_HISTORY);
                        });
                assertThat(ctx.jdbc().sql("SELECT COUNT(*) FROM history").query(Long.class).single())
                        .isEqualTo(RICH_HISTORY + ADDED_HISTORY);
                assertThat(importer(ctx).verify().tables()).isEqualTo(report.tables());
            });
        }
    }

    @Test
    @DisplayName("the common codes are set with one upsert batch: no read of the keys the table holds and no second batch of "
            + "updates; every code compares equal to the 1.x side afterwards")
    void theCommonCodesAreOneUpsertBatch() {
        try (LegacyLedger legacy = LegacyFixtures.rich()) {
            ImportRunners.importing(legacy, legacy.reader(), ctx -> {
                RecordingDataSource spy = ctx.spy();
                spy.clear();

                ImportReport report = importer(ctx).importLegacy(TestOwners.OWNER);

                List<String> codeStatements = spy.statements().stream()
                        .filter(sql -> sql.startsWith("INSERT INTO common_code") || sql.startsWith("UPDATE common_code")
                                || sql.startsWith("SELECT code_group, code FROM common_code"))
                        .toList();
                assertThat(codeStatements).singleElement().asString()
                        .startsWith("INSERT INTO common_code (code_group, code, ")
                        .contains(" ON CONFLICT (code_group, code) DO UPDATE SET name_ko = EXCLUDED.name_ko");
                assertThat(report.tables()).filteredOn(check -> check.table() == LegacyTable.COMMON_CODE).singleElement()
                        .satisfies(check -> assertThat(check.matches()).isTrue());
            });
        }
    }

    @Test
    @DisplayName("a row the new schema refuses in the middle of a later batch fails the import naming the table and that batch "
            + "(the keys of its first and last row), with the database error of the row (its SQLState and the failing row in "
            + "the detail) as the cause, as a write of the row alone reported it; nothing is written")
    void aRefusedRowIsNamed() {
        // the history rows in the order of the copy: the rows of the fixture, then the added ones; this one is in the middle of
        // the second batch, which holds the rows from position BATCH to 2 * BATCH - 1
        long firstOfBatch = FIRST_ADDED_ID + LegacyTargetRepository.BATCH - RICH_HISTORY;
        long lastOfBatch = firstOfBatch + LegacyTargetRepository.BATCH - 1;
        long refused = firstOfBatch + LegacyTargetRepository.BATCH / 2;
        try (LegacyLedger legacy = withLongHistory()) {
            ImportRunners.importing(legacy, legacy.reader(), ctx -> {
                // the context's account owns the copied database; the constraint goes with the database at the end of the test
                ctx.jdbc().sql("ALTER TABLE history ADD CONSTRAINT ck_history_refuses_one CHECK (id <> " + refused + ")")
                        .update();

                assertThatThrownBy(() -> importer(ctx).importLegacy(TestOwners.OWNER))
                        .isInstanceOfSatisfying(LegacyRowWriteException.class, failure -> {
                            assertThat(failure.table()).isEqualTo(LegacyTable.HISTORY);
                            assertThat(failure.first()).containsExactly("id=" + firstOfBatch);
                            assertThat(failure.last()).containsExactly("id=" + lastOfBatch);
                            // the driver names the row by its update counts or not at all (PostgreSQL marks every row of a
                            // batch failed when the failure aborts the transaction); it never names another row
                            assertThat(failure.key()).isSubsetOf(List.of("id=" + refused));
                            assertThat(failure).hasMessageContaining("history").hasMessageContaining("id=" + firstOfBatch)
                                    .hasMessageContaining("id=" + lastOfBatch);
                            assertThat(failure.getCause()).isInstanceOf(DataAccessException.class)
                                    .hasMessageContaining(LegacyTable.HISTORY.targetInsert());
                        })
                        // 23514: check_violation (PostgreSQL error codes, class 23 integrity constraint violation); the detail
                        // of the server error is "Failing row contains (<the values of the row>)", the id first
                        .rootCause().isInstanceOfSatisfying(SQLException.class, cause -> {
                            assertThat(cause.getSQLState()).isEqualTo("23514");
                            assertThat(cause.getMessage()).contains("ck_history_refuses_one").contains("(" + refused + ",");
                        });

                assertThat(ctx.jdbc().sql("SELECT COUNT(*) FROM history").query(Long.class).single()).isZero();
                assertThat(ctx.jdbc().sql("SELECT COUNT(*) FROM project").query(Long.class).single()).isZero();
            });
        }
    }
}
