// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.veridger.admin.web.AdminHttpExceptionAdvice;
import org.veridger.application.admin.ProjectScreens;
import org.veridger.application.admin.ProjectService.ActiveCommand;
import org.veridger.application.admin.ProjectService.DefaultCommand;
import org.veridger.application.admin.ProjectService.EditCommand;
import org.veridger.application.admin.ProjectService.ProjectCommand;
import org.veridger.application.admin.ProjectService.RenameCommand;
import org.veridger.application.admin.ProjectService.VerificationCommand;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.value.OwnerIdentity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/** The projects: the list and the form that adds one (stamped {@code user:owner} by the service, recorded with the signed-in owner). */
@Controller
@RequiredArgsConstructor
public class ProjectsController {

    /** The inputs of the add form by the wire path of the failure that names them (the domain values and the constraints of the command). */
    static final Map<String, String> ADD_INPUTS = Map.of("id", "id", "project_id", "id", "code", "code",
            "project_code", "code", "project_title", "title", "project_name", "displayName",
            AdminHttpExceptionAdvice.refused(ConflictCode.DUPLICATE_KEY, "project"), "id",
            AdminHttpExceptionAdvice.refused(ConflictCode.DUPLICATE_KEY, "project_code"), "code");

    /** The inputs of the edit form; the id and the version are hidden, so a failure of them keeps the banner of the failure. */
    static final Map<String, String> EDIT_INPUTS = Map.of("project_name", "displayName", "project_title",
            "title");

    private final ProjectScreens screens;
    private final Pages pages;

    @GetMapping("/projects")
    ModelAndView page() {
        return pages.page("projects", screens.page());
    }

    @PostMapping("/projects")
    String add(@ModelAttribute ProjectCommand command, OwnerIdentity actor, HttpServletRequest request,
            RedirectAttributes flash) {
        screens.add(command, request.getParameterMap(), actor, pages.failure(request, "projects", ADD_INPUTS));
        return FlashKeys.redirect(flash, "flash.projectAdded", "/projects");
    }

    @PostMapping("/projects/rename")
    String rename(@ModelAttribute RenameCommand command, OwnerIdentity actor, HttpServletRequest request,
            RedirectAttributes flash) {
        screens.rename(command, actor, pages.failure(request, "projects"));
        return FlashKeys.redirect(flash, "flash.projectRenamed", "/projects");
    }

    @PostMapping("/projects/edit")
    String edit(@ModelAttribute EditCommand command, OwnerIdentity actor, HttpServletRequest request,
            RedirectAttributes flash) {
        screens.edit(command, request.getParameterMap(), actor, pages.failure(request, "projects", EDIT_INPUTS));
        return FlashKeys.redirect(flash, "flash.projectEdited", "/projects");
    }

    /** Turns on or off the rule that completions of the project need a passing verification record. */
    @PostMapping("/projects/verification")
    String setVerificationRequired(@ModelAttribute VerificationCommand command, OwnerIdentity actor, HttpServletRequest request,
            RedirectAttributes flash) {
        screens.setVerificationRequired(command, actor, pages.failure(request, "projects"));
        return FlashKeys.redirect(flash, "flash.projectEdited", "/projects");
    }

    @PostMapping("/projects/active")
    String setActive(@ModelAttribute ActiveCommand command, OwnerIdentity actor, HttpServletRequest request,
            RedirectAttributes flash) {
        screens.setActive(command, actor, pages.failure(request, "projects"));
        return FlashKeys.redirect(flash, "flash.projectEdited", "/projects");
    }

    @PostMapping("/projects/default")
    String setDefault(@ModelAttribute DefaultCommand command, OwnerIdentity actor, HttpServletRequest request,
            RedirectAttributes flash) {
        screens.setDefault(command, actor, pages.failure(request, "projects"));
        return FlashKeys.redirect(flash, "flash.projectDefaultUpdated", "/projects");
    }
}
