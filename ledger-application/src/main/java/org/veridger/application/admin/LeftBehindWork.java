// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.util.ArrayList;
import java.util.List;
import org.veridger.application.admin.MilestoneService.Readiness;

/**
 * The work that stays open in earlier milestones. The list and the overview show it, so that it is not forgotten while the
 * later milestones move on.
 */
public final class LeftBehindWork {

    private LeftBehindWork() {
    }

    /**
     * The milestones of any status that have an open issue, specification or task and are followed by another milestone, the
     * oldest first. A closed or archived one is listed too: an item reopened after the close is left behind as much. The newest
     * milestone of a project is where work is now, so nothing is behind in it.
     *
     * @param inOrder every milestone of the project, of every status, in the order of the project (oldest first)
     */
    public static List<Readiness> of(List<Readiness> inOrder) {
        List<Readiness> behind = new ArrayList<>();
        for (int i = 0; i < inOrder.size() - 1; i++) {
            Readiness m = inOrder.get(i);
            if (m.openIssues() + m.openSpecs() + m.openTasks() > 0) {
                behind.add(m);
            }
        }
        return List.copyOf(behind);
    }
}
