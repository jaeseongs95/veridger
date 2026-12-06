// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.domain.context.CallerScope;
import org.veridger.domain.model.OAuthAuthCode;
import org.veridger.domain.model.OAuthClient;
import org.veridger.domain.model.OAuthRefreshToken;
import org.veridger.domain.model.OAuthSigningKey;
import org.veridger.domain.model.OAuthTokenFamily;
import org.veridger.domain.rule.OAuthClientAuthMethod;
import org.veridger.domain.rule.OAuthKeyState;
import org.veridger.domain.rule.OAuthRegistrationKind;
import org.veridger.domain.rule.OAuthRevocationReason;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.domain.value.AuthorId;

class OAuthDomainModelTest {

    @Test
    @DisplayName("OAUTH-DOM-01: CallerScope ScopedValue propagation, <=20-char OwnerAction constants, and immutable OAuth domain records")
    void callerScopeBindsAndUnbindsAuthorWithoutLeaking() throws Exception {
        AuthorId author = AuthorId.of("oauth:g-101");
        assertThat(CallerScope.currentAuthor()).isEmpty();
        String inside = CallerScope.callAs(author, () -> CallerScope.currentAuthor().orElseThrow().value());
        assertThat(inside).isEqualTo("oauth:g-101");
        assertThat(CallerScope.currentAuthor()).isEmpty();

        List<AuthorId> seen = new ArrayList<>();
        CallerScope.runAs(author, () -> seen.add(CallerScope.currentAuthor().orElseThrow()));
        assertThat(seen).containsExactly(author);
        assertThat(CallerScope.currentAuthor()).isEmpty();
    }

    @Test
    void ownerActionsAllFitVarchar20ColumnLimit() {
        for (OwnerAction action : OwnerAction.values()) {
            assertThat(action.name().length()).as(action.name()).isLessThanOrEqualTo(20);
        }
        assertThat(List.of(OwnerAction.values())).contains(
                OwnerAction.OAUTH_CLIENT_ADDED,
                OwnerAction.OAUTH_CLIENT_REVOKED,
                OwnerAction.OAUTH_GRANT_ISSUED,
                OwnerAction.OAUTH_GRANT_REVOKED);
    }

    @Test
    void oauthModelsEnforceImmutabilityAndWireMethodResolution() {
        Instant now = Instant.parse("2026-12-05T12:00:00Z");
        assertThat(OAuthClientAuthMethod.fromWireValue("none")).contains(OAuthClientAuthMethod.NONE);
        assertThat(OAuthClientAuthMethod.fromWireValue("client_secret_post"))
                .contains(OAuthClientAuthMethod.CLIENT_SECRET_POST);
        assertThat(OAuthClientAuthMethod.fromWireValue("client_secret_basic"))
                .contains(OAuthClientAuthMethod.CLIENT_SECRET_BASIC);
        assertThat(OAuthClientAuthMethod.fromWireValue("private_key_jwt")).isEmpty();
        assertThat(OAuthClientAuthMethod.fromWireValue(null)).isEmpty();

        OAuthSigningKey active = new OAuthSigningKey("0123456789abcdef0123456789abcdef", "pub",
                OAuthKeyState.ACTIVE, now, null);
        OAuthSigningKey retired = new OAuthSigningKey("fedcba9876543210fedcba9876543210", "pub2",
                OAuthKeyState.RETIRED, now, now);
        assertThat(active.canVerify()).isTrue();
        assertThat(retired.canVerify()).isFalse();

        List<String> mutable = new ArrayList<>(List.of("http://127.0.0.1:8080/callback"));
        OAuthClient client = new OAuthClient("cid-1", null, "Test Client", mutable, OAuthRegistrationKind.DCR,
                OAuthClientAuthMethod.NONE, now, "dcr:anonymous", null, null);
        mutable.clear();
        assertThat(client.redirectUris()).containsExactly("http://127.0.0.1:8080/callback");
        assertThat(client.isLive()).isTrue();

        AuthorId author = AuthorId.of("oauth:session-1");
        OAuthAuthCode code = new OAuthAuthCode(1L, "h".repeat(64), null, "cid-1", author, "passkey:owner",
                "http://127.0.0.1:8080/callback", "st", "challenge", "https://mcp.example.test/mcp", "mcp:tools",
                now, now.plusSeconds(60), null, now.plusSeconds(120), null, null);
        assertThat(code.authorId()).isEqualTo(author);

        OAuthTokenFamily liveFamily = new OAuthTokenFamily("fam-1", "cid-1", author,
                "https://mcp.example.test/mcp", "mcp:tools", "passkey:owner", now, now, now.plusSeconds(3600),
                null, null, null);
        OAuthTokenFamily revokedFamily = new OAuthTokenFamily("fam-2", "cid-1", author,
                "https://mcp.example.test/mcp", "mcp:tools", "passkey:owner", now, now, now.plusSeconds(3600),
                now, "passkey:owner", OAuthRevocationReason.OWNER_REVOKED);
        assertThat(liveFamily.isLiveAt(now.plusSeconds(60))).isTrue();
        assertThat(liveFamily.isLiveAt(now.plusSeconds(3600))).isFalse();
        assertThat(revokedFamily.isLiveAt(now)).isFalse();

        OAuthRefreshToken token = new OAuthRefreshToken("t".repeat(64), "fam-1", now, null);
        assertThat(token.isUnrotated()).isTrue();
    }
}
