// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.api;

import java.time.Instant;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.veridger.admin.console.Paging;
import org.veridger.application.admin.StepUpState;
import org.veridger.application.oauth.CreatedCursor;
import org.veridger.application.oauth.OAuthAdminService;
import org.veridger.application.oauth.OAuthAdminService.ConnectionFilter;
import org.veridger.application.oauth.OAuthAdminService.ConsolePage;
import org.veridger.domain.model.OAuthTokenFamily;
import org.veridger.domain.value.OwnerIdentity;

/**
 * The live OAuth connections (token families) as JSON: what {@code oauth-grant-list} and {@code oauth-grant-revoke} do. No token is
 * stored, so none is in an answer. It does not depend on {@code ledger.admin.oauth.enabled}, as {@link OAuthClientsApiController}.
 */
@RestController
@RequiredArgsConstructor
public class OAuthGrantsApiController {

    /** One live connection; {@code familyId} names it for its revocation. */
    public record GrantView(String familyId, String author, String clientId, String grantedScopes, String resourceUri,
            String approvedBy, Instant createdAt, Instant refreshedAt, Instant expiresAt) {

        static GrantView of(OAuthTokenFamily family) {
            return new GrantView(family.familyId(), family.authorId().value(), family.clientId(), family.grantedScopes(),
                    family.resourceUri(), family.approvedBy(), family.createdAt(), family.refreshedAt(), family.expiresAt());
        }
    }

    /** One page of the live connections, newest first; {@code nextCursor} is null on the last page. */
    public record GrantPage(List<GrantView> grants, @Nullable String nextCursor) {

        static GrantPage of(ConsolePage<OAuthTokenFamily> page) {
            return new GrantPage(page.rows().stream().map(GrantView::of).toList(), CreatedCursor.encode(page.next()));
        }
    }

    public record RevokedGrant(String familyId) {
    }

    /** Why every connection is revoked; the reason is recorded in the audit trail. */
    public record RevokeAll(@Nullable String reason) {
    }

    public record RevokedGrants(int revokedGrants) {
    }

    private final OAuthAdminService oauth;

    @GetMapping("/api/oauth-grants")
    GrantPage list(@RequestParam(name = "clientId", required = false) @Nullable String clientId,
            @RequestParam(name = "cursor", required = false) @Nullable String cursor,
            @RequestParam(name = "limit", required = false) @Nullable Integer limit) {
        return GrantPage.of(oauth.familyPageFiltered(new ConnectionFilter(true, clientId, null, null, null),
                OAuthListCursor.after(cursor), Paging.limitOf(limit)));
    }

    @PostMapping("/api/oauth-grants/{familyId}/revoke")
    RevokedGrant revoke(@PathVariable("familyId") String familyId, OwnerIdentity actor) {
        return new RevokedGrant(oauth.revokeTokenFamily(familyId, actor).familyId());
    }

    /** As on the console, ending every connection at once spends a re-authentication of the owner. */
    @PostMapping("/api/oauth-grants/revoke-all")
    RevokedGrants revokeAll(@RequestBody RevokeAll request, OwnerIdentity actor, StepUpState stepUp) {
        stepUp.requireAndConsume();
        return new RevokedGrants(oauth.revokeAllFamilies(request.reason(), actor));
    }
}
