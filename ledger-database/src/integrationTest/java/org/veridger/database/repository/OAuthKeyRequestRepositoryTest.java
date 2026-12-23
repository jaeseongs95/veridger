// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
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
import org.veridger.database.support.LedgerTestContext;
import org.veridger.domain.model.OAuthKeyRequest;

/** The requests for a new OAuth signing key. They belong to no project and the repository fulfils every pending one at once, so the tests of this class share a database of their own. */
@VeridgerKind("INT")
class OAuthKeyRequestRepositoryTest {

    private static final Instant T0 = Instant.parse("2026-12-10T09:00:00Z");
    private static final String REQUESTER = "token:owner";

    private static @Nullable LedgerTestContext ctx;
    private static @Nullable OAuthKeyRequestRepository requests;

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

    private static OAuthKeyRequestRepository requests() {
        return Objects.requireNonNull(requests, "requests");
    }

    @BeforeAll
    static void openDatabase() {
        LedgerTestContext created = LedgerTestContext.create();
        ctx = created;
        requests = created.bean(OAuthKeyRequestRepository.class);
    }

    @AfterAll
    static void closeDatabase() {
        if (ctx != null) {
            ctx.close();
        }
    }

    /** The table is this class's alone; every test starts without a request. */
    @BeforeEach
    void emptyTable() {
        LedgerTestContext current = ctx;
        if (current == null) {
            throw new IllegalStateException("ctx");
        }
        current.tx(() -> current.bean(JdbcClient.class).sql("DELETE FROM oauth_key_request WHERE requested_by = :requester")
                .param("requester", REQUESTER).update());
    }

    private static OAuthKeyRequest request(String id, Instant at, @Nullable String note) {
        OAuthKeyRequest request = new OAuthKeyRequest(id, REQUESTER, at, null, null, note);
        txVoid(() -> requests().insert(request));
        return request;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7444")
    @Test
    @DisplayName("without a request there is no pending one, no recent one and no latest time")
    void withoutARequestThereIsNothing() {
        assertThat(requests().findPending()).isEmpty();
        assertThat(requests().findRecent(10)).isEmpty();
        assertThat(requests().latestRequestedAt()).isEmpty();
        assertThat(tx(() -> requests().fulfillAllPending(T0, "k1"))).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7445")
    @Test
    @DisplayName("pending requests are listed oldest first, a tie by id; recent ones newest first, as many as asked for; the latest time "
            + "is that of the newest request")
    void requestsAreListedByTime() {
        OAuthKeyRequest b = request("rq-b", T0, "second of the tie");
        OAuthKeyRequest a = request("rq-a", T0, null);
        OAuthKeyRequest newest = request("rq-c", T0.plusSeconds(60).plusNanos(5_000), "newest");

        assertThat(requests().findPending()).containsExactly(a, b, newest);
        assertThat(requests().findRecent(1)).containsExactly(newest);
        assertThat(requests().findRecent(3)).containsExactly(newest, a, b);
        assertThat(requests().latestRequestedAt()).contains(T0.plusSeconds(60).plusNanos(5_000));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7446")
    @Test
    @DisplayName("fulfilling marks every pending request with the time and the new key, and none after that; a fulfilled request stays "
            + "among the recent ones")
    void fulfillingEndsEveryPendingRequest() {
        request("rq-1", T0, null);
        request("rq-2", T0.plusSeconds(1), null);

        assertThat(tx(() -> requests().fulfillAllPending(T0.plusSeconds(30), "key-7"))).isEqualTo(2);
        assertThat(tx(() -> requests().fulfillAllPending(T0.plusSeconds(40), "key-8"))).isZero();

        assertThat(requests().findPending()).isEmpty();
        assertThat(requests().findRecent(5)).allSatisfy(done -> {
            assertThat(done.isPending()).isFalse();
            assertThat(done.fulfilledAt()).isEqualTo(T0.plusSeconds(30));
            assertThat(done.newKeyId()).isEqualTo("key-7");
        }).hasSize(2);
    }
}
