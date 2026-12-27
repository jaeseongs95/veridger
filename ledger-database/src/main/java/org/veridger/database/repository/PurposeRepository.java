// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.rule.PurposeState;

/**
 * The purposes of the projects ({@code purpose}). A purpose is written when it is proposed and changed with its version, so a
 * change made since the caller read it is refused. Like every repository it joins the transaction of its caller and opens none.
 */
@Repository
@RequiredArgsConstructor
public class PurposeRepository {

    /**
     * A purpose: its text, where it stands, the text that an agent proposed in its place ({@code proposedText}, for a confirmed
     * purpose), who proposed it and when, and who confirmed it and when.
     */
    public record Purpose(String id, String projectId, long purposeNo, String text, PurposeState state,
            @Nullable String proposedText, String proposedBy, Instant proposedAt, @Nullable String confirmedBy,
            @Nullable Instant confirmedAt, long version) {
    }

    private static final String COLUMNS = "id, project_id, purpose_no, purpose_text, state, proposed_text, proposed_by, "
            + "proposed_at, confirmed_by, confirmed_at, version";

    private final JdbcClient jdbc;

    public void insert(Purpose p) {
        jdbc.sql("INSERT INTO purpose (" + COLUMNS + ") VALUES (:id, :project, :no, :text, :state, :proposed, :by, :at, "
                + ":confirmedBy, :confirmedAt, :version)")
                .param("id", p.id()).param("project", p.projectId()).param("no", p.purposeNo()).param("text", p.text())
                .param("state", p.state().name()).param("proposed", p.proposedText()).param("by", p.proposedBy())
                .param("at", UtcTime.toDb(p.proposedAt())).param("confirmedBy", p.confirmedBy())
                .param("confirmedAt", p.confirmedAt() == null ? null : UtcTime.toDb(p.confirmedAt()))
                .param("version", p.version()).update();
    }

    /** Writes the purpose over the one of version {@code expected}; whether that was still the stored version. */
    public boolean update(Purpose p, long expected) {
        return jdbc.sql("UPDATE purpose SET purpose_text = :text, state = :state, proposed_text = :proposed, "
                + "proposed_by = :by, proposed_at = :at, confirmed_by = :confirmedBy, confirmed_at = :confirmedAt, "
                + "version = :version WHERE id = :id AND version = :expected")
                .param("text", p.text()).param("state", p.state().name()).param("proposed", p.proposedText())
                .param("by", p.proposedBy()).param("at", UtcTime.toDb(p.proposedAt())).param("confirmedBy", p.confirmedBy())
                .param("confirmedAt", p.confirmedAt() == null ? null : UtcTime.toDb(p.confirmedAt()))
                .param("version", p.version()).param("id", p.id()).param("expected", expected).update() == 1;
    }

    public Optional<Purpose> find(String id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM purpose WHERE id = :id").param("id", id).query((rs, _) -> row(rs))
                .optional();
    }

    /** The purposes of a project in the order of their numbers. */
    public List<Purpose> ofProject(String project) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM purpose WHERE project_id = :project ORDER BY purpose_no")
                .param("project", project).query((rs, _) -> row(rs)).list();
    }

    private static Purpose row(ResultSet rs) throws SQLException {
        return new Purpose(rs.getString("id"), rs.getString("project_id"), rs.getLong("purpose_no"),
                rs.getString("purpose_text"), PurposeState.valueOf(rs.getString("state")), rs.getString("proposed_text"),
                rs.getString("proposed_by"), UtcTime.readPresent(rs, "proposed_at"),
                rs.getString("confirmed_by"), UtcTime.read(rs, "confirmed_at"), rs.getLong("version"));
    }
}
