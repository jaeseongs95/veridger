// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.veridger.application.oauth.OAuthScreens;
import org.veridger.application.oauth.OAuthScreens.CreatedManualClient;
import org.veridger.application.oauth.OAuthScreens.ManualClientInput;
import org.veridger.domain.value.OwnerIdentity;

/**
 * Administration console page ({@code /oauth}) for managing registered OAuth 2.1 clients and active token families.
 * It exists only when {@code ledger.admin.oauth.enabled} is {@code true}.
 */
@Controller
@ConditionalOnBooleanProperty(prefix = OAuthUiProperties.PREFIX, name = OAuthUiProperties.ENABLED_PROPERTY)
public class OAuthClientsController {

    private static final Map<String, String> CLIENT_INPUTS = Map.of(
            "clientName", "clientName",
            "client_name", "clientName",
            "redirectUrisText", "redirectUrisText",
            "redirect_uris", "redirectUrisText",
            "authMethod", "authMethod");

    private final OAuthScreens screens;
    private final OAuthUiProperties oauthProperties;
    private final Pages pages;

    public OAuthClientsController(OAuthScreens screens, OAuthUiProperties oauthProperties, Pages pages) {
        this.screens = screens;
        this.oauthProperties = oauthProperties;
        this.pages = pages;
    }

    @GetMapping("/oauth")
    String page(Model model) {
        pages.fill(model, screens.consolePage(oauthProperties.mcpResourceUrl()));
        return "oauth";
    }

    @PostMapping("/oauth/clients")
    String createClient(@ModelAttribute ManualClientInput form, OwnerIdentity actor, HttpServletRequest request,
            RedirectAttributes flash) {
        CreatedManualClient created = screens.createManualClient(form, oauthProperties.mcpResourceUrl(), actor,
                pages.failure(request, "oauth", CLIENT_INPUTS));
        flash.addFlashAttribute("flashKey", "flash.oauthClientAdded");
        flash.addFlashAttribute("createdOAuthClient", created);
        return "redirect:/oauth";
    }

    @PostMapping("/oauth/clients/revoke")
    String revokeClient(@RequestParam(name = "clientId", required = false) String clientId, OwnerIdentity actor,
            HttpServletRequest request, RedirectAttributes flash) {
        screens.revokeClient(clientId, oauthProperties.mcpResourceUrl(), actor, pages.failure(request, "oauth"));
        flash.addFlashAttribute("flashKey", "flash.oauthClientRevoked");
        return "redirect:/oauth";
    }

    @PostMapping("/oauth/grants/revoke")
    String revokeFamily(@RequestParam(name = "familyId", required = false) String familyId, OwnerIdentity actor,
            HttpServletRequest request, RedirectAttributes flash) {
        screens.revokeFamily(familyId, oauthProperties.mcpResourceUrl(), actor, pages.failure(request, "oauth"));
        flash.addFlashAttribute("flashKey", "flash.oauthFamilyRevoked");
        return "redirect:/oauth";
    }
}
