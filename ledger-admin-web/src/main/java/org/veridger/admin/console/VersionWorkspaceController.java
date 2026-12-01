// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.veridger.application.admin.ProjectVersionService.ItemForm;
import org.veridger.application.admin.VersionScreens;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.Tokens;

@Controller
@RequestMapping("/projects/versions/{versionId}")
public class VersionWorkspaceController {
    private static final String VIEW = "version-workspace";

    private final VersionScreens screens;
    private final Pages pages;

    public VersionWorkspaceController(VersionScreens screens, Pages pages) {
        this.screens = screens;
        this.pages = pages;
    }

    @GetMapping
    String view(@PathVariable String versionId, @RequestParam String project,
            @RequestParam(defaultValue = "spec") String kind, @RequestParam(required = false) String after,
            Model model) {
        pages.fill(model, screens.workspace(project, versionId, kind(kind), after));
        return VIEW;
    }

    @PostMapping("/items")
    String create(@PathVariable String versionId, @RequestParam String project, @RequestParam String kind,
            @ModelAttribute ItemForm form, OwnerIdentity owner, HttpServletRequest request, RedirectAttributes redirect) {
        screens.createItem(owner, project, versionId, kind(kind), form, pages.failure(request, VIEW));
        return saved(project, versionId, kind, "versions.itemSaved", redirect);
    }

    @PostMapping("/relationships")
    String relationship(@PathVariable String versionId, @RequestParam String project, @RequestParam String kind,
            @RequestParam String itemId, @RequestParam(defaultValue = "false") boolean remove,
            HttpServletRequest request, RedirectAttributes redirect) {
        screens.changeItemLink(project, versionId, kind(kind), itemId, remove, pages.failure(request, VIEW));
        return saved(project, versionId, kind, "versions.relationshipSaved", redirect);
    }

    private static HistoryEntity kind(String token) {
        return Tokens.parse("entity", token, VersionScreens.KINDS.toArray(HistoryEntity[]::new));
    }

    private static String saved(String project, String versionId, String kind, String message, RedirectAttributes redirect) {
        redirect.addAttribute("versionId", versionId);
        redirect.addAttribute("project", project);
        redirect.addAttribute("kind", kind);
        redirect.addFlashAttribute("flashKey", message);
        return "redirect:/projects/versions/{versionId}";
    }
}
