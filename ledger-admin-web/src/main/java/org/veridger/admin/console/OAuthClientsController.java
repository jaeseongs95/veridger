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
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.veridger.admin.reauth.StepUpReauthResolver;
import org.veridger.application.admin.FailurePage;
import org.veridger.application.admin.PageModel;
import org.veridger.application.admin.StepUpState;
import org.veridger.application.oauth.OAuthScreens;
import org.veridger.application.oauth.OAuthScreens.CreatedManualClient;
import org.veridger.application.oauth.OAuthScreens.EditManualClientInput;
import org.veridger.application.oauth.OAuthScreens.ManualClientInput;
import org.veridger.application.oauth.OAuthScreens.SettingInput;
import org.veridger.application.oauth.OAuthScreens.TokenPolicyInput;
import org.veridger.domain.value.OwnerIdentity;

/**
 * Administration console page ({@code /oauth}) for OAuth 2.1 status, registered clients, connections, signing keys,
 * runtime settings, cross-project CI credentials, and audit trail. Every handler delegates to exactly one
 * {@link OAuthScreens} method without branching ({@code ARC-021}).
 */
@Controller
@RequiredArgsConstructor
public class OAuthClientsController {

    static final Map<String, String> CLIENT_INPUTS = Map.of(
            "clientName", "clientName",
            "client_name", "clientName",
            "redirectUrisText", "redirectUrisText",
            "redirect_uris", "redirectUrisText",
            "authMethod", "authMethod");

    static final Map<String, String> EDIT_INPUTS = Map.of(
            "clientId", "editClientId",
            "client_id", "editClientId",
            "clientName", "editClientName",
            "client_name", "editClientName",
            "redirectUrisText", "editRedirectUrisText",
            "redirect_uris", "editRedirectUrisText");

    static final Map<String, String> CONFIRM_INPUTS = Map.of("confirmName", "confirmName");
    static final Map<String, String> TOKEN_POLICY_INPUTS = Map.of(
            "accessTokenTtl", "accessTokenTtl",
            "refreshTokenTtl", "refreshTokenTtl");
    static final Map<String, String> SETTING_INPUTS = Map.of(
            "op_state", "opState",
            "opState", "opState",
            "dcr_enabled", "dcrEnabled",
            "dcrEnabled", "dcrEnabled",
            "dcr_max_clients", "dcrMaxClients",
            "dcrMaxClients", "dcrMaxClients",
            "prune_retention", "pruneRetention",
            "dcr_redirect_hosts", "dcrRedirectHostsText");
    static final Map<String, String> ROTATE_KEY_INPUTS = Map.of("note", "rotateNote");
    static final Map<String, String> RETIRE_KEY_INPUTS = Map.of("confirmKeyId", "confirmKeyId");
    static final Map<String, String> REVOKE_ALL_INPUTS = Map.of("reason", "revokeAllReason");

    /** A manual client registration form and the console page it was sent from. */
    public record ClientForm(@Nullable String clientName, @Nullable String redirectUrisText, @Nullable String authMethod, @Nullable String returnTo) {

        ManualClientInput input() {
            return new ManualClientInput(clientName, redirectUrisText, authMethod);
        }
    }

    /**
     * A manual client edit form keeping client ID and secret intact while updating name and allowed redirect URIs; {@code shown} is
     * the fingerprint of the values that the form was filled from.
     */
    public record EditClientForm(@Nullable String clientId, @Nullable String clientName, @Nullable String redirectUrisText,
            @Nullable String shown, @Nullable String returnTo) {

        EditManualClientInput input() {
            return new EditManualClientInput(clientId, clientName, redirectUrisText, shown);
        }
    }

    /** The revocation of a client once {@code confirmName} is its name. */
    public record RevokeClientForm(@Nullable String clientId, @Nullable String confirmName, @Nullable String returnTo) {
    }

    /** The revocation of one token family (connection). */
    public record RevokeFamilyForm(@Nullable String familyId, @Nullable String returnTo) {
    }

    /** The owner-configured OAuth access and refresh token lifetimes form; {@code shown} is the fingerprint of those the page showed. */
    public record TokenPolicyForm(@Nullable String accessTokenTtl, @Nullable String refreshTokenTtl, @Nullable String shown,
            @Nullable String returnTo) {

        TokenPolicyInput input() {
            return new TokenPolicyInput(accessTokenTtl, refreshTokenTtl, shown);
        }
    }

    /** Clears the database OAuth token lifetime override so the MCP server uses {@code local.yaml} / defaults. */
    public record ResetTokenPolicyForm(@Nullable String shown, @Nullable String returnTo) {
    }

    /** Updates runtime {@code oauth_setting} within the server YAML ceiling; {@code shown} is the fingerprint of the stored values. */
    public record SettingForm(@Nullable String opState, @Nullable String dcrEnabled, @Nullable String dcrMaxClients, @Nullable String pruneRetention,
            @Nullable String dcrRedirectHostsText, @Nullable String shown, @Nullable String returnTo) {

        SettingInput input() {
            return new SettingInput(opState, dcrEnabled, dcrMaxClients, pruneRetention, dcrRedirectHostsText, shown);
        }
    }

    /** Single-action form carrying only the return address (DCR prune or pending-consent clear). */
    public record ReturnForm(@Nullable String returnTo) {
    }

    /** Bulk revocation of selected token families. */
    public record RevokeSelectedForm(@Nullable List<String> familyIds, @Nullable String returnTo) {
    }

    /** Emergency revocation of all live token families with a mandatory reason. */
    public record RevokeAllForm(@Nullable String reason, @Nullable String returnTo) {
    }

    /** Retirement of a {@code VERIFY_ONLY} signing key after exact typed key-ID confirmation. */
    public record RetireKeyForm(@Nullable String keyId, @Nullable String confirmKeyId, @Nullable String returnTo) {
    }

    /** Queues a signing-key rotation request for the next MCP server startup. */
    public record RotateKeyForm(@Nullable String note, @Nullable String returnTo) {
    }

    /** Revokes a CI upload token from the cross-project CI tab. */
    public record CiTokenRevokeForm(@Nullable String tokenId, @Nullable String returnTo) {
    }

    /** Updates the state of an OIDC trust policy from the cross-project CI tab. */
    public record CiTrustStateForm(@Nullable String policyId, @Nullable String state, @Nullable String version, @Nullable String returnTo) {
    }

    private final OAuthScreens screens;
    private final OAuthUiProperties oauthProperties;
    private final OAuthCeiling ceiling;
    private final OAuthPages oauthPages;
    private final Pages pages;
    private final StepUpReauthResolver stepUps;

    @GetMapping("/oauth")
    ModelAndView page(@ModelAttribute("filter") OAuthConsoleFilter filter, StepUpState stepUp) {
        return pages.page("oauth", oauthPages.page(filter,
                screens.consolePage(oauthProperties.mcpResourceUrl(), filter.query(), ceiling.current()), stepUp));
    }

    @PostMapping("/oauth/clients")
    String createClient(@ModelAttribute ClientForm form, OwnerIdentity actor, HttpServletRequest request,
            RedirectAttributes flash) {
        OAuthConsoleFilter shown = OAuthConsoleFilter.returnedTo(form.returnTo());
        CreatedManualClient created = screens.createManualClient(form.input(), ceiling.current(), oauthProperties.mcpResourceUrl(),
                shown.query(), actor, failure(request, shown, CLIENT_INPUTS, "registerForm", form));
        flash.addFlashAttribute("flashKey", "flash.oauthClientAdded");
        flash.addFlashAttribute("createdOAuthClient", created);
        return redirect(shown);
    }

    @PostMapping("/oauth/clients/edit")
    String editClient(@ModelAttribute EditClientForm form, OwnerIdentity actor, HttpServletRequest request,
            RedirectAttributes flash) {
        OAuthConsoleFilter shown = OAuthConsoleFilter.returnedTo(form.returnTo());
        screens.updateManualClient(form.input(), ceiling.current(), oauthProperties.mcpResourceUrl(), shown.query(), actor,
                failure(request, shown, EDIT_INPUTS, "editClientForm", form));
        flash.addFlashAttribute("flashKey", "flash.oauthClientUpdated");
        return redirect(shown);
    }

    @PostMapping("/oauth/clients/revoke")
    String revokeClient(@ModelAttribute RevokeClientForm form, OwnerIdentity actor, HttpServletRequest request,
            RedirectAttributes flash) {
        OAuthConsoleFilter shown = OAuthConsoleFilter.returnedTo(form.returnTo());
        screens.revokeClient(form.clientId(), form.confirmName(), ceiling.current(), oauthProperties.mcpResourceUrl(), shown.query(), actor,
                failure(request, shown, CONFIRM_INPUTS, "revokeClientForm", form));
        flash.addFlashAttribute("flashKey", "flash.oauthClientRevoked");
        return redirect(shown);
    }

    @PostMapping("/oauth/clients/prune-dcr")
    String pruneUnusedDcr(@ModelAttribute ReturnForm form, OwnerIdentity actor, StepUpState stepUp,
            HttpServletRequest request, RedirectAttributes flash) {
        OAuthConsoleFilter shown = OAuthConsoleFilter.returnedTo(form.returnTo());
        screens.pruneUnusedDcr(ceiling.current(), oauthProperties.mcpResourceUrl(), shown.query(), actor, stepUp,
                failure(request, shown, null, "pruneDcrForm", form));
        flash.addFlashAttribute("flashKey", "flash.oauthDcrPruned");
        return redirect(shown);
    }

    @PostMapping("/oauth/consents/clear")
    String clearPendingConsents(@ModelAttribute ReturnForm form, OwnerIdentity actor, StepUpState stepUp,
            HttpServletRequest request, RedirectAttributes flash) {
        OAuthConsoleFilter shown = OAuthConsoleFilter.returnedTo(form.returnTo());
        screens.clearPendingConsents(ceiling.current(), oauthProperties.mcpResourceUrl(), shown.query(), actor, stepUp,
                failure(request, shown, null, "clearConsentsForm", form));
        flash.addFlashAttribute("flashKey", "flash.oauthConsentsCleared");
        return redirect(shown);
    }

    @PostMapping("/oauth/grants/revoke")
    String revokeFamily(@ModelAttribute RevokeFamilyForm form, OwnerIdentity actor, HttpServletRequest request,
            RedirectAttributes flash) {
        OAuthConsoleFilter shown = OAuthConsoleFilter.returnedTo(form.returnTo());
        screens.revokeFamily(form.familyId(), ceiling.current(), oauthProperties.mcpResourceUrl(), shown.query(), actor,
                failure(request, shown, null, "revokeFamilyForm", form));
        flash.addFlashAttribute("flashKey", "flash.oauthFamilyRevoked");
        return redirect(shown);
    }

    @PostMapping("/oauth/grants/revoke-selected")
    String revokeSelectedFamilies(@ModelAttribute RevokeSelectedForm form, OwnerIdentity actor,
            HttpServletRequest request, RedirectAttributes flash) {
        OAuthConsoleFilter shown = OAuthConsoleFilter.returnedTo(form.returnTo());
        screens.revokeSelectedFamilies(form.familyIds(), ceiling.current(), oauthProperties.mcpResourceUrl(),
                shown.query(), actor, failure(request, shown, null, "revokeSelectedForm", form));
        flash.addFlashAttribute("flashKey", "flash.oauthSelectedFamiliesRevoked");
        return redirect(shown);
    }

    @PostMapping("/oauth/grants/revoke-all")
    String revokeAllFamilies(@ModelAttribute RevokeAllForm form, OwnerIdentity actor, StepUpState stepUp,
            HttpServletRequest request, RedirectAttributes flash) {
        OAuthConsoleFilter shown = OAuthConsoleFilter.returnedTo(form.returnTo());
        screens.revokeAllFamilies(form.reason(), ceiling.current(), oauthProperties.mcpResourceUrl(), shown.query(),
                actor, stepUp, failure(request, shown, REVOKE_ALL_INPUTS, "revokeAllForm", form));
        flash.addFlashAttribute("flashKey", "flash.oauthAllFamiliesRevoked");
        return redirect(shown);
    }

    @PostMapping("/oauth/keys/retire")
    String retireKey(@ModelAttribute RetireKeyForm form, OwnerIdentity actor, HttpServletRequest request,
            RedirectAttributes flash) {
        OAuthConsoleFilter shown = OAuthConsoleFilter.returnedTo(form.returnTo());
        screens.retireKey(form.keyId(), form.confirmKeyId(), ceiling.current(), oauthProperties.mcpResourceUrl(),
                shown.query(), actor, failure(request, shown, RETIRE_KEY_INPUTS, "retireKeyForm", form));
        flash.addFlashAttribute("flashKey", "flash.oauthKeyRetired");
        return redirect(shown);
    }

    @PostMapping("/oauth/keys/rotate")
    String requestKeyRotation(@ModelAttribute RotateKeyForm form, OwnerIdentity actor, HttpServletRequest request,
            RedirectAttributes flash) {
        OAuthConsoleFilter shown = OAuthConsoleFilter.returnedTo(form.returnTo());
        screens.requestKeyRotation(form.note(), ceiling.current(), oauthProperties.mcpResourceUrl(), shown.query(),
                actor, failure(request, shown, ROTATE_KEY_INPUTS, "rotateKeyForm", form));
        flash.addFlashAttribute("flashKey", "flash.oauthKeyRotationRequested");
        return redirect(shown);
    }

    @PostMapping("/oauth/settings")
    String updateSetting(@ModelAttribute SettingForm form, OwnerIdentity actor, StepUpState stepUp,
            HttpServletRequest request, RedirectAttributes flash) {
        OAuthConsoleFilter shown = OAuthConsoleFilter.returnedTo(form.returnTo());
        screens.updateSetting(form.input(), ceiling.current(), oauthProperties.mcpResourceUrl(), shown.query(), actor,
                stepUp, failure(request, shown, SETTING_INPUTS, "settingForm", form));
        flash.addFlashAttribute("flashKey", "flash.oauthSettingsUpdated");
        return redirect(shown);
    }

    @PostMapping("/oauth/token-policy")
    String updateTokenPolicy(@ModelAttribute TokenPolicyForm form, OwnerIdentity actor, HttpServletRequest request,
            RedirectAttributes flash) {
        OAuthConsoleFilter shown = OAuthConsoleFilter.returnedTo(form.returnTo());
        screens.updateTokenPolicy(form.input(), ceiling.current(), oauthProperties.mcpResourceUrl(), shown.query(), actor,
                failure(request, shown, TOKEN_POLICY_INPUTS, "tokenPolicyForm", form));
        flash.addFlashAttribute("flashKey", "flash.oauthTokenPolicyUpdated");
        return redirect(shown);
    }

    @PostMapping("/oauth/token-policy/reset")
    String resetTokenPolicy(@ModelAttribute ResetTokenPolicyForm form, OwnerIdentity actor, HttpServletRequest request,
            RedirectAttributes flash) {
        OAuthConsoleFilter shown = OAuthConsoleFilter.returnedTo(form.returnTo());
        screens.resetTokenPolicy(form.shown(), ceiling.current(), oauthProperties.mcpResourceUrl(), shown.query(), actor,
                failure(request, shown, null, "resetTokenPolicyForm", form));
        flash.addFlashAttribute("flashKey", "flash.oauthTokenPolicyReset");
        return redirect(shown);
    }

    @PostMapping("/oauth/ci/tokens/revoke")
    String revokeCiToken(@ModelAttribute CiTokenRevokeForm form, OwnerIdentity actor, HttpServletRequest request,
            RedirectAttributes flash) {
        OAuthConsoleFilter shown = OAuthConsoleFilter.returnedTo(form.returnTo());
        screens.revokeCiToken(form.tokenId(), ceiling.current(), oauthProperties.mcpResourceUrl(), shown.query(), actor,
                failure(request, shown, null, "ciTokenRevokeForm", form));
        flash.addFlashAttribute("flashKey", "flash.ciTokenRevoked");
        return redirect(shown);
    }

    @PostMapping("/oauth/ci/trust/state")
    String setCiTrustState(@ModelAttribute CiTrustStateForm form, OwnerIdentity actor, StepUpState stepUp,
            HttpServletRequest request, RedirectAttributes flash) {
        OAuthConsoleFilter shown = OAuthConsoleFilter.returnedTo(form.returnTo());
        screens.setCiTrustState(form.policyId(), form.state(), form.version(), ceiling.current(),
                oauthProperties.mcpResourceUrl(), shown.query(), actor, stepUp,
                failure(request, shown, null, "ciTrustStateForm", form));
        flash.addFlashAttribute("flashKey", "flash.ciTrustUpdated");
        return redirect(shown);
    }

    private static String redirect(OAuthConsoleFilter shown) {
        return "redirect:" + shown.href();
    }

    /**
     * The console page a refusal shows again: the page the form was sent from, with the form under {@code formKey}. Its
     * step-up state is read when the page is rendered, not when the request started: a refusal that comes after the action
     * spent the proof shows the session without it.
     */
    private FailurePage<PageModel> failure(HttpServletRequest request, OAuthConsoleFilter shown,
            @Nullable Map<String, String> inputs, String formKey, Object form) {
        return pages.failure(request, "oauth", inputs,
                screen -> oauthPages.recovery(shown, screen, formKey, form, stepUps.resolve(request)));
    }
}
