// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.veridger.application.admin.MilestoneScreens;
import org.veridger.application.admin.MilestoneService.ItemForm;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.Tokens;

@Controller
@RequestMapping("/milestones/workspace")
public class MilestoneWorkspaceController {

    private static final String VIEW = "milestone-workspace";

    private final MilestoneScreens screens;
    private final Pages pages;

    public MilestoneWorkspaceController(MilestoneScreens screens, Pages pages) {
        this.screens = screens;
        this.pages = pages;
    }

    @GetMapping
    String view(@RequestParam String milestoneId, @RequestParam String project,
            @RequestParam(defaultValue = "spec") String kind, @RequestParam(required = false) String after,
            Model model) {
        pages.fill(model, screens.workspace(project, milestoneId, kind(kind), after));
        return VIEW;
    }

    @PostMapping("/items")
    String create(@RequestParam String milestoneId, @RequestParam String project, @RequestParam String kind,
            @ModelAttribute ItemForm form, OwnerIdentity owner, HttpServletRequest request, RedirectAttributes redirect) {
        screens.createItem(owner, project, milestoneId, kind(kind), form, pages.failure(request, VIEW));
        return saved(project, milestoneId, kind, "milestones.itemSaved", redirect);
    }

    @PostMapping("/relationships")
    String relationship(@RequestParam String milestoneId, @RequestParam String project, @RequestParam String kind,
            @RequestParam String itemId, @RequestParam(defaultValue = "false") boolean remove,
            HttpServletRequest request, RedirectAttributes redirect) {
        screens.changeItemLink(project, milestoneId, kind(kind), itemId, remove, pages.failure(request, VIEW));
        return saved(project, milestoneId, kind, "milestones.relationshipSaved", redirect);
    }

    @PostMapping("/status")
    String status(@RequestParam String milestoneId, @RequestParam String project,
            @RequestParam(defaultValue = "spec") String kind, @RequestParam String status,
            @RequestParam(defaultValue = "false") boolean force, OwnerIdentity owner, HttpServletRequest request,
            RedirectAttributes redirect) {
        boolean changed = screens.changeWorkspaceStatus(project, milestoneId, kind(kind), status, force, owner,
                pages.failure(request, VIEW));
        return saved(project, milestoneId, kind, FlashKeys.milestoneSingleStatus(changed), redirect);
    }

    private static HistoryEntity kind(String token) {
        return Tokens.parse("entity", token, MilestoneScreens.KINDS.toArray(HistoryEntity[]::new));
    }

    private static String saved(String project, String milestoneId, String kind, String message,
            RedirectAttributes redirect) {
        redirect.addAttribute("milestoneId", milestoneId);
        redirect.addAttribute("project", project);
        redirect.addAttribute("kind", kind);
        redirect.addFlashAttribute("flashKey", message);
        return "redirect:/milestones/workspace";
    }
}
