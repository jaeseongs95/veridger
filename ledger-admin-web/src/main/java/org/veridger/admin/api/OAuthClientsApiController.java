// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.api;

import java.time.Instant;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.veridger.admin.console.Paging;
import org.veridger.application.oauth.CreatedCursor;
import org.veridger.application.oauth.OAuthAdminService;
import org.veridger.application.oauth.OAuthAdminService.ConsolePage;
import org.veridger.application.oauth.OAuthAdminService.ManualClientCommand;
import org.veridger.application.oauth.OAuthAdminService.RegisteredClient;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.OAuthClient;
import org.veridger.domain.rule.OAuthClientAuthMethod;
import org.veridger.domain.rule.OAuthRegistrationKind;
import org.veridger.domain.value.OwnerIdentity;

/**
 * The OAuth clients as JSON: what {@code oauth-client-add}, {@code oauth-client-list} and {@code oauth-client-revoke} do. As the
 * {@code /oauth} console and the commands, it does not depend on {@code ledger.admin.oauth.enabled}: clients are registered before
 * OAuth is switched on, and revoked after it is switched off.
 */
@RestController
@RequiredArgsConstructor
public class OAuthClientsApiController {

    /** A client to register; without {@code authMethod} it is a public client, which has no secret. */
    public record NewClient(@Nullable String clientName, @Nullable List<@Nullable String> redirectUris,
            @Nullable String authMethod) {

        ManualClientCommand command() {
            return new ManualClientCommand(clientName, redirectUris, authMethod == null ? null
                    : OAuthClientAuthMethod.fromWireValue(authMethod).orElseThrow(() -> ValidationException.invalid(
                            "auth_method", ValidationReason.UNKNOWN_VALUE, OAuthClientAuthMethod.wireValues(), authMethod)));
        }
    }

    /** A client as the lists show it: neither its secret nor the hash of the secret. */
    public record ClientView(String clientId, String clientName, List<String> redirectUris,
            OAuthRegistrationKind registrationKind, String authMethod, Instant createdAt, String createdBy) {

        static ClientView of(OAuthClient client) {
            return new ClientView(client.clientId(), client.clientName(), client.redirectUris(), client.registrationKind(),
                    client.authMethod().wireValue(), client.createdAt(), client.createdBy());
        }
    }

    /** The registered client with its secret, which no other answer has; null for a public client. */
    public record CreatedClient(ClientView client, @Nullable String clientSecret) {

        static CreatedClient of(RegisteredClient created) {
            return new CreatedClient(ClientView.of(created.client()), created.clientSecret());
        }

        /** The web framework writes the answers to its debug log: the secret is not in it. */
        @Override
        public String toString() {
            return "CreatedClient[client=" + client + ", clientSecret=<hidden>]";
        }
    }

    /** One page of the live clients, newest first; {@code nextCursor} is null on the last page. */
    public record ClientPage(List<ClientView> clients, @Nullable String nextCursor) {

        static ClientPage of(ConsolePage<OAuthClient> page) {
            return new ClientPage(page.rows().stream().map(ClientView::of).toList(), CreatedCursor.encode(page.next()));
        }
    }

    /** The revoked client and how many of its connections ended with it. */
    public record RevokedClient(String clientId, int revokedGrants) {
    }

    private final OAuthAdminService oauth;

    @GetMapping("/api/oauth-clients")
    ClientPage list(@RequestParam(name = "cursor", required = false) @Nullable String cursor,
            @RequestParam(name = "limit", required = false) @Nullable Integer limit) {
        return ClientPage.of(oauth.clientPage(true, OAuthListCursor.after(cursor), Paging.limitOf(limit)));
    }

    @PostMapping("/api/oauth-clients")
    @ResponseStatus(HttpStatus.CREATED)
    CreatedClient add(@RequestBody NewClient client, OwnerIdentity actor) {
        return CreatedClient.of(oauth.registerManualClient(client.command(), actor));
    }

    @PostMapping("/api/oauth-clients/{clientId}/revoke")
    RevokedClient revoke(@PathVariable("clientId") String clientId, OwnerIdentity actor) {
        return new RevokedClient(clientId, oauth.revokeClient(clientId, actor));
    }
}
