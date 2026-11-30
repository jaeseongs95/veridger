// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.veridger.application.write.ConsoleTransitionService;
import org.veridger.domain.value.OwnerIdentity;
import org.springframework.stereotype.Component;

/**
 * The panel that changes the state of an issue, specification, task or milestone criterion on its detail page (S-0008):
 * the states the owner may choose from, the reason (required) and the form that posts them. The change itself is
 * {@link ConsoleTransitionService}: the same rules of the states as the review tools, recorded with the owner who is
 * signed in and the reason.
 */
@Component
public class StatusPanels {

    /** What the owner sent; kept so that a refusal shows the page again with the choice and the reason as they were. */
    public record StatusForm(String entity, String id, Long version, String to, String reason, String operationKey) {
    }

    private final ConsoleTransitionService transitions;

    public StatusPanels(ConsoleTransitionService transitions) {
        this.transitions = transitions;
    }

    /**
     * The model of the panel for the detail page of one record: its choices, a fresh operation key for the form, and
     * (after a refusal) the form as it was sent.
     */
    public Map<String, Object> model(String entity, String id, StatusForm refused) {
        var choices = transitions.choices(entity, id);
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("statusChoices", choices);
        model.put("statusOperationKey", refused != null && refused.operationKey() != null ? refused.operationKey()
                : UUID.randomUUID().toString());
        if (refused != null) {
            model.put("statusForm", refused);
            model.put("statusFormFailed", true);
        }
        return model;
    }

    /** Moves the record as the signed-in owner. */
    public void change(OwnerIdentity owner, StatusForm form) {
        String key = form.operationKey() == null ? UUID.randomUUID().toString() : form.operationKey();
        transitions.change(owner, key, form.entity(), form.id(), form.version(), form.to(), form.reason());
    }
}
