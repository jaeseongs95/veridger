// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.application.admin.ProjectService.ActiveCommand;
import org.veridger.application.admin.ProjectService.DefaultCommand;
import org.veridger.application.admin.ProjectService.EditCommand;
import org.veridger.application.admin.ProjectService.ProjectCommand;
import org.veridger.application.admin.ProjectService.RenameCommand;
import org.veridger.application.admin.ProjectService.VerificationCommand;
import org.veridger.application.read.CatalogService.ProjectView;
import org.veridger.application.workrule.WorkRuleReadService;
import org.veridger.domain.model.CommonCode;
import org.veridger.domain.model.ProjectAttrDef;
import org.veridger.domain.model.ProjectAttrInput;
import org.veridger.domain.model.ProjectAttrValue;
import org.veridger.domain.model.ProjectAttributes;
import org.veridger.domain.rule.AttributeFormat;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.VisibleText;
import org.veridger.domain.workrule.WorkRuleText;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * The projects screen of the console: the list, and adding, renaming, editing, and toggling active state of a project;
 * a refusal shows the list again with the form as it was typed. The add and edit forms carry the project attributes: one field
 * for each active definition ({@link AttributeField}), sent as {@code attr_<name>} (several for a multi-valued code attribute),
 * {@code attrmain_<name>} for its main code, and the names in {@code attr_names}.
 */
@Service
@Transactional
@RequiredArgsConstructor
public class ProjectScreens {

    /** The prefix of the request parameters that carry the values of an attribute. */
    public static final String VALUE_PARAM = "attr_";
    /** The prefix of the request parameter that carries the main code of an attribute. */
    public static final String MAIN_PARAM = "attrmain_";
    /** The request parameter that lists the attributes a form carries (so an attribute without values is cleared). */
    public static final String NAMES_PARAM = "attr_names";

    /**
     * One field of the attribute part of a form: the definition, the codes it may take (a code attribute), and the codes whose
     * group attribute suggests turning test cases on ({@link CodeGroup#TEST_CASES_SUGGESTION_SLOT} of PROJECT_KIND).
     */
    public record AttributeField(ProjectAttrDef def, List<CommonCode> codes, List<String> suggestTests) {

        public String name() {
            return def.name();
        }

        /** The values the form shows first: the typed ones after a refusal, else the default of the definition. */
        public List<String> initial(@Nullable Map<String, List<String>> typed) {
            if (typed != null && typed.containsKey(def.name())) {
                return typed.get(def.name());
            }
            return def.defaultValue() == null ? List.of() : List.of(def.defaultValue());
        }

        /** {@code checkboxes}, {@code select}, {@code flag}, {@code number}, {@code date} or {@code text}. */
        public String control() {
            return switch (def.type()) {
                case CODE -> def.multi() ? "checkboxes" : "select";
                case FLAG -> "flag";
                case INTEGER -> "number";
                case DATE -> "date";
                case TEXT -> "text";
            };
        }
    }

    /**
     * The project whose row sent a refused form, and the version that the row showed: the forms of the row keep it, so sending
     * one again is refused too until the page is opened anew.
     */
    public record RefusedRow(String id, long version) {
    }

    private final ChoiceLists choices;
    private final ProjectService projects;
    private final ProjectAttributeService attributes;
    private final CommonCodeService codes;
    private final JsonMapper json;
    private final WorkRuleReadService workRules;

    /**
     * The attribute values of a form from its request parameters: one input for each name in {@code attr_names}, with the
     * values of {@code attr_<name>} and the main code {@code attrmain_<name>}.
     */
    public static List<ProjectAttrInput> inputs(Map<String, String[]> parameters) {
        List<ProjectAttrInput> inputs = new ArrayList<>();
        String[] names = parameters.get(NAMES_PARAM);
        if (names == null) {
            return inputs;
        }
        java.util.Set<String> seen = new java.util.LinkedHashSet<>();
        for (String name : names) {
            String attr = VisibleText.token(name);
            if (attr.isEmpty() || !seen.add(attr)) {
                continue;
            }
            String[] values = parameters.get(VALUE_PARAM + attr);
            String[] main = parameters.get(MAIN_PARAM + attr);
            inputs.add(new ProjectAttrInput(attr, values == null ? List.of() : List.of(values),
                    main == null || main.length == 0 ? null : main[0]));
        }
        return inputs;
    }

    /** The page: every project. */
    @Transactional(readOnly = true)
    public PageModel page() {
        return PageModel.of(model(null, null));
    }

    /** Adds a project as the owner; {@code failure} gets the list with the add form as it was typed. */
    public void add(ProjectCommand command, OwnerIdentity actor, FailurePage<PageModel> failure) {
        failure.show(() -> PageModel.of(model("projectForm", command)));
        projects.add(command, actor);
    }

    /**
     * Adds a project as the owner with the attribute values of the form ({@link #inputs}); {@code failure} gets the list with the
     * add form as it was typed.
     */
    public void add(ProjectCommand command, Map<String, String[]> parameters, OwnerIdentity actor,
            FailurePage<PageModel> failure) {
        add(new ProjectCommand(command.id(), command.code(), command.title(), command.displayName(), inputs(parameters)),
                actor, failure);
    }

    /** Renames a project as the owner; {@code failure} gets the list with the edit form, the title as the project has it. */
    public void rename(RenameCommand command, OwnerIdentity actor, FailurePage<PageModel> failure) {
        failure.show(() -> PageModel.of(model("editForm", new EditCommand(command.id(), command.displayName(),
                titleOf(command.id()), command.version()))));
        projects.rename(command, actor);
    }

    /** Changes the name, description, and active state of a project as the owner; {@code failure} gets the list with the edit form. */
    public void edit(EditCommand command, OwnerIdentity actor, FailurePage<PageModel> failure) {
        failure.show(() -> PageModel.of(model("editForm", command)));
        projects.edit(command, actor);
    }

    /** Changes a project as the owner with the attribute values of the form ({@link #inputs}); {@code failure} gets the edit form. */
    public void edit(EditCommand command, Map<String, String[]> parameters, OwnerIdentity actor,
            FailurePage<PageModel> failure) {
        edit(new EditCommand(command.id(), command.displayName(), command.title(), command.active(), command.version(),
                inputs(parameters)), actor, failure);
    }

    /** Toggles whether a project is active as the owner; {@code failure} gets the list with the {@link RefusedRow}. */
    public void setActive(ActiveCommand command, OwnerIdentity actor, FailurePage<PageModel> failure) {
        failure.show(() -> PageModel.of(modelAfterRow(command.id(), command.version())));
        projects.setActive(command, actor);
    }

    /**
     * Marks or unmarks the owner-selected default project of the console; {@code failure} gets the list with the {@link Shown} of
     * the default that the refused form carried, and its {@link RefusedRow}.
     */
    public void setDefault(DefaultCommand command, OwnerIdentity actor, FailurePage<PageModel> failure) {
        failure.show(() -> {
            Map<String, @Nullable Object> model = modelAfterRow(command.id(), command.version());
            model.put("defaultShown", command.shown());
            return PageModel.of(model);
        });
        projects.setDefault(command, actor);
    }

    /** Turns the verification rule of a project on or off as the owner; {@code failure} gets the list with the {@link RefusedRow}. */
    public void setVerificationRequired(VerificationCommand command, OwnerIdentity actor, FailurePage<PageModel> failure) {
        failure.show(() -> PageModel.of(modelAfterRow(command.id(), command.version())));
        projects.setVerificationRequired(command, actor);
    }

    private Map<String, @Nullable Object> modelAfterRow(@Nullable String id, @Nullable Long version) {
        Map<String, @Nullable Object> model = model(null, null);
        if (id != null && version != null) {
            model.put("refusedRow", new RefusedRow(id, version));
        }
        return model;
    }

    private String titleOf(String id) {
        return choices.projects().stream().filter(project -> Objects.equals(project.id(), id))
                .map(ProjectView::title).findFirst().orElse("");
    }

    private Map<String, @Nullable Object> model(@Nullable String formKey, @Nullable Object form) {
        var all = choices.projects();
        long activeCount = all.stream().filter(ProjectView::active).count();
        Map<String, @Nullable Object> model = new LinkedHashMap<>();
        model.put("projects", all);
        model.put("defaultShown", Shown.of(all.stream().filter(project -> project.active() && project.defaultProject())
                .map(ProjectView::id).findFirst().orElse(null)));
        model.put("activeProjectCount", activeCount);
        model.put("inactiveProjectCount", all.size() - activeCount);
        model.put("verificationOff", projects.projectsWithoutVerification());
        List<AttributeField> fields = fields();
        model.put("attributeFields", fields);
        model.put("attributeHeaders", fields.stream().map(AttributeField::def)
                .filter(def -> def.showWhen() == null).toList());
        Map<String, ProjectAttributes> stored = attributes.all(all.stream().map(ProjectView::id).toList());
        model.put("projectAttributes", stored);
        Map<String, String> attrJson = new LinkedHashMap<>();
        stored.forEach((id, attrs) -> attrJson.put(id, json.writeValueAsString(storedValues(attrs))));
        model.put("projectAttrJson", attrJson);
        Map<String, Integer> unacked = workRules.unackedAuthorCounts();
        Map<String, Integer> unackedCounts = new LinkedHashMap<>();
        for (ProjectView p : all) {
            unackedCounts.put(p.id(), unacked.getOrDefault(p.id(), 0));
        }
        model.put("projectUnackedCounts", unackedCounts);
        model.put("minWorkRuleHookVersion", WorkRuleText.MIN_HOOK_VERSION);
        if (formKey != null) {
            model.put(formKey, form);
            List<ProjectAttrInput> typed = form instanceof ProjectCommand add ? add.attributes()
                    : form instanceof EditCommand edit ? edit.attributes() : List.of();
            model.put("typedAttrs", typedValues(typed));
            model.put("typedAttrMain", typedMain(typed));
        }
        return model;
    }

    private List<AttributeField> fields() {
        List<AttributeField> fields = new ArrayList<>();
        for (ProjectAttrDef def : attributes.definitions()) {
            if (!def.active()) {
                continue;
            }
            List<CommonCode> groupCodes = def.codeGroup() == null ? List.of()
                    : codes.list(def.codeGroup()).stream().filter(CommonCode::active).toList();
            List<String> suggest = def.codeGroup() != CodeGroup.PROJECT_KIND ? List.of()
                    : groupCodes.stream().filter(code -> AttributeFormat.YES.equals(
                            code.attributes().get(CodeGroup.TEST_CASES_SUGGESTION_SLOT)))
                            .map(code -> code.code().value()).toList();
            fields.add(new AttributeField(def, groupCodes, suggest));
        }
        return fields;
    }

    /** The stored values of a project for the edit form: the values by name, the main code under {@code <name>.main}. */
    private static Map<String, Object> storedValues(ProjectAttributes attrs) {
        Map<String, Object> values = new LinkedHashMap<>();
        for (ProjectAttrDef def : attrs.definitions()) {
            List<String> stored = attrs.storedOf(def.name()).stream().map(ProjectAttrValue::display).toList();
            values.put(def.name(), stored.isEmpty() && def.defaultValue() != null ? List.of(def.defaultValue()) : stored);
            attrs.mainCode(def.name()).ifPresent(main -> values.put(def.name() + ".main", main));
        }
        return values;
    }

    private static Map<String, List<String>> typedValues(List<ProjectAttrInput> typed) {
        Map<String, List<String>> values = new LinkedHashMap<>();
        typed.forEach(input -> values.put(input.attr(), input.values()));
        return values;
    }

    private static Map<String, String> typedMain(List<ProjectAttrInput> typed) {
        Map<String, String> main = new LinkedHashMap<>();
        typed.stream().filter(input -> input.main() != null).forEach(input -> main.put(input.attr(), input.main()));
        return main;
    }
}
