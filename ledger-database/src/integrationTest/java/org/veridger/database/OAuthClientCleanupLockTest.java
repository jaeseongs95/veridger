// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.Counter;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.OAuthAuthCodeRepository;
import org.veridger.database.repository.OAuthClientRepository;
import org.veridger.database.repository.OAuthClientRepository.ClientRow;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.Parallel;
import org.veridger.domain.model.OAuthAuthCode;
import org.veridger.domain.rule.OAuthClientAuthMethod;
import org.veridger.domain.rule.OAuthRegistrationKind;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.JsonDocument;
import org.veridger.domain.value.Sha256;
import org.veridger.testing.database.LockWaits;
import org.veridger.testplatform.database.StoredRows;

/**
 * LKO-09 to LKO-11: the cleanup of unused dynamic clients locks each client row before it reads its references. The
 * client rows of this class are dated in 2000, after the rows of the other cleanup test of the shared schema and decades
 * before every other row. A cleanup of the range runs before each test, so the cutoff here reaches only them.
 */
@VeridgerKind("INT")
@DatabaseTest
@ResourceLock(value = StoredRows.OAUTH, mode = ResourceAccessMode.READ_WRITE)
class OAuthClientCleanupLockTest {

    private static final Instant OLD = Instant.parse("2000-01-01T00:00:00Z");
    private static final Instant CUTOFF = Instant.parse("2000-03-01T00:00:00Z");

    private LedgerTestContext ctx;
    private OAuthClientRepository clients;
    private JdbcClient jdbc;

    @BeforeEach
    void setUp(LedgerTestContext context) {
        ctx = context;
        clients = ctx.bean(OAuthClientRepository.class);
        jdbc = ctx.jdbc();
        ctx.tx(() -> clients.deleteUnusedDynamic(CUTOFF, 1000));
    }

    private ClientRow unusedClient() {
        ClientRow row = new ClientRow("oc_l" + UUID.randomUUID().toString().replace("-", ""), null, "Lock Order Test",
                JsonDocument.of("[\"http://127.0.0.1:9/cb\"]"), OAuthRegistrationKind.DCR, OAuthClientAuthMethod.NONE,
                OLD, "dcr:anonymous", null, null);
        ctx.txVoid(() -> clients.insert(row));
        return row;
    }

    /**
     * Runs {@code work} in a transaction that stays open, then the cleanup of the range in another one, waits until the cleanup
     * waits for the first transaction, lets the first one commit, and answers what the cleanup deleted.
     */
    private int cleanupBehind(Runnable work) throws Exception {
        TransactionTemplate tx = ctx.bean(TransactionTemplate.class);
        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger holderPid = new AtomicInteger();
        Future<Void> holder = Parallel.start(() -> tx.execute(_ -> {
            work.run();
            holderPid.set(LockWaits.backendPid(jdbc));
            held.countDown();
            try {
                assertThat(release.await(30, TimeUnit.SECONDS)).as("released by the test within 30 seconds").isTrue();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            return null;
        }));
        assertThat(held.await(30, TimeUnit.SECONDS)).isTrue();
        Future<Integer> cleanup = Parallel.start(() -> tx.execute(_ -> clients.deleteUnusedDynamic(CUTOFF, 1000)));
        LockWaits.awaitWaitingFor(jdbc, holderPid.get());
        release.countDown();
        holder.get(30, TimeUnit.SECONDS);
        return cleanup.get(30, TimeUnit.SECONDS);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0307")
    @Test
    @DisplayName("LKO-09: a cleanup that waits for a transaction that locked a live client and wrote a code for it keeps the client: no foreign key error, nothing deleted")
    void cleanupKeepsAClientThatGotACodeWhileItWaited() throws Exception {
        ClientRow client = unusedClient();
        OAuthAuthCodeRepository codes = ctx.bean(OAuthAuthCodeRepository.class);
        IdAllocator ids = ctx.bean(IdAllocator.class);
        String handoff = Sha256.ofText("lock-order-" + client.clientId()).hex();

        int deleted = cleanupBehind(() -> {
            assertThat(clients.lockLive(client.clientId())).isTrue();
            codes.insertHandoff(new OAuthAuthCode(ids.next(Counter.OAUTH_AUTH_CODE), handoff, null, client.clientId(),
                    AuthorId.of("oauth:lock-order"), "passkey:owner", "http://127.0.0.1:9/cb", null, "challenge",
                    "https://mcp.example.test/mcp", "mcp:tools", OLD, OLD.plusSeconds(60), null, OLD.plusSeconds(120),
                    null, null));
        });

        assertThat(deleted).isZero();
        assertThat(clients.findByClientId(client.clientId())).contains(client);
        ctx.tx(() -> jdbc.sql("DELETE FROM oauth_auth_code WHERE handoff_hash = :hash").param("hash", handoff).update());
        assertThat(ctx.tx(() -> clients.deleteUnusedDynamic(CUTOFF, 1000))).as("unused again once its code is gone")
                .isEqualTo(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0308")
    @Test
    @DisplayName("LKO-10: a cleanup whose chosen client is deleted by another transaction while it waits for its row skips it")
    void cleanupSkipsAClientDeletedWhileItWaited() throws Exception {
        ClientRow client = unusedClient();

        int deleted = cleanupBehind(() -> jdbc.sql("DELETE FROM oauth_client WHERE client_id = :id")
                .param("id", client.clientId()).update());

        assertThat(deleted).isZero();
        assertThat(clients.findByClientId(client.clientId())).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0306")
    @Test
    @DisplayName("LKO-11: a revoked unused dynamic client is not live (a second revocation and the lock of a live client change nothing) and the cleanup deletes it without locking it")
    void cleanupDeletesARevokedClient() {
        ClientRow client = unusedClient();
        assertThat(ctx.tx(() -> clients.revoke(client.clientId(), OLD.plusSeconds(10), "passkey:owner"))).isTrue();
        assertThat(ctx.tx(() -> clients.revoke(client.clientId(), OLD.plusSeconds(20), "passkey:owner"))).isFalse();
        assertThat(ctx.tx(() -> clients.lockLive(client.clientId()))).isFalse();
        assertThat(clients.findByClientId(client.clientId()).orElseThrow().revokedAt()).isEqualTo(OLD.plusSeconds(10));

        assertThat(ctx.tx(() -> clients.deleteUnusedDynamic(CUTOFF, 1000))).isEqualTo(1);
        assertThat(clients.findByClientId(client.clientId())).isEmpty();
    }
}
