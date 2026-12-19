// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.veridger.domain.model.Spec;
import org.veridger.domain.rule.SpecStatus;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.SpecId;
import org.springframework.data.repository.Repository;

/**
 * Specifications ({@code spec}): save (insert when version is 0, optimistic lock update otherwise) and read.
 *
 * <p>Ids are compared exactly by the database ({@code IdentifierComparison}); {@link #findByIdKey} detects case-folded
 * duplicates via {@code id_key}.
 */
public interface SpecRepository extends Repository<Spec, SpecId>, SpecPin {

    <S extends Spec> S save(S spec);

    Optional<Spec> findById(SpecId id);

    boolean existsById(SpecId id);

    Optional<Spec> findByIdKey(String key);

    List<Spec> findByProjectIdAndStatus(ProjectId projectId, SpecStatus status);

    List<Spec> findByParentId(SpecId parentId);

    List<Spec> findByIdIn(Collection<SpecId> ids);

    /** The children of several specifications. */
    List<Spec> findByParentIdIn(Collection<SpecId> parentIds);
}
