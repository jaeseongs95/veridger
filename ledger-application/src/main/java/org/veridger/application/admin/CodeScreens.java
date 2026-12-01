// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.util.LinkedHashMap;
import java.util.Map;
import org.veridger.application.admin.CommonCodeService.CodeCommand;
import org.veridger.domain.rule.CodeDirection;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.CodeState;
import org.veridger.domain.value.OwnerIdentity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The common codes screen of the console: the list (retired codes included) with the closed sets the form chooses from, and the
 * saving of one code, which shows the same list again with the form as it was typed when the ledger refuses it.
 */
@Service
@Transactional
public class CodeScreens {

    private final ChoiceLists choices;
    private final CommonCodeService codes;

    public CodeScreens(ChoiceLists choices, CommonCodeService codes) {
        this.choices = choices;
        this.codes = codes;
    }

    /** The page: every code and the groups, states and directions the form offers. */
    @Transactional(readOnly = true)
    public PageModel page() {
        return PageModel.of(model(null));
    }

    /**
     * Adds or changes one code as the owner.
     *
     * @param input the form as the person typed it, shown again by the page of a refusal
     * @param failure where the page of a refusal is registered
     */
    public void set(CodeCommand command, boolean confirmReactivation, OwnerIdentity actor, Object input,
            FailurePage<PageModel> failure) {
        failure.show(() -> PageModel.of(model(input)));
        codes.set(command, confirmReactivation, actor);
    }

    private Map<String, Object> model(Object form) {
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("codes", choices.allCodes());
        model.put("groups", CodeGroup.values());
        model.put("states", CodeState.values());
        model.put("directions", CodeDirection.values());
        if (form != null) {
            model.put("codeForm", form);
        }
        return model;
    }
}
