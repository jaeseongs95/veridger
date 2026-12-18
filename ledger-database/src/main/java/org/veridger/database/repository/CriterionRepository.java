// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.util.Collection;
import java.util.List;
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

    Optional<Criterion> findById(CriterionId id);

    boolean existsById(CriterionId id);

    Optional<Criterion> findByIdKey(String key);

    List<Criterion> findByIdIn(Collection<CriterionId> ids);

    Optional<Criterion> findByProjectIdAndMilestoneIdAndCode(ProjectId projectId, String milestoneId, String code);
}
