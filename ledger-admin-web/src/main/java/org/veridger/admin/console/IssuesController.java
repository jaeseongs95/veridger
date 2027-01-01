// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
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

/** The issues of a project (filtered, paged) and the detail of one with its deliverables, links, and recent history. */
@Controller
@RequiredArgsConstructor
public class IssuesController {

    /** The filters and the paging position of the list, as the query string carries them. */
    public record IssueFilter(@Nullable String project, @Nullable List<String> status, @Nullable List<String> severity,
            @Nullable List<String> category, @Nullable List<String> attention,
            @Nullable List<String> owner, @Nullable String taskId, @Nullable String milestone, @Nullable Integer limit,
                    @Nullable String cursor, @Nullable String back,
            @Nullable String q) {

        /** The narrowing and the page the screen is asked for. */
        ListScreens.IssueRequest request() {
            return new ListScreens.IssueRequest(project, status, severity, category, owner, attention, taskId,
                    milestone, Paging.limitOf(limit), cursor, q);
        }
    }

    private final ListScreens lists;
    private final DetailScreens details;
    private final ListPages listPages;
    private final Pages pages;

    @GetMapping("/issues")
    ModelAndView list(@ModelAttribute("filter") IssueFilter filter, @ModelAttribute("dates") ListDateFilter dates) {
        return pages.page("issues",
                listPages.issues(filter, dates, lists.issues(filter.request(), dates.query(false))));
    }

    @GetMapping("/issues/{id}")
    ModelAndView detail(@PathVariable("id") String id) {
        return pages.page("issue", details.issue(id));
    }

    @PostMapping("/issues/{id}/milestones")
    String milestone(@PathVariable("id") String id, @RequestParam String name,
            @RequestParam(defaultValue = "false") boolean remove, HttpServletRequest request,
            RedirectAttributes flash) {
        details.changeIssueMilestone(id, name, remove, pages.failure(request, "issue"));
        return FlashKeys.redirect(flash, "milestones.itemLinkSaved", "/issues/{id}#project-milestones");
    }

    /** The owner moves the issue to another state; a refusal shows the page again with the reason of it. */
    @PostMapping("/issues/{id}/status")
    String status(@PathVariable("id") String id, @RequestParam(required = false) Long version,
            @RequestParam(required = false) String to, @RequestParam(required = false) String reason,
            @RequestParam(required = false) String operationKey,
            @RequestParam(required = false) String verificationWaivedReason,
            @RequestParam(required = false) String testsWaivedReason,
            @RequestParam(required = false) String rulesWaivedReason, OwnerIdentity owner, HttpServletRequest request,
            RedirectAttributes flash) {
        return FlashKeys.afterOwnerStatusChange(flash, details.changeIssueStatus(owner,
                new StatusForm(HistoryEntity.ISSUE, id, version, to, reason, operationKey, verificationWaivedReason,
                        testsWaivedReason, rulesWaivedReason),
                pages.failure(request, "issue", Pages.REASON_INPUTS)), "/issues/{id}");
    }

    /** The owner moves the test scope of the issue to another of its milestones. */
    @PostMapping("/issues/{id}/scope/move")
    String moveScope(@PathVariable("id") String id, @RequestParam(required = false) String projectId,
            @RequestParam(required = false) String milestoneId, @RequestParam(required = false) String reason,
            @RequestParam(required = false) String operationKey, OwnerIdentity owner, HttpServletRequest request,
            RedirectAttributes flash) {
        details.moveScope(owner, new MoveForm(HistoryEntity.ISSUE, id, projectId, milestoneId, reason, operationKey),
                pages.failure(request, "issue", Pages.REASON_INPUTS));
        return FlashKeys.redirect(flash, "testsCard.move.done", "/issues/{id}#tests-card");
    }

    /** The next cases of a list of the tests card of the issue, as its page asks for them. */
    @GetMapping("/issues/{id}/cases")
    @ResponseBody
    List<ScopeCaseView> cases(@PathVariable("id") String id, @RequestParam boolean met, @RequestParam int from) {
        return details.scopeCases(HistoryEntity.ISSUE, id, met, from);
    }

    /** The owner takes back the request of a reviewer for a test case; a refusal shows the page again with the reason of it. */
    @PostMapping("/issues/{id}/cases/withdraw")
    String withdrawCase(@PathVariable("id") String id, @RequestParam long historyId, @RequestParam String caseId,
            @RequestParam(required = false) String reason, @RequestParam(required = false) String operationKey,
            OwnerIdentity owner, HttpServletRequest request, RedirectAttributes flash) {
        details.withdrawCase(owner, new WithdrawForm(HistoryEntity.ISSUE, id, historyId, caseId, reason, operationKey),
                pages.failure(request, "issue", Pages.REASON_INPUTS));
        return FlashKeys.redirect(flash, "testsCard.asked.withdrawn", "/issues/{id}#tests-card");
    }
}
