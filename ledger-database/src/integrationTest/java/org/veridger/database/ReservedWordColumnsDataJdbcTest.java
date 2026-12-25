// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.database.support.LedgerDataJdbcTest;
import org.veridger.database.repository.HistoryRepository;
import org.veridger.database.repository.OwnerAuditRepository;
import org.veridger.database.repository.SessionGrantRepository;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.model.OwnerAuditEntry;
import org.veridger.domain.model.SessionGrant;
import org.veridger.domain.rule.ActorAssurance;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.JsonDocument;
import org.veridger.domain.value.OperationKey;
import org.veridger.domain.value.ProjectId;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * REPO-061 (F10): the three records whose column names are not the names of their components ({@code at} is stored in
 * {@code occurred_at}, {@code scope} in {@code grant_scope}, because AT and SCOPE are reserved words of SQL:2003) are written and
 * read through their repositories, and the text of the columns is what the schema files say.
 */
@VeridgerKind("INT")
@LedgerDataJdbcTest
class ReservedWordColumnsDataJdbcTest {

    private static final Instant WHEN = Instant.parse("2026-11-05T10:00:00.123456Z");

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private SessionGrantRepository grants;

    @Autowired
    private HistoryRepository history;

    @Autowired
    private OwnerAuditRepository audit;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0492")
    @Test
    @DisplayName("REPO-061 a grant keeps its scope in grant_scope, a history row and an audit row their time in occurred_at")
    void theRenamedColumnsAreWrittenAndRead() {
        jdbc.sql("INSERT INTO project (id, code, title, version, created_by) VALUES ('P1', 'P1', 'p', 1, 'user:owner')")
                .update();

        grants.insert(SessionGrant.issue(1L, AuthorId.of("claude:a"), ProjectId.of("P1"), Scope.DELIVERABLE_ADD,
                AuthorId.OWNER, WHEN, null, null));
        history.insert(new HistoryEntry(1L, WHEN, AuthorId.of("claude:a"), "ledger_author", ActorAssurance.DECLARED,
                HistoryEntity.ISSUE, "P1-I-0001", HistoryOp.CREATE, null, null, JsonDocument.EMPTY_OBJECT, null,
                "a reason of enough length", null, null, null, new OperationKey(UUID.randomUUID().toString()),
                null, null));
        audit.insert(new OwnerAuditEntry(1L, WHEN, "token:owner", OwnerAction.GRANT_ISSUED, "claude:a|P1", null));

        assertThat(jdbc.sql("SELECT grant_scope FROM session_grant WHERE id = 1").query(String.class).single())
                .isEqualTo("DELIVERABLE_ADD");
        assertThat(grants.findById(1L)).get().extracting(SessionGrant::scope).isEqualTo(Scope.DELIVERABLE_ADD);
        assertThat(history.findById(1L)).get().extracting(HistoryEntry::at).isEqualTo(WHEN);
        assertThat(audit.findBySubjectOrderById("claude:a|P1")).extracting(OwnerAuditEntry::at).containsExactly(WHEN);
        assertThat(jdbc.sql("SELECT occurred_at FROM history WHERE id = 1").query(java.time.LocalDateTime.class)
                .single()).hasToString("2026-11-05T10:00:00.123456");
        assertThat(jdbc.sql("SELECT occurred_at FROM owner_audit WHERE id = 1").query(java.time.LocalDateTime.class)
                .single()).hasToString("2026-11-05T10:00:00.123456");
    }
}
