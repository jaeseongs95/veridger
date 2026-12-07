// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import org.veridger.application.admin.ProjectService.ActiveCommand;
import org.veridger.application.admin.ProjectService.EditCommand;
import org.veridger.application.admin.ProjectService.ProjectCommand;
import org.veridger.application.admin.ProjectService.RenameCommand;
import org.veridger.application.read.CatalogService.ProjectView;
import org.veridger.domain.value.OwnerIdentity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The projects screen of the console: the list, and adding, renaming, editing, and toggling active state of a project;
 * a refusal shows the list again with the form as it was typed.
 */
@Service
@Transactional
public class ProjectScreens {

    private final ChoiceLists choices;
    private final ProjectService projects;

    public ProjectScreens(ChoiceLists choices, ProjectService projects) {
        this.choices = choices;
        this.projects = projects;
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

    /** Toggles whether a project is active as the owner. */
    public void setActive(ActiveCommand command, OwnerIdentity actor, FailurePage<PageModel> failure) {
        failure.show(() -> PageModel.of(model(null, null)));
        projects.setActive(command, actor);
    }

    /** Turns the verification rule of a project on or off as the owner; {@code failure} gets the list. */
    public void setVerificationRequired(String id, boolean required, OwnerIdentity actor, FailurePage<PageModel> failure) {
        failure.show(() -> PageModel.of(model(null, null)));
        projects.setVerificationRequired(id, required, actor);
    }

    private String titleOf(String id) {
        return choices.projects().stream().filter(project -> Objects.equals(project.id(), id))
                .map(project -> project.title()).findFirst().orElse("");
    }

    private Map<String, Object> model(String formKey, Object form) {
        var all = choices.projects();
        long activeCount = all.stream().filter(ProjectView::active).count();
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("projects", all);
        model.put("activeProjectCount", activeCount);
        model.put("inactiveProjectCount", all.size() - activeCount);
        model.put("verificationOff", projects.projectsWithoutVerification());
        if (formKey != null) {
            model.put(formKey, form);
        }
        return model;
    }
}
