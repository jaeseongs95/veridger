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
        return classify(totalIssues, openIssues, totalSpecs, openSpecs, totalTasks, openTasks, criteriaTotal, criteriaMet,
                0L);
    }

    /**
     * As {@link #classify(long, long, long, long, long, long, long, long)}, with the cases of the published test plan of the
     * milestone that are neither met nor waived by a reviewer ({@code testsUnmet}, counted only when the test gate of the project
     * is on): a milestone with such a case is not ready to close.
     */
    public static MilestoneReadinessState classify(long totalIssues, long openIssues, long totalSpecs, long openSpecs,
            long totalTasks, long openTasks, long criteriaTotal, long criteriaMet, long testsUnmet) {
        if (totalIssues + totalSpecs + totalTasks + criteriaTotal <= 0L) {
            return EMPTY;
        }
        if (openIssues == 0L && openSpecs == 0L && openTasks == 0L && criteriaMet == criteriaTotal && testsUnmet <= 0L) {
            return READY_TO_CLOSE;
        }
        return BLOCKED;
    }
}
