// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import jakarta.servlet.http.HttpServletRequest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.web.util.UriComponentsBuilder;
import org.veridger.admin.reauth.ReauthService;
import org.veridger.admin.reauth.StepUpReauthResolver;
import org.veridger.application.admin.FailurePage;
import org.veridger.application.admin.PageModel;
import org.veridger.application.admin.StepUpState;
import org.veridger.application.admin.WorkRuleScreens.RefusedDecision;
import org.veridger.application.admin.WorkRuleScreens.SavedRule;
import org.veridger.application.admin.WorkRuleScreens;
import org.veridger.application.admin.WorkRuleScreens.CreateSetForm;
import org.veridger.application.admin.WorkRuleScreens.DraftForm;
import org.veridger.application.admin.WorkRuleScreens.RenameSetForm;
import org.veridger.application.admin.WorkRuleScreens.RuleFilter;
import org.veridger.application.admin.WorkRuleScreens.SetOrderForm;
import org.veridger.application.workrule.WorkRuleModels.AffectedProjectRev;
import org.veridger.application.workrule.WorkRuleModels.PublishResult;
import org.veridger.application.workrule.WorkRuleModels.RevertResult;
import org.veridger.domain.value.OwnerIdentity;

/**
 * Console screen coordinator for project work rules ({@code /projects/{id}/rules}) and shared rule sets
 * ({@code /rule-sets}, {@code /rule-sets/{code}}). Combines {@link WorkRuleScreens} with the step-up state of the session
 * ({@link StepUpState}) so global-impact operations spend one per-sign-in-method re-authentication, like every other
 * sensitive action, while {@link WorkRulesController} handlers remain single-call and branchless ({@code ARC-021}).
 */
@Service
@RequiredArgsConstructor
public class WorkRuleConsoleService {

    /** The path of the list of the shared rule sets; the page of a set is below it. */
    private static final String SETS = "/rule-sets";

    private final WorkRuleScreens screens;
    private final StepUpReauthResolver stepUps;
    private final ReauthService reauth;

    public PageModel projectRulesPage(String projectId, @Nullable String tab, RuleFilter filter, @Nullable Long fromRev,
            @Nullable Long toRev) {
        return screens.projectRulesPage(projectId, tab, filter, fromRev, toRev);
    }

    public PageModel sharedSetsPage(HttpServletRequest request) {
        return withReauthModel(screens.sharedSetsPage(), request, SETS);
    }

    public PageModel sharedSetDetailPage(String setCode, @Nullable String tab, RuleFilter filter, @Nullable Long fromRev,
            @Nullable Long toRev,
            HttpServletRequest request) {
        return detailWithReauth(screens.sharedSetDetailPage(setCode, tab, filter, fromRev, toRev), request, setCode);
    }

    public SavedRule saveProjectDraft(String projectId, DraftForm form, OwnerIdentity actor,
            FailurePage<PageModel> failure) {
        return screens.saveProjectDraft(projectId, form, actor, failure);
    }

    public void deleteProjectDraft(String projectId, String ruleId, long expectedDraftRev, OwnerIdentity actor,
            FailurePage<PageModel> failure) {
        screens.deleteProjectDraft(projectId, ruleId, expectedDraftRev, actor, failure);
    }

    public PublishResult publishProjectSet(String projectId, long expectedDraftRev, @Nullable String reason,
            OwnerIdentity actor,
            FailurePage<PageModel> failure) {
        return screens.publishProjectSet(projectId, expectedDraftRev, reason, actor, failure);
    }

    public RevertResult revertProjectDrafts(String projectId, long revNo, long expectedDraftRev, OwnerIdentity actor,
            FailurePage<PageModel> failure) {
        return screens.revertProjectDrafts(projectId, revNo, expectedDraftRev, actor, failure);
    }

    public @Nullable PublishResult decideProjectProposal(String projectId, String proposalId, String decision, @Nullable String reason,
            long expectedVersion, long expectedDraftRev, OwnerIdentity actor, FailurePage<PageModel> failure) {
        return screens.decideProjectProposal(projectId, proposalId, decision, reason, expectedVersion, expectedDraftRev, actor, failure);
    }

    public void linkSetToProject(String projectId, String setCode, @Nullable Integer sortOrder, @Nullable String operationKey,
            OwnerIdentity actor, FailurePage<PageModel> failure) {
        screens.linkSetToProject(projectId, setCode, sortOrder, operationKey, actor, failure);
    }

    public void unlinkSetFromProject(String projectId, String setCode, OwnerIdentity actor,
            FailurePage<PageModel> failure) {
        screens.unlinkSetFromProject(projectId, setCode, actor, failure);
    }

    public void reorderProjectSets(String projectId, SetOrderForm form, OwnerIdentity actor,
            FailurePage<PageModel> failure) {
        screens.reorderProjectSets(projectId, form, actor, failure);
    }

    public void createSharedSet(CreateSetForm form, OwnerIdentity actor, HttpServletRequest request,
            FailurePage<PageModel> failure) {
        FailurePage<PageModel> wrapped = wrapSets(failure, request);
        screens.createSharedSet(form, actor, wrapped);
    }

    public void renameSharedSet(String setCode, RenameSetForm form, OwnerIdentity actor, HttpServletRequest request,
            FailurePage<PageModel> failure) {
        FailurePage<PageModel> wrapped = wrapSettings(failure, request, setCode);
        screens.renameSharedSet(setCode, form, actor, wrapped);
    }

    public void retireSharedSet(String setCode, OwnerIdentity actor, HttpServletRequest request,
            FailurePage<PageModel> failure) {
        FailurePage<PageModel> wrapped = wrapSets(failure, request);
        screens.retireSharedSet(setCode, actor, wrapped);
    }

    /** Toggles {@code all_projects} on a shared set after spending one per-sign-in-method owner re-authentication. */
    public List<AffectedProjectRev> toggleAllProjects(String setCode, boolean allProjects, long readVersion,
            @Nullable String reason, @Nullable String reauthToken, OwnerIdentity actor, HttpServletRequest request,
            FailurePage<PageModel> failure) {
        FailurePage<PageModel> wrapped = wrapSettings(failure, request, setCode);
        wrapped.show(() -> screens.sharedSetDetailPage(setCode, "rules", RuleFilter.EMPTY, null, null));
        StepUpState stepUp = prepareStepUp(reauthToken, actor, request);
        return screens.toggleAllProjects(setCode, allProjects, readVersion, reason, actor, wrapped, stepUp::requireAndConsume);
    }

    /**
     * Saves a rule of a shared set. A rule that takes effect at once in a set of every project spends the step-up proof of the
     * session under the work-rule lock, as {@link #publishSharedSet} does; one that is gathered in the drafts does not.
     */
    public SavedRule saveSharedDraft(String setCode, DraftForm form, @Nullable String reauthToken, OwnerIdentity actor,
            HttpServletRequest request, FailurePage<PageModel> failure) {
        FailurePage<PageModel> wrapped = wrapDetail(failure, request, setCode);
        wrapped.show(() -> screens.refusedSharedRule(setCode, form));
        StepUpState stepUp = prepareStepUp(reauthToken, actor, request);
        return screens.saveSharedDraft(setCode, form, actor, wrapped, stepUp::requireAndConsume);
    }

    public void deleteSharedDraft(String setCode, String ruleId, long expectedDraftRev, OwnerIdentity actor,
            HttpServletRequest request, FailurePage<PageModel> failure) {
        FailurePage<PageModel> wrapped = wrapDetail(failure, request, setCode);
        screens.deleteSharedDraft(setCode, ruleId, expectedDraftRev, actor, wrapped);
    }

    /**
     * Publishes a shared rule set; verifies any non-blank inline admin token before locking, and spends the session
     * step-up proof under the work-rule lock when the locked set has {@code all_projects} enabled.
     */
    public PublishResult publishSharedSet(String setCode, long expectedDraftRev, @Nullable String reason,
            @Nullable String reauthToken,
            OwnerIdentity actor, HttpServletRequest request, FailurePage<PageModel> failure) {
        FailurePage<PageModel> wrapped = wrapDetail(failure, request, setCode);
        wrapped.show(() -> screens.sharedSetDetailPage(setCode, "publish", RuleFilter.EMPTY, null, null));
        StepUpState stepUp = prepareStepUp(reauthToken, actor, request);
        return screens.publishSharedSet(setCode, expectedDraftRev, reason, actor, wrapped, stepUp::requireAndConsume);
    }

    public RevertResult revertSharedDrafts(String setCode, long revNo, long expectedDraftRev, OwnerIdentity actor,
            HttpServletRequest request, FailurePage<PageModel> failure) {
        FailurePage<PageModel> wrapped = wrapDetail(failure, request, setCode);
        return screens.revertSharedDrafts(setCode, revNo, expectedDraftRev, actor, wrapped);
    }

    /** Decides a proposal to a shared set; one that takes effect in every project spends the step-up proof of the session. */
    public @Nullable PublishResult decideSharedProposal(String setCode, String proposalId, String decision, @Nullable String reason,
            long expectedVersion, long expectedDraftRev, @Nullable String reauthToken, OwnerIdentity actor,
            HttpServletRequest request, FailurePage<PageModel> failure) {
        FailurePage<PageModel> wrapped = wrapDetail(failure, request, setCode);
        wrapped.show(() -> screens.refusedSharedDecision(setCode,
                new RefusedDecision(proposalId, decision, reason, expectedDraftRev)));
        StepUpState stepUp = prepareStepUp(reauthToken, actor, request);
        return screens.decideSharedProposal(setCode, proposalId, decision, reason, expectedVersion, expectedDraftRev, actor,
                wrapped, stepUp::requireAndConsume);
    }

    /**
     * The step-up proof of the session, which the change itself spends as its last check ({@link StepUpState#requireAndConsume()}).
     * A token-signed-in owner may type the admin token into the form instead of re-authenticating first: it is checked by
     * {@link ReauthService#verifyToken} (the check of {@code /reauth/token}), which stores the proof.
     */
    private StepUpState prepareStepUp(@Nullable String reauthToken, OwnerIdentity actor, HttpServletRequest request) {
        StepUpState stepUp = stepUps.resolve(request);
        if (reauthToken != null && !reauthToken.isBlank()
                && Objects.equals(StepUpState.METHOD_TOKEN, stepUp.signInMethod())) {
            reauth.verifyToken(reauthToken, null, actor, request);
        }
        return stepUp;
    }

    private FailurePage<PageModel> wrapSets(FailurePage<PageModel> failure, HttpServletRequest request) {
        return supplier -> failure.show(() -> withReauthModel(supplier.get(), request, SETS));
    }

    private FailurePage<PageModel> wrapDetail(FailurePage<PageModel> failure, HttpServletRequest request, String setCode) {
        return supplier -> failure.show(() -> detailWithReauth(supplier.get(), request, setCode));
    }

    /** As {@link #wrapDetail} for the forms of the set settings, which the page folds: it shows them open after their refusal. */
    private FailurePage<PageModel> wrapSettings(FailurePage<PageModel> failure, HttpServletRequest request, String setCode) {
        return supplier -> failure.show(() ->
                with(detailWithReauth(supplier.get(), request, setCode), Map.of("settingsRefused", true)));
    }

    /**
     * The detail page of a set with the state of the re-authentication, which leads back to the tab that the page shows. The
     * tab is the one the screen chose, never the text of the request.
     */
    private PageModel detailWithReauth(PageModel page, HttpServletRequest request, String setCode) {
        String returnTo = UriComponentsBuilder.fromPath(SETS + "/{code}").queryParam("tab", "{tab}").encode()
                .buildAndExpand(setCode, String.valueOf(page.attributes().get("activeTab"))).toUriString();
        return withReauthModel(page, request, returnTo);
    }

    private PageModel withReauthModel(PageModel base, HttpServletRequest request, String returnTo) {
        StepUpState stepUp = stepUps.resolve(request);
        Map<String, @Nullable Object> added = new LinkedHashMap<>();
        added.put("reauthMethod", stepUp.signInMethod());
        added.put("reauthFresh", stepUp.verified());
        added.put("reauthReturnTo", returnTo);
        return with(base, added);
    }

    private static PageModel with(PageModel base, Map<String, @Nullable Object> added) {
        Map<String, @Nullable Object> merged = new LinkedHashMap<>(base.attributes());
        merged.putAll(added);
        return new PageModel(merged, base.sessions());
    }
}
