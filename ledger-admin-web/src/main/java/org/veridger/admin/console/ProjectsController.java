// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.veridger.application.admin.ProjectScreens;
import org.veridger.application.admin.ProjectService.ActiveCommand;
import org.veridger.application.admin.ProjectService.DefaultCommand;
import org.veridger.application.admin.ProjectService.EditCommand;
import org.veridger.application.admin.ProjectService.ProjectCommand;
import org.veridger.application.admin.ProjectService.RenameCommand;
import org.veridger.domain.value.OwnerIdentity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/** The projects: the list and the form that adds one (stamped {@code user:owner} by the service, recorded with the signed-in owner). */
@Controller
public class ProjectsController {

    /** The inputs of the add form by the wire path of the failure that names them (the domain values and the constraints of the command). */
    private static final Map<String, String> ADD_INPUTS = Map.of("id", "id", "project_id", "id", "code", "code",
            "project_code", "code", "project_title", "title", "project_name", "displayName");

    /** The inputs of the edit form; the id and the version are hidden, so a failure of them keeps the banner of the failure. */
    private static final Map<String, String> EDIT_INPUTS = Map.of("project_name", "displayName", "project_title",
            "title");

    private final ProjectScreens screens;
    private final Pages pages;

    public ProjectsController(ProjectScreens screens, Pages pages) {
        this.screens = screens;
        this.pages = pages;
    }

    @GetMapping("/projects")
    String page(Model model) {
        pages.fill(model, screens.page());
        return "projects";
    }

    @PostMapping("/projects")
    String add(@ModelAttribute ProjectCommand command, OwnerIdentity actor, HttpServletRequest request,
            RedirectAttributes flash) {
        screens.add(command, request.getParameterMap(), actor, pages.failure(request, "projects", ADD_INPUTS));
        flash.addFlashAttribute("flashKey", "flash.projectAdded");
        return "redirect:/projects";
    }

    @PostMapping("/projects/rename")
    String rename(@ModelAttribute RenameCommand command, OwnerIdentity actor, HttpServletRequest request,
            RedirectAttributes flash) {
        screens.rename(command, actor, pages.failure(request, "projects"));
        flash.addFlashAttribute("flashKey", "flash.projectRenamed");
        return "redirect:/projects";
    }

    @PostMapping("/projects/edit")
    String edit(@ModelAttribute EditCommand command, OwnerIdentity actor, HttpServletRequest request,
            RedirectAttributes flash) {
        screens.edit(command, request.getParameterMap(), actor, pages.failure(request, "projects", EDIT_INPUTS));
        flash.addFlashAttribute("flashKey", "flash.projectEdited");
        return "redirect:/projects";
    }

    /** Turns on or off the rule that completions of the project need a passing verification record. */
    @PostMapping("/projects/verification")
    String setVerificationRequired(@RequestParam("id") String id, @RequestParam("required") boolean required,
            OwnerIdentity actor, HttpServletRequest request, RedirectAttributes flash) {
        screens.setVerificationRequired(id, required, actor, pages.failure(request, "projects"));
        flash.addFlashAttribute("flashKey", "flash.projectEdited");
        return "redirect:/projects";
    }

    @PostMapping("/projects/active")
    String setActive(@ModelAttribute ActiveCommand command, OwnerIdentity actor, HttpServletRequest request,
            RedirectAttributes flash) {
        screens.setActive(command, actor, pages.failure(request, "projects"));
        flash.addFlashAttribute("flashKey", "flash.projectEdited");
        return "redirect:/projects";
    }

    @PostMapping("/projects/default")
    String setDefault(@ModelAttribute DefaultCommand command, OwnerIdentity actor, HttpServletRequest request,
            RedirectAttributes flash) {
        screens.setDefault(command, actor, pages.failure(request, "projects"));
        flash.addFlashAttribute("flashKey", "flash.projectDefaultUpdated");
        return "redirect:/projects";
    }
}
