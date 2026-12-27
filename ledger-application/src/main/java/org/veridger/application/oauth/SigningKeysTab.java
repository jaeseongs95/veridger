// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.oauth;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.application.json.LedgerJson;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.OAuthKeyRequest;
import org.veridger.domain.model.OAuthSigningKey;
import org.veridger.domain.value.OAuthTokenLifetimes;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.VisibleText;

/** The tab of the OAuth page with the signing keys and the requests to rotate them. */
@Component
@RequiredArgsConstructor
class SigningKeysTab {

    private final OAuthKeyAdminService keyAdminService;
    private final OAuthKeyBootstrapService keyBootstrapService;
    private final OAuthKeyStore keyStore;
    private final LedgerJson json;

    void put(Map<String, @Nullable Object> model) {
        List<OAuthSigningKey> keys = keyAdminService.listAllKeys();
        List<OAuthKeyRequest> pendingKeyReqs = keyAdminService.listPendingRequests();
        List<OAuthKeyRequest> recentKeyReqs = keyAdminService.listRecentRequests(10);
        model.put("signingKeys", keys);
        model.put("pendingKeyRequests", pendingKeyReqs);
        model.put("recentKeyRequests", recentKeyReqs);
        List<OAuthKeyStore.JwkKey> jwks = keyStore.toJwks(
                keyBootstrapService.listVerifyingKeys(OAuthTokenLifetimes.MAX_ACCESS));
        model.put("jwksPreviewJson", json.write(Map.of("keys", jwks)).text());
    }

    /** Retires a key once {@code confirmKeyId} repeats its id. */
    void retire(@Nullable String keyId, @Nullable String confirmKeyId, OwnerIdentity actor) {
        String id = VisibleText.token(keyId);
        if (id.isEmpty()) {
            throw ValidationException.invalid("keyId", ValidationReason.REQUIRED);
        }
        if (!Objects.equals(VisibleText.token(confirmKeyId), id)) {
            throw ValidationException.invalid("confirmKeyId", ValidationReason.MUST_MATCH, id);
        }
        keyAdminService.retire(id, actor);
    }

    void requestRotation(@Nullable String note, OwnerIdentity actor) {
        keyAdminService.requestRotation(note, actor);
    }
}
