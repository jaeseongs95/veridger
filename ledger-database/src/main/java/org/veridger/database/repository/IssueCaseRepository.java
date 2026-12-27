// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.veridger.domain.model.IssueCase;
import org.veridger.domain.value.IssueId;
import org.springframework.data.jdbc.repository.query.Query;
import org.springframework.data.repository.Repository;

/** Observed cases of issues: insert and read only. */
public interface IssueCaseRepository extends Repository<IssueCase, Long>, Insertable<IssueCase> {

    Optional<IssueCase> findById(Long id);

    List<IssueCase> findByIssueIdOrderById(IssueId issueId);

    /** The cases of several issues in id order; every case holds its issue id (callers cut the list into chunks). */
    List<IssueCase> findByIssueIdInOrderById(Collection<IssueId> issueIds);

    /** The cases of all issues of a project in id order. */
    @Query("SELECT c.id, c.issue_id, c.observation, c.evidence, c.source_quote, c.observed_at, c.recorded_by, c.recorded_at "
            + "FROM issue_case c JOIN issue i ON i.id = c.issue_id WHERE i.project_id = :project ORDER BY c.id")
    List<IssueCase> ofProject(String project);
}
