// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.veridger.domain.model.Criterion;
import org.veridger.domain.value.CriterionId;
import org.veridger.domain.value.ProjectId;
import org.springframework.data.repository.Repository;

/**
 * Milestone criteria ({@code milestone_criterion}): save and exact-id read.
 */
public interface CriterionRepository extends Repository<Criterion, CriterionId>, CriterionPin {

    <S extends Criterion> S save(S criterion);

    /** Raw fetch that may return a sibling differing only in case on case-insensitive collations. */
    Optional<Criterion> findOneById(CriterionId id);

    default Optional<Criterion> findById(CriterionId id) {
        return findOneById(id).filter(row -> Objects.equals(row.id(), id));
    }

    default boolean existsById(CriterionId id) {
        return findById(id).isPresent();
    }

    Optional<Criterion> findByIdKey(String key);

    /** Raw fetch of several criteria; like {@link #findOneById} it may return a differently cased row, compare the id. */
    List<Criterion> findByIdIn(Collection<CriterionId> ids);

    Optional<Criterion> findByProjectIdAndMilestoneIdAndCode(ProjectId projectId, String milestoneId, String code);
}
