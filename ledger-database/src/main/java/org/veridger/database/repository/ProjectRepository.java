// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.util.List;
import java.util.Optional;
import org.veridger.domain.model.Project;
import org.veridger.domain.value.ProjectCode;
import org.veridger.domain.value.ProjectId;
import org.springframework.data.jdbc.repository.query.Modifying;
import org.springframework.data.jdbc.repository.query.Query;
import org.springframework.data.repository.Repository;
import org.springframework.validation.annotation.Validated;
import org.veridger.domain.validation.Between;

/** Projects: add, read and edit. The counters are advanced by {@link IdAllocator}. */
@Validated
public interface ProjectRepository extends Repository<Project, ProjectId>, Insertable<Project>, ProjectPin {

    Optional<Project> findById(ProjectId id);

    Optional<Project> findByCode(ProjectCode code);

    boolean existsById(ProjectId id);

    List<Project> findAllByOrderByCode();

    @Modifying
    @Query("UPDATE project SET display_name = :name, title = :title, active = :active, version = version + 1 WHERE id = :id AND version = :version")
    boolean edit(ProjectId id, String name, String title, @Between(min = 0, max = 1) int active, long version);

    @Modifying
    @Query("UPDATE project SET active = :active, version = version + 1 WHERE id = :id AND version = :version")
    boolean setActive(ProjectId id, @Between(min = 0, max = 1) int active, long version);

    /** Raises the version of a project whose attributes changed, while it still has {@code version}. */
    @Modifying
    @Query("UPDATE project SET version = version + 1 WHERE id = :id AND version = :version")
    boolean touch(ProjectId id, long version);
}
