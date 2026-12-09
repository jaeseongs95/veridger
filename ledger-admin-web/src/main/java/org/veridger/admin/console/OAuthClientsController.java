// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.veridger.application.admin.FailurePage;
import org.veridger.application.admin.PageModel;
import org.veridger.application.oauth.OAuthScreens;
import org.veridger.application.oauth.OAuthScreens.CreatedManualClient;
import org.veridger.application.oauth.OAuthScreens.EditManualClientInput;
import org.veridger.application.oauth.OAuthScreens.ManualClientInput;
import org.veridger.application.oauth.OAuthScreens.TokenPolicyInput;
import org.veridger.domain.value.OwnerIdentity;

/**
 * Administration console page ({@code /oauth}) for the registered OAuth 2.1 clients and the token families (connections).
 * It exists in every console, whether {@code ledger.admin.oauth.enabled} is on or not: the page says whether the OAuth surface
 * is on and how to switch it on, and clients can be registered before it is. Only the owner reaches it; the authorization
 * and consent routes ({@link OAuthAuthorizeController}) still exist only when the switch is on.
 */
@Controller
public class OAuthClientsController {

    private static final Map<String, String> CLIENT_INPUTS = Map.of(
            "clientName", "clientName",
            "client_name", "clientName",
            "redirectUrisText", "redirectUrisText",
            "redirect_uris", "redirectUrisText",
            "authMethod", "authMethod");

    private static final Map<String, String> EDIT_INPUTS = Map.of(
            "clientId", "editClientId",
            "client_id", "editClientId",
            "clientName", "editClientName",
            "client_name", "editClientName",
            "redirectUrisText", "editRedirectUrisText",
            "redirect_uris", "editRedirectUrisText");

    private static final Map<String, String> CONFIRM_INPUTS = Map.of("confirmName", "confirmName");
    private static final Map<String, String> TOKEN_POLICY_INPUTS = Map.of(
            "accessTokenTtl", "accessTokenTtl",
            "refreshTokenTtl", "refreshTokenTtl");

    /** A manual client registration form and the console page it was sent from. */
    public record ClientForm(String clientName, String redirectUrisText, String authMethod, String returnTo) {

        ManualClientInput input() {
            return new ManualClientInput(clientName, redirectUrisText, authMethod);
        }
    }

    /** A manual client edit form keeping client ID and secret intact while updating name and allowed redirect URIs. */
    public record EditClientForm(String clientId, String clientName, String redirectUrisText, String returnTo) {

        EditManualClientInput input() {
            return new EditManualClientInput(clientId, clientName, redirectUrisText);
        }
    }

    /** The revocation of a client once {@code confirmName} is its name. */
    public record RevokeClientForm(String clientId, String confirmName, String returnTo) {
    }

    /** The revocation of one token family (connection). */
    public record RevokeFamilyForm(String familyId, String returnTo) {
    }

    /** The owner-configured OAuth access and refresh token lifetimes form. */
    public record TokenPolicyForm(String accessTokenTtl, String refreshTokenTtl, String returnTo) {

        TokenPolicyInput input() {
            return new TokenPolicyInput(accessTokenTtl, refreshTokenTtl);
        }
    }

    /** Clears the database OAuth token lifetime override so the MCP server uses {@code local.yaml} / defaults. */
    public record ResetTokenPolicyForm(String returnTo) {
    }

    private final OAuthScreens screens;
    private final OAuthUiProperties oauthProperties;
    private final OAuthPages oauthPages;
    private final Pages pages;

    public OAuthClientsController(OAuthScreens screens, OAuthUiProperties oauthProperties, OAuthPages oauthPages,
            Pages pages) {
        this.screens = screens;
        this.oauthProperties = oauthProperties;
        this.oauthPages = oauthPages;
        this.pages = pages;
    }

    @GetMapping("/oauth")
    String page(@ModelAttribute("filter") OAuthConsoleFilter filter, Model model) {
        pages.fill(model, oauthPages.page(filter, screens.consolePage(oauthProperties.mcpResourceUrl(), filter.query())));
        return "oauth";
    }

    @PostMapping("/oauth/clients")
    String createClient(@ModelAttribute ClientForm form, OwnerIdentity actor, HttpServletRequest request,
            RedirectAttributes flash) {
        OAuthConsoleFilter shown = OAuthConsoleFilter.returnedTo(form.returnTo());
        CreatedManualClient created = screens.createManualClient(form.input(), oauthProperties.mcpResourceUrl(),
                shown.query(), actor, failure(request, shown, CLIENT_INPUTS, "registerForm", form));
        flash.addFlashAttribute("flashKey", "flash.oauthClientAdded");
        flash.addFlashAttribute("createdOAuthClient", created);
        return redirect(shown);
    }

    @PostMapping("/oauth/clients/edit")
    String editClient(@ModelAttribute EditClientForm form, OwnerIdentity actor, HttpServletRequest request,
            RedirectAttributes flash) {
        OAuthConsoleFilter shown = OAuthConsoleFilter.returnedTo(form.returnTo());
        screens.updateManualClient(form.input(), oauthProperties.mcpResourceUrl(), shown.query(), actor,
                failure(request, shown, EDIT_INPUTS, "editClientForm", form));
        flash.addFlashAttribute("flashKey", "flash.oauthClientUpdated");
        return redirect(shown);
    }

    @PostMapping("/oauth/clients/revoke")
    String revokeClient(@ModelAttribute RevokeClientForm form, OwnerIdentity actor, HttpServletRequest request,
            RedirectAttributes flash) {
        OAuthConsoleFilter shown = OAuthConsoleFilter.returnedTo(form.returnTo());
        screens.revokeClient(form.clientId(), form.confirmName(), oauthProperties.mcpResourceUrl(), shown.query(), actor,
                failure(request, shown, CONFIRM_INPUTS, "revokeClientForm", form));
        flash.addFlashAttribute("flashKey", "flash.oauthClientRevoked");
        return redirect(shown);
    }

    @PostMapping("/oauth/grants/revoke")
    String revokeFamily(@ModelAttribute RevokeFamilyForm form, OwnerIdentity actor, HttpServletRequest request,
            RedirectAttributes flash) {
        OAuthConsoleFilter shown = OAuthConsoleFilter.returnedTo(form.returnTo());
        screens.revokeFamily(form.familyId(), oauthProperties.mcpResourceUrl(), shown.query(), actor,
                failure(request, shown, null, "revokeFamilyForm", form));
        flash.addFlashAttribute("flashKey", "flash.oauthFamilyRevoked");
        return redirect(shown);
    }

    @PostMapping("/oauth/token-policy")
    String updateTokenPolicy(@ModelAttribute TokenPolicyForm form, OwnerIdentity actor, HttpServletRequest request,
            RedirectAttributes flash) {
        OAuthConsoleFilter shown = OAuthConsoleFilter.returnedTo(form.returnTo());
        screens.updateTokenPolicy(form.input(), oauthProperties.mcpResourceUrl(), shown.query(), actor,
                failure(request, shown, TOKEN_POLICY_INPUTS, "tokenPolicyForm", form));
        flash.addFlashAttribute("flashKey", "flash.oauthTokenPolicyUpdated");
        return redirect(shown);
    }

    @PostMapping("/oauth/token-policy/reset")
    String resetTokenPolicy(@ModelAttribute ResetTokenPolicyForm form, OwnerIdentity actor, HttpServletRequest request,
            RedirectAttributes flash) {
        OAuthConsoleFilter shown = OAuthConsoleFilter.returnedTo(form.returnTo());
        screens.resetTokenPolicy(oauthProperties.mcpResourceUrl(), shown.query(), actor,
                failure(request, shown, null, "resetTokenPolicyForm", form));
        flash.addFlashAttribute("flashKey", "flash.oauthTokenPolicyReset");
        return redirect(shown);
    }

    private static String redirect(OAuthConsoleFilter shown) {
        return "redirect:" + shown.href();
    }

    /** The console page a refusal shows again: the page the form was sent from, with the form under {@code formKey}. */
    private FailurePage<PageModel> failure(HttpServletRequest request, OAuthConsoleFilter shown, Map<String, String> inputs,
            String formKey, Object form) {
        return pages.failure(request, "oauth", inputs, screen -> oauthPages.recovery(shown, screen, formKey, form));
    }
}
