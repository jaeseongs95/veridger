// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.veridger.domain.model.Issue;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.ProjectId;
import org.springframework.data.repository.Repository;

/**
 * Issues: save (insert when version is 0, optimistic lock update otherwise) and read.
 *
 * <p>Ids are compared exactly by the database: a collation that ignores case or accents is refused when the database is
 * connected ({@code IdentifierComparison}).
 */
public interface IssueRepository extends Repository<Issue, IssueId>, CaseSequence, IssueMergeGuard {

    <S extends Issue> S save(S issue);

    Optional<Issue> findById(IssueId id);

    boolean existsById(IssueId id);

    List<Issue> findByProjectIdAndStatus(ProjectId projectId, IssueStatus status);

    List<Issue> findByMergedInto(IssueId mergedInto);

    List<Issue> findByIdIn(Collection<IssueId> ids);
}
