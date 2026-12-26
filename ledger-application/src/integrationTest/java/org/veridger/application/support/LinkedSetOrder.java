// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.support;

import java.util.List;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.veridger.application.admin.Shown;
import org.veridger.application.workrule.WorkRuleModels.LinkedSetView;
import org.veridger.application.workrule.WorkRuleReadService;

/** What the rules page of a project sends with a new order of the linked sets. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class LinkedSetOrder {

    /** The fingerprint of the linked sets and their order as they are now. */
    public static String shown(WorkRuleReadService read, String projectId) {
        List<LinkedSetView> linked = read.linkedSetsOfProject(projectId);
        return Shown.of(linked.stream().map(LinkedSetView::setCode).toList(),
                linked.stream().map(LinkedSetView::sortOrder).toList());
    }
}
