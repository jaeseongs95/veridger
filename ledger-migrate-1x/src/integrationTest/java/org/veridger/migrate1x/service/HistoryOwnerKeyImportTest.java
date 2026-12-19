// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.migrate1x.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.migrate1x.fixture.LegacyFixtures;
import org.veridger.migrate1x.fixture.LegacyLedger;
import org.veridger.migrate1x.support.ImportRunners;
import org.veridger.testing.TestOwners;

/**
 * (, edition 12.0.0): the history of an imported 1.x ledger stores the owner of each row where the
 * owner is certain, as a database migrated to V28 does (the import runs the {@code UPDATE} statements of the schema file on the
 * copied rows), and stores none where it is not. The fixture of the import ({@link LegacyFixtures#rich()}) with one more history
 * row of each kind that has an owner.
 */
class HistoryOwnerKeyImportTest {

    /** A history row of 1.x (the columns of the table, the old names of the entity). */
    private static void history(LegacyLedger l, long id, String entity, String entityId, String op) {
        l.insert("history", "id", id, "at", LegacyLedger.at("2026-11-07T00:00:00Z"), "author_id", LegacyFixtures.SEED, "login",
                "ledger_author", "actor_assurance", "DECLARED", "entity", entity, "entity_id", entityId, "op", op,
                "from_state", null, "to_state", null, "changes", "{}", "reason", "t0013b-09: a row of " + entity,
                "evidence_uri", null, "evidence_sha256", null, "corrects_id", null, "request_id",
                UUID.nameUUIDFromBytes(("request-" + id).getBytes(StandardCharsets.UTF_8)), "legacy_ref", null);
    }

    private static LegacyLedger withOwnedRows() {
        LegacyLedger l = LegacyFixtures.rich();
        // the rows whose owner is certain: the issue before the first |, the one criterion that is followed by | and an existing
        // task, the issue of a deliverable (with the prefix of the key and without it)
        history(l, 101, "defect_task", "OLD-D-0001|OLD-T-1", "LINK");
        history(l, 102, "defect_relation", "OLD-D-0001|OLD-D-0002|same_site", "LINK");
        history(l, 103, "defect_case", "OLD-D-0002|5", "CREATE");
        history(l, 104, "defect_fix", "issue:E2E-D-0007@code_change:" + "a".repeat(40), "LINK");
        history(l, 105, "defect_fix", "OLD-D-0001@code_change:" + "b".repeat(40), "LINK");
        history(l, 106, "condition_link", "OLD-PIPE-C|T", "LINK");
        // the rows whose owner is not certain: the criteria OLD-PIPE-C and OLD-PIPE-C|A both fit a key that goes on with
        // | and the id of a task (A|T, T), no issue of the key, no deliverable of a task, the row of an entity itself
        history(l, 107, "condition_link", "OLD-PIPE-C|A|T", "LINK");
        history(l, 108, "defect_task", "NOPE-D-1|OLD-T-1", "LINK");
        history(l, 109, "defect_fix", "task:T@code_change:" + "c".repeat(40), "LINK");
        history(l, 110, "defect", "OLD-D-0001", "EDIT");
        return l;
    }

    @Test
    @DisplayName("import: the history rows of an imported 1.x ledger store their owner where it is certain (the issue of a case, "
            + "task link, relation and deliverable, the one criterion of a criterion link) and none where it is not (two criteria fit, "
            + "no such issue, no deliverable of the target, a row of an entity itself, the plain numbers of the 1.x case and fix rows), "
            + "and the comparison of the import and verify are not changed by the column")
    void theImportedHistoryStoresTheOwnerWhereItIsCertain() {
        try (LegacyLedger legacy = withOwnedRows()) {
            ImportRunners.importing(legacy, legacy.reader(), ctx -> {
                LegacyImportService service = ctx.bean(LegacyImportService.class);

                ImportReport report = service.importLegacy(TestOwners.OWNER);

                assertThat(report.tables()).as("every table matched, owner_key is no part of a digest").isNotEmpty();
                Map<Long, @Nullable String> owners = new HashMap<>();
                for (Map<String, @Nullable Object> row : ctx.jdbc().sql("SELECT id, owner_key FROM history").query().listOfRows()) {
                    owners.put(idOf(row), (String) row.get("owner_key"));
                }
                Map<Long, @Nullable String> expected = new HashMap<>();
                // the rows of the fixture: the issue, task and fix rows of an entity itself and the plain numbers of a case and a
                // fix have none; the link of the criterion OLD-C-1 to the task OLD-T-1 has the criterion
                for (long id : new long[] {1, 2, 3, 5, 8, 13, 21, 55, 57}) {
                    expected.put(id, null);
                }
                expected.put(34L, "OLD-C-1");
                expected.put(101L, "OLD-D-0001");
                expected.put(102L, "OLD-D-0001");
                expected.put(103L, "OLD-D-0002");
                expected.put(104L, "E2E-D-0007");
                expected.put(105L, "OLD-D-0001");
                expected.put(106L, "OLD-PIPE-C");
                for (long id : new long[] {107, 108, 109, 110}) {
                    expected.put(id, null);
                }
                assertThat(owners).containsExactlyInAnyOrderEntriesOf(expected);

                Map<Long, @Nullable String> projects = new HashMap<>();
                for (Map<String, @Nullable Object> row : ctx.jdbc().sql("SELECT id, project_id FROM history").query().listOfRows()) {
                    projects.put(idOf(row), (String) row.get("project_id"));
                }
                Map<Long, @Nullable String> expectedProjects = new HashMap<>();
                for (long id : new long[] {1, 2, 3, 8, 13, 21, 34, 101, 102, 103, 105, 106, 110}) {
                    expectedProjects.put(id, "old");
                }
                for (long id : new long[] {5, 104}) {
                    expectedProjects.put(id, "e2e");
                }
                for (long id : new long[] {55, 57, 107, 108, 109}) {
                    expectedProjects.put(id, null);
                }
                assertThat(projects).containsExactlyInAnyOrderEntriesOf(expectedProjects);

                // the import compares the new schema with the legacy side in the same run; a later check does too
                service.verify();
                service.verifyMoved();
            });
        }
    }

    /** The key of a history row (never null). */
    private static long idOf(Map<String, @Nullable Object> row) {
        return ((Number) Objects.requireNonNull(row.get("id"), "history.id is the key")).longValue();
    }
}
