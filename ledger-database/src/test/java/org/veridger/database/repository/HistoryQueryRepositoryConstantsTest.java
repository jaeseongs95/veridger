// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * The text of {@link HistoryQueryRepository#IN_MILESTONE}: a link or deliverable row of a spec, task or criterion is of
 * the milestone by the owner it stores, never by comparing its key with the ids of the specs, tasks or criteria.
 */
class HistoryQueryRepositoryConstantsTest {

    @Test
    @DisplayName("the milestone filter reads the rows of a spec, task or criterion by their stored owner and compares no id with the key")
    void theMilestoneFilterReadsTheStoredOwnerOfFreeTextRows() {
        assertThat(HistoryQueryRepository.IN_MILESTONE)
                .contains("(h.entity = :state_HistoryEntity_SPEC_TASK OR (h.entity = :state_HistoryEntity_DELIVERABLE AND "
                        + "SUBSTRING(h.entity_id FROM 1 FOR 5) "
                        + "= 'spec:')) AND h.owner_key IN (SELECT ref.item_id FROM milestone_item ref JOIN spec p ",
                        "(h.entity = :state_HistoryEntity_DELIVERABLE AND SUBSTRING(h.entity_id FROM 1 FOR 5) = 'task:') "
                                + "AND h.owner_key IN "
                                + "(SELECT ref.item_id FROM milestone_item ref JOIN task p ",
                        "(h.entity = :state_HistoryEntity_CRITERION_LINK AND h.owner_key IN "
                                + "(SELECT c.id FROM milestone_criterion c ",
                        "h.entity = :state_HistoryEntity_MILESTONE")
                .as("no id of a spec, task or criterion is compared with a prefix of the key")
                .doesNotContain("CHAR_LENGTH(", "h.owner_key IS NULL AND EXISTS");
    }
}
