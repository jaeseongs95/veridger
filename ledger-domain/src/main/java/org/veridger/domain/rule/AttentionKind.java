// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import java.util.Arrays;
import java.util.List;

/** The kinds of item that need attention across issues, specs, tasks, and milestone criteria. */
public enum AttentionKind {
    OPEN_WITH_DELIVERABLE(HistoryEntity.ISSUE),
    RESOLVED_WITHOUT_DELIVERABLE(HistoryEntity.ISSUE),
    OPEN_NO_OWNER(HistoryEntity.ISSUE),
    RESOLVED_TESTS_WAIVED(HistoryEntity.ISSUE),
    RESOLVED_THEN_FAILED(HistoryEntity.ISSUE),
    SPEC_COMPLETED_NOT_VERIFIED(HistoryEntity.SPEC),
    TASK_UNKNOWN(HistoryEntity.TASK),
    DONE_NOT_VERIFIED(HistoryEntity.TASK),
    DONE_TESTS_WAIVED(HistoryEntity.TASK),
    DONE_THEN_FAILED(HistoryEntity.TASK),
    CRITERION_NOT_MET(HistoryEntity.CRITERION),
    CRITERION_COMPLETED_NOT_VERIFIED(HistoryEntity.CRITERION);

    private final HistoryEntity entity;

    AttentionKind(HistoryEntity entity) {
        this.entity = entity;
    }

    /** The entity kind this item belongs to: ISSUE, SPEC, TASK, or CRITERION. */
    public HistoryEntity entity() {
        return entity;
    }

    public static List<AttentionKind> of(HistoryEntity entity) {
        return Arrays.stream(values()).filter(kind -> kind.entity == entity).toList();
    }
}
