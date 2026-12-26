// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.CriterionVersionArchiveRepository;
import org.veridger.database.repository.CriterionVersionArchiveRepository.Archived;
import org.veridger.database.repository.CriterionVersionArchiveRepository.SourceKind;
import org.veridger.database.support.LedgerDatabaseExtension;
import org.veridger.database.support.SchemaCopy;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.testplatform.database.TestSql;

/**
 * CVL-04: the read-only archive of the 12.x links of a release criterion to another version and the history reads that fill it.
 * The archive repository reads and writes what it is given, in a database of each test (its reads without a project see every
 * row). The keys of the table are in {@code ConstraintTest}, and that the application account may only read it is in
 * {@code DmlAccountTest}.
 */
@VeridgerKind("INT")
@ExtendWith(LedgerDatabaseExtension.class)
class CriterionVersionArchiveTest {

    private static final Instant T0 = Instant.parse("2026-12-07T10:00:00Z");

    private static void seedLedger(JdbcClient jdbc) {
        jdbc.sql("""
                INSERT INTO project (id, code, title, next_issue_no, next_spec_no, next_task_no, version, created_by)
                VALUES ('alpha', 'ALPHA', 'Alpha', 0, 0, 0, 1, 'user:owner'),
                       ('beta', 'BETA', 'Beta', 0, 0, 0, 1, 'user:owner')
                """).update();
        jdbc.sql("""
                INSERT INTO milestone (id, project_id, name, status, sort_order)
                VALUES ('v-1', 'alpha', '1.0', 'ACTIVE', 1), ('v-2', 'alpha', '2.0', 'ACTIVE', 2),
                       ('b-1', 'beta', '1.0', 'ACTIVE', 1)
                """).update();
        jdbc.sql("""
                INSERT INTO milestone_criterion (id, id_key, project_id, milestone_id, code, criterion_text, state, version,
                                                 created_by)
                VALUES ('ALPHA-C-1', 'ALPHA-C-1', 'alpha', 'v-1', 'G1', 'gate', 'UNKNOWN', 1, 'claude:a')
                """).update();
    }

    private static void insertAudit(JdbcClient jdbc, long id, String operation) {
        jdbc.sql("INSERT INTO owner_audit (id, occurred_at, actor, operation, subject) VALUES (:id, :at, 'cli:alice', "
                + ":op, 'subject')").param("id", id).param("at", Timestamp.from(T0)).param("op", operation).update();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0433")
    @Test
    @DisplayName("CVL-04: the archive repository inserts a row with every value, reads it back by project and by criterion, tells whether a row of a key exists (case of the name included), and reads the criterion LINK / UNLINK history rows in order, of one project or of all; audited() and auditedSubjects() find an audit row only of its operation and exact subject")
    void theArchiveRepositoryReadsAndWritesWhatItIsGiven() {
        try (SchemaCopy schema = SchemaCopy.latest()) {
            JdbcClient jdbc = TestSql.client(schema.dataSource());
            seedLedger(jdbc);
            CriterionVersionArchiveRepository archive = new CriterionVersionArchiveRepository(jdbc);
            Archived kept = new Archived("alpha", "ALPHA-C-1", "2.0", "v-2", "v-2", SourceKind.HISTORY_KEEP, 41L,
                    T0.plusNanos(1_000), "cli:alice");
            Archived backup = new Archived("alpha", "ALPHA-C-1", "2.0-rc", null, "v-2", SourceKind.BACKUP, null, T0,
                    "cli:bob");
            Archived fromHistory = new Archived("alpha", "ALPHA-C-1", "2.5", null, "v-2", SourceKind.HISTORY, 42L,
                    T0.plusNanos(2_000), "cli:carol");
            archive.insert(kept);
            archive.insert(backup);
            archive.insert(fromHistory);

            assertThat(archive.archived(null)).containsExactly(kept, backup, fromHistory);
            assertThat(archive.archived("alpha")).containsExactly(kept, backup, fromHistory);
            assertThat(archive.archived("beta")).isEmpty();
            assertThat(archive.archivedOf(List.of("ALPHA-C-1", "ALPHA-C-404"))).containsOnlyKeys("ALPHA-C-1")
                    .containsEntry("ALPHA-C-1", List.of(kept, backup, fromHistory));
            assertThat(archive.archivedOf(List.of())).isEmpty();
            assertThat(archive.exists("alpha", "ALPHA-C-1", "2.0")).isTrue();
            assertThat(archive.exists("alpha", "ALPHA-C-1", "2.0-RC")).isFalse();
            assertThat(archive.exists("beta", "ALPHA-C-1", "2.0")).isFalse();

            history(jdbc, 5, "alpha", "CRITERION", "LINK", "{\"project_version\":[null,\"2.0\"]}");
            history(jdbc, 6, "beta", "CRITERION", "UNLINK", "{\"project_version\":[\"1.0\",null]}");
            history(jdbc, 7, "alpha", "CRITERION", "EDIT", "{}");
            history(jdbc, 8, "alpha", "CRITERION_LINK", "LINK", "{}");
            history(jdbc, 9, "alpha", "CRITERION", "UNLINK", "{\"project_version\":[\"2.0\",null]}");
            assertThat(archive.linkHistory(null)).extracting(CriterionVersionArchiveRepository.LinkHistoryRow::id)
                    .containsExactly(5L, 6L, 9L);
            assertThat(archive.linkHistory("alpha")).containsExactly(
                    new CriterionVersionArchiveRepository.LinkHistoryRow(5, "alpha", "ALPHA-C-1", "LINK",
                            "{\"project_version\":[null,\"2.0\"]}"),
                    new CriterionVersionArchiveRepository.LinkHistoryRow(9, "alpha", "ALPHA-C-1", "UNLINK",
                            "{\"project_version\":[\"2.0\",null]}"));

            insertAudit(jdbc, 1, "CRIT_LINK_DISCARDED");
            jdbc.sql("UPDATE owner_audit SET subject = 'ALPHA-C-1|2.0' WHERE id = 1").update();
            insertAudit(jdbc, 2, "CRIT_LINK_RESTORED");
            jdbc.sql("UPDATE owner_audit SET subject = 'ALPHA-C-1|3.0' WHERE id = 2").update();
            assertThat(archive.audited(OwnerAction.CRIT_LINK_DISCARDED, "ALPHA-C-1|2.0")).isTrue();
            assertThat(archive.audited(OwnerAction.CRIT_LINK_DISCARDED, "ALPHA-C-1|3.0")).isFalse();
            assertThat(archive.audited(OwnerAction.CRIT_LINK_DISCARDED, "alpha-c-1|2.0")).isFalse();
            assertThat(archive.audited(OwnerAction.CRIT_LINK_RESTORED, "ALPHA-C-1|3.0")).isTrue();
            assertThat(archive.auditedSubjects(OwnerAction.CRIT_LINK_RESTORED, null)).isEmpty();
            assertThat(archive.auditedSubjects(OwnerAction.CRIT_LINK_RESTORED, List.of())).isEmpty();
            assertThat(archive.auditedSubjects(OwnerAction.CRIT_LINK_RESTORED,
                    List.of("ALPHA-C-1|3.0", "alpha-c-1|3.0", "ALPHA-C-1|2.0"))).containsExactly("ALPHA-C-1|3.0");
        }
    }

    private static void history(JdbcClient jdbc, long id, String project, String entity, String op, String changes) {
        jdbc.sql("INSERT INTO history (id, occurred_at, author_id, login, actor_assurance, entity, entity_id, op, changes, "
                + "reason, operation_key, project_id) VALUES (:id, :at, 'claude:old', 'ledger_author', 'DECLARED', :entity, "
                + "'ALPHA-C-1', :op, :changes, 'a reason of length', :key, :project)")
                .param("id", id).param("at", Timestamp.from(T0)).param("entity", entity).param("op", op)
                .param("changes", changes).param("key", "h-" + id).param("project", project).update();
    }
}
