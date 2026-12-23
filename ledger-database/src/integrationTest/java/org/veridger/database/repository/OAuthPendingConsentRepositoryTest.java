// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.OAuthClientRepository.ClientRow;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.domain.model.OAuthPendingConsent;
import org.veridger.domain.rule.OAuthClientAuthMethod;
import org.veridger.domain.rule.OAuthRegistrationKind;
import org.veridger.domain.value.JsonDocument;

/** The consents of the owner that an OAuth client waits for. The repository counts and clears them over every client, so the tests of this class share a database of their own. */
@VeridgerKind("INT")
class OAuthPendingConsentRepositoryTest {

    private static final Instant T0 = Instant.parse("2026-12-10T09:00:00Z");
    private static final String OWNER = "passkey:owner";

    private static @Nullable LedgerTestContext ctx;
    private static @Nullable OAuthPendingConsentRepository consents;

    private static <T> T tx(Supplier<T> work) {
        LedgerTestContext current = ctx;
        if (current == null) {
            throw new IllegalStateException("ctx");
        }
        return current.tx(work);
    }

    private static void txVoid(Runnable work) {
        LedgerTestContext current = ctx;
        if (current == null) {
            throw new IllegalStateException("ctx");
        }
        current.txVoid(work);
    }

    private static OAuthPendingConsentRepository consents() {
        return Objects.requireNonNull(consents, "consents");
    }

    @BeforeAll
    static void openDatabase() {
        LedgerTestContext created = LedgerTestContext.create();
        ctx = created;
        consents = created.bean(OAuthPendingConsentRepository.class);
        created.txVoid(() -> {
            OAuthClientRepository clients = created.bean(OAuthClientRepository.class);
            for (String client : List.of("client-a", "client-b")) {
                clients.insert(new ClientRow(client, null, client, JsonDocument.of("[\"http://127.0.0.1:8080/cb\"]"),
                        OAuthRegistrationKind.MANUAL, OAuthClientAuthMethod.NONE, T0, "owner", null, null));
            }
        });
    }

    @AfterAll
    static void closeDatabase() {
        if (ctx != null) {
            ctx.close();
        }
    }

    /** The consents are this class's alone; every test starts without one. */
    @BeforeEach
    void emptyTable() {
        LedgerTestContext current = ctx;
        if (current == null) {
            throw new IllegalStateException("ctx");
        }
        current.tx(() -> current.bean(JdbcClient.class).sql("DELETE FROM oauth_pending_consent WHERE owner_identity = :owner")
                .param("owner", OWNER).update());
    }

    private static OAuthPendingConsent consent(String id, String client, Instant createdAt, Instant expiresAt,
            @Nullable String state) {
        OAuthPendingConsent consent = new OAuthPendingConsent(id, client, OWNER, "http://127.0.0.1:8080/cb", state, "challenge-" + id,
                "https://mcp.example/mcp", "mcp:tools", createdAt, expiresAt, null);
        txVoid(() -> consents().insert(consent));
        return consent;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7447")
    @Test
    @DisplayName("a consent reads back whole by its id, a state of the client or none, every time in UTC; another id finds nothing")
    void aConsentReadsBackWhole() {
        OAuthPendingConsent withState = consent("c1", "client-a", T0.plusNanos(7_000), T0.plusSeconds(600), "state-1");
        OAuthPendingConsent withoutState = consent("c2", "client-b", T0, T0.plusSeconds(600), null);

        assertThat(consents().findByConsentId("c1")).contains(withState);
        assertThat(consents().findByConsentId("c2")).contains(withoutState);
        assertThat(consents().findByConsentId("c3")).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7448")
    @Test
    @DisplayName("a live consent is unconsumed and expires after the moment asked about: counted over every client and per client")
    void liveConsentsAreCounted() {
        consent("c1", "client-a", T0, T0.plusSeconds(60), null);
        consent("c2", "client-a", T0, T0.plusSeconds(120), null);
        consent("c3", "client-b", T0, T0.plusSeconds(120), null);
        tx(() -> consents().consume("c3", OWNER, T0.plusSeconds(1)));

        assertThat(consents().countLive(T0.plusSeconds(30))).isEqualTo(2);
        assertThat(consents().countLive(T0.plusSeconds(60))).as("a consent that expires at the moment is not live").isEqualTo(1);
        assertThat(consents().countLiveByClient("client-a", T0.plusSeconds(30))).isEqualTo(2);
        assertThat(consents().countLiveByClient("client-b", T0.plusSeconds(30))).isZero();
        assertThat(consents().countLive(T0.plusSeconds(120))).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7449")
    @Test
    @DisplayName("a consent is consumed once, only by its owner and only before it expires")
    void aConsentIsConsumedOnce() {
        OAuthPendingConsent stored = consent("c1", "client-a", T0, T0.plusSeconds(60), null);
        consent("c2", "client-a", T0, T0.plusSeconds(60), null);

        assertThat(tx(() -> consents().consume("c1", "passkey:other", T0.plusSeconds(1)))).isFalse();
        assertThat(tx(() -> consents().consume("c2", OWNER, T0.plusSeconds(60)))).as("expired").isFalse();
        assertThat(tx(() -> consents().consume("c1", OWNER, T0.plusSeconds(2)))).isTrue();
        assertThat(tx(() -> consents().consume("c1", OWNER, T0.plusSeconds(3)))).isFalse();
        assertThat(consents().findByConsentId("c1").orElseThrow().consumedAt()).isEqualTo(T0.plusSeconds(2));
        assertThat(stored.consumedAt()).isNull();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7450")
    @Test
    @DisplayName("clearing removes every unconsumed consent and keeps the consumed ones")
    void clearingKeepsTheConsumedOnes() {
        consent("c1", "client-a", T0, T0.plusSeconds(60), null);
        consent("c2", "client-b", T0, T0.plusSeconds(60), null);
        consent("c3", "client-b", T0, T0.plusSeconds(60), null);
        tx(() -> consents().consume("c3", OWNER, T0.plusSeconds(1)));

        assertThat(tx(consents()::clearUnconsumed)).isEqualTo(2);
        assertThat(consents().findByConsentId("c3")).isPresent();
        assertThat(consents().findByConsentId("c1")).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7451")
    @Test
    @DisplayName("pruning removes the consumed and the expired consents, the earliest expiry first and at most as many as asked for; a "
            + "batch of none removes nothing")
    void pruningRemovesConsumedAndExpiredConsents() {
        consent("c1", "client-a", T0, T0.plusSeconds(10), null);
        consent("c2", "client-a", T0, T0.plusSeconds(20), null);
        consent("c3", "client-a", T0, T0.plusSeconds(500), null);
        consent("c4", "client-a", T0, T0.plusSeconds(500), null);
        tx(() -> consents().consume("c3", OWNER, T0.plusSeconds(1)));
        Instant now = T0.plusSeconds(30);

        assertThat(tx(() -> consents().pruneExpiredOrConsumed(now, 0))).isZero();
        assertThat(tx(() -> consents().pruneExpiredOrConsumed(now, 1))).isEqualTo(1);
        assertThat(consents().findByConsentId("c1")).as("the earliest expiry goes first").isEmpty();
        assertThat(consents().findByConsentId("c2")).isPresent();
        assertThat(tx(() -> consents().pruneExpiredOrConsumed(now, 10))).isEqualTo(2);
        assertThat(consents().findByConsentId("c4")).as("live and unconsumed").isPresent();
        assertThat(consents().countLive(now)).isEqualTo(1);
    }
}
