// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.api;

import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.veridger.application.oauth.OAuthKeyAdminService;
import org.veridger.application.oauth.OAuthKeyAdminService.RetireOutcome;
import org.veridger.application.oauth.OAuthKeyAdminService.Retired;
import org.veridger.domain.model.OAuthKeyRequest;
import org.veridger.domain.value.OwnerIdentity;

/**
 * The OAuth signing keys as JSON: what {@code oauth-key-retire} and {@code oauth-key-rotate} do. The admin web holds no private key:
 * a rotation is a request that the MCP server fulfils in its own key directory at its next start. It does not depend on
 * {@code ledger.admin.oauth.enabled}, as {@link OAuthClientsApiController}.
 */
@RestController
@RequiredArgsConstructor
public class OAuthKeysApiController {

    public record RetiredKey(String keyId, RetireOutcome outcome, @Nullable Instant retiredAt) {

        static RetiredKey of(Retired retired) {
            return new RetiredKey(retired.keyId(), retired.outcome(), retired.retiredAt());
        }
    }

    public record NewRotation(@Nullable String note) {
    }

    /** The recorded rotation request. */
    public record RotationView(String id, String requestedBy, Instant requestedAt, @Nullable String note) {

        static RotationView of(OAuthKeyRequest request) {
            return new RotationView(request.id(), request.requestedBy(), request.requestedAt(), request.note());
        }
    }

    private final OAuthKeyAdminService keys;

    @PostMapping("/api/oauth-keys/{keyId}/retire")
    RetiredKey retire(@PathVariable("keyId") String keyId, OwnerIdentity actor) {
        return RetiredKey.of(keys.retire(keyId, actor));
    }

    @PostMapping("/api/oauth-key-rotations")
    @ResponseStatus(HttpStatus.CREATED)
    RotationView rotate(@RequestBody NewRotation rotation, OwnerIdentity actor) {
        return RotationView.of(keys.requestRotation(rotation.note(), actor));
    }
}
