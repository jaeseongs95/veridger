// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.model.OwnerAuditEntry;
import org.veridger.domain.rule.OwnerAction;

/** Read-only keyset paging queries over {@code owner_audit} (append-only; never updates or deletes). */
@Repository
@RequiredArgsConstructor
public class OwnerAuditQueryRepository {

    private final JdbcClient jdbc;
    private final SqlBuilder sql;

    /**
     * Keyset page of {@code owner_audit} entries matching {@code actions}, newest first ({@code id DESC}).
     * {@code afterId} is exclusive ({@code id < afterId}); pass null for the first page. With {@code since}, only the rows
     * that occurred from then on.
     */
    public List<OwnerAuditEntry> pageByActions(@Nullable List<OwnerAction> actions, @Nullable Long afterId,
            @Nullable Instant since, int limit) {
        return pageByActions(actions, afterId, since, null, limit);
    }

    /** The same page; with {@code text}, only the rows whose subject or detail holds it, in any case of letters. */
    public List<OwnerAuditEntry> pageByActions(@Nullable List<OwnerAction> actions, @Nullable Long afterId,
            @Nullable Instant since, @Nullable String text, int limit) {
        if (actions == null || actions.isEmpty() || limit <= 0) {
            return List.of();
        }
        List<String> names = actions.stream().map(OwnerAction::name).toList();
        JdbcClient.StatementSpec spec = jdbc.sql(sql.applyLimit(statement(afterId != null, since != null, text != null), ":row_count"))
                .param("ops", names)
                .param("row_count", limit);
        if (afterId != null) {
            spec = spec.param("afterId", afterId);
        }
        if (since != null) {
            spec = spec.param("since", UtcTime.toDb(since));
        }
        if (text != null) {
            spec = spec.param("text", LikePattern.contains(text));
        }
        return spec.query((rs, _) -> readRow(rs)).list();
    }

    /** The page of {@link #pageByActions} with the conditions that are given. */
    private static String statement(boolean after, boolean since, boolean text) {
        StringBuilder statement = new StringBuilder(
                "SELECT id, occurred_at, actor, operation, subject, detail FROM owner_audit WHERE operation IN (:ops)");
        if (after) {
            statement.append(" AND id < :afterId");
        }
        if (since) {
            statement.append(" AND occurred_at >= :since");
        }
        if (text) {
            statement.append(" AND (LOWER(subject) LIKE LOWER(:text) ESCAPE '\\' OR LOWER(detail) LIKE LOWER(:text) ESCAPE '\\')");
        }
        return statement.append(" ORDER BY id DESC").toString();
    }

    private static OwnerAuditEntry readRow(ResultSet rs) throws SQLException {
        return new OwnerAuditEntry(
                rs.getLong("id"),
                Objects.requireNonNull(UtcTime.read(rs, "occurred_at")),
                rs.getString("actor"),
                OwnerAction.valueOf(rs.getString("operation")),
                rs.getString("subject"),
                rs.getString("detail"));
    }
}
