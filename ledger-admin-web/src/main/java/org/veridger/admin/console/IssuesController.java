// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import jakarta.servlet.http.HttpServletRequest;
import org.jspecify.annotations.Nullable;
import org.veridger.application.admin.DetailScreens;
import org.veridger.application.admin.DetailScreens.StatusForm;
import org.veridger.application.admin.ListScreens;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.value.OwnerIdentity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/** The issues of a project (filtered, paged) and the detail of one with its deliverables, links, and recent history. */
@Controller
public class IssuesController {

    /** The filters and the paging position of the list, as the query string carries them. */
    public record IssueFilter(@Nullable String project, @Nullable String status, @Nullable String severity, @Nullable String category, @Nullable String attention,
            @Nullable String owner, @Nullable String taskId, @Nullable String milestone, @Nullable Integer limit, @Nullable String cursor, @Nullable String back) {

        /** The narrowing and the page the screen is asked for. */
        ListScreens.IssueRequest request() {
            return new ListScreens.IssueRequest(project, status, severity, category, owner, attention, taskId,
                    milestone, Paging.limitOf(limit), cursor);
        }
    }

    private final ListScreens lists;
    private final DetailScreens details;
    private final ListPages listPages;
    private final Pages pages;

    public IssuesController(ListScreens lists, DetailScreens details, ListPages listPages, Pages pages) {
        this.lists = lists;
        this.details = details;
        this.listPages = listPages;
        this.pages = pages;
    }

    @GetMapping("/issues")
    String list(@ModelAttribute("filter") IssueFilter filter, @ModelAttribute("dates") ListDateFilter dates,
            Model model) {
        pages.fill(model, listPages.issues(filter, dates, lists.issues(filter.request(), dates.query(false))));
        return "issues";
    }

    @GetMapping("/issues/{id}")
    String detail(@PathVariable("id") String id, Model model) {
        pages.fill(model, details.issue(id));
        return "issue";
    }

    @PostMapping("/issues/{id}/milestones")
    String milestone(@PathVariable("id") String id, @RequestParam String name,
            @RequestParam(defaultValue = "false") boolean remove, HttpServletRequest request,
            RedirectAttributes flash) {
        details.changeIssueMilestone(id, name, remove, pages.failure(request, "issue"));
        flash.addFlashAttribute("flashKey", "milestones.itemLinkSaved");
        return "redirect:/issues/{id}#project-milestones";
    }

    /** The owner moves the issue to another state; a refusal shows the page again with the reason of it. */
    @PostMapping("/issues/{id}/status")
    String status(@PathVariable("id") String id, @RequestParam(required = false) Long version,
            @RequestParam(required = false) String to, @RequestParam(required = false) String reason,
            @RequestParam(required = false) String operationKey,
            @RequestParam(required = false) String verificationWaivedReason,
            @RequestParam(required = false) String testsWaivedReason, OwnerIdentity owner, HttpServletRequest request,
            RedirectAttributes flash) {
        FlashKeys.afterOwnerStatusChange(flash, details.changeIssueStatus(owner,
                new StatusForm(HistoryEntity.ISSUE, id, version, to, reason, operationKey, verificationWaivedReason,
                        testsWaivedReason),
                pages.failure(request, "issue", Pages.REASON_INPUTS)));
        return "redirect:/issues/{id}";
    }
}
