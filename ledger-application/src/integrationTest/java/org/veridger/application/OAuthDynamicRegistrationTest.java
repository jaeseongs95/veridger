// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.veridger.application.oauth.OAuthAdminService;
import org.veridger.application.oauth.OAuthAdminService.DcrOutcome;
import org.veridger.application.oauth.OAuthAdminService.DcrRequest;
import org.veridger.application.oauth.OAuthAdminService.ManualClientCommand;
import org.veridger.application.oauth.OAuthProtocolError;
import org.veridger.application.oauth.OAuthPruner;
import org.veridger.application.support.HeldTransaction;
import org.veridger.application.support.LedgerAppContext;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Parallel;
import org.veridger.application.support.TestClock;
import org.veridger.database.repository.OAuthClientRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.rule.OAuthClientAuthMethod;
import org.veridger.domain.value.OwnerIdentity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.testing.Waits;
import org.veridger.testplatform.database.StoredRows;

/**
 * Dynamic client registration with its limit, its owner audit row, and the cleanup of the clients that are not used. The
 * schema of the context is shared with other test classes, so each limit here is set relative to the live dynamic clients
 * that exist when the test starts.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class OAuthDynamicRegistrationTest {

    private static final OwnerIdentity OWNER = OwnerIdentity.of("passkey:owner");

    private static DcrRequest request(String name) {
        return new DcrRequest(name, List.of("http://127.0.0.1:43210/oauth/callback"), null, null, null);
    }

    private static String registered(DcrOutcome outcome) {
        assertThat(outcome).isInstanceOf(DcrOutcome.Registered.class);
        return ((DcrOutcome.Registered) outcome).client().client().clientId();
    }

    private static long auditCounter(JdbcClient jdbc) {
        return jdbc.sql("SELECT issued_no FROM id_counter WHERE name = 'OWNER_AUDIT'").query(Long.class).single();
    }

    private static long auditRows(JdbcClient jdbc, String clientName) {
        return jdbc.sql("SELECT COUNT(*) FROM owner_audit WHERE subject = ?").param(clientName).query(Long.class).single();
    }

    /**
     * How many sessions wait on a lock behind {@code holder}: directly, or behind a session that waits on it (the second
     * update of the same counter row waits for the first one, which holds the row's tuple lock while it waits).
     */
    private static long waitingBehind(JdbcClient jdbc, int holder) {
        return jdbc.sql("SELECT COUNT(*) FROM pg_stat_activity a WHERE a.wait_event_type = 'Lock' "
                + "AND (:holder = ANY (pg_blocking_pids(a.pid)) OR EXISTS (SELECT 1 FROM unnest(pg_blocking_pids(a.pid)) "
                + "AS b(pid) WHERE :holder = ANY (pg_blocking_pids(b.pid))))")
                .param("holder", holder)
                .query(Long.class)
                .single();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8424")
    @ResourceLock(value = StoredRows.OAUTH, mode = ResourceAccessMode.READ)
    @Test
    @DisplayName("OAS-09: a dynamic registration is refused with temporarily_unavailable once the live dynamic clients reach the limit, leaves no row, audit row or audit number, and is accepted again after the owner revokes one; each accepted one has an owner audit row")
    void registrationLimitAndAudit(LedgerAppContext ctx) {
        OAuthAdminService admin = ctx.bean(OAuthAdminService.class);
        OAuthClientRepository clients = ctx.bean(OAuthClientRepository.class);
        JdbcClient jdbc = ctx.jdbc();
        int limit = Math.toIntExact(clients.countLiveDynamic() + 2);
        String name = "Limit Client " + UUID.randomUUID();

        String first = registered(admin.registerDynamicClient(request(name), limit));
        registered(admin.registerDynamicClient(request(name), limit));
        long counterAtLimit = auditCounter(jdbc);
        assertThat(auditRows(jdbc, name)).as("one row for each accepted registration").isEqualTo(2);
        int clientsAtLimit = admin.listClients().size();

        DcrOutcome refused = admin.registerDynamicClient(request(name), limit);
        assertThat(refused).isEqualTo(new DcrOutcome.Rejected(OAuthProtocolError.TEMPORARILY_UNAVAILABLE));
        assertThat(OAuthProtocolError.TEMPORARILY_UNAVAILABLE.wireCode()).isEqualTo("temporarily_unavailable");
        assertThat(OAuthProtocolError.TEMPORARILY_UNAVAILABLE.httpStatus()).isEqualTo(503);
        assertThat(admin.listClients()).hasSize(clientsAtLimit);
        assertThat(auditCounter(jdbc)).isEqualTo(counterAtLimit);
        assertThat(auditRows(jdbc, name)).isEqualTo(2);

        // manual clients do not count toward the limit of dynamic ones
        admin.registerManualClient(new ManualClientCommand("Manual " + name,
                List.of("https://client.example.test/cb"), OAuthClientAuthMethod.NONE), OWNER);
        assertThat(admin.registerDynamicClient(request(name), limit)).isInstanceOf(DcrOutcome.Rejected.class);

        admin.revokeClient(first, OWNER);
        String again = registered(admin.registerDynamicClient(request(name), limit));

        List<@Nullable String> audit = jdbc.sql("SELECT actor || '|' || operation || '|' || subject || '|' || detail "
                + "FROM owner_audit WHERE detail LIKE :detail")
                .param("detail", "client_id=" + again + " %")
                .query(String.class).list();
        assertThat(audit).containsExactly("dcr:anonymous|OAUTH_CLIENT_ADDED|" + name + "|client_id=" + again
                + " registration=DCR auth_method=none redirects=1");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM owner_audit WHERE actor = 'dcr:anonymous' AND subject = :name")
                .param("name", name).query(Long.class).single()).isEqualTo(3L);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8425")
    @ResourceLock(value = StoredRows.OAUTH, mode = ResourceAccessMode.READ)
    @Test
    @DisplayName("OAS-10: two registrations that both pass the unlocked count at the last free place wait on the owner audit lock; exactly one is registered and the other is refused with CONCURRENT_MODIFICATION, its transaction and audit number rolled back")
    void concurrentRegistrationsAtTheLimitRegisterOnlyOne(LedgerAppContext ctx) throws Exception {
        OAuthAdminService admin = ctx.bean(OAuthAdminService.class);
        OAuthClientRepository clients = ctx.bean(OAuthClientRepository.class);
        JdbcClient jdbc = ctx.jdbc();
        int limit = Math.toIntExact(clients.countLiveDynamic() + 1);
        String name = "Race Client " + UUID.randomUUID();

        HeldTransaction<Integer> counterHold = HeldTransaction.start(ctx, () -> jdbc
                .sql("UPDATE id_counter SET issued_no = issued_no WHERE name = 'OWNER_AUDIT'").update());
        int holder = counterHold.awaitHeld();
        long counterBefore = auditCounter(jdbc);
        Future<DcrOutcome> one = Parallel.start(() -> admin.registerDynamicClient(request(name), limit));
        Future<DcrOutcome> two = Parallel.start(() -> admin.registerDynamicClient(request(name), limit));
        Waits.untilOrFail("both registrations wait on the owner audit lock", Duration.ofSeconds(30),
                () -> waitingBehind(jdbc, holder) >= 2);
        counterHold.release();

        List<Object> outcomes = new ArrayList<>();
        for (Future<DcrOutcome> registration : List.of(one, two)) {
            try {
                outcomes.add(registration.get());
            } catch (ExecutionException failure) {
                outcomes.add(failure.getCause());
            }
        }
        assertThat(outcomes).filteredOn(DcrOutcome.Registered.class::isInstance).hasSize(1);
        assertThat(outcomes).filteredOn(ConflictException.class::isInstance).singleElement()
                .satisfies(lost -> assertThat(((ConflictException) lost).code())
                        .isEqualTo(ConflictCode.CONCURRENT_MODIFICATION));
        assertThat(clients.countLiveDynamic()).isEqualTo(limit);
        assertThat(auditCounter(jdbc)).isEqualTo(counterBefore + 1);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM owner_audit WHERE subject = :name").param("name", name)
                .query(Long.class).single()).isEqualTo(1L);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8426")
    @ResourceLock(value = StoredRows.OAUTH, mode = ResourceAccessMode.READ_WRITE)
    @Test
    @DisplayName("OAS-11: the OAuth cleanup removes, in as many batches as it needs, the dynamic clients registered before the retention cutoff that have no code or family, and keeps a manual client and a recent dynamic one")
    void cleanupRemovesUnusedDynamicClients(LedgerAppContext ctx) {
        OAuthAdminService admin = ctx.bean(OAuthAdminService.class);
        OAuthPruner pruner = ctx.bean(OAuthPruner.class);
        TestClock clock = ctx.bean(TestClock.class);
        String name = "Unused Client " + UUID.randomUUID();

        String unusedOne = registered(admin.registerDynamicClient(request(name), Integer.MAX_VALUE));
        String unusedTwo = registered(admin.registerDynamicClient(request(name), Integer.MAX_VALUE));
        String manual = admin.registerManualClient(new ManualClientCommand("Manual " + name,
                List.of("https://client.example.test/cb"), OAuthClientAuthMethod.NONE), OWNER).client().clientId();
        clock.set(clock.instant().plus(Duration.ofHours(2)));
        String recent = registered(admin.registerDynamicClient(request(name), Integer.MAX_VALUE));

        OAuthPruner.Run run = pruner.prune(Duration.ofHours(1), 1, Integer.MAX_VALUE);
        assertThat(run.deletedClients()).isGreaterThanOrEqualTo(2);
        assertThat(run.batches()).isGreaterThanOrEqualTo(3);
        assertThat(run.capped()).isFalse();
        assertThat(admin.findClient(unusedOne)).isEmpty();
        assertThat(admin.findClient(unusedTwo)).isEmpty();
        assertThat(admin.findClient(manual)).isPresent();
        assertThat(admin.findClient(recent)).isPresent();
    }
}
