// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.veridger.admin.web.AdminHttpExceptionAdvice;
import org.veridger.application.admin.WorkRuleScreens.CreateSetForm;
import org.veridger.application.admin.WorkRuleScreens.DraftForm;
import org.veridger.application.admin.WorkRuleScreens.RenameSetForm;
import org.veridger.application.admin.WorkRuleScreens.RuleFilter;
import org.veridger.application.admin.WorkRuleScreens.SavedRule;
import org.veridger.application.admin.WorkRuleScreens.SetOrderForm;
import org.veridger.application.workrule.WorkRuleModels.AffectedProjectRev;
import org.veridger.application.workrule.WorkRuleModels.PublishResult;
import org.veridger.application.workrule.WorkRuleModels.RevertResult;
import org.veridger.domain.value.OwnerIdentity;

/**
 * Owner-only work rules console ({@code /projects/{id}/rules}, {@code /rule-sets}, {@code /rule-sets/{code}}).
 * Every handler makes exactly one call to {@link WorkRuleConsoleService} with zero branches ({@code ARC-021}).
 */
@Controller
@RequiredArgsConstructor
public class WorkRulesController {

    private static final String PROJECT_VIEW = "project-rules";
    private static final String SETS_VIEW = "rule-sets";
    private static final String SET_DETAIL_VIEW = "rule-set-detail";

    /** The inputs of the forms by the wire path of the failure; a page holds several forms, so their reasons have names of their own. */
    static final Map<String, String> DRAFT_INPUTS = Map.of("title", "title", "level", "level", "role", "role", "kind_code",
            "kindCode", "phases", "phases", "body", "body", "adr_ref", "adrRef", "overrides_rule_id", "overridesRuleId",
            "source_quote", "sourceQuote", "reason", "ruleReason");
    static final Map<String, String> PUBLISH_INPUTS = Map.of("reason", "publishReason");
    static final Map<String, String> DECISION_INPUTS = Map.of("reason", "decisionReason");
    static final Map<String, String> ALL_PROJECTS_INPUTS = Map.of("reason", "toggleReason");
    static final Map<String, String> LINK_INPUTS = Map.of("set_code", "setCode");
    static final Map<String, String> ORDER_INPUTS = Map.of("set_codes", "orderedCodes");
    static final Map<String, String> SET_INPUTS = Map.of("set_code", "code", "name", "name",
            AdminHttpExceptionAdvice.TAKEN_VALUE, "code");
    static final Map<String, String> RENAME_INPUTS = Map.of("name", "setName");

    private final WorkRuleConsoleService rules;
    private final Pages pages;

    @GetMapping("/projects/{id}/rules")
    ModelAndView projectRules(@PathVariable("id") String id,
            @RequestParam(name = "tab", required = false) String tab,
            @ModelAttribute("filter") RuleFilter filter,
            @RequestParam(name = "fromRev", required = false) Long fromRev,
            @RequestParam(name = "toRev", required = false) Long toRev) {
        return pages.page(PROJECT_VIEW, rules.projectRulesPage(id, tab, filter, fromRev, toRev));
    }

    @PostMapping("/projects/{id}/rules/drafts")
    String saveProjectDraft(@PathVariable("id") String id, @ModelAttribute DraftForm form, OwnerIdentity actor,
            HttpServletRequest request, RedirectAttributes flash) {
        SavedRule saved = rules.saveProjectDraft(id, form, actor, pages.failure(request, PROJECT_VIEW, DRAFT_INPUTS));
        return FlashKeys.redirect(flash, FlashKeys.ruleSaved(saved), "/projects/{id}/rules?tab=rules");
    }

    @PostMapping("/projects/{id}/rules/drafts/delete")
    String deleteProjectDraft(@PathVariable("id") String id, @RequestParam("ruleId") String ruleId,
            @RequestParam("expectedDraftRev") long expectedDraftRev, OwnerIdentity actor, HttpServletRequest request, RedirectAttributes flash) {
        rules.deleteProjectDraft(id, ruleId, expectedDraftRev, actor, pages.failure(request, PROJECT_VIEW));
        return FlashKeys.redirect(flash, "rules.flash.draftDeleted", "/projects/{id}/rules?tab=rules");
    }

    @PostMapping("/projects/{id}/rules/publish")
    String publishProjectSet(@PathVariable("id") String id,
            @RequestParam("expectedDraftRev") long expectedDraftRev,
            @RequestParam(name = "reason", required = false) String reason,
            OwnerIdentity actor, HttpServletRequest request, RedirectAttributes flash) {
        PublishResult result = rules.publishProjectSet(id, expectedDraftRev, reason, actor,
                pages.failure(request, PROJECT_VIEW, PUBLISH_INPUTS));
        return FlashKeys.redirect(flash, FlashKeys.rulePublished(result), "/projects/{id}/rules?tab=revisions");
    }

    @PostMapping("/projects/{id}/rules/revert")
    String revertProjectDrafts(@PathVariable("id") String id, @RequestParam("revNo") long revNo,
            @RequestParam("expectedDraftRev") long expectedDraftRev, OwnerIdentity actor, HttpServletRequest request, RedirectAttributes flash) {
        RevertResult result = rules.revertProjectDrafts(id, revNo, expectedDraftRev, actor,
                pages.failure(request, PROJECT_VIEW));
        return FlashKeys.redirect(flash, FlashKeys.ruleReverted(result), "/projects/{id}/rules?tab=publish");
    }

    @PostMapping("/projects/{id}/rules/proposals/{proposalId}/decide")
    String decideProjectProposal(@PathVariable("id") String id, @PathVariable("proposalId") String proposalId,
            @RequestParam("decision") String decision,
            @RequestParam(name = "reason", required = false) String reason,
            @RequestParam("expectedVersion") long expectedVersion,
            @RequestParam("expectedDraftRev") long expectedDraftRev,
            OwnerIdentity actor, HttpServletRequest request, RedirectAttributes flash) {
        PublishResult published = rules.decideProjectProposal(id, proposalId, decision, reason, expectedVersion,
                expectedDraftRev, actor, pages.failure(request, PROJECT_VIEW, DECISION_INPUTS));
        return FlashKeys.redirect(flash, FlashKeys.ruleProposalDecided(published), "/projects/{id}/rules?tab=proposals");
    }

    /** The form that links a shared set to a project, as it was sent. */
    public record LinkSetForm(String setCode, @Nullable Integer sortOrder) {
    }

    @PostMapping("/projects/{id}/rules/sets/link")
    String linkSet(@PathVariable("id") String id, @RequestParam("setCode") String setCode,
            @RequestParam(name = "sortOrder", required = false) Integer sortOrder,
            @RequestParam(name = "operationKey", required = false) String operationKey,
            OwnerIdentity actor, HttpServletRequest request, RedirectAttributes flash) {
        rules.linkSetToProject(id, setCode, sortOrder, operationKey, actor, pages.failure(request, PROJECT_VIEW, LINK_INPUTS,
                Pages.keeping("linkSetForm", new LinkSetForm(setCode, sortOrder))));
        return FlashKeys.redirect(flash, "rules.flash.setLinked", "/projects/{id}/rules?tab=rules");
    }

    @PostMapping("/projects/{id}/rules/sets/unlink")
    String unlinkSet(@PathVariable("id") String id, @RequestParam("setCode") String setCode,
            OwnerIdentity actor, HttpServletRequest request, RedirectAttributes flash) {
        rules.unlinkSetFromProject(id, setCode, actor, pages.failure(request, PROJECT_VIEW));
        return FlashKeys.redirect(flash, "rules.flash.setUnlinked", "/projects/{id}/rules?tab=rules");
    }

    @PostMapping("/projects/{id}/rules/sets/reorder")
    String reorderSets(@PathVariable("id") String id, @RequestParam(name = "orderedCodes", required = false) String orderedCodes,
            @RequestParam(name = "shown", required = false) String shown, OwnerIdentity actor, HttpServletRequest request,
            RedirectAttributes flash) {
        rules.reorderProjectSets(id, new SetOrderForm(orderedCodes, shown), actor, pages.failure(request, PROJECT_VIEW, ORDER_INPUTS));
        return FlashKeys.redirect(flash, "rules.flash.setsReordered", "/projects/{id}/rules?tab=rules");
    }

    @GetMapping("/rule-sets")
    ModelAndView sharedSets(HttpServletRequest request) {
        return pages.page(SETS_VIEW, rules.sharedSetsPage(request));
    }

    @PostMapping("/rule-sets")
    String createSharedSet(@ModelAttribute CreateSetForm form, OwnerIdentity actor, HttpServletRequest request,
            RedirectAttributes flash) {
        rules.createSharedSet(form, actor, request, pages.failure(request, SETS_VIEW, SET_INPUTS));
        return FlashKeys.redirect(flash, "rules.flash.setCreated", "/rule-sets");
    }

    @GetMapping("/rule-sets/{code}")
    ModelAndView sharedSetDetail(@PathVariable("code") String code,
            @RequestParam(name = "tab", required = false) String tab,
            @ModelAttribute("filter") RuleFilter filter,
            @RequestParam(name = "fromRev", required = false) Long fromRev,
            @RequestParam(name = "toRev", required = false) Long toRev,
            HttpServletRequest request) {
        return pages.page(SET_DETAIL_VIEW, rules.sharedSetDetailPage(code, tab, filter, fromRev, toRev, request));
    }

    @PostMapping("/rule-sets/{code}/rename")
    String renameSharedSet(@PathVariable("code") String code, @RequestParam(name = "name", required = false) String name,
            @RequestParam(name = "shown", required = false) String shown, OwnerIdentity actor, HttpServletRequest request,
            RedirectAttributes flash) {
        rules.renameSharedSet(code, new RenameSetForm(Objects.requireNonNullElse(name, ""), shown), actor, request,
                pages.failure(request, SET_DETAIL_VIEW, RENAME_INPUTS));
        return FlashKeys.redirect(flash, "rules.flash.setRenamed", "/rule-sets/{code}");
    }

    @PostMapping("/rule-sets/{code}/retire")
    String retireSharedSet(@PathVariable("code") String code, OwnerIdentity actor, HttpServletRequest request,
            RedirectAttributes flash) {
        rules.retireSharedSet(code, actor, request, pages.failure(request, SETS_VIEW));
        return FlashKeys.redirect(flash, "rules.flash.setRetired", "/rule-sets");
    }

    @PostMapping("/rule-sets/{code}/all-projects")
    String toggleAllProjects(@PathVariable("code") String code, @RequestParam("allProjects") boolean allProjects,
            @RequestParam("version") long version, @RequestParam(name = "reason", required = false) String reason,
            @RequestParam(name = "reauthToken", required = false) String reauthToken,
            OwnerIdentity actor, HttpServletRequest request, RedirectAttributes flash) {
        List<AffectedProjectRev> affected = rules.toggleAllProjects(code, allProjects, version, reason, reauthToken,
                actor, request, pages.failure(request, SET_DETAIL_VIEW, ALL_PROJECTS_INPUTS,
                        Pages.keeping("toggleReason", reason)));
        return FlashKeys.redirect(flash, FlashKeys.ruleAllProjectsToggled(allProjects, affected), "/rule-sets/{code}");
    }

    @PostMapping("/rule-sets/{code}/drafts")
    String saveSharedDraft(@PathVariable("code") String code, @ModelAttribute DraftForm form,
            @RequestParam(name = "reauthToken", required = false) String reauthToken, OwnerIdentity actor,
            HttpServletRequest request, RedirectAttributes flash) {
        SavedRule saved = rules.saveSharedDraft(code, form, reauthToken, actor, request,
                pages.failure(request, SET_DETAIL_VIEW, DRAFT_INPUTS));
        return FlashKeys.redirect(flash, FlashKeys.ruleSaved(saved), "/rule-sets/{code}?tab=rules");
    }

    @PostMapping("/rule-sets/{code}/drafts/delete")
    String deleteSharedDraft(@PathVariable("code") String code, @RequestParam("ruleId") String ruleId,
            @RequestParam("expectedDraftRev") long expectedDraftRev, OwnerIdentity actor, HttpServletRequest request, RedirectAttributes flash) {
        rules.deleteSharedDraft(code, ruleId, expectedDraftRev, actor, request, pages.failure(request, SET_DETAIL_VIEW));
        return FlashKeys.redirect(flash, "rules.flash.draftDeleted", "/rule-sets/{code}?tab=rules");
    }

    @PostMapping("/rule-sets/{code}/publish")
    String publishSharedSet(@PathVariable("code") String code,
            @RequestParam("expectedDraftRev") long expectedDraftRev,
            @RequestParam(name = "reason", required = false) String reason,
            @RequestParam(name = "reauthToken", required = false) String reauthToken,
            OwnerIdentity actor, HttpServletRequest request, RedirectAttributes flash) {
        PublishResult result = rules.publishSharedSet(code, expectedDraftRev, reason, reauthToken, actor, request,
                pages.failure(request, SET_DETAIL_VIEW, PUBLISH_INPUTS));
        return FlashKeys.redirect(flash, FlashKeys.rulePublished(result), "/rule-sets/{code}?tab=revisions");
    }

    @PostMapping("/rule-sets/{code}/revert")
    String revertSharedDrafts(@PathVariable("code") String code, @RequestParam("revNo") long revNo,
            @RequestParam("expectedDraftRev") long expectedDraftRev, OwnerIdentity actor, HttpServletRequest request, RedirectAttributes flash) {
        RevertResult result = rules.revertSharedDrafts(code, revNo, expectedDraftRev, actor, request,
                pages.failure(request, SET_DETAIL_VIEW));
        return FlashKeys.redirect(flash, FlashKeys.ruleReverted(result), "/rule-sets/{code}?tab=publish");
    }

    @PostMapping("/rule-sets/{code}/proposals/{proposalId}/decide")
    String decideSharedProposal(@PathVariable("code") String code, @PathVariable("proposalId") String proposalId,
            @RequestParam("decision") String decision,
            @RequestParam(name = "reason", required = false) String reason,
            @RequestParam("expectedVersion") long expectedVersion,
            @RequestParam("expectedDraftRev") long expectedDraftRev,
            @RequestParam(name = "reauthToken", required = false) String reauthToken,
            OwnerIdentity actor, HttpServletRequest request, RedirectAttributes flash) {
        PublishResult published = rules.decideSharedProposal(code, proposalId, decision, reason, expectedVersion,
                expectedDraftRev, reauthToken, actor, request, pages.failure(request, SET_DETAIL_VIEW, DECISION_INPUTS));
        return FlashKeys.redirect(flash, FlashKeys.ruleProposalDecided(published), "/rule-sets/{code}?tab=proposals");
    }
}
