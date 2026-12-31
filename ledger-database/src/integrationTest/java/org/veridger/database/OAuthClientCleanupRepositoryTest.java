// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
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
import org.veridger.database.repository.OAuthTokenRepository;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.domain.model.OAuthAuthCode;
import org.veridger.domain.model.OAuthTokenFamily;
import org.veridger.domain.rule.OAuthClientAuthMethod;
import org.veridger.domain.rule.OAuthRegistrationKind;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.JsonDocument;
import org.veridger.domain.value.Sha256;
import org.veridger.testplatform.database.StoredRows;

/**
 * The count of live dynamically registered clients (the registration limit) and the cleanup of the unused ones. The rows
 * of this test are dated decades before any other test's rows of the shared schema, so the cleanup cutoffs here reach only
 * them.
 */
@VeridgerKind("INT")
@DatabaseTest
class OAuthClientCleanupRepositoryTest {

    private static final Instant OLD = Instant.parse("1999-01-01T00:00:00Z");
    private static final Instant CUTOFF = Instant.parse("1999-03-01T00:00:00Z");

    private static ClientRow client(OAuthRegistrationKind kind, Instant createdAt, @Nullable Instant revokedAt) {
        return new ClientRow("oc_t" + UUID.randomUUID().toString().replace("-", ""), null, "Cleanup Test",
                JsonDocument.of("[\"http://127.0.0.1:9/cb\"]"), kind, OAuthClientAuthMethod.NONE, createdAt,
                "dcr:anonymous", revokedAt, revokedAt == null ? null : "passkey:owner");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0368")
    @ResourceLock(value = StoredRows.OAUTH, mode = ResourceAccessMode.READ_WRITE)
    @Test
    @DisplayName("OAS-08: only live dynamically registered clients are counted, and the cleanup deletes, oldest first and in batches, the dynamically registered clients older than the cutoff that no code or family refers to, never a manual one")
    void countAndCleanupOfDynamicClients(LedgerTestContext ctx) {
        OAuthClientRepository clients = ctx.bean(OAuthClientRepository.class);
        OAuthAuthCodeRepository codes = ctx.bean(OAuthAuthCodeRepository.class);
        OAuthTokenRepository tokens = ctx.bean(OAuthTokenRepository.class);
        IdAllocator ids = ctx.bean(IdAllocator.class);

        ClientRow unused = client(OAuthRegistrationKind.DCR, OLD, null);
        ClientRow revokedUnused = client(OAuthRegistrationKind.DCR, OLD.plusSeconds(60), OLD.plusSeconds(120));
        ClientRow withCode = client(OAuthRegistrationKind.DCR, OLD.plusSeconds(1), null);
        ClientRow withFamily = client(OAuthRegistrationKind.DCR, OLD.plusSeconds(2), null);
        ClientRow manual = client(OAuthRegistrationKind.MANUAL, OLD.plusSeconds(3), null);
        ClientRow recent = client(OAuthRegistrationKind.DCR, CUTOFF, null);
        AuthorId author = AuthorId.of("oauth:cleanup-" + UUID.randomUUID().toString().substring(0, 8));
        String familyId = UUID.randomUUID().toString();

        long liveBefore = clients.countLiveDynamic();
        ctx.txVoid(() -> {
            for (ClientRow row : new ClientRow[] {unused, revokedUnused, withCode, withFamily, manual, recent}) {
                clients.insert(row);
            }
            long id = ids.next(Counter.OAUTH_AUTH_CODE);
            codes.insertHandoff(new OAuthAuthCode(id, Sha256.ofText("handoff-" + familyId).hex(), null,
                    withCode.clientId(), author, "passkey:owner", "http://127.0.0.1:9/cb", null, "challenge",
                    "https://mcp.example.test/mcp", "mcp:tools", OLD, OLD.plusSeconds(60), null, OLD.plusSeconds(120),
                    null, null));
            tokens.insertFamily(new OAuthTokenFamily(familyId, withFamily.clientId(), author,
                    "https://mcp.example.test/mcp", "mcp:tools", "passkey:owner", OLD, OLD, OLD.plusSeconds(3600),
                    null, null, null));
        });
        // unused, withCode, withFamily and recent are live dynamic clients; the revoked and the manual one are not
        assertThat(clients.countLiveDynamic()).isEqualTo(liveBefore + 4);

        assertThat(ctx.tx(() -> clients.deleteUnusedDynamic(CUTOFF, 0))).isZero();
        assertThat(ctx.tx(() -> clients.deleteUnusedDynamic(CUTOFF, 1))).isEqualTo(1);
        assertThat(clients.findByClientId(unused.clientId())).as("the oldest goes first").isEmpty();
        assertThat(clients.findByClientId(revokedUnused.clientId())).isPresent();
        assertThat(ctx.tx(() -> clients.deleteUnusedDynamic(CUTOFF, 10))).isEqualTo(1);
        assertThat(clients.findByClientId(revokedUnused.clientId())).isEmpty();
        assertThat(ctx.tx(() -> clients.deleteUnusedDynamic(CUTOFF, 10))).isZero();
        for (ClientRow kept : new ClientRow[] {withCode, withFamily, manual, recent}) {
            assertThat(clients.findByClientId(kept.clientId())).as(kept.toString()).contains(kept);
        }
        assertThat(clients.countLiveDynamic()).isEqualTo(liveBefore + 3);

        // once their code and family are cleaned up, the two used clients are unused as well; the manual one stays
        ctx.txVoid(() -> {
            codes.pruneExpired(OLD.plusSeconds(121), 10);
            tokens.pruneExpiredAndRevoked(OLD.plusSeconds(3601), 10);
        });
        assertThat(tokens.findFamily(familyId)).isEmpty();
        assertThat(ctx.tx(() -> clients.deleteUnusedDynamic(CUTOFF, 10))).isEqualTo(2);
        assertThat(clients.findByClientId(withCode.clientId())).isEmpty();
        assertThat(clients.findByClientId(withFamily.clientId())).isEmpty();
        assertThat(clients.findByClientId(manual.clientId())).contains(manual);
        assertThat(clients.findByClientId(recent.clientId())).contains(recent);
        assertThat(clients.countLiveDynamic()).isEqualTo(liveBefore + 1);
    }
}
