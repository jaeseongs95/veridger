// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.veridger.admin.reauth.StepUpReauthResolver;
import org.veridger.application.admin.FailurePage;
import org.veridger.application.admin.PageModel;
import org.veridger.application.admin.StepUpState;
import org.veridger.application.ci.ProjectCiScreens;
import org.veridger.application.ci.ProjectCiScreens.CreatedCiToken;
import org.veridger.application.ci.ProjectCiScreens.IssueTokenInput;
import org.veridger.application.ci.ProjectCiScreens.TrustPolicyInput;
import org.veridger.domain.value.OwnerIdentity;

/**
 * Owner console endpoints for project-scoped CI upload credentials ({@code /projects/{id}/ci}): project upload tokens
 * ({@code vdu_}) and vendor-neutral OIDC trust policies. Every handler delegates to exactly one
 * {@link ProjectCiScreens} method without branching ({@code ARC-021}).
 */
@Controller
public class ProjectCiController {

    /** The inputs by the wire path of the failure; the page holds both forms, so the labels have names of their own. */
    private static final Map<String, String> TOKEN_INPUTS = Map.of(
            "label", "tokenLabel",
            "ttl_days", "ttlDays",
            "ttlDays", "ttlDays");

    private static final Map<String, String> TRUST_INPUTS = Map.of(
            "label", "policyLabel",
            "issuer", "issuer",
            "audience", "audience",
            "subject_pattern", "subjectPattern",
            "claimRulesText", "claimRulesText",
            "claim_rules", "claimRulesText",
            "allow_sync", "allowSync",
            "ref_claim", "refClaim",
            "commit_claim", "commitClaim");

    /** Form payload for issuing a project CI upload token. */
    public record IssueTokenForm(@Nullable String label, @Nullable String milestoneId, @Nullable String ttlDays) {

        IssueTokenInput input() {
            return new IssueTokenInput(label, milestoneId, ttlDays);
        }
    }

    /** Form payload for revoking a project CI upload token. */
    public record RevokeTokenForm(@Nullable String tokenId) {
    }

    /** Form payload for creating or updating a vendor-neutral project OIDC trust policy. */
    public record TrustPolicyForm(@Nullable String policyId, @Nullable String version, @Nullable String label, @Nullable String issuer, @Nullable String audience,
            @Nullable String subjectPattern, @Nullable String claimRulesText, @Nullable Boolean allowSync, @Nullable Boolean allowPrivateJwks,
            @Nullable String refClaim, @Nullable String commitClaim, @Nullable String state) {

        TrustPolicyInput input() {
            return new TrustPolicyInput(policyId, version, label, issuer, audience, subjectPattern, claimRulesText,
                    Boolean.TRUE.equals(allowSync), Boolean.TRUE.equals(allowPrivateJwks), refClaim, commitClaim,
                    state);
        }
    }

    /** Form payload for pausing, activating, or revoking an OIDC trust policy. */
    public record TrustStateForm(@Nullable String policyId, @Nullable String state, @Nullable String version) {
    }

    private final ProjectCiScreens screens;
    private final OAuthUiProperties oauthProperties;
    private final ProjectCiPages ciPages;
    private final Pages pages;
    private final StepUpReauthResolver stepUps;

    public ProjectCiController(ProjectCiScreens screens, OAuthUiProperties oauthProperties, ProjectCiPages ciPages,
            Pages pages, StepUpReauthResolver stepUps) {
        this.screens = screens;
        this.oauthProperties = oauthProperties;
        this.ciPages = ciPages;
        this.pages = pages;
        this.stepUps = stepUps;
    }

    @GetMapping("/projects/{id}/ci")
    String page(@PathVariable("id") String projectId, StepUpState stepUp, Model model) {
        pages.fill(model, ciPages.page(projectId, screens.page(projectId, oauthProperties.mcpResourceUrl()), stepUp));
        return "project-ci";
    }

    @PostMapping("/projects/{id}/ci/tokens")
    String issueToken(@PathVariable("id") String projectId, @ModelAttribute IssueTokenForm form, OwnerIdentity actor,
            HttpServletRequest request, RedirectAttributes flash) {
        CreatedCiToken created = screens.issueToken(projectId, form.input(), oauthProperties.mcpResourceUrl(), actor,
                failure(request, projectId, TOKEN_INPUTS));
        flash.addFlashAttribute("flashKey", "flash.ciTokenIssued");
        flash.addFlashAttribute("createdCiToken", created);
        flash.addAttribute("id", projectId);
        return "redirect:/projects/{id}/ci";
    }

    @PostMapping("/projects/{id}/ci/tokens/revoke")
    String revokeToken(@PathVariable("id") String projectId, @ModelAttribute RevokeTokenForm form, OwnerIdentity actor,
            HttpServletRequest request, RedirectAttributes flash) {
        screens.revokeToken(projectId, form.tokenId(), oauthProperties.mcpResourceUrl(), actor,
                failure(request, projectId, null));
        flash.addFlashAttribute("flashKey", "flash.ciTokenRevoked");
        flash.addAttribute("id", projectId);
        return "redirect:/projects/{id}/ci";
    }

    @PostMapping("/projects/{id}/ci/trust")
    String saveTrustPolicy(@PathVariable("id") String projectId, @ModelAttribute TrustPolicyForm form,
            OwnerIdentity actor, StepUpState stepUp, HttpServletRequest request, RedirectAttributes flash) {
        screens.saveTrustPolicy(projectId, form.input(), oauthProperties.mcpResourceUrl(), actor, stepUp,
                failure(request, projectId, TRUST_INPUTS));
        flash.addFlashAttribute("flashKey", "flash.ciTrustSaved");
        flash.addAttribute("id", projectId);
        return "redirect:/projects/{id}/ci";
    }

    @PostMapping("/projects/{id}/ci/trust/state")
    String setTrustPolicyState(@PathVariable("id") String projectId, @ModelAttribute TrustStateForm form,
            OwnerIdentity actor, StepUpState stepUp, HttpServletRequest request, RedirectAttributes flash) {
        screens.setTrustPolicyState(projectId, form.policyId(), form.state(), form.version(),
                oauthProperties.mcpResourceUrl(), actor, stepUp, failure(request, projectId, null));
        flash.addFlashAttribute("flashKey", "flash.ciTrustUpdated");
        flash.addAttribute("id", projectId);
        return "redirect:/projects/{id}/ci";
    }

    /**
     * The page a refusal shows again. Its step-up state is read when the page is rendered, not when the request started: a
     * refusal that comes after the action spent the proof shows the session without it.
     */
    private FailurePage<PageModel> failure(HttpServletRequest request, String projectId,
            @Nullable Map<String, String> inputs) {
        return pages.failure(request, "project-ci", inputs,
                screen -> ciPages.page(projectId, screen, stepUps.resolve(request)));
    }
}
