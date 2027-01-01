// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.oauth.OAuthTokenService;
import org.veridger.application.oauth.OAuthTokenService.AuthenticatedOAuthCaller;
import org.veridger.application.oauth.OAuthTokenService.TokenOutcome;
import org.veridger.application.support.LedgerAppContext;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.TestClock;
import org.veridger.database.repository.OAuthTokenRepository;
import org.veridger.testplatform.database.StoredRows;

/**
 * MSC-04: a connection lives only as long as it can still authenticate. Without a refresh token (no
 * {@code offline_access}) that is the lifetime of its access token, so its token family stops being live, for the
 * listening streams that the MCP server checks with {@link OAuthTokenService#isFamilyLive}, when that token expires; a
 * refresh that narrows {@code offline_access} away ends it with the access token that refresh issues. A connection with
 * a refresh token keeps the refresh-token lifetime.
 */
@VeridgerKind("INT")
@LedgerServiceTest
@ResourceLock(value = StoredRows.OAUTH, mode = ResourceAccessMode.READ)
class OAuthConnectionLifetimeTest {

    private static final String REDIRECT = "https://client.example.test/cb";
    private static final Duration ACCESS = Duration.ofMinutes(15);
    private static final Duration REFRESH = Duration.ofDays(30);

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8416")
    @Test
    @DisplayName("MSC-04: a connection without offline_access ends when its access token expires: the family is live and the token authenticates until then, neither after")
    void withoutOfflineAccessTheConnectionEndsWithItsAccessToken(LedgerAppContext ctx, @TempDir Path keys) {
        OAuthFlows.installKey(ctx, keys);
        OAuthTokenService tokens = ctx.bean(OAuthTokenService.class);
        TestClock clock = ctx.clock();
        Instant issuedAt = clock.instant();
        TokenOutcome.Issued issued = OAuthFlows.issued(ctx, REDIRECT, "mcp:tools");
        assertThat(issued.refreshToken()).isNull();
        String family = familyOf(tokens, issued);

        assertThat(familyExpiry(ctx, family)).isEqualTo(issuedAt.plus(ACCESS));
        clock.set(issuedAt.plus(ACCESS).minusSeconds(1));
        assertThat(tokens.isFamilyLive(family, ACCESS)).as("one second before the access token expires").isTrue();
        assertThat(authenticate(tokens, issued)).isTrue();

        clock.set(issuedAt.plus(ACCESS));
        assertThat(tokens.isFamilyLive(family, ACCESS)).as("when the access token expires").isFalse();
        assertThat(authenticate(tokens, issued)).isFalse();
        clock.set(issuedAt.plus(Duration.ofDays(29)));
        assertThat(tokens.isFamilyLive(family, ACCESS)).as("within the refresh-token lifetime").isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8417")
    @Test
    @DisplayName("MSC-04: a connection with offline_access stays live after its access token expires, until the refresh-token lifetime")
    void withOfflineAccessTheConnectionKeepsTheRefreshLifetime(LedgerAppContext ctx, @TempDir Path keys) {
        OAuthFlows.installKey(ctx, keys);
        OAuthTokenService tokens = ctx.bean(OAuthTokenService.class);
        TestClock clock = ctx.clock();
        Instant issuedAt = clock.instant();
        TokenOutcome.Issued issued = OAuthFlows.issued(ctx, REDIRECT, null);
        assertThat(issued.refreshToken()).isNotBlank();
        String family = familyOf(tokens, issued);

        assertThat(familyExpiry(ctx, family)).isEqualTo(issuedAt.plus(REFRESH));
        clock.set(issuedAt.plus(ACCESS));
        assertThat(tokens.isFamilyLive(family, ACCESS)).as("after the access token expired, while it can refresh").isTrue();
        clock.set(issuedAt.plus(REFRESH));
        assertThat(tokens.isFamilyLive(family, ACCESS)).as("at the refresh-token lifetime").isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8418")
    @Test
    @DisplayName("MSC-04: a refresh that narrows offline_access away ends the connection with the access token it issues; a refresh that keeps it does not shorten it")
    void aRefreshWithoutOfflineAccessEndsTheConnectionWithItsAccessToken(LedgerAppContext ctx, @TempDir Path keys) {
        OAuthTokenService tokens = ctx.bean(OAuthTokenService.class);
        TestClock clock = ctx.clock();
        Instant issuedAt = clock.instant();
        OAuthFlows.Connection first = OAuthFlows.connected(ctx, keys, REDIRECT);
        String clientId = first.clientId();
        String family = first.familyId();

        Instant keptAt = issuedAt.plus(Duration.ofMinutes(10));
        clock.set(keptAt);
        TokenOutcome.Issued kept = (TokenOutcome.Issued) OAuthFlows.refresh(ctx, clientId,
                Objects.requireNonNull(first.issued().refreshToken()), null);
        assertThat(kept.refreshToken()).isNotBlank();
        assertThat(familyExpiry(ctx, family)).as("a refresh that keeps offline_access").isEqualTo(issuedAt.plus(REFRESH));

        Instant narrowedAt = issuedAt.plus(Duration.ofHours(2));
        clock.set(narrowedAt);
        TokenOutcome.Issued narrowed = (TokenOutcome.Issued) OAuthFlows.refresh(ctx, clientId, kept.refreshToken(),
                "mcp:tools");
        assertThat(narrowed.refreshToken()).isNull();
        assertThat(familyExpiry(ctx, family)).isEqualTo(narrowedAt.plus(ACCESS));

        clock.set(narrowedAt.plus(ACCESS).minusSeconds(1));
        assertThat(tokens.isFamilyLive(family, ACCESS)).as("before the narrowed access token expires").isTrue();
        assertThat(authenticate(tokens, narrowed)).isTrue();
        clock.set(narrowedAt.plus(ACCESS));
        assertThat(tokens.isFamilyLive(family, ACCESS)).as("when the narrowed access token expires").isFalse();
        assertThat(authenticate(tokens, narrowed)).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8419")
    @Test
    @DisplayName("MSC-04: a refresh that narrows offline_access away near the end of the connection does not extend it")
    void aNarrowingRefreshNearTheEndDoesNotExtendTheConnection(LedgerAppContext ctx, @TempDir Path keys) {
        OAuthTokenService tokens = ctx.bean(OAuthTokenService.class);
        TestClock clock = ctx.clock();
        Instant issuedAt = clock.instant();
        OAuthFlows.Connection first = OAuthFlows.connected(ctx, keys, REDIRECT);
        String family = first.familyId();

        clock.set(issuedAt.plus(REFRESH).minus(Duration.ofMinutes(5)));
        TokenOutcome.Issued narrowed = (TokenOutcome.Issued) OAuthFlows.refresh(ctx, first.clientId(),
                Objects.requireNonNull(first.issued().refreshToken()), "mcp:tools");
        assertThat(narrowed.refreshToken()).isNull();
        assertThat(familyExpiry(ctx, family)).isEqualTo(issuedAt.plus(REFRESH));
        clock.set(issuedAt.plus(REFRESH));
        assertThat(tokens.isFamilyLive(family, ACCESS)).isFalse();
    }

    private static String familyOf(OAuthTokenService tokens, TokenOutcome.Issued issued) {
        return tokens.authenticateAccessToken(issued.accessToken(), OAuthFlows.ISSUER, OAuthFlows.RESOURCE_URI)
                .map(AuthenticatedOAuthCaller::familyId).orElseThrow();
    }

    private static boolean authenticate(OAuthTokenService tokens, TokenOutcome.Issued issued) {
        return tokens.authenticateAccessToken(issued.accessToken(), OAuthFlows.ISSUER, OAuthFlows.RESOURCE_URI)
                .isPresent();
    }

    private static Instant familyExpiry(LedgerAppContext ctx, String family) {
        return ctx.bean(OAuthTokenRepository.class).findFamily(family).orElseThrow().expiresAt();
    }
}
