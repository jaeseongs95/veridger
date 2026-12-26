// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.ci;

import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.admin.FailurePage;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.admin.MilestoneService.Milestone;
import org.veridger.application.admin.PageModel;
import org.veridger.application.admin.StepUpState;
import org.veridger.application.ci.CiTokenService.IssueCommand;
import org.veridger.application.ci.CiTokenService.IssuedToken;
import org.veridger.application.ci.OidcTrustService.SavePolicyCommand;
import org.veridger.application.read.CatalogService;
import org.veridger.database.repository.ProjectRepository;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.CiToken;
import org.veridger.domain.model.OidcClaimRule;
import org.veridger.domain.model.OidcTrustPolicy;
import org.veridger.domain.rule.OidcClaimMatch;
import org.veridger.domain.rule.OidcTrustState;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.Tokens;
import org.veridger.domain.value.VisibleText;

/**
 * Application screen service for {@code /projects/{id}/ci}: project-scoped CI upload tokens and vendor-neutral OIDC
 * trust policies. Trust policy creation, editing, and state transitions require fresh owner step-up re-authentication.
 */
@Service
@Transactional
@RequiredArgsConstructor
public class ProjectCiScreens {

    /** Form payload to issue a project CI upload token ({@code vdu_}). */
    public record IssueTokenInput(@Nullable String label, @Nullable String milestoneId, @Nullable String ttlDays) {
    }

    /** One-time issued token details revealed once to the owner via flash attribute. */
    public record CreatedCiToken(String id, String label, String prefix, @Nullable String milestoneId, String rawToken) {
    }

    /** Form payload to create or update a vendor-neutral project OIDC trust policy. */
    public record TrustPolicyInput(@Nullable String policyId, @Nullable String version, @Nullable String label,
            @Nullable String issuer, @Nullable String audience, @Nullable String subjectPattern,
            @Nullable String claimRulesText, boolean allowSync, boolean allowPrivateJwks, @Nullable String refClaim,
            @Nullable String commitClaim, @Nullable String state) {
    }

    private final ProjectRepository projects;
    private final CatalogService catalog;
    private final MilestoneService milestones;
    private final CiTokenService tokenService;
    private final OidcTrustService trustService;
    private final Clock clock;

    @Transactional(readOnly = true)
    public PageModel page(String projectId, String serverPublicUrl) {
        return buildModel(projectId, serverPublicUrl,
                new IssueTokenInput("", "", Integer.toString(CiTokenService.DEFAULT_TTL_DAYS)),
                defaultPolicyForm(serverPublicUrl));
    }

    public CreatedCiToken issueToken(String projectId, @Nullable IssueTokenInput form, String serverPublicUrl,
            OwnerIdentity actor, FailurePage<PageModel> failure) {
        IssueTokenInput preserved = form == null
                ? new IssueTokenInput("", "", Integer.toString(CiTokenService.DEFAULT_TTL_DAYS))
                : new IssueTokenInput(
                        form.label() == null ? "" : form.label(),
                        form.milestoneId() == null ? "" : form.milestoneId(),
                        form.ttlDays() == null ? Integer.toString(CiTokenService.DEFAULT_TTL_DAYS) : form.ttlDays());
        failure.show(() -> buildModel(projectId, serverPublicUrl, preserved, defaultPolicyForm(serverPublicUrl)));
        Integer ttlDays = parseTtlDays(preserved.ttlDays());
        IssuedToken issued = tokenService.issue(
                new IssueCommand(projectId, preserved.milestoneId(), preserved.label(), ttlDays), actor);
        return new CreatedCiToken(issued.token().id(), issued.token().label(), issued.token().tokenPrefix(),
                issued.token().milestoneId(), issued.rawToken());
    }

    public void revokeToken(String projectId, @Nullable String tokenId, String serverPublicUrl, OwnerIdentity actor,
            FailurePage<PageModel> failure) {
        failure.show(() -> page(projectId, serverPublicUrl));
        ProjectId pid = ProjectId.of(projectId);
        CiToken found = tokenService.findById(tokenId)
                .filter(t -> Objects.equals(pid.value(), t.projectId()))
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND,
                        List.of("ci_token", tokenId == null ? "" : tokenId)));
        tokenService.revoke(found.id(), actor);
    }

    public OidcTrustPolicy saveTrustPolicy(String projectId, @Nullable TrustPolicyInput form, String serverPublicUrl,
            OwnerIdentity actor, StepUpState stepUp, FailurePage<PageModel> failure) {
        TrustPolicyInput preserved = form == null ? defaultPolicyForm(serverPublicUrl) : form;
        failure.show(() -> buildModel(projectId, serverPublicUrl,
                new IssueTokenInput("", "", Integer.toString(CiTokenService.DEFAULT_TTL_DAYS)), preserved));
        ProjectId pid = ProjectId.of(projectId);
        List<OidcClaimRule> rules = parseClaimRules(preserved.claimRulesText());
        OidcTrustState parsedState = parseOptionalState(preserved.state());
        SavePolicyCommand cmd = new SavePolicyCommand(
                pid.value(),
                preserved.label(),
                preserved.issuer(),
                preserved.audience(),
                preserved.subjectPattern(),
                rules,
                preserved.allowSync(),
                preserved.allowPrivateJwks(),
                preserved.refClaim(),
                preserved.commitClaim(),
                parsedState);
        String policyId = VisibleText.token(preserved.policyId());
        if (!policyId.isEmpty()) {
            OidcTrustPolicy existing = trustService.findById(policyId)
                    .filter(p -> Objects.equals(pid.value(), p.projectId()))
                    .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("oidc_trust", policyId)));
            long version = parseVersion(preserved.version());
            return trustService.update(existing.id(), cmd, version, actor, stepUp::requireAndConsume);
        }
        return trustService.create(cmd, actor, stepUp::requireAndConsume);
    }

    /**
     * Pauses, activates or revokes a trust policy at the version that the page showed; the page of a refusal keeps that version in
     * the forms of this policy.
     */
    public void setTrustPolicyState(String projectId, @Nullable String policyId, @Nullable String stateText,
            @Nullable String versionText, String serverPublicUrl, OwnerIdentity actor, StepUpState stepUp,
            FailurePage<PageModel> failure) {
        failure.show(() -> {
            Map<String, @Nullable Object> model = new LinkedHashMap<>(page(projectId, serverPublicUrl).attributes());
            model.put("refusedPolicyId", policyId);
            model.put("refusedVersion", versionText);
            return PageModel.of(model);
        });
        ProjectId pid = ProjectId.of(projectId);
        OidcTrustPolicy existing = trustService.findById(policyId)
                .filter(p -> Objects.equals(pid.value(), p.projectId()))
                .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND,
                        List.of("oidc_trust", policyId == null ? "" : policyId)));
        OidcTrustState next = parseRequiredState(stateText);
        long version = parseVersion(versionText);
        trustService.setState(existing.id(), next, version, actor, stepUp::requireAndConsume);
    }

    private PageModel buildModel(String projectId, String serverPublicUrl, IssueTokenInput tokenForm,
            TrustPolicyInput policyForm) {
        ProjectId pid = ProjectId.of(projectId);
        if (!projects.existsById(pid)) {
            throw new LookupException(LookupCode.NOT_FOUND, List.of("project", pid.value()));
        }
        String projectName = catalog.projectName(pid);
        List<Milestone> activeMilestones = milestones.list(pid.value(), false);
        Map<String, String> milestoneNames = new LinkedHashMap<>();
        for (Milestone m : milestones.list(pid.value(), true)) {
            milestoneNames.put(m.id(), m.name());
        }
        List<CiToken> tokens = tokenService.listByProject(pid.value());
        List<OidcTrustPolicy> policies = trustService.listByProject(pid.value());
        Map<String, String> policyRulesText = new LinkedHashMap<>();
        for (OidcTrustPolicy p : policies) {
            policyRulesText.put(p.id(), formatClaimRules(p.claimRules()));
        }
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("now", clock.instant());
        model.put("projectId", pid.value());
        model.put("projectName", projectName);
        model.put("activeMilestones", activeMilestones);
        model.put("milestoneNames", milestoneNames);
        model.put("ciTokens", tokens);
        model.put("oidcPolicies", policies);
        model.put("policyRulesText", policyRulesText);
        model.put("defaultAudience", OidcTrustService.defaultAudience(serverPublicUrl));
        model.put("tokenForm", tokenForm);
        model.put("policyForm", policyForm);
        return PageModel.of(model);
    }

    private static TrustPolicyInput defaultPolicyForm(String serverPublicUrl) {
        return new TrustPolicyInput("", "", "", "", OidcTrustService.defaultAudience(serverPublicUrl), "", "", false,
                false, "", "", OidcTrustState.ACTIVE.name());
    }

    /**
     * Parses line-based generic claim rules of the form {@code <claim>=<expected>} (exact),
     * {@code <claim>~=<expected>} (glob), or {@code protected:<claim>=<expected>} (exact protected condition).
     */
    public static List<OidcClaimRule> parseClaimRules(@Nullable String rawText) {
        // refuses a character that the field may not hold; the rules are read as they were written, so that they match the claims
        if (rawText == null || VisibleText.text("claimRulesText", rawText, true, true) == null) {
            return List.of();
        }
        List<OidcClaimRule> out = new ArrayList<>();
        String[] lines = rawText.split("\\r\\n|\\r|\\n");
        for (String rawLine : lines) {
            String line = VisibleText.stripEdges(rawLine);
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            boolean isProtected = false;
            if (line.startsWith("protected:")) {
                isProtected = true;
                line = VisibleText.stripEdges(line.substring("protected:".length()));
            }
            int globOp = line.indexOf("~=");
            int exactOp = line.indexOf('=');
            OidcClaimMatch match;
            String claim;
            String expected;
            if (globOp > 0 && (exactOp < 0 || globOp < exactOp)) {
                match = OidcClaimMatch.GLOB;
                claim = VisibleText.stripEdges(line.substring(0, globOp));
                expected = VisibleText.stripEdges(line.substring(globOp + 2));
            } else if (exactOp > 0) {
                match = OidcClaimMatch.EXACT;
                claim = VisibleText.stripEdges(line.substring(0, exactOp));
                expected = VisibleText.stripEdges(line.substring(exactOp + 1));
            } else {
                throw ValidationException.invalid("claimRulesText", ValidationReason.CI_OIDC_CLAIM_RULE_INVALID);
            }
            if (isProtected && match != OidcClaimMatch.EXACT) {
                throw ValidationException.invalid("claimRulesText", ValidationReason.CI_OIDC_CLAIM_RULE_INVALID);
            }
            out.add(new OidcClaimRule(claim, match, expected, isProtected ? 1 : 0));
        }
        return List.copyOf(out);
    }

    public static String formatClaimRules(@Nullable List<OidcClaimRule> rules) {
        if (rules == null || rules.isEmpty()) {
            return "";
        }
        List<String> lines = new ArrayList<>(rules.size());
        for (OidcClaimRule rule : rules) {
            String prefix = rule.isProtected() ? "protected:" : "";
            String op = rule.match() == OidcClaimMatch.GLOB ? "~=" : "=";
            lines.add(prefix + rule.claim() + op + rule.expected());
        }
        return String.join("\n", lines);
    }

    private static Integer parseTtlDays(@Nullable String raw) {
        String days = VisibleText.token(raw);
        if (days.isEmpty()) {
            return CiTokenService.DEFAULT_TTL_DAYS;
        }
        try {
            return Integer.parseInt(days);
        } catch (NumberFormatException bad) {
            throw ValidationException.invalid("ttlDays", ValidationReason.NOT_AN_INTEGER, bad);
        }
    }

    private static long parseVersion(@Nullable String raw) {
        String version = VisibleText.token(raw);
        if (version.isEmpty()) {
            throw ValidationException.invalid("version", ValidationReason.REQUIRED);
        }
        try {
            return Long.parseLong(version);
        } catch (NumberFormatException bad) {
            throw ValidationException.invalid("version", ValidationReason.NOT_AN_INTEGER, bad);
        }
    }

    private static OidcTrustState parseOptionalState(@Nullable String raw) {
        return VisibleText.hasVisibleGlyph(raw) ? parseRequiredState(raw) : OidcTrustState.ACTIVE;
    }

    private static OidcTrustState parseRequiredState(@Nullable String raw) {
        String state = VisibleText.token(raw);
        if (state.isEmpty()) {
            throw ValidationException.invalid("state", ValidationReason.REQUIRED);
        }
        return Tokens.parseName("state", state.toUpperCase(Locale.ROOT), OidcTrustState.values());
    }
}
