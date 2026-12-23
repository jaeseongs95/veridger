// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.veridger.application.admin.CommonCodeService.CodeCommand;
import org.veridger.application.read.CatalogService;
import org.veridger.database.repository.ProjectAttrRepository;
import org.veridger.domain.rule.CodeAttributeSlot;
import org.veridger.domain.rule.CodeDirection;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.CodeState;
import org.veridger.domain.value.OwnerIdentity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * The common codes screen of the console: the list (retired codes included) with the closed sets the form chooses from, and the
 * saving of one code, which shows the same list again with the form as it was typed when the ledger refuses it.
 */
@Service
@Transactional
public class CodeScreens {

    private final ChoiceLists choices;
    private final CommonCodeService codes;
    private final JsonMapper json;
    private final ProjectAttrRepository projectAttrs;

    public CodeScreens(ChoiceLists choices, CommonCodeService codes, JsonMapper json,
            ProjectAttrRepository projectAttrs) {
        this.choices = choices;
        this.codes = codes;
        this.json = json;
        this.projectAttrs = projectAttrs;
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
    public void set(CodeCommand command, boolean confirmReactivation, OwnerIdentity actor, @Nullable Object input,
            FailurePage<PageModel> failure) {
        set(command, confirmReactivation, false, actor, input, failure);
    }

    /**
     * Adds or changes one code as the owner, requiring {@code confirmImpact} when changing a declared operational
     * attribute slot of an existing code.
     */
    public void set(CodeCommand command, boolean confirmReactivation, boolean confirmImpact, OwnerIdentity actor,
            @Nullable Object input, FailurePage<PageModel> failure) {
        failure.show(() -> PageModel.of(model(input)));
        codes.set(command, confirmReactivation, confirmImpact, actor);
    }

    /**
     * One attribute column of the form ({@code atrb01} .. {@code atrb10}) with the meaning that each group gives it: a group that
     * declares no meaning for the column is not in {@code byGroup}, and its codes take any text there.
     */
    public record SlotField(int slot, String column, Map<String, CodeAttributeSlot> byGroup) {
    }

    private static List<SlotField> slotFields() {
        List<SlotField> fields = new ArrayList<>();
        for (int slot = 1; slot <= CodeAttributeSlot.SLOTS; slot++) {
            Map<String, CodeAttributeSlot> byGroup = new LinkedHashMap<>();
            for (CodeGroup group : CodeGroup.values()) {
                int wanted = slot;
                group.attributeSlots().stream().filter(s -> s.slot() == wanted).findFirst()
                        .ifPresent(s -> byGroup.put(group.token(), s));
            }
            fields.add(new SlotField(slot, CodeAttributeSlot.column(slot), byGroup));
        }
        return fields;
    }

    private Map<String, @Nullable Object> model(@Nullable Object form) {
        Map<String, @Nullable Object> model = new LinkedHashMap<>();
        List<CatalogService.CodeView> all = choices.allCodes();
        model.put("codes", all);
        Map<String, String> attrJson = new LinkedHashMap<>();
        all.forEach(code -> attrJson.put(code.group() + "/" + code.code(), json.writeValueAsString(code.attributes())));
        model.put("codeAttrJson", attrJson);
        model.put("groups", CodeGroup.values());
        model.put("states", CodeState.values());
        model.put("directions", CodeDirection.values());
        model.put("attributeSlots", slotFields());
        Map<String, Long> affectedProjects = new LinkedHashMap<>();
        Set<String> operationalGroups = new LinkedHashSet<>();
        Map<String, List<String>> operationalSlots = new LinkedHashMap<>();
        for (CodeGroup group : CodeGroup.values()) {
            if (!group.attributeSlots().isEmpty()) {
                operationalGroups.add(group.token());
                operationalSlots.put(group.token(), group.attributeSlots().stream()
                        .map(CodeAttributeSlot::column).toList());
                Map<String, Long> counts = projectAttrs.countProjectsByCodeInGroup(group);
                counts.forEach((code, count) -> affectedProjects.put(group.token() + "/" + code, count));
            }
        }
        model.put("codeAffectedProjects", affectedProjects);
        model.put("operationalGroups", operationalGroups);
        model.put("operationalSlotsJson", json.writeValueAsString(operationalSlots));
        if (form != null) {
            model.put("codeForm", form);
        }
        return model;
    }
}
