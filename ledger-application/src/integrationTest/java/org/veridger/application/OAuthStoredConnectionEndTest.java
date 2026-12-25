// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.oauth.OAuthAdminService;
import org.veridger.application.oauth.OAuthPruner;
import org.veridger.application.oauth.OAuthTokenService;
import org.veridger.application.support.LedgerAppContext;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.TestClock;
import org.veridger.database.repository.OAuthTokenRepository;
import org.veridger.domain.model.OAuthRefreshToken;
import org.veridger.domain.model.OAuthTokenFamily;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.Sha256;

/**
 * MSC-09: a connection may be stored with the refresh-token lifetime as its expiry and still hold no unused refresh token.
 * An earlier version stored a connection without {@code offline_access} so, and one whose refresh narrowed it away. Such a
 * connection ends when the last access token issued for it expires ({@code refreshed_at + access-token-ttl}): the family
 * check of the listening streams says so at once. The cleanup run stores that end as its expiry, so the connection lists
 * (which read the expiry) agree. A connection with an unused refresh token keeps its expiry.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class OAuthStoredConnectionEndTest {

    private static final String REDIRECT = "https://client.example.test/cb";
    private static final Duration ACCESS = Duration.ofMinutes(15);
    private static final Duration REFRESH = Duration.ofDays(30);

    private record Stored(String withoutRefresh, String rotatedOnly, String refreshable, Instant refreshedAt) {
    }

    /** Three connections of one client, last issued an hour after the clock's start, all expiring after 30 days. */
    private static Stored store(LedgerAppContext ctx) {
        TestClock clock = ctx.clock();
        Instant created = clock.instant();
        Instant refreshed = created.plus(Duration.ofHours(1));
        String clientId = OAuthFlows.publicClient(ctx, REDIRECT);
        OAuthTokenRepository tokens = ctx.bean(OAuthTokenRepository.class);
        Stored stored = new Stored(UUID.randomUUID().toString(), UUID.randomUUID().toString(),
                UUID.randomUUID().toString(), refreshed);
        for (String familyId : new String[] {stored.withoutRefresh(), stored.rotatedOnly(), stored.refreshable()}) {
            ctx.txVoid(() -> tokens.insertFamily(new OAuthTokenFamily(familyId, clientId,
                    AuthorId.of("oauth:stored-" + familyId.substring(0, 8)), OAuthFlows.RESOURCE_URI,
                    familyId.equals(stored.withoutRefresh()) ? "mcp:tools" : "mcp:tools offline_access",
                    "passkey:owner", created, refreshed, created.plus(REFRESH), null, null, null)));
        }
        ctx.txVoid(() -> tokens.insertRefreshToken(new OAuthRefreshToken(Sha256.ofText("rotated-" + UUID.randomUUID()).hex(),
                stored.rotatedOnly(), created, refreshed)));
        ctx.txVoid(() -> tokens.insertRefreshToken(new OAuthRefreshToken(Sha256.ofText("unused-" + UUID.randomUUID()).hex(),
                stored.refreshable(), refreshed, null)));
        return stored;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8451")
    @Test
    @DisplayName("MSC-09: the family check ends a stored connection without an unused refresh token when its last access token expires; one with an unused refresh token stays live")
    void theFamilyCheckEndsAStoredConnectionWithItsLastAccessToken(LedgerAppContext ctx) {
        Stored stored = store(ctx);
        OAuthTokenService service = ctx.bean(OAuthTokenService.class);
        TestClock clock = ctx.clock();

        clock.set(stored.refreshedAt().plus(ACCESS).minusSeconds(1));
        assertThat(service.isFamilyLive(stored.withoutRefresh(), ACCESS)).isTrue();
        assertThat(service.isFamilyLive(stored.rotatedOnly(), ACCESS)).isTrue();
        assertThat(service.isFamilyLive(stored.refreshable(), ACCESS)).isTrue();

        clock.set(stored.refreshedAt().plus(ACCESS));
        assertThat(service.isFamilyLive(stored.withoutRefresh(), ACCESS)).as("no refresh token").isFalse();
        assertThat(service.isFamilyLive(stored.rotatedOnly(), ACCESS)).as("only a used refresh token").isFalse();
        assertThat(service.isFamilyLive(stored.refreshable(), ACCESS)).as("an unused refresh token").isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8452")
    @Test
    @DisplayName("MSC-09: the cleanup run stores the end of a stored connection without an unused refresh token as its expiry, so the live connection list drops it then; it leaves one with an unused refresh token as it is")
    void theCleanupStoresTheEndAsTheExpiry(LedgerAppContext ctx) {
        Stored stored = store(ctx);
        OAuthPruner pruner = ctx.bean(OAuthPruner.class);
        OAuthTokenRepository tokens = ctx.bean(OAuthTokenRepository.class);
        OAuthAdminService admin = ctx.bean(OAuthAdminService.class);
        TestClock clock = ctx.clock();
        Instant end = stored.refreshedAt().plus(ACCESS);

        clock.set(end.minusSeconds(1));
        assertThat(pruner.endConnectionsWithoutRefreshToken(ACCESS)).isGreaterThanOrEqualTo(2);
        assertThat(tokens.findFamily(stored.withoutRefresh()).orElseThrow().expiresAt()).isEqualTo(end);
        assertThat(tokens.findFamily(stored.rotatedOnly()).orElseThrow().expiresAt()).isEqualTo(end);
        assertThat(tokens.findFamily(stored.refreshable()).orElseThrow().expiresAt())
                .isEqualTo(tokens.findFamily(stored.refreshable()).orElseThrow().createdAt().plus(REFRESH));
        assertThat(admin.listLiveFamilies()).extracting(OAuthTokenFamily::familyId)
                .contains(stored.withoutRefresh(), stored.rotatedOnly(), stored.refreshable());
        assertThat(pruner.endConnectionsWithoutRefreshToken(ACCESS)).as("a second run while they are live ends none again")
                .isZero();
        assertThat(tokens.findFamily(stored.withoutRefresh()).orElseThrow().expiresAt()).isEqualTo(end);

        clock.set(end);
        assertThat(admin.listLiveFamilies()).extracting(OAuthTokenFamily::familyId)
                .doesNotContain(stored.withoutRefresh(), stored.rotatedOnly()).contains(stored.refreshable());
        pruner.endConnectionsWithoutRefreshToken(ACCESS);
        assertThat(tokens.findFamily(stored.withoutRefresh()).orElseThrow().expiresAt()).as("a second run keeps the end")
                .isEqualTo(end);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8453")
    @Test
    @DisplayName("MSC-09: the cleanup run refuses an access-token lifetime that is missing, zero or negative")
    void anAccessTokenLifetimeMustBePositive(LedgerAppContext ctx) {
        OAuthPruner pruner = ctx.bean(OAuthPruner.class);
        for (@Nullable Duration wrong : new @Nullable Duration[] {null, Duration.ZERO, Duration.ofSeconds(-1)}) {
            assertThatThrownBy(() -> pruner.endConnectionsWithoutRefreshToken(wrong))
                    .isInstanceOf(IllegalArgumentException.class).hasMessage("accessTokenTtl must be positive");
        }
    }
}
