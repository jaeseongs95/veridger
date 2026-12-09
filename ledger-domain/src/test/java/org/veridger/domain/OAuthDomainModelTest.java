// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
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
import org.veridger.domain.rule.OAuthGrantType;
import org.veridger.domain.rule.OAuthKeyState;
import org.veridger.domain.rule.OAuthRegistrationKind;
import org.veridger.domain.rule.OAuthResponseType;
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
                OwnerAction.OAUTH_CLIENT_EDITED,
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
        assertThat(OAuthClientAuthMethod.wireValues())
                .containsExactly("none", "client_secret_post", "client_secret_basic");

        assertThat(OAuthGrantType.wireValues()).containsExactly("authorization_code", "refresh_token");
        assertThat(OAuthGrantType.fromWireValue("authorization_code")).contains(OAuthGrantType.AUTHORIZATION_CODE);
        assertThat(OAuthGrantType.fromWireValue("refresh_token")).contains(OAuthGrantType.REFRESH_TOKEN);
        assertThat(OAuthGrantType.fromWireValue("client_credentials")).isEmpty();
        assertThat(OAuthGrantType.fromWireValue(null)).isEmpty();

        assertThat(OAuthResponseType.wireValues()).containsExactly("code");
        assertThat(OAuthResponseType.fromWireValue("code")).contains(OAuthResponseType.CODE);
        assertThat(OAuthResponseType.fromWireValue("token")).isEmpty();
        assertThat(OAuthResponseType.fromWireValue(null)).isEmpty();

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

    @Test
    @DisplayName("MSC-08: a connection with an unused refresh token ends at its expiry; without one it ends with its last access token (refreshedAt + the access-token lifetime), never after its expiry, and a revoked one is never live")
    void aConnectionWithoutARefreshTokenEndsWithItsLastAccessToken() {
        Instant created = Instant.parse("2026-12-01T00:00:00Z");
        Instant refreshed = created.plusSeconds(3600);
        Duration access = Duration.ofMinutes(15);
        AuthorId author = AuthorId.of("oauth:ends");
        OAuthTokenFamily family = new OAuthTokenFamily("fam-ends", "cid-1", author, "https://mcp.example.test/mcp",
                "mcp:tools", "passkey:owner", created, refreshed, created.plus(Duration.ofDays(30)), null, null, null);

        assertThat(family.endsAt(true, access)).isEqualTo(created.plus(Duration.ofDays(30)));
        assertThat(family.endsAt(false, access)).isEqualTo(refreshed.plus(access));
        assertThat(family.isLiveAt(refreshed.plus(access).minusNanos(1), false, access)).isTrue();
        assertThat(family.isLiveAt(refreshed.plus(access), false, access)).isFalse();
        assertThat(family.isLiveAt(refreshed.plus(access), true, access)).isTrue();
        assertThat(family.isLiveAt(created.plus(Duration.ofDays(30)), true, access)).isFalse();

        OAuthTokenFamily nearEnd = new OAuthTokenFamily("fam-near", "cid-1", author, "https://mcp.example.test/mcp",
                "mcp:tools", "passkey:owner", created, created.plus(Duration.ofDays(30)).minusSeconds(60),
                created.plus(Duration.ofDays(30)), null, null, null);
        assertThat(nearEnd.endsAt(false, access)).as("never after the expiry").isEqualTo(created.plus(Duration.ofDays(30)));
        OAuthTokenFamily exact = new OAuthTokenFamily("fam-exact", "cid-1", author, "https://mcp.example.test/mcp",
                "mcp:tools", "passkey:owner", created, created, created.plus(access), null, null, null);
        assertThat(exact.endsAt(false, access)).isEqualTo(created.plus(access));

        OAuthTokenFamily revoked = new OAuthTokenFamily("fam-gone", "cid-1", author, "https://mcp.example.test/mcp",
                "mcp:tools", "passkey:owner", created, refreshed, created.plus(Duration.ofDays(30)), refreshed,
                "passkey:owner", OAuthRevocationReason.TOKEN_REVOKED);
        assertThat(revoked.isLiveAt(refreshed.plusSeconds(1), true, access)).isFalse();
        assertThatThrownBy(() -> family.endsAt(true, null)).isInstanceOf(NullPointerException.class)
                .hasMessage("accessTokenTtl");
        assertThatThrownBy(() -> family.isLiveAt(null, true, access)).isInstanceOf(NullPointerException.class)
                .hasMessage("now");
    }
}
