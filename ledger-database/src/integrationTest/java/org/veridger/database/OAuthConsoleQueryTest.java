// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.CreatedKey;
import org.veridger.database.repository.OAuthClientRepository;
import org.veridger.database.repository.OAuthClientRepository.ClientRow;
import org.veridger.database.repository.OAuthClientRepository.Totals;
import org.veridger.database.repository.OAuthTokenRepository;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.domain.model.OAuthTokenFamily;
import org.veridger.domain.rule.OAuthClientAuthMethod;
import org.veridger.domain.rule.OAuthRegistrationKind;
import org.veridger.domain.rule.OAuthRevocationReason;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.JsonDocument;
import org.veridger.testplatform.database.StoredRows;

/**
 * GRX-05: the lists of the OAuth console are read a page at a time, newest first and by id at the same time: every page size
 * reads each row exactly once; the active lists leave out a revoked client, and a connection that is revoked, expired or of a
 * revoked client; the totals count every row and the active ones; the active connections are counted per client.
 */
@VeridgerKind("INT")
@DatabaseTest
@ResourceLock(value = StoredRows.OAUTH, mode = ResourceAccessMode.READ)
class OAuthConsoleQueryTest {

    /** Later than every row the other tests write, so the rows of this test are the first of the lists. */
    private static final Instant LATE = Instant.parse("2099-06-01T00:00:00Z");
    private static final Instant NOW = Instant.parse("2099-06-02T00:00:00Z");

    private LedgerTestContext ctx;
    private OAuthClientRepository clients;
    private OAuthTokenRepository tokens;

    @BeforeEach
    void setUp(LedgerTestContext context) {
        ctx = context;
        clients = ctx.bean(OAuthClientRepository.class);
        tokens = ctx.bean(OAuthTokenRepository.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0244")
    @Test
    @DisplayName("GRX-05: the clients page newest first, equal times by id; every page size reads each client once; the active list leaves out the revoked one; the totals count all and the active ones; the clients of ids leave out an unknown id")
    void grx05_clientPages() {
        Totals before = clients.totals();
        String stem = "cq-" + UUID.randomUUID().toString().substring(0, 8);
        String newest = stem + "-a";
        String tieFirst = stem + "-b";
        String tieSecond = stem + "-c";
        String revoked = stem + "-d";
        ctx.txVoid(() -> {
            clients.insert(client(newest, LATE.plusSeconds(30), null));
            clients.insert(client(tieSecond, LATE.plusSeconds(20), null));
            clients.insert(client(tieFirst, LATE.plusSeconds(20), null));
            clients.insert(client(revoked, LATE.plusSeconds(25), LATE.plusSeconds(40)));
        });

        for (int limit = 1; limit <= 5; limit++) {
            int size = limit;
            assertThat(walk(limit, 4, after -> clients.page(false, after, size), ClientRow::clientId,
                    row -> new CreatedKey(row.createdAt(), row.clientId())))
                    .as("all, %d a page", limit).containsExactly(newest, revoked, tieFirst, tieSecond);
            assertThat(walk(limit, 3, after -> clients.page(true, after, size), ClientRow::clientId,
                    row -> new CreatedKey(row.createdAt(), row.clientId())))
                    .as("active, %d a page", limit).containsExactly(newest, tieFirst, tieSecond);
        }
        assertThat(clients.totals()).isEqualTo(new Totals(before.total() + 4, before.live() + 3));
        assertThat(clients.findByClientIds(List.of(newest, revoked, stem + "-none"))).extracting(ClientRow::clientId)
                .containsExactlyInAnyOrder(newest, revoked);
        assertThat(clients.findByClientIds(List.of())).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0245")
    @Test
    @DisplayName("GRX-05: the connections page newest first, equal times by id; every page size reads each once; the active list leaves out a revoked or expired connection and one of a revoked client; the totals and the active connections per client agree")
    void grx05_familyPages() {
        Totals before = tokens.familyTotals(NOW);
        String stem = "fq-" + UUID.randomUUID().toString().substring(0, 8);
        String live = stem + "-client";
        String gone = stem + "-revoked-client";
        AuthorId author = AuthorId.of("oauth:" + stem);
        String a = stem + "-1";
        String b = stem + "-2";
        String c = stem + "-3";
        String expired = stem + "-4";
        String revokedFamily = stem + "-5";
        String ofRevokedClient = stem + "-6";
        ctx.txVoid(() -> {
            clients.insert(client(live, LATE, null));
            clients.insert(client(gone, LATE, LATE.plusSeconds(1)));
            tokens.insertFamily(family(a, live, author, LATE.plusSeconds(50), NOW.plusSeconds(3600), null));
            tokens.insertFamily(family(c, live, author, LATE.plusSeconds(40), NOW.plusSeconds(3600), null));
            tokens.insertFamily(family(b, live, author, LATE.plusSeconds(40), NOW.plusSeconds(3600), null));
            tokens.insertFamily(family(expired, live, author, LATE.plusSeconds(45), NOW, null));
            tokens.insertFamily(family(revokedFamily, live, author, LATE.plusSeconds(44), NOW.plusSeconds(3600),
                    LATE.plusSeconds(60)));
            tokens.insertFamily(family(ofRevokedClient, gone, author, LATE.plusSeconds(43), NOW.plusSeconds(3600), null));
        });

        for (int limit = 1; limit <= 7; limit++) {
            int size = limit;
            assertThat(walk(limit, 6, after -> tokens.familyPage(false, NOW, after, size),
                    OAuthTokenFamily::familyId, family -> new CreatedKey(family.createdAt(), family.familyId())))
                    .as("all, %d a page", limit)
                    .containsExactly(a, expired, revokedFamily, ofRevokedClient, b, c);
            assertThat(walk(limit, 3, after -> tokens.familyPage(true, NOW, after, size),
                    OAuthTokenFamily::familyId, family -> new CreatedKey(family.createdAt(), family.familyId())))
                    .as("active, %d a page", limit).containsExactly(a, b, c);
        }
        assertThat(tokens.familyTotals(NOW)).isEqualTo(new Totals(before.total() + 6, before.live() + 3));
        assertThat(tokens.countLiveFamiliesByClient(List.of(live, gone, stem + "-none"), NOW))
                .as("an active connection of a revoked client still counts for that client; none: absent")
                .containsOnlyKeys(live, gone).containsEntry(live, 3L).containsEntry(gone, 1L);
        assertThat(tokens.countLiveFamiliesByClient(List.of(), NOW)).isEmpty();
    }

    /** The ids of the first {@code wanted} rows of the list, read {@code limit} rows a page from the place of the last row. */
    private static <T> List<String> walk(int limit, int wanted, Function<@Nullable CreatedKey, List<T>> page, Function<T, String> id,
            Function<T, CreatedKey> key) {
        List<String> read = new ArrayList<>();
        CreatedKey after = null;
        while (read.size() < wanted) {
            List<T> rows = page.apply(after);
            assertThat(rows).hasSizeLessThanOrEqualTo(limit).isNotEmpty();
            rows.forEach(row -> read.add(id.apply(row)));
            after = key.apply(rows.getLast());
        }
        return read.subList(0, wanted);
    }

    private static ClientRow client(String clientId, Instant createdAt, @Nullable Instant revokedAt) {
        return new ClientRow(clientId, null, "Console " + clientId, JsonDocument.of("[\"http://127.0.0.1:8080/cb\"]"),
                OAuthRegistrationKind.MANUAL, OAuthClientAuthMethod.NONE, createdAt, "passkey:owner", revokedAt,
                revokedAt == null ? null : "passkey:owner");
    }

    private static OAuthTokenFamily family(String familyId, String clientId, AuthorId author, Instant createdAt,
            Instant expiresAt, @Nullable Instant revokedAt) {
        return new OAuthTokenFamily(familyId, clientId, author, "https://mcp.example.test/mcp", "mcp:tools",
                "passkey:owner", createdAt, createdAt, expiresAt, revokedAt, revokedAt == null ? null : "passkey:owner",
                revokedAt == null ? null : OAuthRevocationReason.OWNER_REVOKED);
    }
}
