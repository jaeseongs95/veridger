// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.veridger.application.admin.MilestoneScreens;
import org.veridger.application.admin.MilestoneScreens.CasesLinked;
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
    ModelAndView view(@RequestParam String milestoneId, @RequestParam String project,
            @RequestParam(defaultValue = "spec") String kind, @RequestParam(required = false) String after) {
        return pages.page(VIEW, screens.workspace(project, milestoneId, kind(kind), after));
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

    @PostMapping("/cases/link-all")
    String linkAllCases(@RequestParam String milestoneId, @RequestParam String project,
            @RequestParam(defaultValue = "spec") String kind, @RequestParam(required = false) String operationKey,
            OwnerIdentity owner, HttpServletRequest request, RedirectAttributes redirect) {
        CasesLinked linked = screens.linkAllCases(owner, project, milestoneId, kind(kind), operationKey,
                pages.failure(request, VIEW));
        return saved(project, milestoneId, kind, FlashKeys.linkedCases("milestones.tests.allLinked", linked), redirect);
    }

    @PostMapping("/cases/carry-over")
    String carryOverCases(@RequestParam String milestoneId, @RequestParam String project,
            @RequestParam(defaultValue = "spec") String kind, @RequestParam String fromMilestoneId,
            @RequestParam(required = false) String operationKey, OwnerIdentity owner, HttpServletRequest request,
            RedirectAttributes redirect) {
        CasesLinked linked = screens.carryOverCases(owner, project, milestoneId, kind(kind), fromMilestoneId, operationKey,
                pages.failure(request, VIEW));
        return saved(project, milestoneId, kind, FlashKeys.linkedCases("milestones.tests.carriedOver", linked), redirect);
    }

    private static HistoryEntity kind(String token) {
        return Tokens.parse("entity", token, MilestoneScreens.KINDS.toArray(HistoryEntity[]::new));
    }

    private static String saved(String project, String milestoneId, String kind, String message,
            RedirectAttributes redirect) {
        return saved(project, milestoneId, kind, FlashKeys.FlashMessage.of(message), redirect);
    }

    private static String saved(String project, String milestoneId, String kind, FlashKeys.FlashMessage message,
            RedirectAttributes redirect) {
        redirect.addAttribute("milestoneId", milestoneId);
        redirect.addAttribute("project", project);
        redirect.addAttribute("kind", kind);
        return FlashKeys.redirect(redirect, message, "/milestones/workspace");
    }
}
