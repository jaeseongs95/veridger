// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.veridger.domain.model.Task;
import org.veridger.domain.rule.TaskState;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.TaskId;
import org.springframework.data.repository.Repository;

/**
 * Tasks: save (insert when the version is 0, update with the version check otherwise) and read. No delete.
 *
 * <p>The id of a task is compared exactly by the database: a collation that ignores case or accents is refused when the
 * database is connected ({@code IdentifierComparison}). Ids that differ only in case cannot be created ({@link #findByIdKey} finds the id a new one would equal, and the key
 * column is UNIQUE), so there is never a sibling row to choose between.
 */
public interface TaskRepository extends Repository<Task, TaskId>, TaskPin {

    <S extends Task> S save(S task);

    Optional<Task> findById(TaskId id);

    boolean existsById(TaskId id);

    /** The task whose id is {@code key} in upper case ({@link TaskId#key()}), that is the task an id of any case would equal. */
    Optional<Task> findByIdKey(String key);

    List<Task> findByProjectIdAndState(ProjectId projectId, TaskState state);

    List<Task> findByIdIn(Collection<TaskId> ids);
}
