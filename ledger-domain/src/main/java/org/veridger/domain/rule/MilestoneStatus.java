// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import org.veridger.domain.value.Token;

/** Lifecycle state of a project milestone. */
public enum MilestoneStatus implements Token {
    ACTIVE,
    CLOSED,
    ARCHIVED;

    /** Only ACTIVE milestones accept new items or criterion links. */
    public boolean acceptsWork() {
        return this == ACTIVE;
    }

    @Override
    public String token() {
        return name();
    }
}
