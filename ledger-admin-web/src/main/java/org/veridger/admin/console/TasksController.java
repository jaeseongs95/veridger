// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.veridger.application.admin.DetailScreens;
import org.veridger.application.admin.DetailScreens.MoveForm;
import org.veridger.application.admin.DetailScreens.StatusForm;
import org.veridger.application.admin.DetailScreens.WithdrawForm;
import org.veridger.application.admin.ListScreens;
import org.veridger.application.admin.TestsCards.ScopeCaseView;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.value.OwnerIdentity;

/** The tasks of a project (filtered, paged) and the detail of a task. */
@Controller
@RequiredArgsConstructor
public class TasksController {

    /** The filters and the paging position of the task list. */
    public record TaskFilter(@Nullable String project, @Nullable List<String> state, @Nullable List<String> owner,
            @Nullable List<String> attention, @Nullable String milestone, @Nullable Integer limit,
            @Nullable String cursor, @Nullable String back, @Nullable String q) {

        /** The narrowing and the page the screen is asked for. */
        ListScreens.TaskRequest request() {
            return new ListScreens.TaskRequest(project, state, owner, attention, milestone, Paging.limitOf(limit),
                    cursor, q);
        }
    }

    private final ListScreens lists;
    private final DetailScreens details;
    private final ListPages listPages;
    private final Pages pages;

    @GetMapping("/tasks")
    ModelAndView tasks(@ModelAttribute("filter") TaskFilter filter, @ModelAttribute("dates") ListDateFilter dates) {
        return pages.page("tasks", listPages.tasks(filter, dates, lists.tasks(filter.request(), dates.query(false))));
    }

    /**
     * The page of one task. The id is a query parameter and not a path segment: ids are free text and may contain
     * characters (a slash, a number sign, a question mark) that a path segment cannot carry, and the web container
     * refuses an encoded slash.
     */
    @GetMapping("/tasks/detail")
    ModelAndView task(@RequestParam("id") String id) {
        return pages.page("task", details.task(id));
    }

    /** The owner moves the task to another state; a refusal shows the page again with the reason. */
    @PostMapping("/tasks/status")
    String taskStatus(@RequestParam("id") String id, @RequestParam(required = false) Long version,
            @RequestParam(required = false) String to, @RequestParam(required = false) String reason,
            @RequestParam(required = false) String operationKey,
            @RequestParam(required = false) String verificationWaivedReason,
            @RequestParam(required = false) String testsWaivedReason,
            @RequestParam(required = false) String rulesWaivedReason, OwnerIdentity owner, HttpServletRequest request,
            RedirectAttributes flash) {
        flash.addAttribute("id", id);
        return FlashKeys.afterOwnerStatusChange(flash, details.changeTaskStatus(owner,
                new StatusForm(HistoryEntity.TASK, id, version, to, reason, operationKey, verificationWaivedReason,
                        testsWaivedReason, rulesWaivedReason),
                pages.failure(request, "task", Pages.REASON_INPUTS)), "/tasks/detail");
    }

    /** The next cases of a list of the tests card of the task, as its page asks for them. */
    @GetMapping("/tasks/cases")
    @ResponseBody
    List<ScopeCaseView> cases(@RequestParam("id") String id, @RequestParam boolean met, @RequestParam int from) {
        return details.scopeCases(HistoryEntity.TASK, id, met, from);
    }

    /** The owner takes back the request of a reviewer for a test case; a refusal shows the page again with the reason. */
    @PostMapping("/tasks/cases/withdraw")
    String withdrawCase(@RequestParam("id") String id, @RequestParam long historyId, @RequestParam String caseId,
            @RequestParam(required = false) String reason, @RequestParam(required = false) String operationKey,
            OwnerIdentity owner, HttpServletRequest request, RedirectAttributes flash) {
        details.withdrawCase(owner, new WithdrawForm(HistoryEntity.TASK, id, historyId, caseId, reason, operationKey),
                pages.failure(request, "task", Pages.REASON_INPUTS));
        flash.addAttribute("id", id);
        return FlashKeys.redirect(flash, "testsCard.asked.withdrawn", "/tasks/detail#tests-card");
    }

    /** The owner moves the test scope of the task to another of its milestones. */
    @PostMapping("/tasks/scope/move")
    String moveScope(@RequestParam("id") String id, @RequestParam(required = false) String projectId,
            @RequestParam(required = false) String milestoneId, @RequestParam(required = false) String reason,
            @RequestParam(required = false) String operationKey, OwnerIdentity owner, HttpServletRequest request,
            RedirectAttributes flash) {
        details.moveScope(owner, new MoveForm(HistoryEntity.TASK, id, projectId, milestoneId, reason, operationKey),
                pages.failure(request, "task", Pages.REASON_INPUTS));
        flash.addAttribute("id", id);
        return FlashKeys.redirect(flash, "testsCard.move.done", "/tasks/detail#tests-card");
    }

    @PostMapping("/tasks/milestones")
    String taskMilestone(@RequestParam("id") String id, @RequestParam String name,
            @RequestParam(defaultValue = "false") boolean remove, HttpServletRequest request,
            RedirectAttributes flash) {
        details.changeTaskMilestone(id, name, remove, pages.failure(request, "task"));
        flash.addAttribute("id", id);
        return FlashKeys.redirect(flash, "milestones.itemLinkSaved", "/tasks/detail#project-milestones");
    }
}
