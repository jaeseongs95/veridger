// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import org.jspecify.annotations.Nullable;
import org.veridger.domain.value.Token;

/** Entity kinds that can own a recorded deliverable. */
public enum DeliverableTarget implements Token {
    ISSUE("issue"),
    SPEC("spec"),
    TASK("task");

    private final String token;

    DeliverableTarget(String token) {
        this.token = token;
    }

    @Override
    public String token() {
        return token;
    }

    public HistoryEntity historyEntity() {
        return switch (this) {
            case ISSUE -> HistoryEntity.ISSUE;
            case SPEC -> HistoryEntity.SPEC;
            case TASK -> HistoryEntity.TASK;
        };
    }

    /** Maps a {@link HistoryEntity} to its target kind, refusing entities outside {@code ISSUE}, {@code SPEC} and {@code TASK}. */
    public static DeliverableTarget of(@Nullable HistoryEntity entity) {
        if (entity == null) {
            throw new IllegalArgumentException("not a target entity: null");
        }
        return switch (entity) {
            case ISSUE -> ISSUE;
            case SPEC -> SPEC;
            case TASK -> TASK;
            default -> throw new IllegalArgumentException("not a target entity: " + entity);
        };
    }
}
