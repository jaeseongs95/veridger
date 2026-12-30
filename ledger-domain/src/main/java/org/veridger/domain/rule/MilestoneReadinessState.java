// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

/**
 * Operational readiness state of a milestone derived from its linked work items.
 * Distinguishes completed milestones ({@link #READY_TO_CLOSE}) from empty placeholder or historical milestones
 * ({@link #EMPTY}) and milestones that still have open work ({@link #BLOCKED}).
 */
public enum MilestoneReadinessState {
    READY_TO_CLOSE,
    EMPTY,
    BLOCKED;

    /**
     * The one verdict on a milestone. {@code testsUnmet} counts its linked test cases that are neither met nor waived by a
     * reviewer, only when the test gate of the project is on; {@code uncheckedRecords} counts its records that are neither
     * checked nor waived, only when the coverage gate is on. A milestone with either is not ready to close.
     */
    public static MilestoneReadinessState classify(long totalIssues, long openIssues, long totalSpecs, long openSpecs,
            long totalTasks, long openTasks, long testsUnmet, long uncheckedRecords) {
        if (totalIssues + totalSpecs + totalTasks <= 0L) {
            return EMPTY;
        }
        if (openIssues == 0L && openSpecs == 0L && openTasks == 0L && testsUnmet <= 0L && uncheckedRecords <= 0L) {
            return READY_TO_CLOSE;
        }
        return BLOCKED;
    }
}
