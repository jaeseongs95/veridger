// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.tests;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.veridger.database.repository.SpecRepository;
import org.veridger.database.repository.TaskRepository;
import org.veridger.domain.model.Spec;
import org.veridger.domain.model.Task;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.value.SpecId;
import org.veridger.domain.value.TaskId;

/**
 * The texts whose items test cases check: the acceptance criteria of a specification, the success condition of a task.
 * It reads in the transaction of its caller.
 */
@Component
@RequiredArgsConstructor
public class RecordTexts {

    private final SpecRepository specs;
    private final TaskRepository tasks;

    /** The texts of the records of one kind, by id; a record without one, or of a kind without items, has no entry. */
    public Map<String, String> of(HistoryEntity kind, List<String> ids) {
        Map<String, String> out = new HashMap<>();
        if (kind == HistoryEntity.SPEC) {
            for (Spec s : specs.findByIdIn(ids.stream().map(SpecId::of).toList())) {
                if (s.acceptanceCriteria() != null) {
                    out.put(s.id().value(), s.acceptanceCriteria());
                }
            }
        } else if (kind == HistoryEntity.TASK) {
            for (Task t : tasks.findByIdIn(ids.stream().map(TaskId::of).toList())) {
                if (t.successCondition() != null) {
                    out.put(t.id().value(), t.successCondition());
                }
            }
        }
        return out;
    }
}
