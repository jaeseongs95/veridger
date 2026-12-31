// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.Counter;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.OAuthAuthCodeRepository;
import org.veridger.database.repository.OAuthClientRepository;
import org.veridger.database.repository.OAuthClientRepository.ClientRow;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.domain.model.OAuthAuthCode;
import org.veridger.domain.rule.OAuthClientAuthMethod;
import org.veridger.domain.rule.OAuthRegistrationKind;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.JsonDocument;
import org.veridger.domain.value.Sha256;
import org.veridger.testplatform.database.StoredRows;

/**
 * OCV-26: the batch of the cleanup of expired authorization codes. The rows are dated decades before any other test's
 * rows of the shared schema, so the cutoffs here reach only them.
 */
@VeridgerKind("INT")
@DatabaseTest
class OAuthCodePruneBatchTest {

    private static final Instant OLD = Instant.parse("1998-01-01T00:00:00Z");

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0242")
    @ResourceLock(value = StoredRows.OAUTH, mode = ResourceAccessMode.READ_WRITE)
    @Test
    @DisplayName("OCV-26: a code cleanup with a batch of 0 or less removes nothing; a batch of 1 removes the code that expired first, then the next")
    void codeCleanupRemovesAtMostItsBatch(LedgerTestContext ctx) {
        OAuthClientRepository clients = ctx.bean(OAuthClientRepository.class);
        OAuthAuthCodeRepository codes = ctx.bean(OAuthAuthCodeRepository.class);
        IdAllocator ids = ctx.bean(IdAllocator.class);
        ClientRow client = new ClientRow("oc_p" + UUID.randomUUID().toString().replace("-", ""), null, "Prune Batch",
                JsonDocument.of("[\"http://127.0.0.1:9/cb\"]"), OAuthRegistrationKind.MANUAL,
                OAuthClientAuthMethod.NONE, OLD, "passkey:owner", null, null);
        AuthorId author = AuthorId.of("oauth:prune-" + UUID.randomUUID().toString().substring(0, 8));
        List<String> handoffs = List.of("first-" + UUID.randomUUID(), "second-" + UUID.randomUUID());
        ctx.txVoid(() -> {
            clients.insert(client);
            for (int n = 0; n < handoffs.size(); n++) {
                codes.insertHandoff(new OAuthAuthCode(ids.next(Counter.OAUTH_AUTH_CODE),
                        Sha256.ofText(handoffs.get(n)).hex(), null, client.clientId(), author, "passkey:owner",
                        "http://127.0.0.1:9/cb", null, "challenge", "https://mcp.example.test/mcp", "mcp:tools", OLD,
                        OLD.plusSeconds(60), null, OLD.plusSeconds(120 + n), null, null));
            }
        });
        Instant cutoff = OLD.plusSeconds(3600);

        assertThat(ctx.tx(() -> codes.pruneExpired(cutoff, 0))).isZero();
        assertThat(ctx.tx(() -> codes.pruneExpired(cutoff, -1))).isZero();
        assertThat(codes.findByHandoffHash(Sha256.ofText(handoffs.getFirst()).hex())).isPresent();

        assertThat(ctx.tx(() -> codes.pruneExpired(cutoff, 1))).isEqualTo(1);
        assertThat(codes.findByHandoffHash(Sha256.ofText(handoffs.get(0)).hex())).as("expired first").isEmpty();
        assertThat(codes.findByHandoffHash(Sha256.ofText(handoffs.get(1)).hex())).isPresent();
        assertThat(ctx.tx(() -> codes.pruneExpired(cutoff, 1))).isEqualTo(1);
        assertThat(codes.findByHandoffHash(Sha256.ofText(handoffs.get(1)).hex())).isEmpty();
    }
}
