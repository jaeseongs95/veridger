// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.AdminSessionRepository;
import org.veridger.database.repository.AdminSessionRepository.FamilyRow;
import org.veridger.database.repository.CiExchangeTokenRepository;
import org.veridger.database.repository.CiTokenRepository;
import org.veridger.database.repository.Counter;
import org.veridger.database.repository.GrantStateRepository;
import org.veridger.database.repository.HostKeyRepository;
import org.veridger.database.repository.HostKeyStateRepository;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.OAuthClientRepository;
import org.veridger.database.repository.OAuthClientRepository.ClientRow;
import org.veridger.database.repository.OAuthTokenRepository;
import org.veridger.database.repository.OidcTrustRepository;
import org.veridger.database.repository.OidcTrustRepository.PolicyRow;
import org.veridger.database.repository.SessionGrantRepository;
import org.veridger.database.repository.SessionKeyRepository;
import org.veridger.database.repository.SessionKeyStateRepository;
import org.veridger.database.repository.SessionTokenRepository;
import org.veridger.database.repository.SessionTokenStateRepository;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.Seed;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.model.CiExchangeToken;
import org.veridger.domain.model.CiToken;
import org.veridger.domain.model.HostKey;
import org.veridger.domain.model.OAuthTokenFamily;
import org.veridger.domain.model.SessionGrant;
import org.veridger.domain.model.SessionPublicKey;
import org.veridger.domain.model.SessionToken;
import org.veridger.domain.rule.AdminSessionRevocationReason;
import org.veridger.domain.rule.AdminSignInMethod;
import org.veridger.domain.rule.OAuthClientAuthMethod;
import org.veridger.domain.rule.OAuthRegistrationKind;
import org.veridger.domain.rule.OAuthRevocationReason;
import org.veridger.domain.rule.OidcTrustState;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.JsonDocument;
import org.veridger.domain.value.Sha256;

/**
 * Every statement that revokes a row, run after the clock was set back behind the time the row began: the row is revoked, at the
 * time it began. The same of a signing key that is retired is in {@link OAuthRepositoryTest}.
 */
@VeridgerKind("INT")
@DatabaseTest
class EndTimeTest {

    private static final Instant BEGAN = Instant.parse("2026-12-10T10:00:00Z");
    private static final Instant EXPIRES = BEGAN.plusSeconds(3600);
    private static final JsonDocument REDIRECTS = JsonDocument.of("[\"http://127.0.0.1:8080/cb\"]");

    /** Inserts a row that begins at {@link #BEGAN} and answers its key. */
    @FunctionalInterface
    private interface Begin {
        Object insert(LedgerTestContext ctx);
    }

    /** Revokes the row of the key at a time, through its repository. */
    @FunctionalInterface
    private interface End {
        void revoke(LedgerTestContext ctx, Object key, Instant at);
    }

    /** The statement that reads the end of the row of {@code :key}. */
    @FunctionalInterface
    private interface Read {
        JdbcClient.StatementSpec from(JdbcClient jdbc);
    }

    private record Revocation(String table, Read read, Begin begin, End end) {
        @Override
        public String toString() {
            return table;
        }
    }

    static Stream<Revocation> revocations() {
        return Stream.of(
                new Revocation("admin_session_family",
                        jdbc -> jdbc.sql("SELECT revoked_at FROM admin_session_family WHERE family_id = :key"), EndTimeTest::adminSession,
                        (ctx, key, at) -> ctx.bean(AdminSessionRepository.class).revokeFamily((String) key, at, "owner",
                                AdminSessionRevocationReason.LOGOUT)),
                new Revocation("session_grant",
                        jdbc -> jdbc.sql("SELECT revoked_at FROM session_grant WHERE id = :key"), EndTimeTest::grant,
                        (ctx, key, at) -> ctx.bean(GrantStateRepository.class).revoke((Long) key, at)),
                new Revocation("session_token",
                        jdbc -> jdbc.sql("SELECT revoked_at FROM session_token WHERE id = :key"), EndTimeTest::sessionToken,
                        (ctx, key, at) -> ctx.bean(SessionTokenStateRepository.class).revoke((Long) key, at)),
                new Revocation("session_key",
                        jdbc -> jdbc.sql("SELECT revoked_at FROM session_key WHERE id = :key"), EndTimeTest::sessionKey,
                        (ctx, key, at) -> ctx.bean(SessionKeyStateRepository.class).close((Long) key, at)),
                new Revocation("host_key",
                        jdbc -> jdbc.sql("SELECT revoked_at FROM host_key WHERE id = :key"), EndTimeTest::hostKey,
                        (ctx, key, at) -> ctx.bean(HostKeyStateRepository.class).close((Long) key, at)),
                new Revocation("oauth_client",
                        jdbc -> jdbc.sql("SELECT revoked_at FROM oauth_client WHERE client_id = :key"), EndTimeTest::client,
                        (ctx, key, at) -> ctx.bean(OAuthClientRepository.class).revoke((String) key, at, "owner")),
                new Revocation("oauth_token_family",
                        jdbc -> jdbc.sql("SELECT revoked_at FROM oauth_token_family WHERE family_id = :key"), EndTimeTest::tokenFamily,
                        (ctx, key, at) -> ctx.bean(OAuthTokenRepository.class).revokeFamily((String) key, at, "owner",
                                OAuthRevocationReason.OWNER_REVOKED)),
                new Revocation("test_ci_token",
                        jdbc -> jdbc.sql("SELECT revoked_at FROM test_ci_token WHERE id = :key"), EndTimeTest::ciToken,
                        (ctx, key, at) -> ctx.bean(CiTokenRepository.class).revoke((String) key, at, "owner")),
                new Revocation("test_ci_exchange",
                        jdbc -> jdbc.sql("SELECT revoked_at FROM test_ci_exchange WHERE trust_id = :key"), EndTimeTest::exchangeToken,
                        (ctx, key, at) -> ctx.bean(CiExchangeTokenRepository.class).revokeByTrustId((String) key, at)));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10257")
    @ParameterizedTest
    @MethodSource("revocations")
    @DisplayName("a row that is revoked after the clock was set back is revoked, at the time it began")
    void aRowIsRevokedAlthoughTheClockWentBack(Revocation revocation, LedgerTestContext ctx) {
        Object key = ctx.tx(() -> revocation.begin().insert(ctx));

        ctx.txVoid(() -> revocation.end().revoke(ctx, key, BEGAN.minusSeconds(1)));

        assertThat(revocation.read().from(ctx.jdbc()).param("key", key)
                .query((rs, _) -> UtcTime.readPresent(rs, "revoked_at")).single()).isEqualTo(BEGAN);
    }

    private static String unique() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    private static AuthorId author() {
        return AuthorId.of("claude:e" + unique().substring(0, 10));
    }

    private static String adminSession(LedgerTestContext ctx) {
        String family = UUID.randomUUID().toString();
        ctx.bean(AdminSessionRepository.class).insertFamily(new FamilyRow(family, "passkey:owner", "owner",
                AdminSignInMethod.PASSKEY, null, "Chrome / Windows", Sha256.ofText("Chrome / Windows").hex(), BEGAN, BEGAN, EXPIRES,
                null, null, null));
        return family;
    }

    private static long grant(LedgerTestContext ctx) {
        long id = ctx.bean(IdAllocator.class).next(Counter.SESSION_GRANT);
        ctx.bean(SessionGrantRepository.class).insert(SessionGrant.issue(id, author(), new Seed(ctx).project().id(), Scope.READ,
                AuthorId.OWNER, BEGAN, null, null));
        return id;
    }

    private static long sessionToken(LedgerTestContext ctx) {
        long id = ctx.bean(IdAllocator.class).next(Counter.SESSION_TOKEN);
        ctx.bean(SessionTokenRepository.class).insert(SessionToken.issue(id, author(), Sha256.ofText(unique()).hex(), "vt_ended",
                AuthorId.OWNER, BEGAN, null, null));
        return id;
    }

    private static long sessionKey(LedgerTestContext ctx) {
        long id = ctx.bean(IdAllocator.class).next(Counter.SESSION_KEY);
        String fingerprint = Sha256.ofText(unique()).hex();
        ctx.bean(SessionKeyRepository.class).insert(SessionPublicKey.register(id, author(), "MCow" + fingerprint.substring(0, 40),
                fingerprint, AuthorId.OWNER, BEGAN, null));
        return id;
    }

    private static long hostKey(LedgerTestContext ctx) {
        long id = ctx.bean(IdAllocator.class).next(Counter.HOST_KEY);
        String fingerprint = Sha256.ofText(unique()).hex();
        ctx.bean(HostKeyRepository.class).insert(HostKey.register(id, "pc-" + unique().substring(0, 12),
                "MCow" + fingerprint.substring(0, 40), fingerprint, "cli:owner", BEGAN, null));
        return id;
    }

    private static String client(LedgerTestContext ctx) {
        String id = "oc_" + unique().substring(0, 12);
        ctx.bean(OAuthClientRepository.class).insert(new ClientRow(id, null, "Ended", REDIRECTS, OAuthRegistrationKind.MANUAL,
                OAuthClientAuthMethod.NONE, BEGAN, "owner", null, null));
        return id;
    }

    private static String tokenFamily(LedgerTestContext ctx) {
        String family = UUID.randomUUID().toString();
        ctx.bean(OAuthTokenRepository.class).insertFamily(new OAuthTokenFamily(family, client(ctx),
                AuthorId.of("oauth:e" + unique().substring(0, 10)), "owner", "https://mcp.example/mcp", "mcp:tools", BEGAN, BEGAN,
                EXPIRES, null, null, null));
        return family;
    }

    private static String ciToken(LedgerTestContext ctx) {
        String id = "ct_" + unique().substring(0, 12);
        ctx.bean(CiTokenRepository.class).insert(new CiToken(id, new Seed(ctx).project().id().value(), null, "nightly",
                "vdu_12345678", Sha256.ofText(id).hex(), CiToken.UPLOAD_SCOPE, "owner", BEGAN, EXPIRES, null, null, null));
        return id;
    }

    /** An exchange token is revoked with the trust policy that it was minted from: the key is the one of the policy. */
    private static String exchangeToken(LedgerTestContext ctx) {
        String project = new Seed(ctx).project().id().value();
        String trust = "tp_" + unique().substring(0, 12);
        ctx.bean(OidcTrustRepository.class).insert(new PolicyRow(trust, project, "Main CI", "https://idp.example/" + trust,
                "veridger:demo", "repo:acme/*", JsonDocument.of("[]"), 0, 0, "ref", "sha", OidcTrustState.ACTIVE, 0L, "owner", BEGAN,
                "owner", BEGAN));
        String id = "cx_" + unique().substring(0, 12);
        ctx.bean(CiExchangeTokenRepository.class).insert(new CiExchangeToken(id, trust, project, Sha256.ofText(id).hex(),
                CiExchangeToken.UPLOAD_ONLY, "repo:acme/app", null, null, BEGAN, EXPIRES, null));
        return trust;
    }
}
