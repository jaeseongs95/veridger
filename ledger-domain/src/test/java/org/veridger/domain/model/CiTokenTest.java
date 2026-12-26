// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.validation.SelfConsistent;
import org.veridger.domain.value.AuthorId;

/** The CI tokens and their exchange tokens. */
@VeridgerKind("UNIT")
class CiTokenTest {

    private static final Instant T0 = Instant.parse("2026-12-10T10:00:00Z");

    private static final Instant T_EXP = T0.plusSeconds(3600);

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2089")
    @DisplayName("CiToken enforces expiry and revocation boundaries for isRevoked, isExpired, and isLive")
    void ciTokenBoundaries() {
        CiToken live = new CiToken("ct_1", "DEMO", "ms_1", "nightly", "vdu_12345678", "hash", CiToken.UPLOAD_SCOPE,
                "passkey:owner", T0, T_EXP, null, null, null);
        assertThat(live.isRevoked()).isFalse();
        assertThat(live.isExpired(T_EXP.minusSeconds(1))).isFalse();
        assertThat(live.isExpired(T_EXP)).isTrue();
        assertThat(live.isExpired(T_EXP.plusSeconds(1))).isTrue();
        assertThat(live.isLive(T_EXP.minusSeconds(1))).isTrue();
        assertThat(live.isLive(T_EXP)).isFalse();
        assertThat(live.authorId()).isEqualTo(AuthorId.of("ci:ct_1"));

        CiToken revoked = new CiToken("ct_2", "DEMO", null, "revoked", "vdu_87654321", "hash2", CiToken.UPLOAD_SCOPE,
                "passkey:owner", T0, T_EXP, null, T0.plusSeconds(60), "passkey:owner");
        assertThat(revoked.isRevoked()).isTrue();
        assertThat(revoked.isLive(T0.plusSeconds(10))).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7964")
    @Test
    @DisplayName("a token or a consent that would end when it begins is told that its end must be after its beginning")
    void anEndThatIsNotAfterTheBeginning() {
        List<SelfConsistent> ended = List.of(
                new CiToken("ct_1", "DEMO", null, "nightly", "vdu_12345678", "hash", CiToken.UPLOAD_SCOPE, "passkey:owner", T0, T0,
                        null, null, null),
                new CiExchangeToken("cx_1", "tp_1", "DEMO", "h1", CiExchangeToken.UPLOAD_ONLY, "repo:acme/app", null, null, T0, T0,
                        null),
                new OAuthPendingConsent("c1", "client", "user:owner", "http://127.0.0.1/cb", null, "challenge",
                        "https://mcp.example/mcp", "mcp:tools", T0, T0, null));

        assertThat(ended).allSatisfy(row -> assertThat(row.inconsistencies()).containsExactly(
                new ValidationIssue("expires_at", ValidationReason.MUST_BE_AFTER, List.of("created_at"), List.of())));
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2087")
    @DisplayName("CiExchangeToken enforces expiry, revocation, and upload-vs-sync scope boundaries")
    void ciExchangeTokenBoundaries() {
        CiExchangeToken liveSync = new CiExchangeToken("cx_1", "tp_1", "DEMO", "h1", CiExchangeToken.UPLOAD_AND_SYNC,
                "repo:acme/app", "refs/heads/main", "abc123", T0, T_EXP, null);
        assertThat(liveSync.isLive(T_EXP.minusSeconds(1))).isTrue();
        assertThat(liveSync.isLive(T_EXP)).isFalse();
        assertThat(liveSync.allowsSync()).isTrue();
        assertThat(liveSync.authorId()).isEqualTo(AuthorId.of("ci-oidc:tp_1"));

        CiExchangeToken revokedUpload = new CiExchangeToken("cx_2", "tp_1", "DEMO", "h2", CiExchangeToken.UPLOAD_ONLY,
                "repo:acme/app", null, null, T0, T_EXP, T0.plusSeconds(10));
        assertThat(revokedUpload.isLive(T0.plusSeconds(5))).isFalse();
        assertThat(revokedUpload.allowsSync()).isFalse();
    }
}
