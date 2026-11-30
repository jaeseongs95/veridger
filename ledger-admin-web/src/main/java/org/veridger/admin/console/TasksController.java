// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import jakarta.servlet.http.HttpServletRequest;
import org.veridger.application.admin.DetailScreens;
import org.veridger.application.admin.DetailScreens.StatusForm;
import org.veridger.application.admin.ListScreens;
import org.veridger.application.admin.MilestoneAdminService;
import org.veridger.domain.value.OwnerIdentity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/** The tasks and the milestone criteria of a project (filtered, paged) and the detail of a task. */
@Controller
public class TasksController {

    /** The filters and the paging position of the task list. */
    public record TaskFilter(String project, String state, String owner, String attention, String projectVersion, Integer limit,
            String cursor, String back) {

        /** The narrowing and the page the screen is asked for. */
        ListScreens.TaskRequest request() {
            return new ListScreens.TaskRequest(project, state, owner, attention, projectVersion, Paging.limitOf(limit),
                    cursor);
        }
    }

    /** The filters and the paging position of the milestone criteria list. */
    public record CriterionFilter(String project, String state, String milestone, String projectVersion, Integer limit, String cursor,
            String back, Boolean archived) {
        public boolean showsArchived() {
            return Boolean.TRUE.equals(archived);
        }

        /** The narrowing and the page the screen is asked for. */
        ListScreens.CriterionRequest request() {
            return new ListScreens.CriterionRequest(project, state, milestone, projectVersion, Paging.limitOf(limit),
                    cursor, showsArchived());
        }
    }

    private final ListScreens lists;
    private final DetailScreens details;
    private final MilestoneAdminService milestones;
    private final ListPages listPages;
    private final Pages pages;

    public TasksController(ListScreens lists, DetailScreens details, MilestoneAdminService milestones,
            ListPages listPages, Pages pages) {
        this.lists = lists;
        this.details = details;
        this.milestones = milestones;
        this.listPages = listPages;
        this.pages = pages;
    }

    @GetMapping("/tasks")
    String tasks(@ModelAttribute("filter") TaskFilter filter, @ModelAttribute("dates") ListDateFilter dates,
            Model model) {
        pages.fill(model, listPages.tasks(filter, dates, lists.tasks(filter.request(), dates.query(false))));
        return "tasks";
    }

    /**
     * The page of one task. The id is a query parameter and not a path segment: ids are free text and may contain
     * characters (a slash, a number sign, a question mark) that a path segment cannot carry, and the web container
     * refuses an encoded slash.
     */
    @GetMapping("/tasks/detail")
    String task(@RequestParam("id") String id, Model model) {
        pages.fill(model, details.task(id));
        return "task";
    }

    /** The owner moves the task to another state (S-0008); a refusal shows the page again with the reason. */
    @PostMapping("/tasks/status")
    String taskStatus(@RequestParam("id") String id, @RequestParam(required = false) Long version,
            @RequestParam(required = false) String to, @RequestParam(required = false) String reason,
            @RequestParam(required = false) String operationKey, OwnerIdentity owner, HttpServletRequest request,
            RedirectAttributes flash) {
        details.changeTaskStatus(owner, new StatusForm("task", id, version, to, reason, operationKey),
                pages.failure(request, "task"));
        flash.addFlashAttribute("flashKey", "status.changed");
        flash.addAttribute("id", id);
        return "redirect:/tasks/detail";
    }

    @GetMapping("/criteria")
    String criteria(@ModelAttribute("filter") CriterionFilter filter, @ModelAttribute("dates") ListDateFilter dates,
            Model model) {
        pages.fill(model, listPages.criteria(filter, dates, lists.criteria(filter.request(), dates.query(false))));
        return "criteria";
    }

    @PostMapping("/criteria/milestone/archive")
    String changeMilestone(@RequestParam("project") String project, @RequestParam("milestone") String milestone,
            @RequestParam("archive") boolean archive, @RequestParam(required = false) String projectVersion, OwnerIdentity actor,
            RedirectAttributes flash) {
        milestones.setArchived(project, milestone, archive, actor);
        flash.addFlashAttribute("flashKey", FlashKeys.milestone(archive));
        flash.addAttribute("project", project);
        FlashKeys.milestoneReturn(flash, projectVersion, archive);
        return "redirect:/criteria";
    }

    /**
     * The page of one release gate (milestone criterion). Uses a query parameter so free-text ids containing
     * {@code /}, {@code #}, {@code ?}, or {@code :} round-trip cleanly.
     */
    @GetMapping("/criteria/detail")
    String criterion(@RequestParam("id") String id, Model model) {
        pages.fill(model, details.criterion(id));
        return "criterion";
    }

    /** The owner moves the release gate to another state (S-0008); a refusal shows the page again with the reason. */
    @PostMapping("/criteria/status")
    String criterionStatus(@RequestParam("id") String id, @RequestParam(required = false) Long version,
            @RequestParam(required = false) String to, @RequestParam(required = false) String reason,
            @RequestParam(required = false) String operationKey, OwnerIdentity owner, HttpServletRequest request,
            RedirectAttributes flash) {
        details.changeCriterionStatus(owner, new StatusForm("criterion", id, version, to, reason, operationKey),
                pages.failure(request, "criterion"));
        flash.addFlashAttribute("flashKey", "status.changed");
        flash.addAttribute("id", id);
        return "redirect:/criteria/detail";
    }
}
