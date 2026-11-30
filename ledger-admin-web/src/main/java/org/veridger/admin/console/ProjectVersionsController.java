// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.veridger.application.admin.ChoiceLists;
import org.veridger.application.admin.VersionScreens;

@Controller
public class ProjectVersionsController {

    public record VersionForm(String project, String originalName, String name, String description) {}

    private final VersionScreens screens;
    private final ChoiceLists choices;
    private final Pages pages;

    public ProjectVersionsController(VersionScreens screens, ChoiceLists choices, Pages pages) {
        this.screens = screens;
        this.choices = choices;
        this.pages = pages;
    }

    @GetMapping("/projects/versions")
    String page(@RequestParam(required = false) String project, Model model) {
        pages.fill(model, screens.page(project));
        return "versions";
    }

    @GetMapping("/projects/versions/options")
    @ResponseBody
    List<String> options(@RequestParam("project") String project) {
        return choices.versionNames(project);
    }

    @PostMapping("/projects/versions")
    String add(@ModelAttribute VersionForm form, HttpServletRequest request, RedirectAttributes flash) {
        screens.add(form.project(), form.name(), form.description(), form, pages.failure(request, "versions"));
        return success(form, flash);
    }

    @PostMapping("/projects/versions/edit")
    String edit(@ModelAttribute VersionForm form, HttpServletRequest request, RedirectAttributes flash) {
        screens.update(form.project(), form.originalName(), form.name(), form.description(), form,
                pages.failure(request, "versions"));
        return success(form, flash);
    }

    private static String success(VersionForm form, RedirectAttributes flash) {
        flash.addAttribute("project", form.project());
        flash.addFlashAttribute("flashKey", "versions.saved");
        return "redirect:/projects/versions";
    }
}
