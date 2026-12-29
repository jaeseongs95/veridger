// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import java.net.URI;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.application.admin.PageModel;
import org.veridger.application.admin.StepUpState;
import org.veridger.application.oauth.OAuthTokenPolicyService;
import org.veridger.application.oauth.OAuthTokenPolicyService.StoredTokenPolicy;
import org.veridger.domain.model.OAuthClient;

/**
 * What the OAuth console page ({@code /oauth}) shows beside what the screen answers: whether the OAuth surface of the admin
 * web is switched on and the resource it protects (read from the settings of this process, never asked of another), the pages
 * of both lists, the choices of the filters, the tab links, the step-up re-authentication state, and the address the forms go
 * back to. This class calls no service.
 */
@Component
@RequiredArgsConstructor
public class OAuthPages {

    private final OAuthUiProperties settings;
    private final McpOAuthTokenProperties lifetimes;

    /** The page of the screen with what the console shows beside it. */
    PageModel page(OAuthConsoleFilter filter, PageModel screen, StepUpState stepUp) {
        Map<String, @Nullable Object> model = new LinkedHashMap<>(screen.attributes());
        model.put("filter", filter);
        model.put("activeTab", filter.normalizedTab());
        model.put("tabHrefs", tabHrefs(filter));
        model.put("stepUpVerified", stepUp.verified());
        model.put("stepUpMethod", stepUp.signInMethod());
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
        model.put("lifetimesInForce", lifetimesInForce((StoredTokenPolicy) screen.attributes().get("tokenPolicy")));
        model.put("sizes", Paging.SIZES);
        return PageModel.of(model);
    }

    /**
     * The page a refused form shows again: the page it was sent from with the form under {@code formKey}; a refused client
     * revocation also names the client name to type again (empty when the page does not list the client).
     */
    PageModel recovery(OAuthConsoleFilter shown, PageModel screen, String formKey, Object form, StepUpState stepUp) {
        PageModel page = page(shown, screen, stepUp);
        Map<String, @Nullable Object> model = new LinkedHashMap<>(page.attributes());
        model.put(formKey, form);
        if (form instanceof OAuthClientsController.RevokeClientForm revoke) {
            List<?> clients = model.get("clients") instanceof List<?> listed ? listed : List.of();
            model.put("revokeClientExpected", clients.stream()
                    .filter(OAuthClient.class::isInstance)
                    .map(OAuthClient.class::cast)
                    .filter(client -> Objects.equals(client.clientId(), revoke.clientId()))
                    .map(OAuthClient::clientName).findFirst().orElse(""));
        }
        return PageModel.of(model);
    }

    /**
     * The token lifetimes that apply as far as this console can tell: chosen on the page, else set in the configuration that it
     * reads too. One that the MCP server alone reads is left out, with the built-in time beside it, so that the page does not
     * claim a time that the MCP server may not use.
     */
    private Map<String, Object> lifetimesInForce(@Nullable StoredTokenPolicy stored) {
        Map<String, Object> known = new LinkedHashMap<>();
        putFirst(known, "accessTokenTtl", stored == null ? null : stored.accessTokenTtl(), lifetimes.accessTokenTtl());
        putFirst(known, "refreshTokenTtl", stored == null ? null : stored.refreshTokenTtl(), lifetimes.refreshTokenTtl());
        known.put("builtIn", Map.of("accessTokenTtl", OAuthTokenPolicyService.DEFAULT_ACCESS_TTL,
                "refreshTokenTtl", OAuthTokenPolicyService.DEFAULT_REFRESH_TTL));
        return known;
    }

    private static void putFirst(Map<String, Object> known, String name, @Nullable Duration chosen, @Nullable Duration configured) {
        Duration value = chosen != null ? chosen : configured;
        if (value != null) {
            known.put(name, value);
        }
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
