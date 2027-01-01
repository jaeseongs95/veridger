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
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.oauth.OAuthAdminService;
import org.veridger.application.oauth.OAuthAdminService.ManualClientCommand;
import org.veridger.application.oauth.OAuthConsentService;
import org.veridger.application.oauth.OAuthConsentService.ApproveCommand;
import org.veridger.application.oauth.OAuthConsentService.AuthorizeQuery;
import org.veridger.application.oauth.OAuthPruneService;
import org.veridger.application.oauth.OAuthPruner;
import org.veridger.application.oauth.OAuthSettingService;
import org.veridger.application.oauth.OAuthSettingService.UpdateSettingCommand;
import org.veridger.application.oauth.OAuthSettingService.YamlCeiling;
import org.veridger.application.oauth.OAuthTokenPolicyService;
import org.veridger.application.oauth.OAuthTokenPolicyService.StoredTokenPolicy;
import org.veridger.application.support.Expect;
import org.veridger.application.support.LedgerAppContext;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.OAuthClientAuthMethod;
import org.veridger.domain.rule.OAuthOperationalState;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.testplatform.database.StoredRows;

/**
 * The two OAuth durations that are not free settings: the lifetime of an authorization code, fixed in the consent
 * service, and the shortest cleanup retention, which is the bound that the setting of the MCP server checks too.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class OAuthSettingsBoundsTest {

    private static final OwnerIdentity OWNER = OwnerIdentity.of("passkey:owner");
    private static final String RESOURCE_URI = "https://mcp.example.test/mcp";

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8449")
    @ResourceLock(value = StoredRows.OAUTH, mode = ResourceAccessMode.READ)
    @Test
    @DisplayName("OAS-17: an approved authorization request stores a code that expires exactly 120 seconds after it was issued")
    void authorizationCodeLivesTwoMinutes(LedgerAppContext ctx) throws Exception {
        OAuthAdminService admin = ctx.bean(OAuthAdminService.class);
        OAuthConsentService consent = ctx.bean(OAuthConsentService.class);
        String redirect = "https://client.example.test/cb";
        String clientId = admin.registerManualClient(new ManualClientCommand("Lifetime " + UUID.randomUUID(),
                List.of(redirect), OAuthClientAuthMethod.NONE), OWNER).client().clientId();
        byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest("lifetime-verifier-0123456789-0123456789-abcdef".getBytes(StandardCharsets.US_ASCII));
        String challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(digest);

        consent.approve(new ApproveCommand(new AuthorizeQuery(clientId, redirect, "code", "st", challenge, "S256",
                null, null, RESOURCE_URI), null, List.of(), null), OWNER);

        List<Duration> lifetimes = ctx.jdbc()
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

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8450")
    @ResourceLock(value = StoredRows.OAUTH, mode = ResourceAccessMode.READ_WRITE)
    @Test
    @DisplayName("OAS-18: the cleanup runs with a retention of exactly 15 minutes and refuses one a nanosecond shorter, the bound the setting is checked against")
    void cleanupRunsFromItsMinimumRetention(LedgerAppContext ctx) {
        OAuthPruner pruner = ctx.bean(OAuthPruner.class);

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

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9889")
    @ResourceLock(value = StoredRows.OAUTH, mode = ResourceAccessMode.READ_WRITE)
    @Test
    @DisplayName("a token policy outside its bounds, or whose refresh token does not outlive the access token, is refused with the form field and stores nothing")
    void tokenLifetimesHaveBounds(LedgerAppContext ctx) {
        OAuthTokenPolicyService policy = ctx.bean(OAuthTokenPolicyService.class);
        try {
            StoredTokenPolicy before = policy.updatePolicy("2h", "14d", policy.currentStoredPolicy().shown(), OWNER);

            assertThat(refusal(() -> policy.updatePolicy("30s", "30d", policy.currentStoredPolicy().shown(), OWNER)))
                    .isEqualTo(new ValidationIssue("accessTokenTtl", ValidationReason.OUT_OF_RANGE, List.of("1m", "1d")));
            assertThat(refusal(() -> policy.updatePolicy("25h", "30d", policy.currentStoredPolicy().shown(), OWNER)).path()).isEqualTo("accessTokenTtl");
            assertThat(refusal(() -> policy.updatePolicy("15m", "4m", policy.currentStoredPolicy().shown(), OWNER)))
                    .isEqualTo(new ValidationIssue("refreshTokenTtl", ValidationReason.OUT_OF_RANGE, List.of("5m", "365d")));
            assertThat(refusal(() -> policy.updatePolicy("15m", "366d", policy.currentStoredPolicy().shown(), OWNER)).reason()).isEqualTo(ValidationReason.OUT_OF_RANGE);
            assertThat(refusal(() -> policy.updatePolicy("6h", "6h", policy.currentStoredPolicy().shown(), OWNER)))
                    .isEqualTo(new ValidationIssue("refreshTokenTtl", ValidationReason.MUST_EXCEED, List.of("6h")));
            assertThat(policy.currentStoredPolicy().accessTokenTtl()).isEqualTo(before.accessTokenTtl());
            assertThat(policy.resetPolicy(policy.currentStoredPolicy().shown(), OWNER).overridden()).isFalse();
        } finally {
            policy.resetPolicy(policy.currentStoredPolicy().shown(), OWNER);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9890")
    @ResourceLock(value = StoredRows.OAUTH, mode = ResourceAccessMode.READ_WRITE)
    @Test
    @DisplayName("the retention of the cleanup has no upper limit but the one of local.yaml: more than a year is stored; a time that the column cannot hold is refused")
    void retentionMayBeLongerThanAYear(LedgerAppContext ctx) {
        OAuthSettingService settings = ctx.bean(OAuthSettingService.class);
        YamlCeiling ceiling = new YamlCeiling(true, true, 100, Duration.ofDays(36_500));

        try {
            assertThat(settings.update(new UpdateSettingCommand(OAuthOperationalState.ON, null, null, "366d", null), OAuthSettingService.shown(settings.readStored()), ceiling, OWNER, () -> { })
                    .pruneRetentionSec()).isEqualTo(31_622_400);
            ValidationIssue tooLong = refusal(() -> settings.update(new UpdateSettingCommand(OAuthOperationalState.ON, null, null,
                    "30000d", null), OAuthSettingService.shown(settings.readStored()), ceiling, OWNER, () -> { }));
            assertThat(tooLong.path()).isEqualTo("prune_retention");
            assertThat(tooLong.reason()).isEqualTo(ValidationReason.OUT_OF_RANGE);
        } finally {
            settings.update(new UpdateSettingCommand(OAuthOperationalState.ON, null, null, null, null), OAuthSettingService.shown(settings.readStored()), ceiling, OWNER, () -> { });
        }
    }

    private static ValidationIssue refusal(ThrowingCallable call) {
        return Expect.firstIssue(Expect.failure(call, ValidationCode.VALIDATION_FAILED));
    }
}
