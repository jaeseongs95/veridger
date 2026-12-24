// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.time.Instant;
import org.veridger.database.repository.TestScopeDropRepository;

/** A test case that one owner (a milestone, an issue or a task) lost before it was met: who took it out, when and why. */
public record DroppedTestView(String ownerKind, String ownerId, String caseId, String title, String droppedBy, Instant droppedAt,
        String reason) {

    static DroppedTestView of(TestScopeDropRepository.Drop drop) {
        return new DroppedTestView(drop.owner().entity(), drop.owner().id(), drop.caseId(), drop.title(), drop.droppedBy(),
                drop.droppedAt(), drop.reason());
    }
}
