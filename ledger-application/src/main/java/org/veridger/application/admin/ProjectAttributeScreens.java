// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.veridger.application.admin.ProjectAttributeService.DefinitionCommand;
import org.veridger.domain.model.ProjectAttrDef;
import org.veridger.domain.rule.AttributeFormat;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.CodeState;
import org.veridger.domain.value.OwnerIdentity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The project attributes screen of the console (owner only): every definition, retired ones included, with the closed sets
 * the form chooses from, and the saving of one definition, which shows the same list again with the form as it was typed when
 * the ledger refuses it.
 */
@Service
@Transactional
public class ProjectAttributeScreens {

    private final ProjectAttributeService attributes;

    public ProjectAttributeScreens(ProjectAttributeService attributes) {
        this.attributes = attributes;
    }

    /** The page: every definition, the formats, the code groups and states, and the flags a definition can depend on. */
    @Transactional(readOnly = true)
    public PageModel page() {
        return PageModel.of(model(null));
    }

    /**
     * Adds one definition as the owner, or changes one when the command has the version that was read.
     *
     * @param input the form as the person typed it, shown again by the page of a refusal
     * @param failure where the page of a refusal is registered
     */
    public void define(DefinitionCommand command, OwnerIdentity actor, @Nullable Object input,
            FailurePage<PageModel> failure) {
        failure.show(() -> PageModel.of(model(input)));
        attributes.define(command, actor);
    }

    private Map<String, @Nullable Object> model(@Nullable Object form) {
        Map<String, @Nullable Object> model = new LinkedHashMap<>();
        List<ProjectAttrDef> definitions = attributes.definitions();
        model.put("definitions", definitions);
        model.put("flags", definitions.stream().filter(def -> def.type() == AttributeFormat.FLAG).toList());
        model.put("types", AttributeFormat.values());
        model.put("groups", CodeGroup.values());
        model.put("states", CodeState.values());
        if (form != null) {
            model.put("attrForm", form);
        }
        return model;
    }
}
