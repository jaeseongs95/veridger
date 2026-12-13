// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.veridger.application.admin.WorkRuleScreens.CreateSetForm;
import org.veridger.application.admin.WorkRuleScreens.DraftForm;
import org.veridger.application.admin.WorkRuleScreens.RuleFilter;
import org.veridger.application.workrule.WorkRuleModels.AffectedProjectRev;
import org.veridger.application.workrule.WorkRuleModels.PublishResult;
import org.veridger.application.workrule.WorkRuleModels.RevertResult;
import org.veridger.domain.value.OwnerIdentity;

/**
 * Owner-only work rules console ({@code /projects/{id}/rules}, {@code /rule-sets}, {@code /rule-sets/{code}}).
 * Every handler makes exactly one call to {@link WorkRuleConsoleService} with zero branches ({@code ARC-021}).
 */
@Controller
public class WorkRulesController {

    private static final String PROJECT_VIEW = "project-rules";
    private static final String SETS_VIEW = "rule-sets";
    private static final String SET_DETAIL_VIEW = "rule-set-detail";

    private final WorkRuleConsoleService rules;
    private final Pages pages;

    public WorkRulesController(WorkRuleConsoleService rules, Pages pages) {
        this.rules = rules;
        this.pages = pages;
    }

    @GetMapping("/projects/{id}/rules")
    String projectRules(@PathVariable("id") String id,
            @RequestParam(name = "tab", required = false) String tab,
            @ModelAttribute("filter") RuleFilter filter,
            @RequestParam(name = "fromRev", required = false) Long fromRev,
            @RequestParam(name = "toRev", required = false) Long toRev,
            Model model) {
        pages.fill(model, rules.projectRulesPage(id, tab, filter, fromRev, toRev));
        return PROJECT_VIEW;
    }

    @PostMapping("/projects/{id}/rules/drafts")
    String saveProjectDraft(@PathVariable("id") String id, @ModelAttribute DraftForm form, OwnerIdentity actor,
            HttpServletRequest request, RedirectAttributes flash) {
        rules.saveProjectDraft(id, form, actor, pages.failure(request, PROJECT_VIEW));
        flash.addFlashAttribute("flashKey", "rules.flash.draftSaved");
        return "redirect:/projects/{id}/rules?tab=rules";
    }

    @PostMapping("/projects/{id}/rules/drafts/delete")
    String deleteProjectDraft(@PathVariable("id") String id, @RequestParam("ruleId") String ruleId,
            OwnerIdentity actor, HttpServletRequest request, RedirectAttributes flash) {
        rules.deleteProjectDraft(id, ruleId, actor, pages.failure(request, PROJECT_VIEW));
        flash.addFlashAttribute("flashKey", "rules.flash.draftDeleted");
        return "redirect:/projects/{id}/rules?tab=rules";
    }

    @PostMapping("/projects/{id}/rules/publish")
    String publishProjectSet(@PathVariable("id") String id,
            @RequestParam(name = "expectedDraftRev", required = false) Long expectedDraftRev,
            @RequestParam(name = "reason", required = false) String reason,
            OwnerIdentity actor, HttpServletRequest request, RedirectAttributes flash) {
        PublishResult result = rules.publishProjectSet(id, expectedDraftRev, reason, actor,
                pages.failure(request, PROJECT_VIEW));
        FlashKeys.apply(flash, FlashKeys.rulePublished(result));
        return "redirect:/projects/{id}/rules?tab=revisions";
    }

    @PostMapping("/projects/{id}/rules/revert")
    String revertProjectDrafts(@PathVariable("id") String id, @RequestParam("revNo") long revNo,
            OwnerIdentity actor, HttpServletRequest request, RedirectAttributes flash) {
        RevertResult result = rules.revertProjectDrafts(id, revNo, actor, pages.failure(request, PROJECT_VIEW));
        FlashKeys.apply(flash, FlashKeys.ruleReverted(result));
        return "redirect:/projects/{id}/rules?tab=publish";
    }

    @PostMapping("/projects/{id}/rules/proposals/{proposalId}/decide")
    String decideProjectProposal(@PathVariable("id") String id, @PathVariable("proposalId") String proposalId,
            @RequestParam("decision") String decision,
            @RequestParam(name = "reason", required = false) String reason,
            @RequestParam("expectedVersion") long expectedVersion,
            OwnerIdentity actor, HttpServletRequest request, RedirectAttributes flash) {
        rules.decideProjectProposal(id, proposalId, decision, reason, expectedVersion, actor,
                pages.failure(request, PROJECT_VIEW));
        flash.addFlashAttribute("flashKey", "rules.flash.proposalDecided");
        return "redirect:/projects/{id}/rules?tab=proposals";
    }

    @PostMapping("/projects/{id}/rules/sets/link")
    String linkSet(@PathVariable("id") String id, @RequestParam("setCode") String setCode,
            @RequestParam(name = "sortOrder", required = false) Integer sortOrder,
            OwnerIdentity actor, HttpServletRequest request, RedirectAttributes flash) {
        rules.linkSetToProject(id, setCode, sortOrder, actor, pages.failure(request, PROJECT_VIEW));
        flash.addFlashAttribute("flashKey", "rules.flash.setLinked");
        return "redirect:/projects/{id}/rules?tab=rules";
    }

    @PostMapping("/projects/{id}/rules/sets/unlink")
    String unlinkSet(@PathVariable("id") String id, @RequestParam("setCode") String setCode,
            OwnerIdentity actor, HttpServletRequest request, RedirectAttributes flash) {
        rules.unlinkSetFromProject(id, setCode, actor, pages.failure(request, PROJECT_VIEW));
        flash.addFlashAttribute("flashKey", "rules.flash.setUnlinked");
        return "redirect:/projects/{id}/rules?tab=rules";
    }

    @PostMapping("/projects/{id}/rules/sets/reorder")
    String reorderSets(@PathVariable("id") String id, @RequestParam("orderedCodes") String orderedCodes,
            OwnerIdentity actor, HttpServletRequest request, RedirectAttributes flash) {
        rules.reorderProjectSets(id, orderedCodes, actor, pages.failure(request, PROJECT_VIEW));
        flash.addFlashAttribute("flashKey", "rules.flash.setsReordered");
        return "redirect:/projects/{id}/rules?tab=rules";
    }

    @GetMapping("/rule-sets")
    String sharedSets(HttpServletRequest request, Model model) {
        pages.fill(model, rules.sharedSetsPage(request));
        return SETS_VIEW;
    }

    @PostMapping("/rule-sets")
    String createSharedSet(@ModelAttribute CreateSetForm form, OwnerIdentity actor, HttpServletRequest request,
            RedirectAttributes flash) {
        rules.createSharedSet(form, actor, request, pages.failure(request, SETS_VIEW));
        flash.addFlashAttribute("flashKey", "rules.flash.setCreated");
        return "redirect:/rule-sets";
    }

    @GetMapping("/rule-sets/{code}")
    String sharedSetDetail(@PathVariable("code") String code,
            @RequestParam(name = "tab", required = false) String tab,
            @ModelAttribute("filter") RuleFilter filter,
            @RequestParam(name = "fromRev", required = false) Long fromRev,
            @RequestParam(name = "toRev", required = false) Long toRev,
            HttpServletRequest request, Model model) {
        pages.fill(model, rules.sharedSetDetailPage(code, tab, filter, fromRev, toRev, request));
        return SET_DETAIL_VIEW;
    }

    @PostMapping("/rule-sets/{code}/rename")
    String renameSharedSet(@PathVariable("code") String code, @RequestParam("name") String name,
            OwnerIdentity actor, HttpServletRequest request, RedirectAttributes flash) {
        rules.renameSharedSet(code, name, actor, request, pages.failure(request, SET_DETAIL_VIEW));
        flash.addFlashAttribute("flashKey", "rules.flash.setRenamed");
        return "redirect:/rule-sets/{code}";
    }

    @PostMapping("/rule-sets/{code}/retire")
    String retireSharedSet(@PathVariable("code") String code, OwnerIdentity actor, HttpServletRequest request,
            RedirectAttributes flash) {
        rules.retireSharedSet(code, actor, request, pages.failure(request, SETS_VIEW));
        flash.addFlashAttribute("flashKey", "rules.flash.setRetired");
        return "redirect:/rule-sets";
    }

    @PostMapping("/rule-sets/{code}/all-projects")
    String toggleAllProjects(@PathVariable("code") String code, @RequestParam("allProjects") boolean allProjects,
            @RequestParam(name = "reason", required = false) String reason,
            @RequestParam(name = "reauthToken", required = false) String reauthToken,
            OwnerIdentity actor, HttpServletRequest request, RedirectAttributes flash) {
        List<AffectedProjectRev> affected = rules.toggleAllProjects(code, allProjects, reason, reauthToken, actor,
                request, pages.failure(request, SET_DETAIL_VIEW));
        FlashKeys.apply(flash, FlashKeys.ruleAllProjectsToggled(allProjects, affected));
        return "redirect:/rule-sets/{code}";
    }

    @PostMapping("/rule-sets/{code}/drafts")
    String saveSharedDraft(@PathVariable("code") String code, @ModelAttribute DraftForm form, OwnerIdentity actor,
            HttpServletRequest request, RedirectAttributes flash) {
        rules.saveSharedDraft(code, form, actor, request, pages.failure(request, SET_DETAIL_VIEW));
        flash.addFlashAttribute("flashKey", "rules.flash.draftSaved");
        return "redirect:/rule-sets/{code}?tab=rules";
    }

    @PostMapping("/rule-sets/{code}/drafts/delete")
    String deleteSharedDraft(@PathVariable("code") String code, @RequestParam("ruleId") String ruleId,
            OwnerIdentity actor, HttpServletRequest request, RedirectAttributes flash) {
        rules.deleteSharedDraft(code, ruleId, actor, request, pages.failure(request, SET_DETAIL_VIEW));
        flash.addFlashAttribute("flashKey", "rules.flash.draftDeleted");
        return "redirect:/rule-sets/{code}?tab=rules";
    }

    @PostMapping("/rule-sets/{code}/publish")
    String publishSharedSet(@PathVariable("code") String code,
            @RequestParam(name = "expectedDraftRev", required = false) Long expectedDraftRev,
            @RequestParam(name = "reason", required = false) String reason,
            @RequestParam(name = "reauthToken", required = false) String reauthToken,
            OwnerIdentity actor, HttpServletRequest request, RedirectAttributes flash) {
        PublishResult result = rules.publishSharedSet(code, expectedDraftRev, reason, reauthToken, actor, request,
                pages.failure(request, SET_DETAIL_VIEW));
        FlashKeys.apply(flash, FlashKeys.rulePublished(result));
        return "redirect:/rule-sets/{code}?tab=revisions";
    }

    @PostMapping("/rule-sets/{code}/revert")
    String revertSharedDrafts(@PathVariable("code") String code, @RequestParam("revNo") long revNo,
            OwnerIdentity actor, HttpServletRequest request, RedirectAttributes flash) {
        RevertResult result = rules.revertSharedDrafts(code, revNo, actor, request,
                pages.failure(request, SET_DETAIL_VIEW));
        FlashKeys.apply(flash, FlashKeys.ruleReverted(result));
        return "redirect:/rule-sets/{code}?tab=publish";
    }

    @PostMapping("/rule-sets/{code}/proposals/{proposalId}/decide")
    String decideSharedProposal(@PathVariable("code") String code, @PathVariable("proposalId") String proposalId,
            @RequestParam("decision") String decision,
            @RequestParam(name = "reason", required = false) String reason,
            @RequestParam("expectedVersion") long expectedVersion,
            OwnerIdentity actor, HttpServletRequest request, RedirectAttributes flash) {
        rules.decideSharedProposal(code, proposalId, decision, reason, expectedVersion, actor, request,
                pages.failure(request, SET_DETAIL_VIEW));
        flash.addFlashAttribute("flashKey", "rules.flash.proposalDecided");
        return "redirect:/rule-sets/{code}?tab=proposals";
    }
}
