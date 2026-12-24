// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.Counter;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.OAuthAuthCodeRepository;
import org.veridger.database.repository.OAuthClientRepository;
import org.veridger.database.repository.OAuthClientRepository.ClientRow;
import org.veridger.database.repository.OAuthSigningKeyRepository;
import org.veridger.database.repository.OAuthTokenRepository;
import org.veridger.database.repository.OAuthTokenRepository.PruneResult;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.model.OAuthAuthCode;
import org.veridger.domain.model.OAuthRefreshToken;
import org.veridger.domain.model.OAuthSigningKey;
import org.veridger.domain.model.OAuthTokenFamily;
import org.veridger.domain.rule.OAuthClientAuthMethod;
import org.veridger.domain.rule.OAuthKeyState;
import org.veridger.domain.rule.OAuthRegistrationKind;
import org.veridger.domain.rule.OAuthRevocationReason;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.JsonDocument;
import org.veridger.domain.value.Sha256;

@VeridgerKind("INT")
@DatabaseTest
class OAuthRepositoryTest {

    private static final Instant START = Instant.parse("2026-12-05T10:00:00Z");

    private LedgerTestContext ctx;
    private OAuthSigningKeyRepository signingKeys;
    private OAuthClientRepository clients;
    private OAuthAuthCodeRepository authCodes;
    private OAuthTokenRepository tokens;
    private IdAllocator ids;

    @BeforeEach
    void setUp(LedgerTestContext context) {
        ctx = context;
        signingKeys = ctx.bean(OAuthSigningKeyRepository.class);
        clients = ctx.bean(OAuthClientRepository.class);
        authCodes = ctx.bean(OAuthAuthCodeRepository.class);
        tokens = ctx.bean(OAuthTokenRepository.class);
        ids = ctx.bean(IdAllocator.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0161")
    @Test
    @DisplayName("OAUTH-DB-01: signing key metadata inserts, lists verifying keys, and transitions state atomically")
    void signingKeyLifecycle() {
        String kid = UUID.randomUUID().toString().replace("-", "");
        OAuthSigningKey active = new OAuthSigningKey(kid, "MCowBQYDK2VwAyEAb2sj2aOS6oB3cJZE5jcZO8BmfMJoX1qwJsXzxaczA1o=",
                OAuthKeyState.ACTIVE, START, null);
        ctx.txVoid(() -> signingKeys.insert(active));

        assertThat(signingKeys.findByKeyId(kid)).contains(active);
        assertThat(signingKeys.findVerifyingOrdered()).extracting(OAuthSigningKey::keyId).contains(kid);

        assertThat(ctx.tx(() -> signingKeys.transitionState(kid, OAuthKeyState.ACTIVE, OAuthKeyState.VERIFY_ONLY, null)))
                .isTrue();
        assertThat(ctx.tx(() -> signingKeys.transitionState(kid, OAuthKeyState.ACTIVE, OAuthKeyState.RETIRED, START)))
                .isFalse();
        assertThat(ctx.tx(() -> signingKeys.transitionState(kid, OAuthKeyState.VERIFY_ONLY, OAuthKeyState.RETIRED,
                START.plusSeconds(60)))).isTrue();
        assertThat(signingKeys.findVerifyingOrdered()).extracting(OAuthSigningKey::keyId).doesNotContain(kid);
        assertThat(signingKeys.findAllOrdered()).extracting(OAuthSigningKey::keyId).contains(kid);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9547")
    @Test
    @DisplayName("a client that is revoked before it was created contradicts itself; one that is revoked at that time does not")
    void aClientIsNotRevokedBeforeItWasCreated() {
        assertThat(revokedClient(START.minusNanos(1000)).inconsistencies()).extracting(ValidationIssue::path)
                .containsExactly("revoked_at");
        assertThat(revokedClient(START).inconsistencies()).isEmpty();
    }

    private static ClientRow revokedClient(Instant revokedAt) {
        return new ClientRow("cid-revoked", null, "Remote MCP", JsonDocument.of("[\"http://127.0.0.1:8080/cb\"]"),
                OAuthRegistrationKind.MANUAL, OAuthClientAuthMethod.NONE, START, "passkey:owner", revokedAt, "passkey:owner");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0158")
    @Test
    @DisplayName("OAUTH-DB-02: OAuth client, handoff-to-code transition, single-use code consumption, rotation, revocation, and pruning")
    void clientCodeAndTokenFamilyLifecycle() {
        String clientId = "cid-" + UUID.randomUUID();
        ClientRow client = new ClientRow(clientId, null, "Remote MCP", JsonDocument.of("[\"http://127.0.0.1:8080/cb\"]"),
                OAuthRegistrationKind.DCR, OAuthClientAuthMethod.NONE, START, "dcr:anonymous", null, null);
        ctx.txVoid(() -> clients.insert(client));
        assertThat(clients.findByClientId(clientId)).contains(client);
        assertThat(clients.findAllOrdered()).extracting(ClientRow::clientId).contains(clientId);

        String handoffHash = Sha256.ofText("handoff-" + UUID.randomUUID()).hex();
        String codeHash = Sha256.ofText("code-" + UUID.randomUUID()).hex();
        AuthorId author = AuthorId.of("oauth:g-" + UUID.randomUUID().toString().substring(0, 8));

        long codeId = ctx.tx(() -> {
            long id = ids.next(Counter.OAUTH_AUTH_CODE);
            authCodes.insertHandoff(new OAuthAuthCode(id, handoffHash, null, clientId, author, "passkey:owner",
                    "http://127.0.0.1:8080/cb", "st-1", "challenge-1", "https://mcp.example.test/mcp", "mcp:tools",
                    START, START.plusSeconds(60), null, START.plusSeconds(120), null, null));
            return id;
        });

        // Wrong owner cannot redeem handoff
        assertThat(ctx.tx(() -> authCodes.issueCodeForHandoff(handoffHash, "passkey:other", codeHash,
                START.plusSeconds(5)))).isFalse();
        // Matching owner redeems handoff once; second attempt fails
        assertThat(ctx.tx(() -> authCodes.issueCodeForHandoff(handoffHash, "passkey:owner", codeHash,
                START.plusSeconds(5)))).isTrue();
        assertThat(ctx.tx(() -> authCodes.issueCodeForHandoff(handoffHash, "passkey:owner", codeHash,
                START.plusSeconds(6)))).isFalse();

        OAuthAuthCode issued = authCodes.findByCodeHash(codeHash).orElseThrow();
        assertThat(issued.id()).isEqualTo(codeId);
        assertThat(issued.handedOffAt()).isEqualTo(START.plusSeconds(5));

        String familyId = UUID.randomUUID().toString();
        String refreshHash1 = Sha256.ofText("rt-1-" + UUID.randomUUID()).hex();
        String refreshHash2 = Sha256.ofText("rt-2-" + UUID.randomUUID()).hex();

        assertThat(ctx.tx(() -> {
            boolean won = authCodes.consumeCode(codeId, codeHash, familyId, START.plusSeconds(10));
            tokens.insertFamily(new OAuthTokenFamily(familyId, clientId, author, "https://mcp.example.test/mcp",
                    "mcp:tools", "passkey:owner", START.plusSeconds(10), START.plusSeconds(10),
                    START.plusSeconds(3600), null, null, null));
            tokens.insertRefreshToken(new OAuthRefreshToken(refreshHash1, familyId, START.plusSeconds(10), null));
            return won;
        })).isTrue();

        // Second code consumption fails and familyId is recorded on the consumed code row
        assertThat(ctx.tx(() -> authCodes.consumeCode(codeId, codeHash, UUID.randomUUID().toString(),
                START.plusSeconds(11)))).isFalse();
        assertThat(authCodes.findByCodeHash(codeHash).orElseThrow().familyId()).isEqualTo(familyId);

        // Rotate refresh token once
        assertThat(ctx.tx(() -> {
            boolean rotated = tokens.markRefreshTokenRotated(refreshHash1, START.plusSeconds(20));
            boolean touched = tokens.touchRefreshedFamily(familyId, START.plusSeconds(20));
            tokens.insertRefreshToken(new OAuthRefreshToken(refreshHash2, familyId, START.plusSeconds(20), null));
            return rotated && touched;
        })).isTrue();
        assertThat(ctx.tx(() -> tokens.markRefreshTokenRotated(refreshHash1, START.plusSeconds(21)))).isFalse();
        assertThat(tokens.findLiveFamilies(START.plusSeconds(30))).extracting(OAuthTokenFamily::familyId)
                .contains(familyId);

        // Client revocation cascades through repository helper
        assertThat(ctx.tx(() -> {
            boolean clientRevoked = clients.revoke(clientId, START.plusSeconds(40), "passkey:owner");
            int famRevoked = tokens.revokeLiveFamiliesForClient(clientId, START.plusSeconds(40), "passkey:owner",
                    OAuthRevocationReason.CLIENT_REVOKED);
            return clientRevoked && famRevoked == 1;
        })).isTrue();

        assertThat(tokens.findFamily(familyId).orElseThrow().revocationReason())
                .isEqualTo(OAuthRevocationReason.CLIENT_REVOKED);

        // Prune expired code and revoked family past retention cutoff
        int prunedCodes = ctx.tx(() -> authCodes.pruneExpired(START.plusSeconds(300), 50));
        PruneResult prunedTokens = ctx.tx(() -> tokens.pruneExpiredAndRevoked(START.plusSeconds(300), 50));
        assertThat(prunedCodes).isGreaterThanOrEqualTo(1);
        assertThat(prunedTokens.deletedFamilies()).isGreaterThanOrEqualTo(1);
        assertThat(prunedTokens.deletedTokens()).isGreaterThanOrEqualTo(2);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9548")
    @Test
    @DisplayName("a signing key that is retired after the clock was set back is retired, at the time it was made")
    void aKeyIsRetiredAlthoughTheClockWentBack() {
        String kid = UUID.randomUUID().toString().replace("-", "");
        ctx.txVoid(() -> signingKeys.insert(new OAuthSigningKey(kid,
                "MCowBQYDK2VwAyEAb2sj2aOS6oB3cJZE5jcZO8BmfMJoX1qwJsXzxaczA1o=", OAuthKeyState.ACTIVE, START, null)));

        assertThat(ctx.tx(() -> signingKeys.transitionState(kid, OAuthKeyState.ACTIVE, OAuthKeyState.VERIFY_ONLY, null)))
                .isTrue();
        assertThat(signingKeys.findByKeyId(kid).orElseThrow().retiredAt()).as("not retired yet").isNull();
        assertThat(ctx.tx(() -> signingKeys.transitionState(kid, OAuthKeyState.VERIFY_ONLY, OAuthKeyState.RETIRED,
                START.minusSeconds(1)))).isTrue();

        assertThat(signingKeys.findByKeyId(kid).orElseThrow().retiredAt()).isEqualTo(START);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9549")
    @Test
    @DisplayName("a client that is revoked after the clock was set back is revoked, at the time it was made")
    void aClientIsRevokedAlthoughTheClockWentBack() {
        String clientId = "cid-" + UUID.randomUUID();
        ctx.txVoid(() -> clients.insert(new ClientRow(clientId, null, "Set back", JsonDocument.of("[\"http://127.0.0.1:8080/cb\"]"),
                OAuthRegistrationKind.DCR, OAuthClientAuthMethod.NONE, START, "dcr:anonymous", null, null)));

        assertThat(ctx.tx(() -> clients.revoke(clientId, START.minusSeconds(1), "passkey:owner"))).isTrue();

        assertThat(clients.findByClientId(clientId).orElseThrow().revokedAt()).isEqualTo(START);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9550")
    @Test
    @DisplayName("a token family that is revoked after the clock was set back is revoked, at the time it was made")
    void aFamilyIsRevokedAlthoughTheClockWentBack() {
        String clientId = "cid-" + UUID.randomUUID();
        String familyId = UUID.randomUUID().toString();
        ctx.txVoid(() -> {
            clients.insert(new ClientRow(clientId, null, "Set back", JsonDocument.of("[\"http://127.0.0.1:8080/cb\"]"),
                    OAuthRegistrationKind.DCR, OAuthClientAuthMethod.NONE, START, "dcr:anonymous", null, null));
            tokens.insertFamily(new OAuthTokenFamily(familyId, clientId, AuthorId.of("oauth:b-" + familyId.substring(0, 8)),
                    "https://mcp.example.test/mcp", "mcp:tools", "passkey:owner", START, START, START.plusSeconds(3600), null, null,
                    null));
        });

        assertThat(ctx.tx(() -> tokens.revokeFamily(familyId, START.minusSeconds(1), "passkey:owner",
                OAuthRevocationReason.TOKEN_REVOKED))).isTrue();

        assertThat(tokens.findFamily(familyId).orElseThrow().revokedAt()).isEqualTo(START);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0162")
    @Test
    @DisplayName("MSC-05: capFamilyExpiry brings the expiry of a family forward to an earlier instant, never extends it, and leaves other families as they are")
    void capFamilyExpiryOnlyShortens() {
        String clientId = "cid-" + UUID.randomUUID();
        AuthorId author = AuthorId.of("oauth:c-" + UUID.randomUUID().toString().substring(0, 8));
        String capped = UUID.randomUUID().toString();
        String other = UUID.randomUUID().toString();
        ctx.txVoid(() -> {
            clients.insert(new ClientRow(clientId, null, "Capped", JsonDocument.of("[\"http://127.0.0.1:8080/cb\"]"),
                    OAuthRegistrationKind.DCR, OAuthClientAuthMethod.NONE, START, "dcr:anonymous", null, null));
            for (String familyId : List.of(capped, other)) {
                tokens.insertFamily(new OAuthTokenFamily(familyId, clientId, author, "https://mcp.example.test/mcp",
                        "mcp:tools offline_access", "passkey:owner", START, START, START.plusSeconds(3600), null, null,
                        null));
            }
        });

        ctx.txVoid(() -> tokens.capFamilyExpiry(capped, START.plusSeconds(900)));
        assertThat(tokens.findFamily(capped).orElseThrow().expiresAt()).isEqualTo(START.plusSeconds(900));
        assertThat(tokens.findFamily(other).orElseThrow().expiresAt()).isEqualTo(START.plusSeconds(3600));

        ctx.txVoid(() -> tokens.capFamilyExpiry(capped, START.plusSeconds(1800)));
        assertThat(tokens.findFamily(capped).orElseThrow().expiresAt()).as("a later instant does not extend it")
                .isEqualTo(START.plusSeconds(900));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0159")
    @Test
    @DisplayName("MSC-06: a revoked family reads back with its reason and is neither touched nor revoked again; a refresh token reads back by its hash, an unknown hash finds nothing; the ordered list holds the family; a prune with no batch or with nothing before its cut-off removes nothing")
    void familyAndRefreshTokenReadsAndRefusals() {
        String clientId = "cid-" + UUID.randomUUID();
        AuthorId author = AuthorId.of("oauth:r-" + UUID.randomUUID().toString().substring(0, 8));
        String familyId = UUID.randomUUID().toString();
        String tokenHash = Sha256.ofText("rt-read-" + UUID.randomUUID()).hex();
        OAuthTokenFamily revoked = new OAuthTokenFamily(familyId, clientId, author, "https://mcp.example.test/mcp",
                "mcp:tools offline_access", "passkey:owner", START, START, START.plusSeconds(3600),
                START.plusSeconds(60), "passkey:owner", OAuthRevocationReason.TOKEN_REVOKED);
        OAuthRefreshToken token = new OAuthRefreshToken(tokenHash, familyId, START, START.plusSeconds(30));
        ctx.txVoid(() -> {
            clients.insert(new ClientRow(clientId, null, "Reads", JsonDocument.of("[\"http://127.0.0.1:8080/cb\"]"),
                    OAuthRegistrationKind.DCR, OAuthClientAuthMethod.NONE, START, "dcr:anonymous", null, null));
            tokens.insertFamily(revoked);
            tokens.insertRefreshToken(token);
        });

        assertThat(tokens.findFamily(familyId)).contains(revoked);
        assertThat(tokens.findRefreshToken(tokenHash)).contains(token);
        assertThat(tokens.findRefreshToken(Sha256.ofText("rt-unknown-" + UUID.randomUUID()).hex())).isEmpty();
        assertThat(tokens.findAllFamiliesOrdered()).extracting(OAuthTokenFamily::familyId).contains(familyId);
        assertThat(ctx.tx(() -> tokens.touchRefreshedFamily(familyId, START.plusSeconds(120))))
                .as("a revoked family is not touched").isFalse();
        assertThat(ctx.tx(() -> tokens.revokeFamily(familyId, START.plusSeconds(120), "passkey:owner",
                OAuthRevocationReason.CLIENT_REVOKED))).as("a revoked family is not revoked again").isFalse();
        assertThat(tokens.findFamily(familyId)).contains(revoked);

        assertThat(ctx.tx(() -> tokens.pruneExpiredAndRevoked(START.plusSeconds(7200), 0)))
                .isEqualTo(new PruneResult(0, 0));
        assertThat(ctx.tx(() -> tokens.pruneExpiredAndRevoked(Instant.parse("1970-01-02T00:00:00Z"), 50)))
                .isEqualTo(new PruneResult(0, 0));
        assertThat(tokens.findRefreshToken(tokenHash)).contains(token);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0156")
    @Test
    @DisplayName("MSC-10: the live families without an unused refresh token are the unrevoked, unexpired ones with no refresh token or only used ones, the latest expiry first and at most the limit; a family holds an unused refresh token only while one is not rotated")
    void liveFamiliesWithoutAnUnusedRefreshToken() {
        String clientId = "cid-" + UUID.randomUUID();
        AuthorId author = AuthorId.of("oauth:n-" + UUID.randomUUID().toString().substring(0, 8));
        Instant far = START.plus(Duration.ofDays(36500));
        String none = UUID.randomUUID().toString();
        String usedOnly = UUID.randomUUID().toString();
        String unused = UUID.randomUUID().toString();
        String revoked = UUID.randomUUID().toString();
        String expired = UUID.randomUUID().toString();
        ctx.txVoid(() -> {
            clients.insert(new ClientRow(clientId, null, "Unused", JsonDocument.of("[\"http://127.0.0.1:8080/cb\"]"),
                    OAuthRegistrationKind.DCR, OAuthClientAuthMethod.NONE, START, "dcr:anonymous", null, null));
            tokens.insertFamily(family(none, clientId, author, far.plusSeconds(1), null));
            tokens.insertFamily(family(usedOnly, clientId, author, far, null));
            tokens.insertFamily(family(unused, clientId, author, far.plusSeconds(2), null));
            tokens.insertFamily(family(revoked, clientId, author, far.plusSeconds(3), START.plusSeconds(5)));
            tokens.insertFamily(family(expired, clientId, author, START.plusSeconds(30), null));
            tokens.insertRefreshToken(new OAuthRefreshToken(Sha256.ofText("used-" + UUID.randomUUID()).hex(), usedOnly,
                    START, START.plusSeconds(10)));
            tokens.insertRefreshToken(new OAuthRefreshToken(Sha256.ofText("unused-" + UUID.randomUUID()).hex(), unused,
                    START, null));
        });

        assertThat(tokens.hasUnrotatedRefreshToken(unused)).isTrue();
        assertThat(tokens.hasUnrotatedRefreshToken(usedOnly)).isFalse();
        assertThat(tokens.hasUnrotatedRefreshToken(none)).isFalse();
        assertThat(tokens.findLiveFamiliesWithoutRefreshToken(START.plusSeconds(60), 1000))
                .extracting(OAuthTokenFamily::familyId).contains(none, usedOnly)
                .doesNotContain(unused, revoked, expired);
        assertThat(tokens.findLiveFamiliesWithoutRefreshToken(START.plusSeconds(60), 2))
                .extracting(OAuthTokenFamily::familyId).containsExactly(none, usedOnly);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0160")
    @Test
    @DisplayName("oauth_auth_code persists client_state values up to 4096 characters and rejects 4097 characters")
    void authCodeClientStateAllowsUpTo4096CharsAndRejects4097() {
        String clientId = "cid-state-" + UUID.randomUUID();
        AuthorId author = AuthorId.of("oauth:st-" + UUID.randomUUID().toString().substring(0, 8));
        ctx.txVoid(() -> clients.insert(new ClientRow(clientId, null, "Long State Client",
                JsonDocument.of("[\"http://127.0.0.1:8080/cb\"]"),
                OAuthRegistrationKind.DCR, OAuthClientAuthMethod.NONE, START, "dcr:anonymous", null, null)));

        String state1500 = "a".repeat(1500);
        String handoff1500 = Sha256.ofText("h1500-" + UUID.randomUUID()).hex();
        String state4096 = "b".repeat(4096);
        String handoff4096 = Sha256.ofText("h4096-" + UUID.randomUUID()).hex();
        ctx.txVoid(() -> {
            authCodes.insertHandoff(new OAuthAuthCode(ids.next(Counter.OAUTH_AUTH_CODE), handoff1500, null, clientId,
                    author, "passkey:owner", "http://127.0.0.1:8080/cb", state1500, "challenge-1500",
                    "https://mcp.example.test/mcp", "mcp:tools", START, START.plusSeconds(60), null,
                    START.plusSeconds(120), null, null));
            authCodes.insertHandoff(new OAuthAuthCode(ids.next(Counter.OAUTH_AUTH_CODE), handoff4096, null, clientId,
                    author, "passkey:owner", "http://127.0.0.1:8080/cb", state4096, "challenge-4096",
                    "https://mcp.example.test/mcp", "mcp:tools", START, START.plusSeconds(60), null,
                    START.plusSeconds(120), null, null));
        });
        assertThat(authCodes.findByHandoffHash(handoff1500).orElseThrow().clientState()).isEqualTo(state1500);
        assertThat(authCodes.findByHandoffHash(handoff4096).orElseThrow().clientState()).isEqualTo(state4096);

        String state4097 = "c".repeat(4097);
        String handoff4097 = Sha256.ofText("h4097-" + UUID.randomUUID()).hex();
        assertThatThrownBy(() -> ctx.txVoid(() -> authCodes.insertHandoff(new OAuthAuthCode(
                ids.next(Counter.OAUTH_AUTH_CODE), handoff4097, null, clientId,
                author, "passkey:owner", "http://127.0.0.1:8080/cb", state4097, "challenge-4097",
                "https://mcp.example.test/mcp", "mcp:tools", START, START.plusSeconds(60), null,
                START.plusSeconds(120), null, null))))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0157")
    @Test
    @DisplayName("updateMetadata updates name and redirect URIs only for a live MANUAL client, leaving credentials intact and refusing revoked, DCR, or missing clients")
    void updateMetadataOnlyUpdatesLiveManualClient() {
        String manualId = "cid-manual-" + UUID.randomUUID();
        String secretHash = Sha256.ofText("secret-" + UUID.randomUUID()).hex();
        String dcrId = "cid-dcr-" + UUID.randomUUID();
        String revokedManualId = "cid-revoked-" + UUID.randomUUID();

        ClientRow manual = new ClientRow(manualId, secretHash, "Original Manual",
                JsonDocument.of("[\"https://app.example.test/cb\"]"),
                OAuthRegistrationKind.MANUAL, OAuthClientAuthMethod.CLIENT_SECRET_POST, START, "passkey:owner", null, null);
        ClientRow dcr = new ClientRow(dcrId, null, "Dynamic App",
                JsonDocument.of("[\"http://127.0.0.1:8080/cb\"]"),
                OAuthRegistrationKind.DCR, OAuthClientAuthMethod.NONE, START, "dcr:anonymous", null, null);
        ClientRow revokedManual = new ClientRow(revokedManualId, null, "Revoked Manual",
                JsonDocument.of("[\"https://revoked.example.test/cb\"]"),
                OAuthRegistrationKind.MANUAL, OAuthClientAuthMethod.NONE, START, "passkey:owner",
                START.plusSeconds(30), "passkey:owner");

        ctx.txVoid(() -> {
            clients.insert(manual);
            clients.insert(dcr);
            clients.insert(revokedManual);
        });

        JsonDocument updatedRedirects = JsonDocument.of("[\"https://oauth-redirect.googleusercontent.com/r/*\"]");
        assertThat(ctx.tx(() -> clients.updateMetadata(manualId, "Gemini Connected App", updatedRedirects))).isTrue();
        ClientRow reloadedManual = clients.findByClientId(manualId).orElseThrow();
        assertThat(reloadedManual.clientName()).isEqualTo("Gemini Connected App");
        assertThat(reloadedManual.redirectUrisJson()).isEqualTo(updatedRedirects);
        assertThat(reloadedManual.secretHash()).isEqualTo(secretHash);
        assertThat(reloadedManual.authMethod()).isEqualTo(OAuthClientAuthMethod.CLIENT_SECRET_POST);
        assertThat(reloadedManual.createdAt()).isEqualTo(START);
        assertThat(reloadedManual.createdBy()).isEqualTo("passkey:owner");
        assertThat(reloadedManual.revokedAt()).isNull();

        // DCR client refused and unchanged
        assertThat(ctx.tx(() -> clients.updateMetadata(dcrId, "Changed", updatedRedirects))).isFalse();
        assertThat(clients.findByClientId(dcrId)).contains(dcr);

        // Revoked MANUAL client refused and unchanged
        assertThat(ctx.tx(() -> clients.updateMetadata(revokedManualId, "Changed", updatedRedirects))).isFalse();
        assertThat(clients.findByClientId(revokedManualId)).contains(revokedManual);

        // Missing client refused
        assertThat(ctx.tx(() -> clients.updateMetadata("cid-missing-" + UUID.randomUUID(), "Changed", updatedRedirects)))
                .isFalse();
    }

    private static OAuthTokenFamily family(String familyId, String clientId, AuthorId author, Instant expiresAt,
            @Nullable Instant revokedAt) {
        return new OAuthTokenFamily(familyId, clientId, author, "https://mcp.example.test/mcp",
                "mcp:tools offline_access", "passkey:owner", START, START, expiresAt, revokedAt, revokedAt == null ? null : "passkey:owner",
                revokedAt == null ? null : OAuthRevocationReason.OWNER_REVOKED);
    }
}
