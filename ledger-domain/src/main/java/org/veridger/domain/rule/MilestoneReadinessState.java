// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

/**
 * Operational readiness state of a milestone derived from its linked work items and release criteria.
 * Distinguishes completed milestones ({@link #READY_TO_CLOSE}) from empty placeholder or historical milestones
 * ({@link #EMPTY}) and milestones that still have open work or unmet/unverified criteria ({@link #BLOCKED}).
 */
public enum MilestoneReadinessState {
    READY_TO_CLOSE,
    EMPTY,
    BLOCKED;

    public static MilestoneReadinessState classify(long totalIssues, long openIssues, long totalSpecs, long openSpecs,
            long totalTasks, long openTasks, long criteriaTotal, long criteriaMet) {
        if (totalIssues + totalSpecs + totalTasks + criteriaTotal <= 0L) {
            return EMPTY;
        }
        if (openIssues == 0L && openSpecs == 0L && openTasks == 0L && criteriaMet == criteriaTotal) {
            return READY_TO_CLOSE;
        }
        return BLOCKED;
    }
}
