// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.util.List;
import org.veridger.application.write.ConsoleTransitionService;
import org.veridger.domain.value.OwnerIdentity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * What the admin web calls to change the state of an issue, specification, task or criterion (S-0008): the console
 * exception of the ledger write workflow, which the admin does not reach directly.
 */
@Service
@Transactional
public class ItemStatusService {

    /** A record at the console: its row version, its state, the states it can move to and the state it reopens to. */
    public record Choices(String entity, String id, String state, long version, List<String> targets,
            String reopen) {
    }

    private final ConsoleTransitionService transitions;

    public ItemStatusService(ConsoleTransitionService transitions) {
        this.transitions = transitions;
    }

    @Transactional(readOnly = true)
    public Choices choices(String entity, String id) {
        var found = transitions.choices(entity, id);
        return new Choices(found.entity(), found.id(), found.state(), found.version(), found.targets(),
                found.reopen());
    }

    /** As {@link #choices(String, String)}, reusing already-loaded entity state, version, and deliverable flag. */
    @Transactional(readOnly = true)
    public Choices choices(String entity, String id, String state, long version, boolean delivered) {
        var found = transitions.choicesForLoaded(entity, id, state, version, delivered);
        return new Choices(found.entity(), found.id(), found.state(), found.version(), found.targets(),
                found.reopen());
    }

    /**
     * Moves the record as the signed-in owner, for the reason given.
     *
     * @param version the version the form was rendered with
     */
    public void change(OwnerIdentity owner, String operationKey, String entity, String id, Long version, String to,
            String reason) {
        transitions.change(owner, operationKey, entity, id, version, to, reason);
    }
}
