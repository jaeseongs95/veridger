// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import java.sql.Types;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.validation.annotation.Validated;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.validation.HasVisibleText;
import org.veridger.domain.workrule.RulesRevision;

/**
 * Append-only inserts for {@code work_rule_ack} and {@code work_rule_waiver}. Separated from
 * {@link WorkRuleMutationRepository} so write-gate and acknowledgement paths never touch {@code project_rules_head}
 * with an {@code UPDATE}.
 */
@Repository
@Validated
@RequiredArgsConstructor
public class WorkRuleAckRepository {

    private final JdbcClient jdbc;

    /**
     * Inserts an author acknowledgement row if not already present (idempotent across operation keys).
     *
     * @return true when a new row was inserted, false when the same {@code (project_id, author_id, rev_no)} already existed
     */
    public boolean insertAckIfAbsent(String projectId, String authorId, @Valid RulesRevision revision, Instant ackedAt) {
        return jdbc.sql("INSERT INTO work_rule_ack (project_id, author_id, rev_no, sha256, acked_at) "
                + "SELECT p.id, :author, :rev, :sha, :at FROM project p WHERE p.id = :project "
                + "AND NOT EXISTS (SELECT 1 FROM work_rule_ack x "
                + "WHERE x.project_id = :project AND x.author_id = :author AND x.rev_no = :rev)")
                .param("project", projectId)
                .param("author", authorId)
                .param("rev", revision.no())
                .param("sha", revision.sha256(), Types.VARCHAR)
                .param("at", UtcTime.toDb(ackedAt))
                .update() == 1;
    }

    /** Inserts an immutable completion waiver row keyed by the transition history id. */
    public void insertWaiver(long historyId, String projectId, DeliverableTarget targetEntity, String targetId,
            String toState, @Positive long rulesRev, String missingRules,
            @HasVisibleText(multiLine = true) String reason, String waivedBy, Instant waivedAt) {
        jdbc.sql("INSERT INTO work_rule_waiver (history_id, project_id, target_entity, target_id, to_state, "
                + "rules_rev, missing_rules, reason, waived_by, waived_at) "
                + "VALUES (:history, :project, :entity, :target, :state, :rev, :missing, :reason, :by, :at)")
                .param("history", historyId)
                .param("project", projectId)
                .param("entity", targetEntity.name())
                .param("target", targetId)
                .param("state", toState)
                .param("rev", rulesRev)
                .param("missing", missingRules)
                .param("reason", reason)
                .param("by", waivedBy)
                .param("at", UtcTime.toDb(waivedAt))
                .update();
    }
}
