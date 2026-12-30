// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.veridger.application.admin.FailurePage;
import org.veridger.application.admin.MilestoneService.ItemForm;
import org.veridger.application.admin.MilestoneWorkspaceScreens;
import org.veridger.application.admin.MilestoneWorkspaceScreens.CasesLinked;
import org.veridger.application.admin.MilestoneWorkspaceScreens.WorkspaceRequest;
import org.veridger.application.admin.PageModel;
import org.veridger.domain.value.MilestoneIds;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.ProjectId;

/** One milestone: how far it is, and its issues, tasks, specifications, test cases and test runs. */
@Controller
@RequestMapping(MilestonePages.WORKSPACE_PATH)
@RequiredArgsConstructor
public class MilestoneWorkspaceController {

    private static final String VIEW = "milestone-workspace";

    /**
     * The page of a milestone that is shown: which rows and where they start. Every form of the page sends it along, so a write
     * comes back to the same rows.
     */
    public record Shown(@Nullable String project, @Nullable String milestoneId, @Nullable String kind, @Nullable String view,
            @Nullable String q, @Nullable List<String> runState, @Nullable List<String> runSource, @Nullable String cursor,
            @Nullable String back, @Nullable Integer limit) {

        WorkspaceRequest request() {
            return new WorkspaceRequest(ProjectId.of(project).value(), MilestoneIds.required("milestoneId", milestoneId), kind,
                    view, q, runState, runSource, cursor, Paging.limitOf(limit));
        }

        Shown firstPage() {
            return new Shown(project, milestoneId, kind, view, q, runState, runSource, null, null, limit);
        }
    }

    /** The name and the description of the milestone as they were typed, and the version of the milestone they were typed for. */
    public record EditForm(@Nullable Long version, @Nullable String name, @Nullable String description) {
    }

    /** The inputs of the dialog for a new item by the wire path of the failure. */
    static final Map<String, String> ITEM_INPUTS = Map.ofEntries(Map.entry("title", "title"),
            Map.entry("category", "category"), Map.entry("issue.category", "category"), Map.entry("severity", "severity"),
            Map.entry("issue.severity", "severity"), Map.entry("symptom", "symptom"), Map.entry("root_cause", "rootCause"),
            Map.entry("summary", "summary"), Map.entry("acceptance_criteria", "acceptanceCriteria"),
            Map.entry("purpose", "purpose"), Map.entry("success_condition", "successCondition"), Map.entry("reason", "reason"));

    static final Map<String, String> CARRY_OVER_INPUTS = Map.of("fromMilestoneId", "fromMilestoneId");

    /** An item that the dialog offers for a link; {@code state} is the name of its state. */
    public record LinkChoice(String id, String title, String state, boolean linked) {
    }

    private final MilestoneWorkspaceScreens screens;
    private final MilestonePages milestonePages;
    private final Labels labels;
    private final Pages pages;

    @GetMapping
    ModelAndView view(@ModelAttribute Shown shown) {
        return pages.page(VIEW, milestonePages.workspace(shown, screens.page(shown.request())));
    }

    @GetMapping("/candidates")
    @ResponseBody
    List<LinkChoice> candidates(@RequestParam String project, @RequestParam String milestoneId, @RequestParam String kind,
            @RequestParam(required = false) String q) {
        return screens.linkCandidates(project, milestoneId, kind, q).stream()
                .map(c -> new LinkChoice(c.id(), c.title(), labels.historyState(kind, c.state()), c.linked())).toList();
    }

    @PostMapping("/edit")
    String edit(@ModelAttribute Shown shown, @ModelAttribute EditForm form, HttpServletRequest request,
            RedirectAttributes redirect) {
        screens.update(shown.request(), form.version(), form.name(), form.description(), form,
                failure(request, shown, MilestonesController.INPUTS));
        return saved(shown, "milestones.saved", redirect);
    }

    @PostMapping("/items")
    String create(@ModelAttribute Shown shown, @ModelAttribute ItemForm form, OwnerIdentity owner, HttpServletRequest request,
            RedirectAttributes redirect) {
        screens.createItem(owner, shown.request(), form, failure(request, shown, ITEM_INPUTS));
        return saved(shown, "milestones.itemSaved", redirect);
    }

    @PostMapping("/relationships")
    String relationship(@ModelAttribute Shown shown, @RequestParam(required = false) String itemId,
            @RequestParam(defaultValue = "false") boolean remove, HttpServletRequest request, RedirectAttributes redirect) {
        screens.changeItemLink(shown.request(), itemId, remove, failure(request, shown, Map.of()));
        return saved(shown, "milestones.relationshipSaved", redirect);
    }

    @PostMapping("/status")
    String status(@ModelAttribute Shown shown, @RequestParam(required = false) Long version,
            @RequestParam String status, OwnerIdentity owner,
            HttpServletRequest request, RedirectAttributes redirect) {
        boolean changed = screens.changeStatus(shown.request(), version, status, owner, failure(request, shown, Map.of()));
        return saved(shown, FlashKeys.milestoneSingleStatus(changed), redirect);
    }

    @PostMapping("/cases/unlink")
    String unlinkCase(@ModelAttribute Shown shown, @RequestParam(required = false) String itemId,
            @RequestParam(required = false) String operationKey, OwnerIdentity owner, HttpServletRequest request,
            RedirectAttributes redirect) {
        screens.unlinkCase(owner, shown.request(), itemId, operationKey, failure(request, shown, Map.of()));
        return saved(shown, "milestones.relationshipSaved", redirect);
    }

    @PostMapping("/cases/link-all")
    String linkAllCases(@ModelAttribute Shown shown, @RequestParam(required = false) String operationKey, OwnerIdentity owner,
            HttpServletRequest request, RedirectAttributes redirect) {
        CasesLinked linked = screens.linkAllCases(owner, shown.request(), operationKey, failure(request, shown, Map.of()));
        return saved(shown, FlashKeys.linkedCases("milestones.tests.allLinked", linked), redirect);
    }

    @PostMapping("/cases/carry-over")
    String carryOverCases(@ModelAttribute Shown shown, @RequestParam String fromMilestoneId,
            @RequestParam(required = false) String operationKey, OwnerIdentity owner, HttpServletRequest request,
            RedirectAttributes redirect) {
        CasesLinked linked = screens.carryOverCases(owner, shown.request(), fromMilestoneId, operationKey,
                failure(request, shown, CARRY_OVER_INPUTS));
        return saved(shown, FlashKeys.linkedCases("milestones.tests.carriedOver", linked), redirect);
    }

    private FailurePage<PageModel> failure(HttpServletRequest request, Shown shown, Map<String, String> inputs) {
        return pages.failureFrom(request, VIEW, inputs, page -> milestonePages.workspace(shown, page));
    }

    private static String saved(Shown shown, String message, RedirectAttributes redirect) {
        return saved(shown, FlashKeys.FlashMessage.of(message), redirect);
    }

    private static String saved(Shown shown, FlashKeys.FlashMessage message, RedirectAttributes redirect) {
        return FlashKeys.redirect(redirect, message, MilestonePages.address(shown));
    }
}
