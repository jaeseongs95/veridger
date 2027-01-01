// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.oauth.OAuthAdminService;
import org.veridger.application.oauth.OAuthAdminService.ManualClientCommand;
import org.veridger.application.support.Expect;
import org.veridger.application.support.HeldTransaction;
import org.veridger.application.support.LedgerAppContext;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Parallel;
import org.veridger.database.repository.OAuthTokenRepository;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.OAuthTokenFamily;
import org.veridger.domain.rule.OAuthClientAuthMethod;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.testing.database.LockWaits;
import org.veridger.testplatform.database.StoredRows;

/**
 * OAW-11, OAW-12: an OAuth client or token family is revoked once. A second revocation of the same target is refused as
 * {@code host-key-revoke} refuses a key that is not live (NOT_FOUND), changes nothing and writes no audit row, also when
 * another owner action revoked it between the read and the update.
 */
@VeridgerKind("INT")
@LedgerServiceTest
@ResourceLock(value = StoredRows.OAUTH, mode = ResourceAccessMode.READ)
class OAuthRevokeOnceTest {

    private static final OwnerIdentity OWNER = OwnerIdentity.of("passkey:owner");
    private static final String RESOURCE = "https://mcp.example.test/mcp";

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8447")
    @Test
    @DisplayName("OAW-11: a second revoke of a client, of a family, and of a family that the client revocation cascaded to "
            + "is NOT_FOUND with no second audit row; unknown IDs are NOT_FOUND and blank IDs REQUIRED")
    void oaw11_secondRevokeIsRefusedWithoutAudit(LedgerAppContext ctx) {
        OAuthAdminService admin = ctx.bean(OAuthAdminService.class);
        String clientId = client(admin, "Once Client");
        String single = family(ctx, clientId, "oauth:once-a");
        String cascaded = family(ctx, clientId, "oauth:once-b");

        admin.revokeTokenFamily(single, OWNER);
        assertThat(ctx.jdbc().sql("SELECT COUNT(*) FROM oauth_token_family WHERE family_id = ? AND revocation_reason = 'OWNER_REVOKED'").param(single).query(Long.class).single())
                .isEqualTo(1);
        assertThat(audits(ctx, "OAUTH_GRANT_REVOKED", "oauth:once-a|" + clientId)).isEqualTo(1);
        Expect.fails(() -> admin.revokeTokenFamily(single, OWNER), LookupCode.NOT_FOUND);
        Expect.fails(() -> admin.revokeTokenFamily(" " + single + " ", OWNER), LookupCode.NOT_FOUND);
        assertThat(audits(ctx, "OAUTH_GRANT_REVOKED", "oauth:once-a|" + clientId)).isEqualTo(1);

        assertThat(admin.revokeClient(clientId, OWNER)).isEqualTo(1);
        assertThat(audits(ctx, "OAUTH_CLIENT_REVOKED", clientId)).isEqualTo(1);
        Expect.fails(() -> admin.revokeClient(clientId, OWNER), LookupCode.NOT_FOUND);
        assertThat(audits(ctx, "OAUTH_CLIENT_REVOKED", clientId)).isEqualTo(1);

        Expect.fails(() -> admin.revokeTokenFamily(cascaded, OWNER), LookupCode.NOT_FOUND);
        assertThat(audits(ctx, "OAUTH_GRANT_REVOKED", "oauth:once-b|" + clientId)).isZero();

        Expect.fails(() -> admin.revokeClient("oc_unknown", OWNER), LookupCode.NOT_FOUND);
        Expect.fails(() -> admin.revokeTokenFamily("fam-unknown", OWNER), LookupCode.NOT_FOUND);
        Expect.refused(() -> admin.revokeClient(" ", OWNER), "client_id", ValidationReason.REQUIRED);
        Expect.refused(() -> admin.revokeTokenFamily(null, OWNER), "family_id", ValidationReason.REQUIRED);
        Expect.refused(() -> admin.revokeClient(null, OWNER), "client_id", ValidationReason.REQUIRED);
        Expect.refused(() -> admin.revokeTokenFamily(" ", OWNER), "family_id", ValidationReason.REQUIRED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8448")
    @Test
    @DisplayName("OAW-12: when another transaction revokes the client or the family after the read, the owner's revoke waits "
            + "for it, then is NOT_FOUND and its audit row is rolled back with it")
    void oaw12_revokeThatLosesTheRaceIsRolledBack(LedgerAppContext ctx) throws Exception {
        OAuthAdminService admin = ctx.bean(OAuthAdminService.class);
        String clientId = client(admin, "Race Client");
        String familyId = family(ctx, clientId, "oauth:race-a");

        HeldTransaction<Integer> familyHold = HeldTransaction.start(ctx, () -> ctx.jdbc()
                .sql("UPDATE oauth_token_family SET revoked_at = :at, revoked_by = 'other', "
                        + "revocation_reason = 'TOKEN_REVOKED' WHERE family_id = :id")
                .param("at", java.sql.Timestamp.from(ctx.clock().instant())).param("id", familyId).update());
        int familyHolder = familyHold.awaitHeld();
        Future<?> familyRevoke = Parallel.start(() -> admin.revokeTokenFamily(familyId, OWNER));
        LockWaits.awaitWaitingFor(ctx.jdbc(), familyHolder);
        familyHold.release();
        assertNotFound(familyRevoke);
        assertThat(audits(ctx, "OAUTH_GRANT_REVOKED", "oauth:race-a|" + clientId)).isZero();

        HeldTransaction<Integer> clientHold = HeldTransaction.start(ctx, () -> ctx.jdbc()
                .sql("UPDATE oauth_client SET revoked_at = :at, revoked_by = 'other' WHERE client_id = :id")
                .param("at", java.sql.Timestamp.from(ctx.clock().instant())).param("id", clientId).update());
        int clientHolder = clientHold.awaitHeld();
        Future<Integer> clientRevoke = Parallel.start(() -> admin.revokeClient(clientId, OWNER));
        LockWaits.awaitWaitingFor(ctx.jdbc(), clientHolder);
        clientHold.release();
        assertNotFound(clientRevoke);
        assertThat(audits(ctx, "OAUTH_CLIENT_REVOKED", clientId)).isZero();
    }

    private static void assertNotFound(Future<?> revoke) throws InterruptedException, java.util.concurrent.TimeoutException {
        try {
            revoke.get(60, TimeUnit.SECONDS);
            throw new AssertionError("the revoke that lost the race succeeded");
        } catch (ExecutionException failed) {
            assertThat(failed.getCause()).isInstanceOf(LedgerException.class);
            assertThat(((LedgerException) failed.getCause()).code()).isEqualTo(LookupCode.NOT_FOUND);
        }
    }

    private static String client(OAuthAdminService admin, String name) {
        return admin.registerManualClient(new ManualClientCommand(name, List.of("https://client.example.test/cb"),
                OAuthClientAuthMethod.NONE), OWNER).client().clientId();
    }

    private static String family(LedgerAppContext ctx, String clientId, String author) {
        String familyId = UUID.randomUUID().toString();
        Instant now = ctx.clock().instant();
        ctx.txVoid(() -> ctx.bean(OAuthTokenRepository.class).insertFamily(new OAuthTokenFamily(familyId, clientId, AuthorId.of(author),
                RESOURCE, "mcp:tools", OWNER.value(), now, now, now.plus(Duration.ofDays(7)), null, null, null)));
        return familyId;
    }

    private static long audits(LedgerAppContext ctx, String operation, String subject) {
        return ctx.jdbc().sql("SELECT COUNT(*) FROM owner_audit WHERE operation = ? AND subject = ?").param(operation).param(subject).query(Long.class).single();
    }
}
