// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.application.oauth.OAuthAdminService;
import org.veridger.application.oauth.OAuthAdminService.ManualClientCommand;
import org.veridger.application.oauth.OAuthConsentService;
import org.veridger.application.oauth.OAuthConsentService.ApproveCommand;
import org.veridger.application.oauth.OAuthConsentService.AuthorizeQuery;
import org.veridger.application.oauth.OAuthPruneService;
import org.veridger.application.oauth.OAuthPruner;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.rule.OAuthClientAuthMethod;
import org.veridger.domain.value.OwnerIdentity;

/**
 * The two OAuth durations that are not free settings: the lifetime of an authorization code, fixed in the consent
 * service, and the shortest cleanup retention, which is the bound that the setting of the MCP server checks too.
 */
@LedgerServiceTest
class OAuthSettingsBoundsTest {

    private static final OwnerIdentity OWNER = OwnerIdentity.of("passkey:owner");
    private static final String RESOURCE_URI = "https://mcp.example.test/mcp";

    @Test
    @DisplayName("OAS-17: an approved authorization request stores a code that expires exactly 120 seconds after it was issued")
    void authorizationCodeLivesTwoMinutes(Scenario s) throws Exception {
        OAuthAdminService admin = s.bean(OAuthAdminService.class);
        OAuthConsentService consent = s.bean(OAuthConsentService.class);
        String redirect = "https://client.example.test/cb";
        String clientId = admin.registerManualClient(new ManualClientCommand("Lifetime " + UUID.randomUUID(),
                List.of(redirect), OAuthClientAuthMethod.NONE), OWNER).client().clientId();
        byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest("lifetime-verifier-0123456789-0123456789-abcdef".getBytes(StandardCharsets.US_ASCII));
        String challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(digest);

        consent.approve(new ApproveCommand(new AuthorizeQuery(clientId, redirect, "code", "st", challenge, "S256",
                null, null, RESOURCE_URI), null, List.of(), null), OWNER);

        List<Duration> lifetimes = s.ctx().jdbc()
                .sql("SELECT issued_at, expires_at FROM oauth_auth_code WHERE client_id = :client")
                .param("client", clientId)
                .query((rs, _) -> {
                    Instant issued = Objects.requireNonNull(UtcTime.read(rs, "issued_at"));
                    Instant expires = Objects.requireNonNull(UtcTime.read(rs, "expires_at"));
                    return Duration.between(issued, expires);
                })
                .list();
        assertThat(lifetimes).containsExactly(Duration.ofSeconds(120));
        assertThat(OAuthConsentService.AUTH_CODE_TTL).isEqualTo(Duration.ofSeconds(120));
    }

    @Test
    @DisplayName("OAS-18: the cleanup runs with a retention of exactly 15 minutes and refuses one a nanosecond shorter, the bound the setting is checked against")
    void cleanupRunsFromItsMinimumRetention(Scenario s) {
        OAuthPruner pruner = s.bean(OAuthPruner.class);

        OAuthPruner.Run run = pruner.prune(OAuthPruneService.MIN_RETENTION);
        assertThat(run.capped()).isFalse();
        assertThatThrownBy(() -> pruner.prune(OAuthPruneService.MIN_RETENTION.minusNanos(1)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("retention must be at least " + OAuthPruneService.MIN_RETENTION);
        assertThatThrownBy(() -> pruner.prune(null)).isInstanceOf(IllegalArgumentException.class)
                .hasMessage("retention must be at least " + OAuthPruneService.MIN_RETENTION);
        assertThatThrownBy(() -> pruner.prune(OAuthPruneService.MIN_RETENTION, 0, 1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("batchSize and maxBatches must be at least 1");
        assertThatThrownBy(() -> pruner.prune(OAuthPruneService.MIN_RETENTION, 1, 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("batchSize and maxBatches must be at least 1");
    }
}
