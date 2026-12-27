// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.model.ReviewGuidelines;

/** The versions of the review guidelines, which are only ever added. */
@Repository
@RequiredArgsConstructor
public class ReviewGuidelinesRepository {

    private final JdbcClient jdbc;

    /** The newest version; none before the owner saved one. */
    public Optional<ReviewGuidelines> newest() {
        return jdbc.sql("SELECT version, guidelines_text, saved_by, saved_at FROM review_guidelines "
                + "WHERE version = (SELECT MAX(version) FROM review_guidelines)")
                .query((rs, _) -> new ReviewGuidelines(rs.getLong("version"), rs.getString("guidelines_text"),
                        rs.getString("saved_by"), UtcTime.readPresent(rs, "saved_at"))).optional();
    }

    /** Whether the newest version has a text for the reviewers. */
    public boolean inEffect() {
        return jdbc.sql("SELECT COUNT(*) FROM review_guidelines WHERE version = (SELECT MAX(version) FROM review_guidelines) "
                + "AND guidelines_text <> ''").query(Long.class).single() > 0;
    }

    public void insert(ReviewGuidelines guidelines) {
        jdbc.sql("INSERT INTO review_guidelines (version, guidelines_text, saved_by, saved_at) VALUES (:version, :text, :by, :at)")
                .param("version", guidelines.version()).param("text", guidelines.text()).param("by", guidelines.savedBy())
                .param("at", UtcTime.toDb(guidelines.savedAt())).update();
    }
}
