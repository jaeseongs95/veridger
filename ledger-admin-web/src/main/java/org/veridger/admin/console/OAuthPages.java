// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.stereotype.Component;
import org.veridger.application.admin.PageModel;
import org.veridger.application.admin.StepUpState;
import org.veridger.domain.model.OAuthClient;

/**
 * What the OAuth console page ({@code /oauth}) shows beside what the screen answers: whether the OAuth surface of the admin
 * web is switched on and the resource it protects (read from the settings of this process, never asked of another), the pages
 * of both lists, the choices of the filters, the tab links, the step-up re-authentication state, and the address the forms go
 * back to. This class calls no service.
 */
@Component
public class OAuthPages {

    private final OAuthUiProperties settings;

    public OAuthPages(OAuthUiProperties settings) {
        this.settings = settings;
    }

    /** Backward-compatible overload assuming unverified step-up state. */
    PageModel page(OAuthConsoleFilter filter, PageModel screen) {
        return page(filter, screen, StepUpState.unverified(StepUpState.METHOD_UNKNOWN));
    }

    /** The page of the screen with what the console shows beside it. */
    PageModel page(OAuthConsoleFilter filter, PageModel screen, StepUpState stepUp) {
        StepUpState safeStepUp = stepUp == null ? StepUpState.unverified(StepUpState.METHOD_UNKNOWN) : stepUp;
        Map<String, Object> model = new LinkedHashMap<>(screen.attributes());
        model.put("filter", filter);
        model.put("activeTab", filter.normalizedTab());
        model.put("tabHrefs", tabHrefs(filter));
        model.put("stepUpVerified", safeStepUp.verified());
        model.put("stepUpMethod", safeStepUp.signInMethod());
        model.put("oauthEnabled", settings.enabled());
        model.put("enabledSetting", OAuthUiProperties.PREFIX + ".enabled");
        model.put("resourceSetting", OAuthUiProperties.PREFIX + ".mcp-resource-url");
        model.put("clientPaging", Paging.of(OAuthConsoleFilter.PATH, filter.clientLinkParameters(), "cursor", "back",
                filter.limit(), filter.cursor(), filter.back(), (String) screen.attributes().get("clientNextCursor")));
        model.put("connectionPaging", Paging.of(OAuthConsoleFilter.PATH, filter.connectionLinkParameters(), "ccursor",
                "cback", filter.limit(), filter.ccursor(), filter.cback(),
                (String) screen.attributes().get("familyNextCursor")));
        Long auditNextAfterId = screen.attributes().get("auditNextAfterId") instanceof Long id ? id : null;
        model.put("auditNextHref", filter.auditNextHref(auditNextAfterId));
        model.put("mcpCheckCommand", "curl -s " + metadataAddress(settings.mcpResourceUrl()));
        model.put("returnTo", filter.href());
        model.put("sizes", Paging.SIZES);
        Map<String, String> redirectsTextByClient = new LinkedHashMap<>();
        for (Object item : (List<?>) model.getOrDefault("clients", List.of())) {
            OAuthClient client = (OAuthClient) item;
            redirectsTextByClient.put(client.clientId(), String.join("\n", client.redirectUris()));
        }
        model.put("clientRedirectsText", redirectsTextByClient);
        return new PageModel(model, screen.sessions());
    }

    /**
     * The page a refused form shows again: the page it was sent from with the form under {@code formKey}; a refused client
     * revocation also names the client name to type again (empty when the page does not list the client).
     */
    PageModel recovery(OAuthConsoleFilter shown, PageModel screen, String formKey, Object form, StepUpState stepUp) {
        PageModel page = page(shown, screen, stepUp);
        Map<String, Object> model = new LinkedHashMap<>(page.attributes());
        model.put(formKey, form);
        if (form instanceof OAuthClientsController.RevokeClientForm revoke) {
            model.put("revokeClientExpected", ((List<?>) model.getOrDefault("clients", List.of())).stream()
                    .filter(OAuthClient.class::isInstance)
                    .map(OAuthClient.class::cast)
                    .filter(client -> Objects.equals(client.clientId(), revoke.clientId()))
                    .map(OAuthClient::clientName).findFirst().orElse(""));
        }
        return new PageModel(model, page.sessions());
    }

    private static Map<String, String> tabHrefs(OAuthConsoleFilter filter) {
        Map<String, String> links = new LinkedHashMap<>();
        links.put("all", filter.tabHref(null));
        for (String name : List.of("status", "clients", "connections", "keys", "settings", "ci", "audit")) {
            links.put(name, filter.tabHref(name));
        }
        return links;
    }

    /**
     * The address of the authorization server metadata of the MCP server whose resource is {@code resourceUrl}: the same
     * origin, then {@code /.well-known/oauth-authorization-server}. The page only shows it for the owner to ask; the admin web does
     * not ask it.
     */
    static String metadataAddress(String resourceUrl) {
        // the setting is checked at the start to be a URL without user information (OAuthUiProperties)
        URI resource = URI.create(resourceUrl);
        return resource.getScheme() + "://" + resource.getRawAuthority() + "/.well-known/oauth-authorization-server";
    }
}
